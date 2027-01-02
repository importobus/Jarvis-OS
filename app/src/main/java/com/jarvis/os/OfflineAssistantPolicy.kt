package com.jarvis.os

import java.util.Locale

/**
 * Routing and user-facing contracts for the dependable local-first assistant.
 *
 * This file deliberately has no Android dependencies so the routing rules can be
 * regression-tested on a JVM. A cloud request is never inferred from an ordinary
 * question when offline-assistant mode is enabled.
 */
object OfflineAssistantPolicy {
    private val CLOUD_PREFIXES = listOf("سحابي:", "cloud:", "online:")

    const val LOCAL_ONLY_MESSAGE: String =
        "وضع المساعد الأوفلاين مفعّل. الذاكرة والمهام تعملان محليًا. " +
            "جرّب: «تذكر ...»، «ابحث عن ...»، أو «ذكرني بعد 15 دقيقة ...». " +
            "الفهم الحر وتحليل الصوت يحتاجان محركًا محليًا مهيأً؛ لا يُرسل الطلب إلى السحابة تلقائيًا."

    const val LOCAL_AUDIO_MESSAGE: String =
        "تحليل الصوت السحابي متوقف في الوضع الأوفلاين؛ لم يتم إرسال التسجيل. " +
            "استخدم التعرف الأوفلاين المثبت أو فعّل محرك Whisper المحلي، أو أوقف وضع المساعد الأوفلاين صراحة."

    /** Returns the payload only for an explicit cloud opt-in such as «سحابي: اشرح ...». */
    fun extractCloudPrompt(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        for (prefix in CLOUD_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return trimmed.substring(prefix.length).trim().ifEmpty { null }
            }
        }
        return null
    }

    /**
     * True when the ordinary cloud fallback must be suppressed.
     * Explicit local-LLM requests and explicit cloud opt-ins remain possible.
     */
    fun shouldBlockCloudFallback(
        offlineMode: Boolean,
        rawInput: String,
        explicitLocalPrompt: Boolean = false
    ): Boolean = offlineMode && !explicitLocalPrompt && extractCloudPrompt(rawInput) == null

    /** Removes an explicit cloud prefix before handing the prompt to the existing client. */
    fun withoutCloudPrefix(rawInput: String): String = extractCloudPrompt(rawInput) ?: rawInput.trim()
}
