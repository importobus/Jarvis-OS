package com.jarvis.os

import java.util.concurrent.atomic.AtomicBoolean

/** Process-local emergency latch. Only an explicit local resume may clear it. */
object EmergencyLatch {
    private val stopped = AtomicBoolean(false)
    fun stop() { stopped.set(true) }
    fun resume() { stopped.set(false) }
    fun isStopped(): Boolean = stopped.get()
}
