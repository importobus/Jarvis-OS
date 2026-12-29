package com.jarvis.os

import android.content.Context
import jarvis.core.TextNorm
import org.json.JSONArray

data class LearnedPattern(
    val normalizedCmd: String,
    val sampleCmd: String,
    val intent: String,
    val count: Int
)

/**
 * Foundational Adaptive Learning Engine (Data-driven, ZERO unsafe runtime DEX patching).
 * Learns ONLY from user-confirmed local trajectories (never untrusted notifications or AI guesses).
 * Designed so any user (e.g., personal, HR, or accounting workflows) turns repeated habits into
 * reusable rules/shortcuts without rebuilding the APK.
 */
object PatternEngine {
    const val MIN_REPEAT_THRESHOLD = 2

    fun detectPatterns(context: Context, minCount: Int = MIN_REPEAT_THRESHOLD): List<LearnedPattern> {
        val db = JarvisDb.getInstance(context)
        val rows = db.getConfirmedTrajectories(limit = 300)
        if (rows.isEmpty()) return emptyList()

        data class Bucket(var sample: String, var intent: String, var count: Int)
        val buckets = LinkedHashMap<String, Bucket>()

        for ((cmd, intent) in rows) {
            val norm = TextNorm.key(cmd)
            if (norm.isBlank()) continue
            val key = "$intent::$norm"
            val existing = buckets[key]
            if (existing == null) {
                buckets[key] = Bucket(cmd.trim(), intent, 1)
            } else {
                existing.count += 1
            }
        }

        return buckets.entries
            .filter { it.value.count >= minCount }
            .sortedByDescending { it.value.count }
            .map { (k, v) ->
                LearnedPattern(
                    normalizedCmd = k.substringAfter("::"),
                    sampleCmd = v.sample,
                    intent = v.intent,
                    count = v.count
                )
            }
    }

    fun promoteTopPatternsToPlaybooks(context: Context, maxToPromote: Int = 5): String {
        val patterns = detectPatterns(context, MIN_REPEAT_THRESHOLD).take(maxToPromote)
        if (patterns.isEmpty()) {
            return "لا توجد عادات متكررة كافية (مرتين على الأقل) لتحويلها إلى مهارات الآن."
        }
        val db = JarvisDb.getInstance(context)
        val existingTriggers = db.getAllPlaybooks().map { TextNorm.key(it.triggerPhrase) }.toSet()
        var created = 0
        val createdNames = ArrayList<String>()
        for (p in patterns) {
            val trigNorm = TextNorm.key(p.sampleCmd)
            if (trigNorm.isEmpty() || trigNorm in existingTriggers) continue
            val label = "عادة: ${p.sampleCmd.take(28)}"
            val steps = JSONArray().put(p.sampleCmd).toString()
            db.upsertPlaybook(name = label, triggerPhrase = p.sampleCmd, stepsJson = steps)
            createdNames.add("«${p.sampleCmd}»")
            created++
        }
        return if (created == 0) {
            "جميع عاداتك المتكررة محفوظة بالفعل ضمن المهارات (Playbooks) ✅"
        } else {
            db.logAudit("USER", "PROMOTE_PATTERNS", "playbooks", "LOCAL", "EXECUTE", "created=$created")
            "تم تحويل $created من عاداتك المتكررة إلى مهارات تلقائية ✅:\n• " + createdNames.joinToString("\n• ")
        }
    }

    fun formatSuggestionsReport(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val total = db.getConfirmedTrajectories(limit = 500).size
        val patterns = detectPatterns(context, MIN_REPEAT_THRESHOLD)

        if (patterns.isEmpty()) {
            return "محرك التعلّم التكيّفي (PatternEngine):\n" +
                "الأوامر المؤكدة المسجّلة: $total\n" +
                "لا توجد أنماط متكررة (مرتين أو أكثر) بعد. استمر في استخدام جارفيس وسيحوّل عاداتك المتكررة تلقائياً إلى قواعد سريعة بدون إعادة بناء التطبيق."
        }

        val sb = StringBuilder()
        sb.append("أنماطك المتكررة الجاهزة للتحويل إلى قواعد سريعة (${patterns.size}):\n")
        for (p in patterns.take(10)) {
            sb.append("• [تكرّر ${p.count}× | ${p.intent}] «${p.sampleCmd}»\n")
        }
        sb.append("\n(قل «حوّل عاداتي لمهارات» لحفظها تلقائياً كـ Playbooks.)")
        return sb.toString().trim()
    }
}
