package com.jarvis.os

/** Exact, network-free voice commands. Longer prose is deliberately not a match. */
enum class InstantCommand(val message: String, val uiAction: String) {
    STOP("تم الإيقاف.", "INSTANT_STOP"),
    WAIT("سأنتظر.", "INSTANT_WAIT"),
    CONTINUE("سأكمل.", "INSTANT_ACK"),
    SILENCE("تم كتم الصوت.", "INSTANT_SILENT"),
    SPEAK("سأتكلم.", "INSTANT_SPEAK")
}

object InstantCommandPolicy {
    fun parse(input: String): InstantCommand? = when (input.trim()) {
        "وقف" -> InstantCommand.STOP
        "انتظر" -> InstantCommand.WAIT
        "كمل" -> InstantCommand.CONTINUE
        "اسكت" -> InstantCommand.SILENCE
        "احكي" -> InstantCommand.SPEAK
        else -> null
    }
}
