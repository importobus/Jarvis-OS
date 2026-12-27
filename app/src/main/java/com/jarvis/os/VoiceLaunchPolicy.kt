package com.jarvis.os

/** Exact, bounded allowlist for cloud-transcribed launch requests. */
object VoiceLaunchPolicy {
    private val targets = mapOf(
        "واتساب" to "واتساب", "الواتساب" to "واتساب", "واتساب بزنس" to "واتساب بزنس",
        "whatsapp" to "whatsapp", "whatsapp business" to "whatsapp business",
        "يوتيوب" to "يوتيوب", "اليوتيوب" to "يوتيوب", "youtube" to "youtube",
        "كروم" to "كروم", "chrome" to "chrome", "تيليجرام" to "تيليجرام",
        "telegram" to "telegram", "الاعدادات" to "الاعدادات", "الإعدادات" to "الإعدادات",
        "settings" to "settings"
    )
    fun target(command: String): String? {
        val normalized = command.trim().lowercase(java.util.Locale.ROOT)
        val prefix = listOf("افتح ", "فتح ", "open ").firstOrNull { normalized.startsWith(it) } ?: return null
        return targets[normalized.removePrefix(prefix).trim()]
    }
}
