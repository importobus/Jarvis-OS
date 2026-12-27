package com.jarvis.os.ui.cp07

/**
 * Phase-preserving vsync scheduler: avoids the 24 -> 20 fps quantization
 * caused by resetting a 41 ms timer after each accepted 60 Hz vsync.
 * No catch-up bursts after a stall or resume.
 */
class Cp07FramePacer {
    private var tier: Cp07FpsTier? = null
    private var deadlineNs = Long.MIN_VALUE

    fun reset() {
        tier = null
        deadlineNs = Long.MIN_VALUE
    }

    fun shouldRender(frameNs: Long, requested: Cp07FpsTier): Boolean {
        if (requested == Cp07FpsTier.STATIC_SLEEP_0) {
            reset()
            return false
        }
        val periodNs = (1_000_000_000L + requested.targetFps / 2) / requested.targetFps
        if (tier != requested || deadlineNs == Long.MIN_VALUE) {
            tier = requested
            deadlineNs = frameNs + periodNs
            return true
        }
        // Up to 0.25ms of tolerance for fractional refresh timing.
        val effectiveFrameNs = frameNs + 250_000L
        if (effectiveFrameNs < deadlineNs) return false
        val overdue = effectiveFrameNs - deadlineNs
        deadlineNs += (overdue / periodNs + 1) * periodNs
        return true
    }
}
