package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Data-driven JSON Playbooks engine (zero APK rebuilds).
 * Exports clean .json Profiles containing ONLY playbooks & workflows (no personal messages/keys)
 * so profiles can be shared cleanly (e.g. HR / accounting workflows).
 */
object PlaybookEngine {
    @Volatile private var runningPlaybook = false

    private val triggerPrefixes = listOf("شغل ", "نفذ ", "ابدأ ", "ابدا ", "run ", "start ", "execute ")

    fun seedDefaultPlaybooksIfEmpty(context: Context) {
        val db = JarvisDb.getInstance(context)
        if (db.getAllPlaybooks().isNotEmpty()) return
        db.upsertPlaybook(
            name = "روتين الصباح",
            triggerPhrase = "روتين الصباح",
            stepsJson = JSONArray().put("ملخص اليوم").put("من ينتظر ردي").toString()
        )
        db.upsertPlaybook(
            name = "فحص نهاية الدوام",
            triggerPhrase = "نهاية الدوام",
            stepsJson = JSONArray().put("من ينتظر ردي").put("التذكيرات").put("حالة الجوال").toString()
        )
    }

    fun tryRunMatchingPlaybook(context: Context, normInput: String): CommandResponse? {
        if (runningPlaybook) return null
        val db = JarvisDb.getInstance(context)
        var pb = db.findPlaybookByTrigger(normInput)
        if (pb == null) {
            for (p in triggerPrefixes) {
                val pn = jarvis.core.TextNorm.key(p)
                if (normInput.startsWith(pn)) {
                    val stripped = normInput.removePrefix(pn).trim()
                    if (stripped.isNotEmpty()) {
                        pb = db.findPlaybookByTrigger(stripped)
                        if (pb != null) break
                    }
                }
            }
        }
        return pb?.let { runPlaybook(context, it) }
    }

    fun runPlaybook(context: Context, pb: PlaybookItem): CommandResponse {
        if (runningPlaybook) return CommandResponse("هناك Playbook قيد التشغيل حالياً.")
        runningPlaybook = true
        return try {
            val steps = JSONArray(pb.stepsJson)
            val sb = StringBuilder()
            sb.append("تشغيل Playbook: «${pb.name}» (${steps.length()} خطوات)\n")
            for (i in 0 until steps.length()) {
                val cmd = steps.optString(i, "").trim()
                if (cmd.isEmpty()) continue
                val res = CommandGrammar.handleLocalOnly(context, cmd)
                sb.append("\n[${i + 1}] $cmd:\n")
                sb.append(res?.message ?: "تم التخطي (يتطلب اتصال Gemini).")
            }
            JarvisDb.getInstance(context).logAudit("USER", "RUN_PLAYBOOK", pb.name, "LOCAL", "EXECUTE", "steps=${steps.length()}")
            CommandResponse(sb.toString().trim())
        } catch (t: Throwable) {
            CommandResponse("فشل تشغيل Playbook «${pb.name}»: ${t.message}")
        } finally {
            runningPlaybook = false
        }
    }

    fun exportProfileJson(context: Context): File {
        val db = JarvisDb.getInstance(context)
        val playbooks = db.getAllPlaybooks()
        val arr = JSONArray()
        for (p in playbooks) {
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("trigger_phrase", p.triggerPhrase)
                    .put("steps", JSONArray(p.stepsJson))
                    .put("enabled", p.enabled)
            )
        }
        val root = JSONObject()
            .put("schema", "jarvis_profile_v1")
            .put("exported_at_ms", System.currentTimeMillis())
            .put("note", "Clean workflow profile (no personal messages, contacts, or API keys)")
            .put("playbooks", arr)

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(context.cacheDir, "backups").apply { mkdirs() }
        val out = File(dir, "jarvis-profile-$ts.json")
        out.writeText(root.toString(2), Charsets.UTF_8)
        db.logAudit("USER", "EXPORT_PROFILE", out.name, "LOCAL", "EXECUTE", "playbooks=${playbooks.size}")
        return out
    }

    fun importProfileJson(context: Context, inputStream: InputStream): String {
        val raw = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(raw)
        if (root.optString("schema") != "jarvis_profile_v1") {
            throw IllegalArgumentException("صيغة الملف غير مدعومة (المطلوب jarvis_profile_v1).")
        }
        val arr = root.optJSONArray("playbooks") ?: JSONArray()
        val db = JarvisDb.getInstance(context)
        var imported = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            val trigger = obj.optString("trigger_phrase", "").trim()
            val steps = obj.optJSONArray("steps") ?: continue
            if (name.isNotEmpty() && trigger.isNotEmpty() && steps.length() > 0) {
                db.upsertPlaybook(name, trigger, steps.toString())
                imported++
            }
        }
        db.logAudit("USER", "IMPORT_PROFILE", "json", "LOCAL", "EXECUTE", "imported=$imported")
        return "تم استيراد ملف الـ Profile بنجاح ✅ (عدد Playbooks: $imported)"
    }
}
