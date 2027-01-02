package com.jarvis.os

import kotlin.math.exp
import kotlin.math.roundToInt

enum class SystemBadgeKind(val label: String, val accentColor: Int) {
    LOW_VOLTAGE("فولتية منخفضة", OrganismThemeTokens.ACCENT_AMBER),
    LOW_BATTERY("بطارية منخفضة", OrganismThemeTokens.ACCENT_AMBER),
    REMINDER("تذكير", OrganismThemeTokens.ACCENT_CYAN),
    OFFLINE_QUEUE("طابور أوفلاين", OrganismThemeTokens.ACCENT_AMBER),
    THERMAL_WARNING("تحذير حرارة", OrganismThemeTokens.ACCENT_RED),
    X_RAY("X-Ray", OrganismThemeTokens.ACCENT_INDIGO)
}

data class SystemBadge(val kind: SystemBadgeKind, val text: String, val color: Int)

data class IslandVisualSpec(
    val accentColor: Int,
    val quickGlyph: String,
    val showOrbitArc: Boolean,
    val orbitFraction: Float,
    val orbitLabel: String,
    val voltageMode: OrganismFrameGovernor.VoltageMode,
    val badges: List<SystemBadge>,
    val renderFpsCap: Int
)

/**
 * Pure-JVM adaptive frame-rate governor, <16ms Audio RMS smoother, and Dynamic Island
 * state mapper for CP07 (v2.4.0). Protects Unisoc T620 / Mali-G57 MP1 thermals & battery.
 */
class OrganismFrameGovernor(
    private val highToMidIdleMs: Long = 2_500L,
    private val midToSleepIdleMs: Long = 8_000L
) {
    enum class FpsTier(val targetFps: Int, val frameIntervalMs: Long) {
        ACTIVE_60(60, 16L),
        AMBIENT_24(24, 41L),
        SLEEP_0(0, Long.MAX_VALUE)
    }

    enum class VoltageMode { NONE, PULSING, SOLID_AMBER_LOCK }

    data class Snapshot(
        val tier: FpsTier,
        val targetFps: Int,
        val frameIntervalMs: Long,
        val shouldAnimate: Boolean,
        val reason: String
    )

    data class Inputs(
        val nowMs: Long,
        val interactive: Boolean,
        val reduceMotion: Boolean = false,
        val screenOff: Boolean = false,
        val inPhoneCall: Boolean = false,
        val viewVisible: Boolean = true,
        val lowVoltageSolid: Boolean = false
    )

    private var lastActivityMs: Long = Long.MIN_VALUE
    private var lastFrameEmitMs: Long = Long.MIN_VALUE
    private var currentTier: FpsTier = FpsTier.SLEEP_0

    fun evaluate(inputs: Inputs): Snapshot {
        if (inputs.screenOff) return lockZero("screen_off")
        if (inputs.inPhoneCall) return lockZero("call_yield")
        if (!inputs.viewVisible) return lockZero("hidden")
        if (inputs.reduceMotion) return lockZero("reduce_motion")
        if (inputs.lowVoltageSolid && !inputs.interactive) return lockZero("low_voltage_solid")

        if (inputs.interactive || lastActivityMs == Long.MIN_VALUE) {
            lastActivityMs = inputs.nowMs
        }

        val idleMs = (inputs.nowMs - lastActivityMs).coerceAtLeast(0L)
        currentTier = when {
            inputs.interactive || idleMs < highToMidIdleMs -> FpsTier.ACTIVE_60
            idleMs < midToSleepIdleMs -> FpsTier.AMBIENT_24
            else -> FpsTier.SLEEP_0
        }

        return Snapshot(
            tier = currentTier,
            targetFps = currentTier.targetFps,
            frameIntervalMs = currentTier.frameIntervalMs,
            shouldAnimate = currentTier != FpsTier.SLEEP_0,
            reason = when (currentTier) {
                FpsTier.ACTIVE_60 -> if (inputs.interactive) "interactive" else "cooldown_60"
                FpsTier.AMBIENT_24 -> "ambient_24"
                FpsTier.SLEEP_0 -> "idle_sleep"
            }
        )
    }

    fun shouldEmitFrame(inputs: Inputs): Boolean {
        val snap = evaluate(inputs)
        if (!snap.shouldAnimate) return false
        if (lastFrameEmitMs == Long.MIN_VALUE || (inputs.nowMs - lastFrameEmitMs) >= snap.frameIntervalMs) {
            lastFrameEmitMs = inputs.nowMs
            return true
        }
        return false
    }

    fun reset() {
        lastActivityMs = Long.MIN_VALUE
        lastFrameEmitMs = Long.MIN_VALUE
        currentTier = FpsTier.SLEEP_0
    }

    private fun lockZero(reason: String): Snapshot {
        currentTier = FpsTier.SLEEP_0
        return Snapshot(FpsTier.SLEEP_0, 0, Long.MAX_VALUE, false, reason)
    }

    class AudioRmsSmoother(
        private val attackTauMs: Float = 12f,
        private val releaseTauMs: Float = 95f,
        private val minFloor: Float = 0.08f,
        private val maxCeil: Float = 1.0f
    ) {
        private var current: Float = minFloor

        @Synchronized
        fun value(): Float = current

        @Synchronized
        fun update(rawLevel: Float, dtMs: Float): Float {
            // A real zero is silence, not the visual noise floor. Normalized microphone
            // inputs still retain their existing floor; explicit zero can decay to zero.
            val safeTarget = if (rawLevel.isNaN() || rawLevel.isInfinite() || rawLevel <= 0f) {
                0f
            } else {
                rawLevel.coerceIn(minFloor, maxCeil)
            }
            val safeDt = dtMs.coerceIn(0f, 250f)
            if (safeDt <= 0f) return current
            val tau = if (safeTarget > current) attackTauMs else releaseTauMs
            val alpha = (1.0 - exp((-safeDt / tau).toDouble())).toFloat().coerceIn(0f, 1f)
            current = (current + (safeTarget - current) * alpha).coerceIn(0f, maxCeil)
            return current
        }

        @Synchronized
        fun reset(level: Float = minFloor) {
            current = level.coerceIn(minFloor, maxCeil)
        }

        /** Clears stale voice energy at activity pause/resume boundaries. */
        @Synchronized
        fun resetSilence() {
            current = 0f
        }
    }

    companion object {
        fun evaluateVoltageMode(
            lowVoltageAlert: Boolean,
            alertStartedMs: Long,
            nowMs: Long
        ): VoltageMode {
            if (!lowVoltageAlert) return VoltageMode.NONE
            val elapsed = (nowMs - alertStartedMs).coerceAtLeast(0L)
            return if (elapsed < OrganismThemeTokens.VOLTAGE_PULSE_TOTAL_MS) {
                VoltageMode.PULSING
            } else {
                VoltageMode.SOLID_AMBER_LOCK
            }
        }

        fun resolveFpsCap(
            callYieldActive: Boolean,
            screenOffHibernated: Boolean,
            voltageMode: VoltageMode,
            animatingOrbit: Boolean
        ): Int {
            if (callYieldActive || screenOffHibernated) return 0
            if (voltageMode == VoltageMode.SOLID_AMBER_LOCK) return 0
            if (voltageMode == VoltageMode.PULSING) return 30
            return if (animatingOrbit) 30 else 0
        }

        fun formatOrbitLabel(done: Int, total: Int): String {
            val safeTotal = total.coerceAtLeast(0)
            val safeDone = done.coerceIn(0, safeTotal)
            return "$safeDone/$safeTotal"
        }

        fun computeOrbitFraction(done: Int, total: Int): Float {
            if (total <= 0) return 0f
            return (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }

        fun mapStateToVisualSpec(
            state: OrganismStateBus.State,
            lowVoltageStartedMs: Long,
            nowMs: Long
        ): IslandVisualSpec {
            val voltageMode = evaluateVoltageMode(state.lowVoltageAlert, lowVoltageStartedMs, nowMs)
            val badges = ArrayList<SystemBadge>(5)
            if (state.lowVoltageAlert) {
                badges.add(SystemBadge(SystemBadgeKind.LOW_VOLTAGE, SystemBadgeKind.LOW_VOLTAGE.label, OrganismThemeTokens.ACCENT_AMBER))
            } else if (state.lowBatteryAlert) {
                badges.add(SystemBadge(SystemBadgeKind.LOW_BATTERY, SystemBadgeKind.LOW_BATTERY.label, OrganismThemeTokens.ACCENT_AMBER))
            }
            if (state.reminderActive) {
                badges.add(SystemBadge(SystemBadgeKind.REMINDER, SystemBadgeKind.REMINDER.label, OrganismThemeTokens.ACCENT_CYAN))
            }
            if (state.offlineQueueCount > 0) {
                badges.add(SystemBadge(SystemBadgeKind.OFFLINE_QUEUE, "طابور أوفلاين (${state.offlineQueueCount})", OrganismThemeTokens.ACCENT_AMBER))
            }
            if (state.thermalWarning) {
                badges.add(SystemBadge(SystemBadgeKind.THERMAL_WARNING, SystemBadgeKind.THERMAL_WARNING.label, OrganismThemeTokens.ACCENT_RED))
            }
            if (state.xRayActive) {
                badges.add(SystemBadge(SystemBadgeKind.X_RAY, SystemBadgeKind.X_RAY.label, OrganismThemeTokens.ACCENT_INDIGO))
            }

            val orbitFrac = (state.orbitProgress ?: 0f).coerceIn(0f, 1f)
            val showOrbit = state.orbitProgress != null || state.orbitLabel.isNotBlank()
            val orbitText = state.orbitLabel.ifBlank {
                if (state.orbitProgress != null) "${(orbitFrac * 100f).roundToInt()}%" else ""
            }
            val accent = when {
                voltageMode != VoltageMode.NONE -> OrganismThemeTokens.ACCENT_AMBER
                state.thermalWarning -> OrganismThemeTokens.ACCENT_RED
                else -> OrganismThemeTokens.accentForEmotion(state.emotion)
            }
            val fpsCap = resolveFpsCap(
                callYieldActive = state.callYieldActive,
                screenOffHibernated = state.screenOffHibernated,
                voltageMode = voltageMode,
                animatingOrbit = showOrbit && orbitFrac < 1f
            )
            return IslandVisualSpec(
                accentColor = accent,
                quickGlyph = OrganismThemeTokens.quickGlyphForEmotion(state.emotion),
                showOrbitArc = showOrbit,
                orbitFraction = orbitFrac,
                orbitLabel = orbitText,
                voltageMode = voltageMode,
                badges = badges,
                renderFpsCap = fpsCap
            )
        }
    }
}
