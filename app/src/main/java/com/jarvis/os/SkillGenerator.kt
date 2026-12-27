package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SkillGenerator {

    /**
     * Converts repeated confirmed USER_LOCAL habits from PatternEngine into active JSON Playbooks
     * without any APK rebuild or unsafe runtime code execution.
     */
    fun generateSkillsFromHabits(context: Context): String {
        val habits = PatternEngine.detectPatterns(context)
        if (habits.isEmpty()) {
            return "لم تُرصد عادات متكررة كافية بعد (كرّر نفس الأمر مرتين على الأقل ليقترحه PatternEngine)."
        }
        val db = JarvisDb.getInstance(context)
        var created = 0
        val createdNames = ArrayList<String>()
        for (h in habits.take(5)) {
            val skillName = "عادة: ${h.sampleCmd.take(24)}"
            val trigger = h.sampleCmd.trim()
            val steps = JSONArray().put(trigger).toString()
            db.upsertPlaybook(skillName, trigger, steps)
            created++
            createdNames.add("• «$skillName» (${h.count}×)")
        }
        db.logAudit("USER", "SKILL_GEN_HABITS", "playbooks", "LOCAL", "EXECUTE", "created=$created")
        return "تم تحويل $created عادة متكررة إلى مهارات Playbook جاهزة ✅:\n" + createdNames.joinToString("\n")
    }

    /**
     * Parses a manual skill line: "اسم المهارة | عبارة التشغيل | خطوة 1 ; خطوة 2"
     */
    fun createCustomSkill(context: Context, spec: String): String {
        val parts = spec.split("|").map { it.trim() }
        if (parts.size < 3) {
            return "الصيغة المطلوبة:\nاسم المهارة | عبارة التشغيل | أمر 1 ; أمر 2\nمثال: فحص المساء | مسائي | ملخص اليوم ; من ينتظر ردي"
        }
        val name = parts[0]
        val trigger = parts[1]
        val stepList = parts[2].split(";", "؛").map { it.trim() }.filter { it.isNotEmpty() }
        if (name.isEmpty() || trigger.isEmpty() || stepList.isEmpty()) {
            return "تأكد من ملء الاسم وعبارة التشغيل وخطوة واحدة على الأقل."
        }
        val arr = JSONArray()
        for (st in stepList) arr.put(st)
        val db = JarvisDb.getInstance(context)
        db.upsertPlaybook(name, trigger, arr.toString())
        db.logAudit("USER", "SKILL_GEN_CUSTOM", name, "LOCAL", "EXECUTE", "steps=${stepList.size}")
        return "تم إنشاء المهارة «$name» ✅\nقل أو اكتب «$trigger» لتنفيذ ${stepList.size} خطوات تلقائياً."
    }
}

object NeedleDatasetExporter {
    fun isExportableTrajectory(source: String, intent: String): Boolean {
        if (source != "USER_LOCAL") return false
        val upperIntent = intent.uppercase(Locale.ROOT)
        if (upperIntent.contains("VAULT") || upperIntent.contains("PERSONAL")) return false
        return true
    }

    /**
     * Exports ONLY confirmed USER_LOCAL trajectories (redacted) into JSONL format
     * ready for future Cactus Needle 3 LoRA fine-tuning.
     */
    fun exportJsonl(context: Context): Pair<File, Int> {
        val db = JarvisDb.getInstance(context)
        val rows = db.getConfirmedTrajectories(limit = 500)
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(context.cacheDir, "backups").apply { mkdirs() }
        val file = File(dir, "jarvis-needle3-dataset-$ts.jsonl")

        val sb = StringBuilder()
        var exportedCount = 0
        for ((cmd, intent) in rows) {
            if (!isExportableTrajectory("USER_LOCAL", intent)) continue
            val safeCmd = GeminiClient.redactIfNeeded(context, cmd)
            val line = JSONObject()
                .put("source", "USER_LOCAL")
                .put("input", safeCmd)
                .put("intent", intent)
                .toString()
            sb.append(line).append('\n')
            exportedCount++
        }
        file.writeText(sb.toString(), Charsets.UTF_8)
        db.logAudit("USER", "EXPORT_NEEDLE_JSONL", file.name, "LOCAL", "EXECUTE", "rows=$exportedCount")
        return file to exportedCount
    }
}
