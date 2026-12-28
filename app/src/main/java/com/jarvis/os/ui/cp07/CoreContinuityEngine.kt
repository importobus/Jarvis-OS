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
    val screenAnchor: CoreScreenAnchor? = null,
    val travelVelocityX: Float? = null, val travelVelocityY: Float? = null,
    val spatialOnly: Boolean = false
)

/** Pixel anchors stay in memory; map into destination coordinates without moving its window. */
data class CoreScreenAnchor(val centerX: Float, val centerY: Float, val width: Float, val height: Float) {
    fun isValid(): Boolean = centerX.isFinite() && centerY.isFinite() &&
        width.isFinite() && height.isFinite() && width in .01f..100_000f &&
        height in .01f..100_000f && kotlin.math.abs(centerX) <= 100_000f &&
        kotlin.math.abs(centerY) <= 100_000f
    fun offsetFrom(source: CoreScreenAnchor): Pair<Float,Float> {
        val scale = minOf(width,height).coerceAtLeast(1f) * .5f
        return Pair(((source.centerX-centerX)/scale).coerceIn(-.25f,.25f),
            ((centerY-source.centerY)/scale).coerceIn(-.25f,.25f))
    }
}

enum class CoreSurface { HOME, VOICE, ISLAND }

/** Classic navigation only disables the bottom Home core, not independent voice/island cores. */
object CoreContinuityPolicy {
    fun allowsGpu(surface: CoreSurface, mode: com.jarvis.os.Cp07CoreMode,
                  zeroGpu: Boolean, reducedMotion: Boolean): Boolean =
        !zeroGpu && !reducedMotion && if (surface == CoreSurface.HOME)
            mode == com.jarvis.os.Cp07CoreMode.ON
        else mode != com.jarvis.os.Cp07CoreMode.STATIC_VECTOR
}

/** Single-use, destination-bound handoff. No background work and no persistence of stale tasks. */
class CoreContinuityEngine(private val nowMs: () -> Long, private val ttlMs: Long = 8_000L) {
    private data class Transfer(val from: CoreSurface, val to: CoreSurface,
        val snapshot: CoreContinuitySnapshot, val created: Long, val epoch: Long, val token: Any)
    private var pending: Transfer? = null
    private var spatialPending: Transfer? = null
    private var owner: CoreSurface? = null
    private var ownerToken: Any? = null
    private var ownerEpoch = 0L
    private var sequence = 0L
    private var result = "idle"

    private fun revokeStale(epoch: Long) {
        val t = pending
        if (t != null && (t.epoch != epoch || nowMs()-t.created !in 0L..ttlMs)) {
            pending = null
            result = "expired or revoked"
        }
        spatialPending?.let {
            if (it.epoch != epoch || nowMs()-it.created !in 0L..ttlMs) spatialPending = null
        }
        if (owner != null && ownerEpoch != epoch) {
            owner = null; ownerToken = null
            result = "owner revoked"
        }
    }

    @Synchronized fun offer(from: CoreSurface, to: CoreSurface, state: CoreContinuitySnapshot,
                            allowed: Boolean, epoch: Long, token: Any = from): Boolean {
        revokeStale(epoch)
        if (state.spatialOnly) {
            if (!allowed) {
                if (spatialPending?.token === token) spatialPending = null
                return false
            }
            // Spatial cues can neither release nor reserve runtime ownership.
            spatialPending = Transfer(from,to,state,nowMs(),epoch,token)
            sequence++
            return true
        }
        if (!allowed) {
            if (ownerToken === token || pending?.token === token) clear("blocked")
            return false
        }
        if (owner != null && (owner != from || ownerToken !== token)) return false
        if (pending != null && pending?.token !== token) return false
        owner = null; ownerToken = null
        spatialPending = null // explicit runtime handoff supersedes old cosmetic cues
        pending = Transfer(from,to,state,nowMs(),epoch,token)
        sequence++
        result = "offered"
        return true
    }

    @Synchronized fun take(to: CoreSurface, allowed: Boolean, epoch: Long,
                           token: Any = to, allowRuntime: Boolean = true): CoreContinuitySnapshot? {
        revokeStale(epoch)
        val t = pending?.takeIf { allowRuntime && it.to == to }
        if (t == null) {
            val spatial = spatialPending?.takeIf { it.to == to } ?: return null
            spatialPending = null
            return spatial.snapshot.takeIf { allowed }
        }
        if (!allowed) { clear("blocked"); return null }
        pending = null
        if (spatialPending?.to == to) spatialPending = null
        owner = to; ownerToken = token; ownerEpoch = epoch
        result = "claimed"
        return t.snapshot
    }

    @Synchronized fun hasPending(epoch: Long? = null): Boolean {
        if (epoch != null) revokeStale(epoch)
        pending?.let { if (nowMs()-it.created !in 0L..ttlMs) { pending = null; result = "expired" } }
        spatialPending?.let { if (nowMs()-it.created !in 0L..ttlMs) spatialPending = null }
        return pending != null || spatialPending != null
    }

    @Synchronized fun hasRuntimePending(epoch: Long): Boolean {
        revokeStale(epoch)
        return pending != null
    }

    @Synchronized fun hasPendingFor(surface: CoreSurface, epoch: Long, allowRuntime: Boolean = true): Boolean =
        hasPending(epoch) && ((allowRuntime && pending?.to == surface) || spatialPending?.to == surface)

    @Synchronized fun activate(surface: CoreSurface, epoch: Long = 0L, token: Any = surface): Boolean {
        revokeStale(epoch)
        if (pending != null) return false
        if (owner == null) { owner = surface; ownerToken = token; ownerEpoch = epoch }
        return owner == surface && ownerToken === token
    }

    @Synchronized fun deactivate(surface: CoreSurface, token: Any = surface) {
        if (owner == surface && ownerToken === token) { owner = null; ownerToken = null }
    }

    @Synchronized fun clear(reason: String) {
        pending = null; spatialPending = null; owner = null; ownerToken = null; result = reason
    }

    @Synchronized fun status(): String {
        val t = pending
        return "Continuity #$sequence: $result, owner=${owner ?: "-"}, spatial=${spatialPending?.to ?: "-"}" + if(t == null) "" else
            " ${t.from} → ${t.to}, bodies=${t.snapshot.dynamics.bodies.size}, age=${nowMs()-t.created}ms"
    }
}

/** Monotonic process clock; recreation within this process only. */
object SharedCoreContinuity {
    fun safetyEpoch(): Long = com.jarvis.os.EmergencyLatch.visualEpoch() + com.jarvis.os.OrganismStateBus.visualEpoch()
    val engine = CoreContinuityEngine({ System.nanoTime() / 1_000_000L })
}
