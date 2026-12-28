package com.jarvis.os

import java.util.concurrent.atomic.AtomicBoolean

/** Process-local emergency latch. Only an explicit local resume may clear it. */
object EmergencyLatch {
    private val stopped = AtomicBoolean(false)
    private val epoch = java.util.concurrent.atomic.AtomicLong(0)
    fun visualEpoch(): Long = epoch.get()
    fun stop() { stopped.set(true); epoch.incrementAndGet() }
    fun resume() { stopped.set(false) }
    fun isStopped(): Boolean = stopped.get()
}

