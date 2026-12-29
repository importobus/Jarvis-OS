package com.jarvis.os

/** Local-only, no Android dependencies. One alert per descending stage until recharge/recovery. */
internal data class BatteryStageSettings(
    val enabled: Boolean = false,
    val levels: Set<Int> = setOf(20, 15, 10, 5),
    val playful: Boolean = false,
    val island: Boolean = true,
    val notification: Boolean = true
)
internal data class BatteryStage(val level: Int, val playful: Boolean)
internal class BatteryStagePolicy(initialStage: Int? = null) {
    private var lastStage: Int? = initialStage?.takeIf { it in setOf(5, 10, 15, 20) }
    @Synchronized fun snapshot(): Int? = lastStage
    @Synchronized fun evaluate(pct: Int, charging: Boolean, settings: BatteryStageSettings): BatteryStage? {
        if (charging || pct in 25..100) { lastStage = null; return null }
        if (!settings.enabled) return null
        if (pct !in 0..100) return null
        val stage = listOf(5, 10, 15, 20).firstOrNull { pct <= it } ?: return null
        if (lastStage?.let { stage >= it } == true) return null
        lastStage = stage
        if (stage !in settings.levels) return null
        return BatteryStage(stage, settings.playful && stage == 10)
    }
}
