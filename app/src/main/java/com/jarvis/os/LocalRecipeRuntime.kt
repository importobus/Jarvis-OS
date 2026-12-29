package com.jarvis.os

import android.content.ContentValues
import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import com.jarvis.os.LocalRecipePolicy.Command
import com.jarvis.os.LocalRecipePolicy.State
import com.jarvis.os.LocalRecipePolicy.Step
import com.jarvis.os.LocalRecipePolicy.Verb

/** Existing SQLite v7 tables; no migration required. Only local read probes. */
object LocalRecipeRuntime {
    private val generation = AtomicLong()
    fun cancelAll() { generation.incrementAndGet() }
    @Synchronized fun handle(context: Context, command: Command): CommandResponse {
        val db = JarvisDb.getInstance(context)
        val sql = db.writableDatabase
        val now = System.currentTimeMillis()
        val key = LocalRecipePolicy.key(command.name)
        fun values(vararg pairs: Pair<String, Any>): ContentValues = ContentValues().apply {
            for ((k, v) in pairs) when(v) {
                is String -> put(k, v)
                is Int -> put(k, v)
                is Long -> put(k, v)
            }
        }
        fun definitionState(state: State) = sql.update("recipe_definitions",
            values("state" to state.name, "updated_at_ms" to System.currentTimeMillis()),
            "recipe_id = ?", arrayOf(key)) == 1
        return try {
            // A previous process death must never appear as an active or completed run.
            sql.update("recipe_runs", values("status" to "INTERRUPTED", "updated_at_ms" to now),
                "status = 'RUNNING'", null)
            if (command.verb == Verb.LIST) {
                val lines = mutableListOf<String>()
                sql.rawQuery("""SELECT d.display_name_ar, d.state,
                    (SELECT r.status FROM recipe_runs r WHERE r.recipe_id=d.recipe_id ORDER BY r.id DESC LIMIT 1)
                    FROM recipe_definitions d WHERE channel='LOCAL_READ_ONLY' ORDER BY d.updated_at_ms DESC LIMIT 50""", null).use { c ->
                    while(c.moveToNext()) lines.add("• ${c.getString(0)} — ${c.getString(1)}${if(c.isNull(2)) "" else " | آخر تشغيل: ${c.getString(2)}"}")
                }
                return CommandResponse(if(lines.isEmpty()) "لا توجد وصفات بعد. علّم وصفة صباح: حالة الجوال؛ التذكيرات" else lines.joinToString("\n"))
            }
            if (command.verb == Verb.TEACH) {
                val id = sql.insertWithOnConflict("recipe_definitions", null, values(
                    "recipe_id" to key, "display_name_ar" to command.name,
                    "template_command" to command.steps.joinToString("|") { it.name },
                    "state" to State.DRAFT.name, "channel" to "LOCAL_READ_ONLY",
                    "created_at_ms" to now, "updated_at_ms" to now
                ), android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
                return CommandResponse(if(id == -1L) "يوجد اسم وصفة مطابق؛ اختر اسمًا جديدًا." else
                    "حُفظت مسودة «${command.name}» (${command.steps.size} خطوات). جرّب وصفة ${command.name}")
            }
            val stored = sql.rawQuery("SELECT state, template_command FROM recipe_definitions WHERE recipe_id=? AND channel='LOCAL_READ_ONLY'", arrayOf(key))
                .use { c -> if(c.moveToFirst()) c.getString(0) to c.getString(1) else null }
                ?: return CommandResponse("الوصفة غير موجودة: «${command.name}».")
            val state = State.valueOf(stored.first)
            val steps = LocalRecipePolicy.decode(stored.second) ?: return CommandResponse("خطوات الوصفة غير صالحة.")
            if(command.verb == Verb.APPROVE) {
                if(!LocalRecipePolicy.canApprove(state)) return CommandResponse("يجب نجاح التجربة قبل الاعتماد.")
                return CommandResponse(if(definitionState(State.VERIFIED)) "اعتمدت وصفة «${command.name}»." else "لم يُحفظ الاعتماد.")
            }
            val dry = command.verb == Verb.TEST
            if (dry && !LocalRecipePolicy.canTest(state)) return CommandResponse("الوصفة معتمدة بالفعل؛ شغّلها مباشرة.")
            if (!dry && !LocalRecipePolicy.canRun(state)) return CommandResponse("جرّب الوصفة واعتمدها أولًا.")
            val token = generation.get()
            val runId = sql.insertOrThrow("recipe_runs", null, values("recipe_id" to key, "last_completed_index" to -1,
                "total_targets" to steps.size, "status" to "RUNNING", "started_at_ms" to now, "updated_at_ms" to now))
            fun checkpoint(index: Int, status: String) {
                check(sql.update("recipe_runs", values("last_completed_index" to index, "status" to status,
                    "updated_at_ms" to System.currentTimeMillis()), "id=?", arrayOf(runId.toString())) == 1)
            }
            var last = -1
            val output = mutableListOf<String>()
            try {
                for((i, step) in steps.withIndex()) {
                    if(token != generation.get()) {
                        checkpoint(last, "INTERRUPTED")
                        return CommandResponse("أُوقفت الوصفة بعد ${last + 1}/${steps.size} خطوات.")
                    }
                    output += "• ${step.label}: " + when(step) {
                        Step.HEALTH -> SystemHealthGuard.check(context, isUserInitiated = true).let { "${it.batteryPct}% — ${it.reason}" }
                        Step.PENDING_REPLIES -> db.getPendingReplies(limit = 250).let { "${it.size} محادثة في أحدث 250 رسالة غير معالجة (حد القراءة)." }
                        Step.REMINDERS -> "${db.getPendingScheduledTasks().size} تذكير مجدول."
                        Step.CAMPAIGN -> db.getLatestCampaignAnyStatus()?.let { c -> db.getCampaignProgress(c.id).let { p -> "#${c.id} ${c.status} — ${p.first}/${p.second}" } } ?: "لا توجد حملة."
                    }
                    last = i
                    checkpoint(last, "RUNNING")
                }
                if(token != generation.get()) {
                    checkpoint(last, "INTERRUPTED")
                    return CommandResponse("أُوقفت الوصفة قبل إكمال التشغيل.")
                }
                checkpoint(last, if(dry) "DRY_RUN_OK" else "DONE")
                if(dry) check(definitionState(State.DRY_RUN))
                CommandResponse((if(dry) "نجحت التجربة المحلية؛ يمكنك الآن اعتماد الوصفة." else "اكتملت الوصفة المحلية.") + "\n" + output.joinToString("\n"))
            } catch(e: Exception) {
                checkpoint(last, "FAILED")
                CommandResponse("لم تكتمل الوصفة؛ آخر خطوة مكتملة: ${last+1}/${steps.size}. (${e.javaClass.simpleName})")
            }
        } catch(e: Exception) {
            CommandResponse("تعذر حفظ أو قراءة الوصفة المحلية (${e.javaClass.simpleName}).")
        }
    }
}
