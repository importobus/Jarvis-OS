package com.jarvis.os.ui.cp07

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-JVM physics & geometry engine for JARVIS OS CP07 Liquid Core.
 * Ported 1:1 from Design-Freeze v2.3.8 for zero-allocation 60fps rendering on Unisoc T620 / Mali-G57 MP1.
 */
object Cp07DesignTokens {
    // Bottom orb anchoring (dp) — anchored firmly to bottom bezel, never jumping to center
    const val ORB_DIAMETER_DP = 68f
    const val ORB_REST_Y_DP = 22f
    const val ORB_OPEN_Y_DP = 18f
    const val ORB_TUCK_Y_DP = 38f

    // 4-Droplet Radial Arc (RTL: القيادة ← المهام ← الأدوات ← النظام)
    val ARC_DEG = floatArrayOf(20f, 58f, 122f, 160f)
    const val ARC_R_BOTTOM_DP = 132f
    const val ARC_R_TOP_DP = 88f
    const val DROPLET_VISUAL_DP = 50f
    const val DROPLET_HIT_TARGET_DP = 60f

    // CP06.4-inspired Liquid Emergence stagger timings (ms)
    val OPEN_STAGGER_MS = longArrayOf(45L, 78L, 108L, 138L)
    val CLOSE_STAGGER_MS = longArrayOf(54L, 36L, 18L, 0L)
    const val ANTICIPATION_SWELL_MS = 45L
    const val GLYPH_AUTO_DISMISS_MS = 3400L

    // Uniform scaling constants matching WebGL2 Design-Freeze
    const val ORB_RADIUS_SCALE = 1.05f
    const val SLEEP_TUCKED_RADIUS = 0.088f
    const val MORPH_AMT_MAX = 1.12f

    // OverlayCoordinator safety cap (v2.3.4 contract)
    const val MAX_OVERLAY_ALPHA = 0.78f

    // Obsidian Dark tokens (Mali-G57 zero-blur tonal elevation)
    const val COLOR_CANVAS = 0xFF0B0F17.toInt()
    const val COLOR_SURFACE = 0xFF141B29.toInt()
    const val COLOR_BORDER = 0xFF232F46.toInt()
    const val COLOR_CYAN = 0xFF38BDF8.toInt()
    const val COLOR_CYAN_MID = 0xFF7DD3FC.toInt()
    const val COLOR_AI_INDIGO = 0xFF818CF8.toInt()
    const val COLOR_AMBER = 0xFFF59E0B.toInt()
    const val COLOR_DANGER = 0xFFEF4444.toInt()
    const val COLOR_SUCCESS = 0xFF22C55E.toInt()
}

/**
 * Second-order spring integrator supporting asymmetric damping (e.g., zeta=0.66 in / 0.90 out).
 */
class Cp07Spring(
    private val stiffness: Float = 320f,
    private val dampingRatioIn: Float = 0.85f,
    private val dampingRatioOut: Float = dampingRatioIn,
    initialValue: Float = 0f
) {
    var value: Float = initialValue
        private set
    var velocity: Float = 0f
        private set
    var target: Float = initialValue

    fun snap(v: Float) {
        value = v
        target = v
        velocity = 0f
    }

    fun impulse(dv: Float) {
        velocity += dv
    }

    fun isSettled(epsilon: Float = 0.0015f): Boolean {
        return kotlin.math.abs(target - value) < epsilon && kotlin.math.abs(velocity) < epsilon
    }

    fun step(dtSec: Float): Float {
        val dt = dtSec.coerceIn(0.001f, 0.033f)
        val zeta = if (target >= value) dampingRatioIn else dampingRatioOut
        val omega = kotlin.math.sqrt(stiffness)
        val c = 2f * zeta * omega
        val accel = -stiffness * (value - target) - c * velocity
        velocity += accel * dt
        value += velocity * dt
        if (isSettled()) {
            value = target
            velocity = 0f
        }
        return value
    }
}

/**
 * Quad-bezier liquid tether geometry between orb center and emerging satellite droplet.
 * Matches buildTetherPath() in JARVIS_OS_v2_3_1_APPROVED_PROTOTYPE.html.
 */
data class TetherGeometry(
    val visible: Boolean,
    val opacity: Float,
    val startLeftX: Float, val startLeftY: Float,
    val ctrlLeftX: Float, val ctrlLeftY: Float,
    val endLeftX: Float, val endLeftY: Float,
    val endRightX: Float, val endRightY: Float,
    val ctrlRightX: Float, val ctrlRightY: Float,
    val startRightX: Float, val startRightY: Float
)

object Cp07TetherMath {
    private val EMPTY = TetherGeometry(false, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)

    /**
     * @param tx Target droplet X offset from orb center (px)
     * @param ty Target droplet Y offset from orb center (px)
     * @param progress Normalized emergence progress [0f..1f]
     * @param centerX Orb center X in view coordinates (px)
     * @param centerY Orb center Y in view coordinates (px)
     * @param density Display density (dp -> px multiplier)
     * @param reducedMotion Respects Android Animator duration scale == 0
     */
    fun compute(
        tx: Float,
        ty: Float,
        progress: Float,
        centerX: Float,
        centerY: Float,
        density: Float,
        reducedMotion: Boolean = false
    ): TetherGeometry {
        val dist = hypot(tx, ty)
        if (reducedMotion || dist < 6f * density || progress <= 0.03f || progress >= 0.92f) {
            return EMPTY
        }
        val ux = tx / dist
        val uy = ty / dist
        val nx = -uy
        val ny = ux

        val norm = min(1f, (progress - 0.03f) / 0.89f)
        val tension = (1f - norm).pow(0.72f)

        val halfBase = (19.0f * density) * (0.40f + 0.60f * tension)
        val halfWaist = ((6.5f * tension * tension) + 1.1f) * density
        val halfTip = (9.5f * density) * tension

        val midX = centerX + tx * 0.44f
        val midY = centerY + ty * 0.44f
        val sx = centerX + ux * (15f * density)
        val sy = centerY + uy * (15f * density)
        val ex = centerX + tx * 0.94f
        val ey = centerY + ty * 0.94f

        val fade = if (norm < 0.72f) 1f else max(0f, 1f - (norm - 0.72f) / 0.28f)
        val op = min(1f, fade * 0.95f)

        return TetherGeometry(
            visible = op > 0.01f,
            opacity = op,
            startLeftX = sx + nx * halfBase,
            startLeftY = sy + ny * halfBase,
            ctrlLeftX = midX + nx * halfWaist,
            ctrlLeftY = midY + ny * halfWaist,
            endLeftX = ex + nx * halfTip,
            endLeftY = ey + ny * halfTip,
            endRightX = ex - nx * halfTip,
            endRightY = ey - ny * halfTip,
            ctrlRightX = midX - nx * halfWaist,
            ctrlRightY = midY - ny * halfWaist,
            startRightX = sx - nx * halfBase,
            startRightY = sy - ny * halfBase
        )
    }

    /**
     * Computes droplet visual scale and label alpha during CP06.4 extrusion (0.18 -> 1.0).
     */
    fun dropletScale(progress: Float): Float {
        val p = progress.coerceIn(0f, 1.15f)
        return 0.18f + 0.82f * p
    }

    fun dropletLabelAlpha(progress: Float): Float {
        if (progress <= 0.58f) return 0f
        return ((progress - 0.58f) / 0.34f).coerceIn(0f, 1f)
    }
}
