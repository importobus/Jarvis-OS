package com.jarvis.os.ui.cp07

import com.jarvis.os.LivingDynamicsEngine

/** Process-local visual state only. Never carries messages, credentials or executable actions. */
data class CoreContinuitySnapshot(
    val dynamics: LivingDynamicsEngine.Checkpoint,
    val state: Cp07SystemState, val glyph: Cp07MorphGlyph,
    val social: Cp07SocialExpression, val eyes: Cp07EyeMotion.Pose,
    val progress: Float, val gazeX: Float, val gazeY: Float,
    val inertiaX: Float, val inertiaY: Float, val x: Float, val y: Float,
    val blend: Float, val morph: Float, val tint: Float, val pulse: Float,
    val clockSeconds: Float,
    val blendVelocity: Float = 0f, val morphVelocity: Float = 0f,
    val tintVelocity: Float = 0f, val pulseVelocity: Float = 0f,
    val screenAnchor: CoreScreenAnchor? = null
)

/** Pixel anchors stay in memory; map into destination coordinates without moving its window. */
data class CoreScreenAnchor(val centerX: Float, val centerY: Float, val width: Float, val height: Float) {
    fun offsetFrom(source: CoreScreenAnchor): Pair<Float,Float> {
        val scale = minOf(width,height).coerceAtLeast(1f) * .5f
        return Pair(((source.centerX-centerX)/scale).coerceIn(-.25f,.25f),
            ((centerY-source.centerY)/scale).coerceIn(-.25f,.25f))
    }
}

enum class CoreSurface { HOME, VOICE, ISLAND }

/** Single-use, destination-bound handoff. No background work and no persistence of stale tasks. */
class CoreContinuityEngine(private val nowMs: () -> Long, private val ttlMs: Long = 8_000L) {
    private data class Transfer(val from: CoreSurface, val to: CoreSurface,
        val snapshot: CoreContinuitySnapshot, val created: Long, val epoch: Long)
    private var pending: Transfer? = null
    private var sequence = 0L
    private var result = "idle"

    @Synchronized fun offer(from: CoreSurface, to: CoreSurface, state: CoreContinuitySnapshot,
                            allowed: Boolean, epoch: Long): Boolean {
        if (!allowed) { clear("blocked"); return false }
        pending = Transfer(from,to,state,nowMs(),epoch)
        sequence++
        result = "offered"
        return true
    }

    @Synchronized fun take(to: CoreSurface, allowed: Boolean, epoch: Long): CoreContinuitySnapshot? {
        if (!allowed) { clear("blocked"); return null }
        val t = pending ?: return null
        if (t.epoch != epoch || nowMs()-t.created !in 0L..ttlMs) { clear("expired or revoked"); return null }
        if (t.to != to) return null
        pending = null
        result = "claimed"
        return t.snapshot
    }

    @Synchronized fun hasPending(): Boolean {
        val t = pending ?: return false
        if (nowMs()-t.created !in 0L..ttlMs) { clear("expired"); return false }
        return true
    }

    @Synchronized fun clear(reason: String) { pending = null; result = reason }
    @Synchronized fun status(): String {
        val t = pending
        return "Continuity #$sequence: $result" + if(t == null) "" else
            " ${t.from} → ${t.to}, bodies=${t.snapshot.dynamics.bodies.size}, age=${nowMs()-t.created}ms"
    }
}

/** Monotonic process clock; recreation within this process only. */
object SharedCoreContinuity {
    fun safetyEpoch(): Long = com.jarvis.os.EmergencyLatch.visualEpoch() + com.jarvis.os.OrganismStateBus.visualEpoch()
    val engine = CoreContinuityEngine({ System.nanoTime() / 1_000_000L })
}
