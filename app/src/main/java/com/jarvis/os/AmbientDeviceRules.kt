package com.jarvis.os

/** Deterministic, local-only presets. No external actions or AI calls. */
internal enum class AmbientDeviceRule { CHARGE_COMPLETE, STORAGE_LOW, NETWORK_LOST, NETWORK_RESTORED, THERMAL_HIGH }
internal data class AmbientRuleState(val active: Boolean = false, val lastAlertMs: Long = -1)
internal data class AmbientRuleResult(val state: AmbientRuleState, val alert: Boolean)
internal object AmbientDeviceRules {
    const val COOLDOWN_MS = 15 * 60_000L
    fun evaluate(previous: AmbientRuleState, enabled: Boolean, condition: Boolean?, clear: Boolean,
                 nowMs: Long, canDeliver: Boolean, cooldownMs: Long = COOLDOWN_MS): AmbientRuleResult {
        if (!enabled) return AmbientRuleResult(AmbientRuleState(), false)
        if (nowMs < 0) return AmbientRuleResult(previous, false)
        val last = previous.lastAlertMs.takeIf { it <= nowMs } ?: -1L
        val state = previous.copy(lastAlertMs = last)
        if (clear) return AmbientRuleResult(state.copy(active = false), false)
        if (condition != true || state.active || !canDeliver) return AmbientRuleResult(state, false)
        if (last >= 0 && nowMs - last < cooldownMs.coerceAtLeast(0)) return AmbientRuleResult(state, false)
        return AmbientRuleResult(AmbientRuleState(true, nowMs), true)
    }
    fun charge(pct: Int, charging: Boolean, target: Int = 100): Pair<Boolean?, Boolean> {
        if (pct !in 0..100) return null to false
        val threshold = target.coerceIn(50, 100)
        return (charging && pct >= threshold) to (!charging || pct <= threshold - 5)
    }
    fun thermal(tempC: Float?, threshold: Int = 43): Pair<Boolean?, Boolean> {
        if (tempC == null || !tempC.isFinite() || tempC !in -20f..100f) return null to false
        val limit = threshold.coerceIn(38, 50)
        return (tempC >= limit) to (tempC <= limit - 3)
    }
    fun storage(available: Long, total: Long, threshold: Int = 5): Pair<Boolean?, Boolean> {
        if (total <= 0 || available !in 0..total) return null to false
        val ratio = available.toDouble() / total
        val low = threshold.coerceIn(1, 30)
        return (ratio <= low / 100.0) to (ratio >= (low + 3) / 100.0)
    }
}
