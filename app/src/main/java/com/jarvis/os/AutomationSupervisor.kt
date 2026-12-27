package com.jarvis.os

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide single-owner lease for UI/Accessibility automation (CON-02).
 * Uses an immutable atomic Lease with TTL auto-expiry to eliminate torn reads and ABA releases.
 */
object AutomationSupervisor {
    private const val DEFAULT_TTL_MS = 10L * 60_000L

    data class LeaseHandle(val owner: String, val token: Long)

    data class Lease(
        val owner: String,
        val token: Long,
        val startedMs: Long,
        val ttlMs: Long = DEFAULT_TTL_MS
    ) {
        fun isExpired(nowMs: Long = MonotonicTtlClock.nowMs()): Boolean =
            owner != "UNIFIED_TASK" && MonotonicTtlClock.isExpired(startedMs, ttlMs, nowMs)
    }

    private val nextToken = AtomicLong(1L)
    private val activeLease = AtomicReference<Lease?>(null)

    fun tryAcquireHandle(owner: String, ttlMs: Long = DEFAULT_TTL_MS): LeaseHandle? {
        val now = MonotonicTtlClock.nowMs()
        while (true) {
            if (EmergencyLatch.isStopped()) return null
            val cur = activeLease.get()
            if (cur != null && !cur.isExpired(now)) return null
            val tok = nextToken.getAndIncrement()
            val fresh = Lease(owner = owner, token = tok, startedMs = now, ttlMs = ttlMs)
            if (activeLease.compareAndSet(cur, fresh)) {
                if (EmergencyLatch.isStopped()) {
                    activeLease.compareAndSet(fresh, null)
                    return null
                }
                return LeaseHandle(owner, tok)
            }
        }
    }

    fun tryAcquire(owner: String, ttlMs: Long = DEFAULT_TTL_MS): Boolean =
        tryAcquireHandle(owner, ttlMs) != null

    fun release(handle: LeaseHandle?) {
        if (handle == null) return
        release(handle.owner, handle.token)
    }

    fun currentToken(): Long? {
        val cur = activeLease.get() ?: return null
        return if (cur.isExpired()) null else cur.token
    }

    fun release(owner: String, token: Long? = null) {
        val cur = activeLease.get() ?: return
        if (cur.owner == owner && (token == null || cur.token == token)) {
            activeLease.compareAndSet(cur, null)
        }
    }

    /** Emergency stop must not release a worker lease before its finally block. */
    fun clearExcept(owner: String) {
        while (true) {
            val cur = activeLease.get() ?: return
            if (cur.owner == owner) return
            if (activeLease.compareAndSet(cur, null)) return
        }
    }

    fun forceClear() {
        activeLease.set(null)
    }

    fun currentOwner(): String? {
        val cur = activeLease.get() ?: return null
        return if (cur.isExpired()) {
            activeLease.compareAndSet(cur, null)
            null
        } else cur.owner
    }

    fun isBusy(): Boolean = currentOwner() != null

    fun summary(): String {
        val cur = activeLease.get() ?: return "IDLE"
        val now = MonotonicTtlClock.nowMs()
        if (cur.isExpired(now)) {
            activeLease.compareAndSet(cur, null)
            return "IDLE"
        }
        val sec = ((now - cur.startedMs) / 1000L).coerceAtLeast(0L)
        return "${cur.owner} (${sec}ث)"
    }
}
