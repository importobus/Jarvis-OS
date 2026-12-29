package com.jarvis.os

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared lightweight daemon executor pools so slow network/AI/media jobs
 * never stall local SQLite or dashboard UI refreshes.
 */
object JarvisExecutors {
    private val uiDbCounter = AtomicInteger(1)
    private val cloudNetCounter = AtomicInteger(1)
    private val heavyMediaCounter = AtomicInteger(1)
    private val geminiHedgeCounter = AtomicInteger(1)
    private val geminiHedgeTimerCounter = AtomicInteger(1)

    /** Single daemon thread for fast local SQLite & dashboard reads. */
    val uiDb: ExecutorService = Executors.newSingleThreadExecutor(
        daemonFactory("jarvis-ui-db-${uiDbCounter.getAndIncrement()}", Thread.NORM_PRIORITY)
    )

    /** 2-thread daemon pool for Gemini HTTP, network calls, and encrypted backup/restore. */
    val cloudNet: ExecutorService = Executors.newFixedThreadPool(
        2,
        ThreadFactory { runnable ->
            Thread(runnable, "jarvis-cloud-net-${cloudNetCounter.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }
        }
    )

    /** Single low-priority daemon thread for heavy gallery scans, PDFs, or ZIP tasks. */
    val heavyMedia: ExecutorService = Executors.newSingleThreadExecutor(
        daemonFactory("jarvis-heavy-media-${heavyMediaCounter.getAndIncrement()}", Thread.MIN_PRIORITY + 1)
    )

    /**
     * Dedicated bounded pool for the two concurrent requests in a Gemini hedge.
     * It is deliberately separate from cloudNet: askCloud callers already occupy
     * both cloudNet threads while they wait for their winning response.
     */
    val geminiHedge: ExecutorService = Executors.newFixedThreadPool(
        4,
        daemonFactory("jarvis-gemini-hedge-${geminiHedgeCounter.getAndIncrement()}", Thread.NORM_PRIORITY)
    )

    /** Only schedules hedge timers; it never performs network or database work. */
    val geminiHedgeScheduler = Executors.newSingleThreadScheduledExecutor(
        daemonFactory("jarvis-gemini-hedge-timer-${geminiHedgeTimerCounter.getAndIncrement()}", Thread.NORM_PRIORITY)
    )

    private fun daemonFactory(threadName: String, threadPriority: Int): ThreadFactory =
        ThreadFactory { runnable ->
            Thread(runnable, threadName).apply {
                isDaemon = true
                priority = threadPriority
            }
        }
}
