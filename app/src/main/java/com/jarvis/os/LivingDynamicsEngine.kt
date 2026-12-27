package com.jarvis.os

import kotlin.math.*

/**
 * Deterministic, renderer-independent CP07 dynamics kernel.
 * Positions and radii are normalized to the parent radius; the renderer owns
 * colors, C7 eyes, material shading, and implicit-surface topology.
 * Fixed-timestep stepping prevents large frame pauses from destabilizing motion.
 */
class LivingDynamicsEngine(
    private val reducedMotion: Boolean = false,
    private val fixedDt: Float = 1f / 120f
) {
    enum class Phase {
        IDLE, ACCUMULATE, PROTRUDE, STRETCH, NECK_THINNING,
        PINCH_OFF, ORBIT, RETURN, MERGE, SETTLE
    }
    data class Particle(
        val x: Float, val y: Float, val vx: Float, val vy: Float,
        val radius: Float, val neck: Float, val detached: Boolean
    )
    data class Frame(
        val phase: Phase, val parentRadius: Float, val children: List<Particle>,
        val progress: Float, val massError: Float
    )
    private data class Body(
        var x: Float, var y: Float, var vx: Float = 0f, var vy: Float = 0f,
        var area: Float, var neck: Float = 1f, var detached: Boolean = false,
        var birth: Float = 1f, var heading: Float = 0f, var mergeArea: Float = 0f
    )
    init { require(fixedDt.isFinite() && fixedDt > 0f && fixedDt <= 0.1f) }
    private val bodies = mutableListOf<Body>()
    private var phase = Phase.IDLE
    private var elapsed = 0f
    private var carry = 0f
    private var targetX = 1.7f
    private var targetY = -0.5f
    private var orbitElapsed = 0f
    private val totalArea = PI.toFloat()
    private val childArea = totalArea * 0.095f
    private val maxChildren = 3

    fun launch(x: Float, y: Float): Boolean {
        if (phase != Phase.IDLE || !x.isFinite() || !y.isFinite()) return false
        targetX = x.coerceIn(-3f, 3f)
        targetY = y.coerceIn(-3f, 3f)
        bodies.clear()
        bodies += Body(0f, 0f, area = childArea)
        phase = Phase.ACCUMULATE
        elapsed = 0f
        carry = 0f
        orbitElapsed = 0f
        return true
    }

    /** Launch an additional task body without resetting existing orbital work. */
    fun launchParallel(x: Float, y: Float): Boolean {
        if (phase != Phase.ORBIT || bodies.size >= maxChildren ||
            !x.isFinite() || !y.isFinite()) return false
        val index = bodies.size
        val angle = atan2(y, x) + index * 0.65f
        bodies += Body(
            x = 0f, y = 0f,
            area = 0f, neck = 1f, detached = false, birth = 0f, heading = angle
        )
        return true
    }

    fun returnHome() {
        if (bodies.isNotEmpty() && phase !in setOf(Phase.IDLE, Phase.RETURN, Phase.MERGE, Phase.SETTLE)) {
            phase = Phase.RETURN
            elapsed = 0f
        }
    }

    fun emergencyStop() {
        bodies.clear()
        phase = Phase.IDLE
        elapsed = 0f
        carry = 0f
    }

    fun step(deltaSeconds: Float): Frame {
        if (!deltaSeconds.isFinite() || deltaSeconds <= 0f) return snapshot()
        if (reducedMotion) {
            if (phase != Phase.IDLE) emergencyStop()
            return snapshot()
        }
        carry = (carry + deltaSeconds.coerceAtMost(0.1f)).coerceAtMost(0.2f)
        var steps = 0
        while (carry >= fixedDt && steps++ < 24) {
            advance(fixedDt)
            carry -= fixedDt
        }
        return snapshot()
    }

    private fun advance(dt: Float) {
        if (phase == Phase.IDLE) return
        elapsed += dt
        val b = bodies.firstOrNull() ?: run { emergencyStop(); return }
        val duration = when (phase) {
            Phase.ACCUMULATE -> 0.24f
            Phase.PROTRUDE -> 0.3f
            Phase.STRETCH -> 0.32f
            Phase.NECK_THINNING -> 0.26f
            Phase.PINCH_OFF -> 0.16f
            Phase.ORBIT -> 2.4f
            Phase.RETURN -> 0.85f
            Phase.MERGE -> 0.42f
            Phase.SETTLE -> 0.3f
            Phase.IDLE -> 1f
        }
        val t = (elapsed / duration).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        when (phase) {
            Phase.ACCUMULATE -> { b.x = 0f; b.y = 0f; b.neck = 1f }
            Phase.PROTRUDE, Phase.STRETCH, Phase.NECK_THINNING -> {
                val distance = when (phase) {
                    Phase.PROTRUDE -> 0.45f * eased
                    Phase.STRETCH -> 0.45f + 0.55f * eased
                    else -> 1f + 0.18f * eased
                }
                val angle = atan2(targetY, targetX)
                b.x = cos(angle) * distance
                b.y = sin(angle) * distance
                b.neck = if (phase == Phase.NECK_THINNING) (1f - eased).coerceAtLeast(0.015f) else 1f
            }
            Phase.PINCH_OFF -> {
                b.detached = true
                b.neck = 0f
                b.vx = (targetX - b.x) * 0.85f
                b.vy = (targetY - b.y) * 0.85f
            }
            Phase.ORBIT -> {
                orbitElapsed += dt
                val omega = 1.45f
                val centerX = targetX * 0.42f
                val centerY = targetY * 0.42f
                bodies.forEachIndexed { index, body ->
                    if (body.birth < 1f) {
                        body.birth = (body.birth + dt / 0.65f).coerceAtMost(1f)
                        val q = body.birth * body.birth * (3f - 2f * body.birth)
                        body.area = childArea * q
                        body.neck = 1f - q
                        body.x = cos(body.heading) * 1.25f * q
                        body.y = sin(body.heading) * 1.25f * q
                        body.detached = body.birth >= 1f
                        return@forEachIndexed
                    }
                    val angle = orbitElapsed * omega + index * (2f * PI.toFloat() / maxChildren)
                    val desiredX = centerX + (0.75f + index * 0.08f) * cos(angle)
                    val desiredY = centerY + (0.48f + index * 0.08f) * sin(angle)
                    spring(body, desiredX, desiredY, dt, 13f, 6.5f)
                }
                // Bounded pairwise separation; no allocations or unbounded solver.
                for (i in 0 until bodies.size) {
                    for (j in i + 1 until bodies.size) {
                        val a = bodies[i]
                        val b2 = bodies[j]
                        if (!a.detached || !b2.detached) continue
                        val dx = b2.x - a.x
                        val dy = b2.y - a.y
                        val distance = sqrt(dx * dx + dy * dy)
                        val minimum = sqrt(a.area / PI.toFloat()) +
                            sqrt(b2.area / PI.toFloat()) + 0.04f
                        if (distance < minimum) {
                            val nx = if (distance > 0.0001f) dx / distance else 1f
                            val ny = if (distance > 0.0001f) dy / distance else 0f
                            val correction = (minimum - distance) * 0.5f
                            a.x -= nx * correction
                            a.y -= ny * correction
                            b2.x += nx * correction
                            b2.y += ny * correction
                        }
                    }
                }
            }
            Phase.RETURN -> bodies.forEach { spring(it, 0f, 0f, dt, 23f, 9.2f) }
            Phase.MERGE -> bodies.forEach {
                spring(it, 0f, 0f, dt, 32f, 12f)
                it.neck = eased
                it.detached = false
                it.area = it.mergeArea * (1f - eased)
            }
            Phase.SETTLE -> bodies.forEach { it.x *= 0.84f; it.y *= 0.84f }
            Phase.IDLE -> Unit
        }
        if (elapsed >= duration) {
            elapsed = 0f
            phase = when (phase) {
                Phase.IDLE -> Phase.IDLE
                Phase.ACCUMULATE -> Phase.PROTRUDE
                Phase.PROTRUDE -> Phase.STRETCH
                Phase.STRETCH -> Phase.NECK_THINNING
                Phase.NECK_THINNING -> Phase.PINCH_OFF
                Phase.PINCH_OFF -> Phase.ORBIT
                Phase.ORBIT -> Phase.RETURN
                Phase.RETURN -> Phase.MERGE
                Phase.MERGE -> Phase.SETTLE
                Phase.SETTLE -> Phase.IDLE
            }
            if (phase == Phase.MERGE) bodies.forEach { it.mergeArea = it.area }
            if (phase == Phase.IDLE) bodies.clear()
        }
    }

    private fun spring(b: Body, x: Float, y: Float, dt: Float, k: Float, damping: Float) {
        b.vx += ((x - b.x) * k - b.vx * damping) * dt
        b.vy += ((y - b.y) * k - b.vy * damping) * dt
        b.x += b.vx * dt
        b.y += b.vy * dt
    }

    fun snapshot(): Frame {
        val childTotal = bodies.sumOf { it.area.toDouble() }.toFloat()
        val parentArea = (totalArea - childTotal).coerceAtLeast(0f)
        val parentRadius = sqrt(parentArea / PI.toFloat())
        val particles = bodies.map {
            Particle(it.x, it.y, it.vx, it.vy,
                sqrt(it.area.coerceAtLeast(0f) / PI.toFloat()),
                it.neck, it.detached)
        }
        val error = abs(parentArea + childTotal - totalArea) / totalArea
        return Frame(phase, parentRadius, particles,
            (elapsed / when (phase) {
                Phase.ORBIT -> 2.4f
                Phase.RETURN -> 0.85f
                else -> 0.3f
            }).coerceIn(0f, 1f), error)
    }
}
