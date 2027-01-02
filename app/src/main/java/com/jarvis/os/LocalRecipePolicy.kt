package com.jarvis.os

import java.util.Locale

/** Deliberately read-only: a recipe cannot smuggle a command into an executor. */
object LocalRecipePolicy {
    enum class Step(val label: String) {
        HEALTH("حالة الجوال"), PENDING_REPLIES("الردود المعلقة"),
        REMINDERS("التذكيرات"), CAMPAIGN("الحملة")
    }
    enum class State { DRAFT, DRY_RUN, VERIFIED }
    enum class Verb { TEACH, TEST, APPROVE, RUN, LIST }
    data class Command(val verb: Verb, val name: String = "", val steps: List<Step> = emptyList())
    sealed class Parsed {
        data class Valid(val command: Command): Parsed()
        data class Invalid(val message: String): Parsed()
        object Other: Parsed()
    }
    private fun clean(s: String) = s.trim().lowercase(Locale.ROOT)
        .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
        .replace(Regex("[أإآ]"), "ا").replace('ة', 'ه').replace(Regex("\\s+"), " ")
    fun key(name: String) = clean(name)
    fun parse(raw: String): Parsed {
        val input = clean(raw)
        if (input == "قائمه الوصفات" || input == "الوصفات" || input == "list recipes")
            return Parsed.Valid(Command(Verb.LIST))
        val prefixes = mapOf("علم وصفه" to Verb.TEACH, "جرب وصفه" to Verb.TEST,
            "اعتمد وصفه" to Verb.APPROVE, "شغل وصفه" to Verb.RUN, "run recipe" to Verb.RUN)
        val entry = prefixes.entries.firstOrNull { input == it.key || input.startsWith(it.key + " ") }
            ?: return Parsed.Other
        val payload = input.removePrefix(entry.key).trim()
        val name = payload.substringBefore(':').trim()
        if (name.isBlank() || name.length > 48 || !name.matches(Regex("[\\p{L}\\p{N} _-]+")))
            return Parsed.Invalid("حدد اسم وصفة واضحًا (1–48 حرفًا).")
        if (entry.value != Verb.TEACH) {
            if (':' in payload) return Parsed.Invalid("لا تغيّر الخطوات عند تشغيل أو اعتماد وصفة.")
            return Parsed.Valid(Command(entry.value, name))
        }
        if (':' !in payload) return Parsed.Invalid("مثال: علّم وصفة صباح: حالة الجوال؛ الردود المعلقة؛ التذكيرات")
        val names = payload.substringAfter(':').split('؛', ';', '،', ',').map { it.trim() }
        if (names.isEmpty() || names.size > 8) return Parsed.Invalid("اختر من خطوة إلى 8 خطوات.")
        val steps = names.map { n -> Step.entries.firstOrNull { clean(it.label) == n }
            ?: return Parsed.Invalid("خطوة غير مدعومة: «$n». الخطوات المتاحة: " + Step.entries.joinToString("، ") { it.label }) }
        return Parsed.Valid(Command(Verb.TEACH, name, steps))
    }
    fun canTest(state: State) = state == State.DRAFT || state == State.DRY_RUN
    fun canApprove(state: State) = state == State.DRY_RUN
    fun canRun(state: State) = state == State.VERIFIED
    fun decode(template: String): List<Step>? = runCatching {
        template.split("|").map { Step.valueOf(it) }.takeIf { it.size in 1..8 }
    }.getOrNull()
}
