package com.jarvis.os

/** Session stopwatch; elapsedRealtime supplied by Android, not wall clock. */
internal class LocalStopwatch {
    private var accumulated = 0L
    private var startedAt: Long? = null
    val running: Boolean get() = startedAt != null
    fun start(now: Long) { if (!running && now >= 0) startedAt = now }
    fun elapsed(now: Long): Long = accumulated + (startedAt?.let { (now - it).coerceAtLeast(0) } ?: 0)
    fun pause(now: Long) { accumulated = elapsed(now); startedAt = null }
    fun reset() { accumulated = 0; startedAt = null }
}
