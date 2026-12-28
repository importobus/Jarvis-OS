package com.jarvis.os.ui.cp07

/** Bounded, process-local measurements. A successful swap is not proof of compositor FPS. */
class Cp08FrameMetrics(private val capacity: Int = 120) {
    init { require(capacity > 1) }
    private val swaps = LongArray(capacity)
    private val intervals = LongArray(capacity)
    private var count = 0
    private var intervalCount = 0
    private var cursor = 0
    private var intervalCursor = 0
    private var previousEnd = -1L
    private var success = 0L
    private var failures = 0L
    @Synchronized fun record(startNs: Long, endNs: Long, swapped: Boolean) {
        if (!swapped || endNs < startNs) { failures++; return }
        success++
        swaps[cursor] = endNs - startNs
        cursor = (cursor + 1) % capacity
        count = (count + 1).coerceAtMost(capacity)
        if (previousEnd >= 0 && endNs > previousEnd) {
            intervals[intervalCursor] = endNs - previousEnd
            intervalCursor = (intervalCursor + 1) % capacity
            intervalCount = (intervalCount + 1).coerceAtMost(capacity)
        }
        previousEnd = endNs
    }
    @Synchronized fun resetCadence() {
        previousEnd = -1L
        intervalCount = 0
        intervalCursor = 0
    }
    data class Snapshot(val swaps: Long, val failures: Long, val fps: Double,
                        val p95SwapMs: Double, val samples: Int)
    @Synchronized fun snapshot(): Snapshot {
        val fps = if (intervalCount == 0) 0.0 else 1e9 / intervals.take(intervalCount).average()
        val sorted = swaps.take(count).sorted()
        val p95 = if (sorted.isEmpty()) 0.0 else
            sorted[(kotlin.math.ceil(sorted.size * .95).toInt() - 1).coerceAtLeast(0)] / 1e6
        return Snapshot(success, failures, fps, p95, count)
    }
    fun diagnostics(): String = snapshot().let {
        "GL swaps=${it.swaps}, failed=${it.failures}, swap cadence=%.1f fps, draw+swap p95=%.2f ms (n=%d)"
            .format(java.util.Locale.US, it.fps, it.p95SwapMs, it.samples)
    }
}

object Cp08TravelDiagnostics {
    private var completed = 0L
    private var cancelled = 0L
    private var fallback = 0L
    private var last = "idle"
    private var lastFrames = "No transit GL samples"
    @Synchronized fun record(outcome: String, elapsedMs: Long, frames: String? = null) {
        when (outcome) {
            "completed" -> completed++
            "fallback" -> fallback++
            else -> cancelled++
        }
        if (frames != null) lastFrames = frames
        last = "$outcome (${elapsedMs.coerceAtLeast(0)}ms)"
    }
    @Synchronized fun status() = "CP08 transit: completed=$completed, cancelled=$cancelled, fallback=$fallback, last=$last\n$lastFrames"
}
