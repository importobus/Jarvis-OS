package com.jarvis.os.ui.cp07

/**
 * Pure-JVM state model mapping JARVIS OS OrganismStateBus / ThermalCampaignGovernor /
 * CallStateObserver / DeviceContextMonitor events into CP07 shader uniforms and power-tier frame pacing.
 */
enum class Cp07ContextMode(val glyphFlip: Float) {
    IN_APP(1.0f),
    OUT_OF_APP(-1.0f)
}

enum class Cp07FpsTier(val targetFps: Int, val frameIntervalMs: Long) {
    ACTIVE_60(60, 16L),
    IDLE_24(24, 41L),
    STATIC_SLEEP_0(0, Long.MAX_VALUE)
}

enum class Cp07MorphGlyph(val uniformType: Float, val semanticTint: Float) {
    NONE(0f, 0f),
    EXCLAMATION(3f, 0.92f),   // Matches cp07_frag.glsl sdExclamation (3.0); Amber/Crimson alert
    QUESTION_AR(2f, 0.35f)    // Matches cp07_frag.glsl sdQuestion (2.0); Indigo/Cyan Arabic ؟
}

enum class Cp07SystemState(
    val materialIndex: Float,
    val defaultGlyph: Cp07MorphGlyph,
    val haloMult: Float
) {
    IDLE(0f, Cp07MorphGlyph.NONE, 0.85f),
    LISTENING(1f, Cp07MorphGlyph.NONE, 1.05f),
    THINKING(2f, Cp07MorphGlyph.QUESTION_AR, 1.00f),
    SPEAKING(3f, Cp07MorphGlyph.NONE, 1.10f),
    LOW_BATTERY(4f, Cp07MorphGlyph.EXCLAMATION, 0.72f),
    REMINDER_ALERT(5f, Cp07MorphGlyph.EXCLAMATION, 1.05f),
    OFFLINE_LOCAL(6f, Cp07MorphGlyph.NONE, 0.80f),
    THERMAL_GUARD(7f, Cp07MorphGlyph.EXCLAMATION, 0.65f),
    XRAY_LENS(8f, Cp07MorphGlyph.NONE, 0.95f),
    APPROVAL(9f, Cp07MorphGlyph.NONE, 1.06f),
    SLEEP_TUCKED(0f, Cp07MorphGlyph.NONE, 0.35f)
}

data class Cp07StatePreset(
    val mat: Float,
    val halo: Float,
    val prog: Float,
    val morphType: Float,
    val semTint: Float
)

object Cp07OrganismPreset {
    fun forState(state: Cp07SystemState): Cp07StatePreset = when (state) {
        Cp07SystemState.IDLE -> Cp07StatePreset(mat = 0.00f, halo = 0.85f, prog = 0f, morphType = 0f, semTint = 0f)
        Cp07SystemState.LISTENING -> Cp07StatePreset(mat = 0.28f, halo = 1.05f, prog = 0f, morphType = 0f, semTint = 0.40f)
        Cp07SystemState.THINKING -> Cp07StatePreset(mat = 0.12f, halo = 1.00f, prog = 0.50f, morphType = 2f, semTint = 0.35f)
        Cp07SystemState.SPEAKING -> Cp07StatePreset(mat = 0.35f, halo = 1.10f, prog = 0f, morphType = 5f, semTint = 0.72f)
        Cp07SystemState.APPROVAL -> Cp07StatePreset(mat = 0.20f, halo = 1.06f, prog = 0.85f, morphType = 0f, semTint = 0.55f)
        Cp07SystemState.LOW_BATTERY -> Cp07StatePreset(mat = 0.08f, halo = 0.72f, prog = 0f, morphType = 3f, semTint = 0.92f)
        Cp07SystemState.REMINDER_ALERT -> Cp07StatePreset(mat = 0.20f, halo = 1.05f, prog = 0f, morphType = 3f, semTint = 0.92f)
        Cp07SystemState.OFFLINE_LOCAL -> Cp07StatePreset(mat = 0.15f, halo = 0.80f, prog = 0f, morphType = 0f, semTint = 0.25f)
        Cp07SystemState.THERMAL_GUARD -> Cp07StatePreset(mat = 0.08f, halo = 0.65f, prog = 0f, morphType = 3f, semTint = 0.92f)
        Cp07SystemState.XRAY_LENS -> Cp07StatePreset(mat = 0.25f, halo = 0.95f, prog = 0f, morphType = 0f, semTint = 0.50f)
        Cp07SystemState.SLEEP_TUCKED -> Cp07StatePreset(mat = 0.00f, halo = 0.35f, prog = 0f, morphType = 0f, semTint = 0f)
    }
}

enum class Cp07Tab(val index: Int, val arabicLabel: String) {
    COMMAND(0, "القيادة"),
    TASKS(1, "واتساب"),
    TOOLS(2, "الأدوات"),
    SYSTEM(3, "النظام");

    fun next(): Cp07Tab = values()[(index + 1) % values().size]
    fun prev(): Cp07Tab = values()[(index - 1 + values().size) % values().size]
}

/**
 * Pure-JVM uniform math clamping harmonic & ripple displacements strictly below SDF radius
 * so speaking voice RMS never blows out or inverts the liquid orb.
 */
object Cp07UniformMath {
    const val MAX_DR_SUM = 0.08f

    data class Harmonics(val h1: Float, val h2: Float, val h3: Float)
    data class Ripple(val amp: Float, val phase: Float, val angle: Float)

    fun computeHarmonics(rawRms: Float): Harmonics {
        val rms = if (rawRms.isFinite()) rawRms.coerceIn(0f, 1f) else 0f
        return Harmonics(
            h1 = (rms * 0.032f).coerceAtMost(0.032f),
            h2 = (rms * 0.018f).coerceAtMost(0.018f),
            h3 = (rms * 0.010f).coerceAtMost(0.010f)
        )
    }

    fun computeRipple(rawRms: Float, elapsedSec: Float): Ripple {
        val rms = if (rawRms.isFinite()) rawRms.coerceIn(0f, 1f) else 0f
        val safeSec = if (elapsedSec.isFinite()) elapsedSec else 0f
        return Ripple(
            amp = (rms * 0.020f).coerceAtMost(0.020f),
            phase = safeSec * 2.5f,
            angle = 0f
        )
    }

    /** Normalized [0..1] obsidian-chrome material factor matching the verified CP07 shader spec. */
    fun normalizedMaterialFactor(state: Cp07SystemState): Float = when (state) {
        Cp07SystemState.IDLE, Cp07SystemState.SLEEP_TUCKED -> 0.00f
        Cp07SystemState.LISTENING -> 0.28f
        Cp07SystemState.THINKING -> 0.12f
        Cp07SystemState.SPEAKING -> 0.35f
        Cp07SystemState.REMINDER_ALERT -> 0.20f
        Cp07SystemState.APPROVAL -> 0.20f
        Cp07SystemState.LOW_BATTERY, Cp07SystemState.THERMAL_GUARD -> 0.08f
        Cp07SystemState.OFFLINE_LOCAL -> 0.15f
        Cp07SystemState.XRAY_LENS -> 0.25f
    }

    /** Progressive tanh elastic drag resistance matching Core C7 prototype (MAX_DRAG_RADIUS = 170dp). */
    fun dampDragDisplacement(rawDistPx: Float, maxRadiusPx: Float): Float {
        if (!rawDistPx.isFinite() || maxRadiusPx <= 0f) return 0f
        return (maxRadiusPx * kotlin.math.tanh((rawDistPx / maxRadiusPx).toDouble())).toFloat()
    }
}

/**
 * Pure-JVM geometry & close-sequence helpers for CP07 orb alignment and tether lifecycle.
 */
object Cp07GeometryMath {
    fun computeTetherCenterY(
        tetherHeightPx: Float,
        orbBottomMarginPx: Float,
        orbHeightPx: Float
    ): Float {
        return (tetherHeightPx - (orbBottomMarginPx + orbHeightPx / 2f)).coerceIn(0f, tetherHeightPx)
    }

    fun computeOrbBottomMarginPx(
        restYDp: Float,
        density: Float,
        systemInsetPx: Int,
        rootAlreadyPadsBottom: Boolean
    ): Int {
        val basePx = (restYDp * density).toInt()
        val extra = if (rootAlreadyPadsBottom) 0 else systemInsetPx.coerceAtLeast(0)
        return (basePx + extra).coerceAtLeast(0)
    }
}

object Cp07CloseSequencer {
    /**
     * CLOSE_STAGGER_MS is [54, 36, 18, 0] so idx == 0 finishes last.
     * Clear tethers only when the last-finishing droplet completes.
     */
    fun shouldClearTethers(finishedIdx: Int, closeStaggerMs: LongArray = Cp07DesignTokens.CLOSE_STAGGER_MS): Boolean {
        if (closeStaggerMs.isEmpty()) return true
        var maxIdx = 0
        var maxDelay = closeStaggerMs[0]
        for (i in 1 until closeStaggerMs.size) {
            if (closeStaggerMs[i] > maxDelay) {
                maxDelay = closeStaggerMs[i]
                maxIdx = i
            }
        }
        return finishedIdx == maxIdx
    }
}

/**
 * Deterministic FPS governor enforcing Mali-G57 MP1 thermal & battery discipline.
 */
object Cp07PowerGovernor {
    const val THERMAL_PREWARN_C = 42.5f
    const val THERMAL_CRITICAL_C = 45.0f
    const val THERMAL_EXIT_C = 41.0f
    const val THERMAL_EXIT_CHARGING_C = 42.5f

    fun resolveFpsTier(
        isScreenOn: Boolean,
        isCallYieldActive: Boolean,
        isUserInteracting: Boolean,
        hasActiveAnimation: Boolean,
        systemState: Cp07SystemState,
        isReduceMotionOrPowerSave: Boolean = false
    ): Cp07FpsTier {
        if (!isScreenOn || isCallYieldActive || isReduceMotionOrPowerSave ||
            systemState == Cp07SystemState.SLEEP_TUCKED ||
            systemState == Cp07SystemState.THERMAL_GUARD
        ) {
            return Cp07FpsTier.STATIC_SLEEP_0
        }
        if (isUserInteracting || hasActiveAnimation ||
            systemState == Cp07SystemState.LISTENING ||
            systemState == Cp07SystemState.SPEAKING ||
            systemState == Cp07SystemState.XRAY_LENS
        ) {
            return Cp07FpsTier.ACTIVE_60
        }
        return Cp07FpsTier.IDLE_24
    }

    /**
     * Mirrors ThermalCampaignGovernor thresholds (>=45C or <=3.55V pauses to THERMAL_GUARD).
     */
    fun shouldEnterThermalGuard(tempCelsius: Float, voltageV: Float): Boolean {
        return tempCelsius >= THERMAL_CRITICAL_C || (voltageV > 0f && voltageV <= 3.55f)
    }

    fun shouldExitThermalGuard(tempCelsius: Float, isCharging: Boolean): Boolean {
        return tempCelsius <= THERMAL_EXIT_C || (isCharging && tempCelsius <= THERMAL_EXIT_CHARGING_C)
    }
}
