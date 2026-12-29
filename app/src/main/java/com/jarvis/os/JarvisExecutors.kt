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

    private fun daemonFactory(threadName: String, threadPriority: Int): ThreadFactory =
        ThreadFactory { runnable ->
            Thread(runnable, threadName).apply {
                isDaemon = true
                priority = threadPriority
            }
        }
}
