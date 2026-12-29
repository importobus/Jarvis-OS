package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.ViewConfiguration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Human-like Accessibility gesture engine with:
 * - Quintic easing and cubic Bezier trajectories
 * - System edge-gesture exclusion zone clamping (>= 48dp)
 * - Serial gesture mutex + minimum inter-gesture cooldown (>= 120ms)
 * - Continuous stroke handling for WhatsApp voice notes with auto slide-to-cancel
 * - Safe stroke release and Android 15 stuck-pointer reset
 */
object HumanGestureEngine {

    data class Point2F(val x: Float, val y: Float)

    data class GestureResult(
        val completed: Boolean,
        val cancelled: Boolean,
        val reason: String = ""
    )

    enum class VoiceNoteOutcome {
        SEND,
        CANCEL,
        LOCK
    }

    private const val MIN_INTER_GESTURE_COOLDOWN_MS = 120L
    private const val VOICE_TICK_MS = 250L
    private const val DEFAULT_EDGE_EXCLUSION_DP = 48f

    private val gestureLock = Any()

    @Volatile private var lastGestureEndMs: Long = 0L
    @Volatile private var activeStroke: GestureDescription.StrokeDescription? = null
    @Volatile private var activeStrokePoint: Point2F? = null

    /**
     * Quintic ease-in-out curve for natural human acceleration and deceleration.
     */
    fun easeInOutQuint(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) {
            16f * x * x * x * x * x
        } else {
            val u = -2f * x + 2f
            1f - (u * u * u * u * u) / 2f
        }
    }

    /**
     * Evaluates a cubic Bezier curve at normalized parameter [t] in [0, 1].
     */
    fun cubicBezier(p0: Point2F, p1: Point2F, p2: Point2F, p3: Point2F, t: Float): Point2F {
        val u = t.coerceIn(0f, 1f)
        val inv = 1f - u
        val inv2 = inv * inv
        val inv3 = inv2 * inv
        val u2 = u * u
        val u3 = u2 * u
        val x = inv3 * p0.x + 3f * inv2 * u * p1.x + 3f * inv * u2 * p2.x + u3 * p3.x
        val y = inv3 * p0.y + 3f * inv2 * u * p1.y + 3f * inv * u2 * p2.y + u3 * p3.y
        return Point2F(x, y)
    }

    /**
     * Clamps horizontal gesture coordinate [x] outside left/right system back-gesture edge zones.
     */
    fun clampXOutsideEdgeZones(
        x: Float,
        screenW: Int,
        density: Float,
        edgeExclusionDp: Float = DEFAULT_EDGE_EXCLUSION_DP
    ): Float {
        val safeW = screenW.coerceAtLeast(1).toFloat()
        val safeDensity = density.coerceAtLeast(0.5f)
        val marginPx = (edgeExclusionDp.coerceAtLeast(0f) * safeDensity).coerceAtMost(safeW * 0.45f)
        val maxX = (safeW - marginPx).coerceAtLeast(marginPx)
        return x.coerceIn(marginPx, maxX)
    }

    /**
     * Reads [ViewConfiguration.getLongPressTimeout] (falling back to 500ms in JVM unit tests)
     * and returns `(timeout + marginMs).coerceIn(650L, 850L)`.
     */
    fun resolveLongPressDurationMs(marginMs: Long = 220L): Long {
        val systemTimeout = try {
            val v = ViewConfiguration.getLongPressTimeout().toLong()
            if (v > 0L) v else 500L
        } catch (_: Throwable) {
            500L
        }
        return (systemTimeout + marginMs).coerceIn(650L, 850L)
    }

    /**
     * Slide-to-cancel horizontal direction for WhatsApp voice notes:
     * `+1f` (right) in RTL layouts, `-1f` (left) in LTR layouts.
     */
    fun computeVoiceCancelDirection(isRtl: Boolean): Float = if (isRtl) 1f else -1f

    /**
     * Computes a safe swipe-to-reply vector for a WhatsApp message bubble.
     * Both endpoints are clamped at least 48dp away from left/right screen edges.
     * RTL swipes left (`end.x < start.x`), LTR swipes right (`end.x > start.x`).
     */
    fun computeSwipeToReplyVector(
        bubbleLeft: Float,
        bubbleRight: Float,
        bubbleCenterY: Float,
        screenW: Int,
        density: Float,
        isRtl: Boolean
    ): Pair<Point2F, Point2F> {
        val safeW = screenW.coerceAtLeast(1)
        val safeDensity = density.coerceAtLeast(0.5f)
        val bubbleW = (bubbleRight - bubbleLeft).coerceAtLeast(0f)
        val swipeDistance = (72f * safeDensity).coerceAtMost(safeW * 0.28f)

        val rawStartX = if (isRtl) {
            bubbleRight - bubbleW * 0.25f
        } else {
            bubbleLeft + bubbleW * 0.25f
        }
        val startX = clampXOutsideEdgeZones(rawStartX, safeW, safeDensity, DEFAULT_EDGE_EXCLUSION_DP)
        val dir = if (isRtl) -1f else 1f
        val endX = clampXOutsideEdgeZones(startX + dir * swipeDistance, safeW, safeDensity, DEFAULT_EDGE_EXCLUSION_DP)
        return Point2F(startX, bubbleCenterY) to Point2F(endX, bubbleCenterY)
    }

    /**
     * Dispatches a human-like curved swipe using cubic Bezier path and quintic easing.
     * Serialized via [gestureLock] with minimum 120ms inter-gesture cooldown.
     */
    fun dispatchHumanSwipe(
        svc: AccessibilityService,
        start: Point2F,
        end: Point2F,
        durationMs: Long = 360L,
        arcJitterPx: Float = 18f,
        steps: Int = 14,
        screenW: Int = ScreenMetricsCompat.realWidth(svc),
        density: Float = svc.resources.displayMetrics.density
    ): GestureResult = synchronized(gestureLock) {
        awaitCooldown()
        val safeDuration = durationMs.coerceIn(120L, 2_500L)
        val safeSteps = steps.coerceIn(6, 40)

        val sx = clampXOutsideEdgeZones(start.x, screenW, density, DEFAULT_EDGE_EXCLUSION_DP)
        val ex = clampXOutsideEdgeZones(end.x, screenW, density, DEFAULT_EDGE_EXCLUSION_DP)
        val p0 = Point2F(sx, start.y)
        val p3 = Point2F(ex, end.y)

        val dx = p3.x - p0.x
        val dy = p3.y - p0.y
        val isMostlyHorizontal = abs(dx) >= abs(dy)
        val jitter1 = (Random.nextFloat() * 2f - 1f) * arcJitterPx
        val jitter2 = (Random.nextFloat() * 2f - 1f) * arcJitterPx

        val p1 = if (isMostlyHorizontal) {
            Point2F(p0.x + dx * 0.33f, p0.y + dy * 0.33f + jitter1)
        } else {
            Point2F(clampXOutsideEdgeZones(p0.x + dx * 0.33f + jitter1, screenW, density), p0.y + dy * 0.33f)
        }
        val p2 = if (isMostlyHorizontal) {
            Point2F(p0.x + dx * 0.67f, p0.y + dy * 0.67f + jitter2)
        } else {
            Point2F(clampXOutsideEdgeZones(p0.x + dx * 0.67f + jitter2, screenW, density), p0.y + dy * 0.67f)
        }

        val path = Path()
        path.moveTo(p0.x, p0.y)
        for (i in 1..safeSteps) {
            val rawT = i.toFloat() / safeSteps.toFloat()
            val eased = easeInOutQuint(rawT)
            val pt = cubicBezier(p0, p1, p2, p3, eased)
            path.lineTo(pt.x, pt.y)
        }

        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()
        return dispatchBlocking(svc, gesture, safeDuration + 900L)
    }

    /**
     * Dispatches a human-like long press at [point], serialized via [gestureLock].
     */
    fun dispatchLongPress(
        svc: AccessibilityService,
        point: Point2F,
        durationMs: Long = resolveLongPressDurationMs(),
        screenW: Int = ScreenMetricsCompat.realWidth(svc),
        density: Float = svc.resources.displayMetrics.density
    ): GestureResult = synchronized(gestureLock) {
        awaitCooldown()
        val safeDuration = durationMs.coerceIn(550L, 2_000L)
        val clampedX = clampXOutsideEdgeZones(point.x, screenW, density, DEFAULT_EDGE_EXCLUSION_DP)
        val path = Path().apply { moveTo(clampedX, point.y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()
        return dispatchBlocking(svc, gesture, safeDuration + 900L)
    }

    /**
     * Records a WhatsApp voice note using a continuous stroke (`willContinue = true`)
     * updated in 250ms ticks. Automatically slides to cancel if [cancelFlag] becomes true
     * or if [outcome] is [VoiceNoteOutcome.CANCEL].
     */
    fun recordWhatsAppVoiceNote(
        svc: AccessibilityService,
        micCenter: Point2F,
        recordDurationMs: Long,
        outcome: VoiceNoteOutcome = VoiceNoteOutcome.SEND,
        isRtl: Boolean = true,
        cancelFlag: AtomicBoolean? = null,
        screenW: Int = ScreenMetricsCompat.realWidth(svc),
        density: Float = svc.resources.displayMetrics.density
    ): GestureResult = synchronized(gestureLock) {
        awaitCooldown()
        if (cancelFlag?.get() == true) {
            return GestureResult(completed = false, cancelled = true, reason = "Cancelled before recording started")
        }

        val startPath = Path().apply { moveTo(micCenter.x, micCenter.y) }
        var currentStroke = GestureDescription.StrokeDescription(startPath, 0L, VOICE_TICK_MS, true)
        var currentPoint = micCenter
        activeStroke = currentStroke
        activeStrokePoint = currentPoint

        val startResult = dispatchBlocking(
            svc,
            GestureDescription.Builder().addStroke(currentStroke).build(),
            VOICE_TICK_MS + 600L
        )
        if (!startResult.completed) {
            activeStroke = null
            activeStrokePoint = null
            return startResult
        }

        val targetTotalMs = recordDurationMs.coerceIn(500L, 60_000L)
        val totalTicks = (targetTotalMs.toFloat() / VOICE_TICK_MS.toFloat()).roundToInt().coerceAtLeast(1)
        var cancelledMidway = false

        for (tick in 1..totalTicks) {
            if (cancelFlag?.get() == true) {
                cancelledMidway = true
                break
            }
            val holdPath = Path().apply { moveTo(currentPoint.x, currentPoint.y) }
            val nextStroke = currentStroke.continueStroke(holdPath, 0L, VOICE_TICK_MS, true)
            activeStroke = nextStroke
            val tickRes = dispatchBlocking(
                svc,
                GestureDescription.Builder().addStroke(nextStroke).build(),
                VOICE_TICK_MS + 600L
            )
            if (!tickRes.completed) {
                activeStroke = null
                activeStrokePoint = null
                return tickRes
            }
            currentStroke = nextStroke
        }

        val effectiveOutcome = if (cancelledMidway) VoiceNoteOutcome.CANCEL else outcome
        val safeDensity = density.coerceAtLeast(0.5f)
        val endPoint = when (effectiveOutcome) {
            VoiceNoteOutcome.SEND -> currentPoint
            VoiceNoteOutcome.CANCEL -> {
                val dir = computeVoiceCancelDirection(isRtl)
                val slidePx = (140f * safeDensity).coerceAtMost(screenW.coerceAtLeast(1) * 0.45f)
                Point2F((currentPoint.x + dir * slidePx).coerceIn(12f, (screenW - 12).toFloat()), currentPoint.y)
            }
            VoiceNoteOutcome.LOCK -> {
                val upPx = (110f * safeDensity)
                Point2F(currentPoint.x, (currentPoint.y - upPx).coerceAtLeast(12f))
            }
        }

        val finalPath = Path().apply {
            moveTo(currentPoint.x, currentPoint.y)
            if (endPoint != currentPoint) {
                lineTo(endPoint.x, endPoint.y)
            }
        }
        val finishDuration = if (effectiveOutcome == VoiceNoteOutcome.SEND) 60L else 320L
        val finishStroke = currentStroke.continueStroke(finalPath, 0L, finishDuration, false)
        val finishRes = dispatchBlocking(
            svc,
            GestureDescription.Builder().addStroke(finishStroke).build(),
            finishDuration + 800L
        )
        activeStroke = null
        activeStrokePoint = null
        currentPoint = endPoint

        return if (cancelledMidway) {
            GestureResult(completed = finishRes.completed, cancelled = true, reason = "Voice note auto-cancelled via slide-to-cancel")
        } else {
            finishRes
        }
    }

    /**
     * Releases any lingering `willContinue = true` stroke so touch input does not remain stuck.
     */
    fun releaseActiveStrokeSafely(svc: AccessibilityService, atPoint: Point2F? = null): Boolean = synchronized(gestureLock) {
        val stroke = activeStroke ?: return false
        val pt = atPoint ?: activeStrokePoint ?: Point2F(1f, 1f)
        activeStroke = null
        activeStrokePoint = null
        return try {
            val path = Path().apply { moveTo(pt.x, pt.y) }
            val endStroke = stroke.continueStroke(path, 0L, 50L, false)
            dispatchBlocking(svc, GestureDescription.Builder().addStroke(endStroke).build(), 600L).completed
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Resets stuck pointer state on Android 15 by releasing any active stroke and dispatching
     * a minimal zero-length tap/release at the screen center (or safe fallback).
     */
    fun resetStuckPointersAndroid15(svc: AccessibilityService): Boolean = synchronized(gestureLock) {
        releaseActiveStrokeSafely(svc)
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            val w = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(10)
            val h = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(10)
            val path = Path().apply { moveTo(w / 2f, h / 2f) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 25L, false))
                .build()
            dispatchBlocking(svc, gesture, 500L).completed
        } catch (_: Throwable) {
            false
        }
    }

    private fun awaitCooldown() {
        val elapsed = System.currentTimeMillis() - lastGestureEndMs
        val remaining = MIN_INTER_GESTURE_COOLDOWN_MS - elapsed
        if (remaining > 0L) {
            try {
                Thread.sleep(remaining)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun dispatchBlocking(
        svc: AccessibilityService,
        gesture: GestureDescription,
        timeoutMs: Long
    ): GestureResult {
        val latch = CountDownLatch(1)
        var completed = false
        var cancelled = false
        val dispatched = try {
            svc.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed = true
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        cancelled = true
                        latch.countDown()
                    }
                },
                null
            )
        } catch (t: Throwable) {
            lastGestureEndMs = System.currentTimeMillis()
            return GestureResult(completed = false, cancelled = false, reason = t.message ?: "dispatchGesture threw")
        }

        if (!dispatched) {
            lastGestureEndMs = System.currentTimeMillis()
            return GestureResult(completed = false, cancelled = false, reason = "dispatchGesture returned false")
        }

        try {
            latch.await(timeoutMs.coerceAtLeast(200L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            cancelled = true
        } finally {
            lastGestureEndMs = System.currentTimeMillis()
        }

        return GestureResult(
            completed = completed,
            cancelled = cancelled,
            reason = when {
                completed -> ""
                cancelled -> "Gesture cancelled by system"
                else -> "Gesture callback timed out"
            }
        )
    }
}
