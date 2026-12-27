package com.jarvis.os.ui.cp07

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * CP04 deterministic orbital motion model. Pure Kotlin: no Android dependencies.
 * Geometry is normalized to the parent core radius. This is a motion state model,
 * not a 3D fluid solver; rendering integration is intentionally a separate gate.
 */
class Cp04OrbitalPhysics {
    enum class Phase { IDLE, PROTRUDE, STRETCH, PINCH_OFF, ORBIT, RETURN, MERGE, SETTLE }
    data class Frame(
        val phase: Phase,
        val x: Float,
        val y: Float,
        val radius: Float,
        val neck: Float,
        val progress: Float
    )
    private var elapsed = 0f
    private var active = false
    private var originX = 0f
    private var originY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var frame = Frame(Phase.IDLE, 0f, 0f, 0f, 0f, 0f)
    fun snapshot(): Frame = frame
    fun launch(x: Float, y: Float): Boolean {
        if (active || !x.isFinite() || !y.isFinite()) return false
        val distance = hypot(x.toDouble(), y.toDouble()).toFloat()
        if (distance < 0.1f) return false
        val scale = min(2.5f / distance, 1f)
        targetX = x * scale
        targetY = y * scale
        originX = 0f
        originY = 0f
        elapsed = 0f
        active = true
        frame = Frame(Phase.PROTRUDE, 0f, 0f, 0.22f, 1f, 0f)
        return true
    }
    fun cancel() {
        active = false
        elapsed = 0f
        frame = Frame(Phase.IDLE, 0f, 0f, 0f, 0f, 0f)
    }
    fun step(deltaSeconds: Float): Frame {
        if (!active) return frame
        if (!deltaSeconds.isFinite() || deltaSeconds <= 0f) return frame
        elapsed += deltaSeconds.coerceAtMost(0.05f)
        val phases = arrayOf(
            Phase.PROTRUDE to 0.22f,
            Phase.STRETCH to 0.30f,
            Phase.PINCH_OFF to 0.16f,
            Phase.ORBIT to 0.85f,
            Phase.RETURN to 0.55f,
            Phase.MERGE to 0.30f,
            Phase.SETTLE to 0.20f
        )
        var t = elapsed
        for ((phase, duration) in phases) {
            if (t < duration) {
                val u = (t / duration).coerceIn(0f, 1f)
                val smooth = u * u * (3f - 2f * u)
                val travel = when (phase) {
                    Phase.PROTRUDE -> smooth * 0.18f
                    Phase.STRETCH -> 0.18f + smooth * 0.32f
                    Phase.PINCH_OFF -> 0.50f + smooth * 0.12f
                    Phase.ORBIT -> 0.62f + smooth * 0.38f
                    Phase.RETURN -> 1f - smooth
                    else -> 0f
                }
                val radius = when (phase) {
                    Phase.MERGE -> 0.22f * (1f - smooth)
                    Phase.SETTLE -> 0f
                    else -> 0.22f
                }
                val neck = when (phase) {
                    Phase.PROTRUDE -> 1f
                    Phase.STRETCH -> 1f - smooth * 0.55f
                    Phase.PINCH_OFF -> 0.45f * (1f - smooth)
                    else -> 0f
                }
                frame = Frame(phase, originX + targetX * travel, originY + targetY * travel,
                    max(0f, radius), neck.coerceIn(0f, 1f), u)
                return frame
            }
            t -= duration
        }
        cancel()
        return frame
    }
}
