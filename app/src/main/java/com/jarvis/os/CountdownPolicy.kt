package com.jarvis.os

internal data class CountdownSnapshot(val id: Long, val status: String, val dueMs: Long, val pausedAtMs: Long) {
    fun remainingMs(now: Long): Long = when (status) {
        "PENDING" -> (dueMs - now).coerceAtLeast(0)
        "PAUSED" -> (dueMs - pausedAtMs).coerceAtLeast(0)
        else -> 0
    }
}

internal object CountdownPolicy {
    const val MAX_MS = 7 * 24 * 60 * 60 * 1000L
    fun deadline(now: Long, duration: Long): Long? {
        if (now < 0 || duration !in 1..MAX_MS || now > Long.MAX_VALUE - duration) return null
        return now + duration
    }
    fun display(remaining: Long): String {
        val seconds = if (remaining > 0) (remaining - 1) / 1000 + 1 else 0
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}
