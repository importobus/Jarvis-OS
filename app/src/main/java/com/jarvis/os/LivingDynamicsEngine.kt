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
        val radius: Float, val neck: Float, val detached: Boolean,
        val taskId: String? = null, val taskPhase: Phase? = null
    )
    data class Frame(
        val phase: Phase, val parentRadius: Float, val children: List<Particle>,
        val progress: Float, val massError: Float
    )
    private data class Body(
        var x: Float, var y: Float, var vx: Float = 0f, var vy: Float = 0f,
        var area: Float, var neck: Float = 1f, var detached: Boolean = false,
        var birth: Float = 1f, var heading: Float = 0f, var mergeArea: Float = 0f,
        val taskId: String? = null, var taskPhase: Phase = Phase.ACCUMULATE,
        var taskTime: Float = 0f, var slot: Int = 0
    )
    init { require(fixedDt.isFinite() && fixedDt > 0f && fixedDt <= 0.1f) }
    /** Exact fixed-step checkpoint, independent of a GL surface. */
    data class BodyState(
        val x: Float, val y: Float, val vx: Float, val vy: Float,
        val area: Float, val neck: Float, val detached: Boolean,
        val birth: Float, val heading: Float, val mergeArea: Float,
        val taskId: String?, val taskPhase: Phase, val taskTime: Float, val slot: Int
    )
    data class Checkpoint(
        val phase: Phase, val elapsed: Float, val carry: Float,
        val targetX: Float, val targetY: Float, val orbitElapsed: Float,
        val bodies: List<BodyState>
    )
    fun checkpoint() = Checkpoint(phase, elapsed, carry, targetX, targetY, orbitElapsed,
        bodies.map { BodyState(it.x, it.y, it.vx, it.vy, it.area, it.neck, it.detached,
            it.birth, it.heading, it.mergeArea, it.taskId, it.taskPhase, it.taskTime, it.slot) })

    /** Validate before mutation; never resurrect an animation in reduced motion. */
    fun restore(s: Checkpoint): Boolean {
        if (reducedMotion || s.bodies.size > maxChildren ||
            listOf(s.elapsed,s.carry,s.targetX,s.targetY,s.orbitElapsed).any { !it.isFinite() } ||
            s.elapsed < 0f || s.carry !in 0f..0.2f || s.orbitElapsed < 0f ||
            s.targetX !in -3f..3f || s.targetY !in -3f..3f ||
            (s.phase == Phase.IDLE) != s.bodies.isEmpty() ||
            s.bodies.any { b -> listOf(b.x,b.y,b.vx,b.vy,b.area,b.neck,b.birth,b.heading,b.mergeArea,b.taskTime).any { !it.isFinite() } ||
                b.x !in -20f..20f || b.y !in -20f..20f || b.vx !in -100f..100f || b.vy !in -100f..100f ||
                b.area !in 0f..childArea || b.mergeArea !in 0f..childArea ||
                b.neck !in 0f..1f || b.birth !in 0f..1f || b.taskTime < 0f ||
                b.slot !in 0 until maxChildren } ||
            s.bodies.mapNotNull { it.taskId }.let { ids ->
                ids.any { it.isBlank() } || ids.distinct().size != ids.size ||
                (ids.isNotEmpty() && (ids.size != s.bodies.size || s.bodies.map { it.slot }.distinct().size != ids.size))
            }) return false
        bodies.clear()
        bodies += s.bodies.map { Body(it.x,it.y,it.vx,it.vy,it.area,it.neck,it.detached,
            it.birth,it.heading,it.mergeArea,it.taskId,it.taskPhase,it.taskTime,it.slot) }
        phase=s.phase; elapsed=s.elapsed; carry=s.carry
        targetX=s.targetX; targetY=s.targetY; orbitElapsed=s.orbitElapsed
        return true
    }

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
        if (reducedMotion || phase != Phase.IDLE || !x.isFinite() || !y.isFinite()) return false
        targetX = x.coerceIn(-3f, 3f)
        targetY = y.coerceIn(-3f, 3f)
        bodies.clear()
        bodies += Body(0f, 0f, area = 0f, birth = 0f)
        phase = Phase.ACCUMULATE
        elapsed = 0f
        carry = 0f
        orbitElapsed = 0f
        return true
    }

    /** Launch an additional task body without resetting existing orbital work. */
    fun launchParallel(x: Float, y: Float): Boolean {
        if (phase != Phase.ORBIT || bodies.any { it.taskId != null } || bodies.size >= maxChildren ||
            !x.isFinite() || !y.isFinite()) return false
        val index = bodies.size
        val angle = atan2(y, x) + index * 0.65f
        bodies += Body(
            x = 0f, y = 0f,
            area = 0f, neck = 1f, detached = false, birth = 0f, heading = angle
        )
        return true
    }

    /** Named task visuals are independently owned; no real action is executed here. */
    fun launchTask(taskId: String, x: Float, y: Float): Boolean {
        if (reducedMotion || taskId.isBlank() || !x.isFinite() || !y.isFinite() ||
            bodies.size >= maxChildren || bodies.any { it.taskId == taskId || it.taskId == null }) return false
        val slot = (0 until maxChildren).first { candidate -> bodies.none { it.slot == candidate } }
        bodies += Body(0f, 0f, area = 0f, birth = 0f, heading = atan2(y, x) + slot * 2.094395f,
            taskId = taskId, slot = slot)
        phase = Phase.ACCUMULATE
        return true
    }

    fun completeTask(taskId: String): Boolean {
        val body = bodies.firstOrNull { it.taskId == taskId } ?: return false
        if (body.taskPhase == Phase.RETURN || body.taskPhase == Phase.MERGE ||
            body.taskPhase == Phase.SETTLE) return false
        body.taskPhase = Phase.RETURN
        body.taskTime = 0f
        return true
    }

    private fun advanceTasks(dt: Float) {
        for (body in bodies) {
            body.taskTime += dt
            when (body.taskPhase) {
                Phase.ACCUMULATE, Phase.PROTRUDE, Phase.STRETCH, Phase.NECK_THINNING, Phase.PINCH_OFF -> {
                    body.birth = (body.birth + dt / 1.28f).coerceAtMost(1f)
                    val q = body.birth * body.birth * (3f - 2f * body.birth)
                    body.area = childArea * q
                    val nextX = cos(body.heading) * 1.32f * q
                    val nextY = sin(body.heading) * 1.32f * q
                    // The first free frame inherits the last connected motion, not zero velocity.
                    body.vx = (nextX - body.x) / dt
                    body.vy = (nextY - body.y) / dt
                    body.x = nextX
                    body.y = nextY
                    body.neck = (1f - q).coerceAtLeast(0f)
                    body.taskPhase = when {
                        body.birth >= 1f -> Phase.ORBIT
                        body.birth >= .88f -> Phase.PINCH_OFF
                        body.birth >= .65f -> Phase.NECK_THINNING
                        body.birth >= .42f -> Phase.STRETCH
                        body.birth >= .18f -> Phase.PROTRUDE
                        else -> Phase.ACCUMULATE
                    }
                    if (body.taskPhase == Phase.ORBIT) {
                        body.detached = true
                        body.taskTime = 0f
                    }
                }
                Phase.ORBIT -> {
                    val angle = body.heading + body.taskTime * 1.45f
                    spring(body, cos(angle) * 1.48f, sin(angle) * 1.48f, dt, 13f, 6.5f)
                }
                Phase.RETURN -> {
                    spring(body, 0f, 0f, dt, 23f, 9.2f)
                    if (body.taskTime >= .85f) {
                        body.mergeArea = body.area
                        body.taskPhase = Phase.MERGE
                        body.taskTime = 0f
                    }
                }
                Phase.MERGE -> {
                    spring(body, 0f, 0f, dt, 32f, 12f)
                    val t = (body.taskTime / .42f).coerceIn(0f, 1f)
                    val q = t * t * (3f - 2f * t)
                    body.area = body.mergeArea * (1f - q)
                    body.neck = q
                    body.detached = false
                    if (t >= 1f) { body.taskPhase = Phase.SETTLE; body.taskTime = 0f }
                }
                Phase.SETTLE -> if (body.taskTime >= .3f) body.taskPhase = Phase.IDLE
                Phase.IDLE -> Unit
            }
        }
        separateOrbitingBodies(named = true)
        bodies.removeAll { it.taskPhase == Phase.IDLE }
        phase = bodies.firstOrNull()?.taskPhase ?: Phase.IDLE
    }

    fun returnHome() {
        if (bodies.any { it.taskId != null }) {
            bodies.mapNotNull { it.taskId }.forEach { completeTask(it) }
            return
        }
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
        if (bodies.any { it.taskId != null }) { advanceTasks(dt); return }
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
        // Continuous area transfer over the entire connected growth, not a jump on launch.
        val birthStart = when (phase) {
            Phase.ACCUMULATE -> 0f
            Phase.PROTRUDE -> .24f
            Phase.STRETCH -> .54f
            Phase.NECK_THINNING -> .86f
            Phase.PINCH_OFF -> 1.12f
            else -> -1f
        }
        if (birthStart >= 0f) {
            b.birth = ((birthStart + elapsed) / 1.28f).coerceIn(0f, 1f)
            val q = b.birth * b.birth * (3f - 2f * b.birth)
            b.area = childArea * q
        }
        when (phase) {
            Phase.ACCUMULATE -> { b.x = 0f; b.y = 0f; b.neck = 1f }
            Phase.PROTRUDE, Phase.STRETCH, Phase.NECK_THINNING -> {
                val distance = when (phase) {
                    Phase.PROTRUDE -> 0.45f * eased
                    Phase.STRETCH -> 0.45f + 0.55f * eased
                    else -> 1f + 0.18f * eased
                }
                val angle = atan2(targetY, targetX)
                val nextX = cos(angle) * distance
                val nextY = sin(angle) * distance
                b.vx = (nextX - b.x) / dt
                b.vy = (nextY - b.y) / dt
                b.x = nextX
                b.y = nextY
                b.neck = if (phase == Phase.NECK_THINNING) (1f - eased).coerceAtLeast(0.015f) else 1f
            }
            Phase.PINCH_OFF -> {
                b.detached = true
                b.neck = 0f
                // Ease into free motion with an impulse only at detachment entry.
                if (elapsed <= dt * 1.01f) {
                    b.vx += (targetX - b.x) * .85f
                    b.vy += (targetY - b.y) * .85f
                }
                b.x += b.vx * dt
                b.y += b.vy * dt
                val drag = exp(-dt * 1.8f)
                b.vx *= drag; b.vy *= drag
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
                        val nextX = cos(body.heading) * 1.25f * q
                        val nextY = sin(body.heading) * 1.25f * q
                        body.vx = (nextX - body.x) / dt
                        body.vy = (nextY - body.y) / dt
                        body.x = nextX
                        body.y = nextY
                        body.detached = body.birth >= 1f
                        return@forEachIndexed
                    }
                    val angle = orbitElapsed * omega + index * (2f * PI.toFloat() / maxChildren)
                    val desiredX = centerX + (0.75f + index * 0.08f) * cos(angle)
                    val desiredY = centerY + (0.48f + index * 0.08f) * sin(angle)
                    spring(body, desiredX, desiredY, dt, 13f, 6.5f)
                }
                separateOrbitingBodies(named = false)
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
            if (phase == Phase.ORBIT) b.birth = 1f
            if (phase == Phase.MERGE) bodies.forEach { it.mergeArea = it.area }
            if (phase == Phase.IDLE) bodies.clear()
        }
    }

    /** Bounded positional separation and damped closing velocity for every detached orbit. */
    private fun separateOrbitingBodies(named: Boolean) {
        for (i in 0 until bodies.size) {
            for (j in i + 1 until bodies.size) {
                val a = bodies[i]
                val b = bodies[j]
                if (!a.detached || !b.detached ||
                    (named && (a.taskPhase != Phase.ORBIT || b.taskPhase != Phase.ORBIT))) continue
                val dx = b.x - a.x
                val dy = b.y - a.y
                val distance = hypot(dx, dy)
                val minimum = sqrt(a.area / PI.toFloat()) + sqrt(b.area / PI.toFloat()) + .04f
                if (distance >= minimum) continue
                val nx = if (distance > .0001f) dx / distance else 1f
                val ny = if (distance > .0001f) dy / distance else 0f
                val correction = (minimum - distance) * .5f
                a.x -= nx * correction; a.y -= ny * correction
                b.x += nx * correction; b.y += ny * correction
                val closing = (b.vx-a.vx)*nx+(b.vy-a.vy)*ny
                if (closing < 0f) {
                    val impulse = -closing * .55f
                    a.vx -= nx * impulse; a.vy -= ny * impulse
                    b.vx += nx * impulse; b.vy += ny * impulse
                }
            }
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
                it.neck, it.detached, it.taskId, it.taskId?.let { _ -> it.taskPhase })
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

