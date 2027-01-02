package com.jarvis.os

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Floating Visual AI Mouse Cursor Overlay (TYPE_ACCESSIBILITY_OVERLAY).
 * Glides smoothly to every target UI element before JARVIS taps, types, scrolls, or goes back,
 * playing a glowing cyan/emerald ripple ring, typing dots, and an edge-aware Arabic action micro-pill.
 * 100% pass-through (FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE) so user touches and
 * Accessibility dispatchGesture() pass straight through to the target app.
 */
object AiCursorOverlay {

    enum class ActionKind { TAP, TYPE, SCROLL_DOWN, SCROLL_UP, SCROLL_LEFT, SCROLL_RIGHT, BACK, DONE }

    data class Point2F(val x: Float, val y: Float)

    @Volatile var enabled: Boolean = true
    @Volatile var batchFastMode: Boolean = false

    private const val AUTO_HIDE_IDLE_MS = 1_800L
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val seqCounter = AtomicLong(0L)

    @Volatile private var overlayView: CursorCanvasView? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var activeAnimator: ValueAnimator? = null
    @Volatile private var activeLatch: CountDownLatch? = null
    @Volatile private var lastX: Float = -1f
    @Volatile private var lastY: Float = -1f

    private val autoHideRunnable = Runnable { hideInternal() }

    fun syncFromVault(context: Context) {
        enabled = SecureVault.isCursorOverlayEnabled(context)
        batchFastMode = SecureVault.isCursorFastMode(context)
        if (!enabled) hideNow()
    }

    // =========================================================================
    // Pure JVM Coordinate & Path Math Helpers (unit-tested in SkydiveSafetyTest)
    // =========================================================================

    internal fun cubicEaseOut(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        val inv = 1f - u
        return 1f - inv * inv * inv
    }

    internal fun interpolatePoint(start: Point2F, end: Point2F, rawFraction: Float): Point2F {
        val e = cubicEaseOut(rawFraction)
        return Point2F(
            x = start.x + (end.x - start.x) * e,
            y = start.y + (end.y - start.y) * e
        )
    }

    internal fun clampToScreen(x: Float, y: Float, screenW: Int, screenH: Int, marginPx: Float = 8f): Point2F {
        if (screenW <= 0 || screenH <= 0) return Point2F(0f, 0f)
        val safeX = if (x.isNaN() || x.isInfinite()) screenW / 2f else x
        val safeY = if (y.isNaN() || y.isInfinite()) screenH / 2f else y
        val maxX = (screenW - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenH - marginPx).coerceAtLeast(marginPx)
        return Point2F(safeX.coerceIn(marginPx, maxX), safeY.coerceIn(marginPx, maxY))
    }

    internal fun applyWindowOriginOffset(screenX: Float, screenY: Float, winOriginX: Int, winOriginY: Int): Point2F =
        Point2F(screenX - winOriginX, screenY - winOriginY)

    internal fun resolveGlideDurationMs(distancePx: Float, fastMode: Boolean, reducedMotion: Boolean = false): Long {
        if (reducedMotion) return 0L
        if (fastMode) return 120L
        val safeDist = if (distancePx.isNaN() || distancePx.isInfinite()) 0f else distancePx.coerceIn(0f, 1_000f)
        return 240L + ((safeDist / 1_000f) * 40f).toLong()
    }

    internal fun computePillAnchor(
        cursorX: Float,
        cursorY: Float,
        pillW: Float,
        pillH: Float,
        screenW: Int,
        screenH: Int,
        gapPx: Float = 16f,
        marginPx: Float = 10f
    ): Point2F {
        if (screenW <= 0 || screenH <= 0) return Point2F(cursorX, cursorY)
        var px = cursorX + gapPx
        if (px + pillW > screenW - marginPx) {
            px = cursorX - gapPx - pillW
        }
        var py = cursorY + gapPx
        if (py + pillH > screenH - marginPx) {
            py = cursorY - gapPx - pillH
        }
        val maxX = (screenW - pillW - marginPx).coerceAtLeast(marginPx)
        val maxY = (screenH - pillH - marginPx).coerceAtLeast(marginPx)
        return Point2F(px.coerceIn(marginPx, maxX), py.coerceIn(marginPx, maxY))
    }

    internal fun computeScrollDragEndpoints(
        screenW: Int,
        screenH: Int,
        forward: Boolean
    ): Pair<Point2F, Point2F> =
        computeScrollDragEndpoints(screenW / 2f, screenH / 2f, screenH, forward)

    internal fun computeScrollDragEndpoints(
        centerX: Float,
        centerY: Float,
        screenH: Int,
        forward: Boolean
    ): Pair<Point2F, Point2F> = computeScrollDragEndpoints(
        centerX,
        centerY,
        1080,
        screenH,
        if (forward) ActionEngine.ScrollDirection.DOWN else ActionEngine.ScrollDirection.UP
    )

    internal fun computeScrollDragEndpoints(
        centerX: Float,
        centerY: Float,
        screenW: Int,
        screenH: Int,
        direction: ActionEngine.ScrollDirection
    ): Pair<Point2F, Point2F> {
        val w = screenW.coerceAtLeast(200).toFloat()
        val h = screenH.coerceAtLeast(200).toFloat()
        return when (direction) {
            ActionEngine.ScrollDirection.DOWN, ActionEngine.ScrollDirection.UP -> {
                val delta = h * 0.16f
                val minY = h * 0.20f
                val maxY = h * 0.80f
                if (direction == ActionEngine.ScrollDirection.DOWN) {
                    val startY = (centerY + delta).coerceIn(minY, maxY)
                    val endY = (centerY - delta).coerceIn(minY, maxY)
                    Point2F(centerX, startY) to Point2F(centerX, endY)
                } else {
                    val startY = (centerY - delta).coerceIn(minY, maxY)
                    val endY = (centerY + delta).coerceIn(minY, maxY)
                    Point2F(centerX, startY) to Point2F(centerX, endY)
                }
            }
            ActionEngine.ScrollDirection.LEFT, ActionEngine.ScrollDirection.RIGHT -> {
                val delta = w * 0.26f
                val minX = w * 0.18f
                val maxX = w * 0.82f
                val cy = centerY.coerceIn(h * 0.25f, h * 0.75f)
                if (direction == ActionEngine.ScrollDirection.LEFT) {
                    val startX = (centerX + delta).coerceIn(minX, maxX)
                    val endX = (centerX - delta).coerceIn(minX, maxX)
                    Point2F(startX, cy) to Point2F(endX, cy)
                } else {
                    val startX = (centerX - delta).coerceIn(minX, maxX)
                    val endX = (centerX + delta).coerceIn(minX, maxX)
                    Point2F(startX, cy) to Point2F(endX, cy)
                }
            }
        }
    }

    internal fun formatActionLabel(kind: ActionKind, rawLabel: String?): String {
        val clean = rawLabel.orEmpty().replace(Regex("[\\r\\n]+"), " ").trim().take(16)
        return when (kind) {
            ActionKind.TAP -> if (clean.isEmpty()) "نقر" else "نقر: $clean"
            ActionKind.TYPE -> if (clean.isEmpty()) "كتابة..." else "كتابة: $clean"
            ActionKind.SCROLL_DOWN -> "تمرير ↓"
            ActionKind.SCROLL_UP -> "تمرير ↑"
            ActionKind.SCROLL_LEFT -> "سحب ←"
            ActionKind.SCROLL_RIGHT -> "سحب →"
            ActionKind.BACK -> if (clean.isEmpty()) "رجوع ↩" else "رجوع: $clean"
            ActionKind.DONE -> if (clean.isEmpty()) "تم ✓" else "تم: $clean"
        }
    }

    // =========================================================================
    // Public API (Safe to call from worker threads or main thread)
    // =========================================================================

    fun moveToAndTap(
        screenX: Float,
        screenY: Float,
        label: String? = null,
        fast: Boolean = batchFastMode,
        awaitGlide: Boolean = true
    ) {
        if (!enabled) return
        dispatchAnimation(
            kind = ActionKind.TAP,
            targetScreenX = screenX,
            targetScreenY = screenY,
            labelText = formatActionLabel(ActionKind.TAP, label),
            fast = fast,
            awaitGlide = awaitGlide,
            isScroll = false,
            scrollForward = true
        )
    }

    fun moveToAndType(
        screenX: Float,
        screenY: Float,
        label: String? = null,
        fast: Boolean = batchFastMode,
        awaitGlide: Boolean = true
    ) {
        if (!enabled) return
        dispatchAnimation(
            kind = ActionKind.TYPE,
            targetScreenX = screenX,
            targetScreenY = screenY,
            labelText = formatActionLabel(ActionKind.TYPE, label),
            fast = fast,
            awaitGlide = awaitGlide,
            isScroll = false,
            scrollForward = true
        )
    }

    fun animateScroll(
        centerX: Float,
        centerY: Float,
        direction: ActionEngine.ScrollDirection,
        fast: Boolean = batchFastMode,
        awaitDrag: Boolean = false
    ) {
        if (!enabled) return
        val kind = when (direction) {
            ActionEngine.ScrollDirection.DOWN -> ActionKind.SCROLL_DOWN
            ActionEngine.ScrollDirection.UP -> ActionKind.SCROLL_UP
            ActionEngine.ScrollDirection.LEFT -> ActionKind.SCROLL_LEFT
            ActionEngine.ScrollDirection.RIGHT -> ActionKind.SCROLL_RIGHT
        }
        dispatchAnimation(
            kind = kind,
            targetScreenX = centerX,
            targetScreenY = centerY,
            labelText = formatActionLabel(kind, null),
            fast = fast,
            awaitGlide = awaitDrag,
            isScroll = true,
            scrollDirection = direction
        )
    }

    fun animateScroll(
        centerX: Float,
        centerY: Float,
        forward: Boolean,
        fast: Boolean = batchFastMode,
        awaitDrag: Boolean = false
    ) = animateScroll(
        centerX,
        centerY,
        if (forward) ActionEngine.ScrollDirection.DOWN else ActionEngine.ScrollDirection.UP,
        fast,
        awaitDrag
    )

    fun showBackPill(label: String? = null) {
        if (!enabled) return
        val svcCtx = ActionEngine.getServiceContext() ?: return
        val dm = svcCtx.resources.displayMetrics
        val x = if (lastX >= 0f) lastX else dm.widthPixels * 0.20f
        val y = if (lastY >= 0f) lastY else dm.heightPixels * 0.85f
        dispatchAnimation(
            kind = ActionKind.BACK,
            targetScreenX = x,
            targetScreenY = y,
            labelText = formatActionLabel(ActionKind.BACK, label),
            fast = true,
            awaitGlide = false,
            isScroll = false,
            scrollForward = true
        )
    }

    fun flashDone(screenX: Float = lastX, screenY: Float = lastY, label: String? = null) {
        if (!enabled) return
        val svcCtx = ActionEngine.getServiceContext() ?: return
        val dm = svcCtx.resources.displayMetrics
        val tx = if (screenX >= 0f) screenX else dm.widthPixels / 2f
        val ty = if (screenY >= 0f) screenY else dm.heightPixels / 2f
        dispatchAnimation(
            kind = ActionKind.DONE,
            targetScreenX = tx,
            targetScreenY = ty,
            labelText = formatActionLabel(ActionKind.DONE, label),
            fast = true,
            awaitGlide = false,
            isScroll = false,
            scrollForward = true
        )
    }

    /**
     * Briefly toggles the full-screen cursor overlay invisible during AccessibilityService.dispatchGesture
     * so OEMs enforcing FILTER_TOUCHES_WHEN_OBSCURED (e.g., e-commerce apps) never drop synthetic taps.
     */
    fun setTemporarilyHidden(hidden: Boolean) {
        mainHandler.post {
            try {
                overlayView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            } catch (_: Throwable) {
            }
        }
    }

    fun hideNow() {
        val hideSeq = seqCounter.incrementAndGet()
        activeLatch?.countDown()
        activeLatch = null
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.post {
            if (seqCounter.get() == hideSeq) {
                hideInternal()
            }
        }
    }

    private fun dispatchAnimation(
        kind: ActionKind,
        targetScreenX: Float,
        targetScreenY: Float,
        labelText: String,
        fast: Boolean,
        awaitGlide: Boolean,
        isScroll: Boolean,
        scrollForward: Boolean = true,
        scrollDirection: ActionEngine.ScrollDirection = if (scrollForward) ActionEngine.ScrollDirection.DOWN else ActionEngine.ScrollDirection.UP
    ) {
        val svcCtx = ActionEngine.getServiceContext() ?: return
        val mySeq = seqCounter.incrementAndGet()
        val latch = if (awaitGlide && Looper.myLooper() != Looper.getMainLooper()) CountDownLatch(1) else null
        activeLatch?.countDown()
        activeLatch = latch

        mainHandler.post {
            try {
                if (seqCounter.get() != mySeq) {
                    latch?.countDown()
                    return@post
                }
                val view = ensureViewAttached(svcCtx)
                if (view == null) {
                    latch?.countDown()
                    return@post
                }
                val dm = svcCtx.resources.displayMetrics
                val screenW = if (view.width > 0) view.width else dm.widthPixels
                val screenH = if (view.height > 0) view.height else dm.heightPixels
                val winLoc = IntArray(2)
                view.getLocationOnScreen(winLoc)

                val localTargetRaw = applyWindowOriginOffset(targetScreenX, targetScreenY, winLoc[0], winLoc[1])
                val target = clampToScreen(localTargetRaw.x, localTargetRaw.y, screenW, screenH)

                val reduced = try {
                    !ValueAnimator.areAnimatorsEnabled()
                } catch (_: Throwable) {
                    false
                }

                activeAnimator?.cancel()
                mainHandler.removeCallbacks(autoHideRunnable)

                val dragPts = if (isScroll) {
                    computeScrollDragEndpoints(target.x, target.y, screenW, screenH, scrollDirection)
                } else null

                val startPt = if (dragPts != null) {
                    dragPts.first
                } else if (lastX >= 0f && lastY >= 0f) {
                    clampToScreen(lastX, lastY, screenW, screenH)
                } else {
                    Point2F(screenW / 2f, screenH / 2f)
                }

                val endPt = dragPts?.second ?: target

                val dist = hypot((endPt.x - startPt.x).toDouble(), (endPt.y - startPt.y).toDouble()).toFloat()
                val durationMs = resolveGlideDurationMs(dist, fast, reduced)

                view.actionKind = kind
                view.pillText = labelText
                view.showTrail = isScroll
                view.trailStartX = startPt.x
                view.trailStartY = startPt.y
                view.rippleProgress = 0f
                view.typingPhase = 0f

                if (durationMs <= 0L) {
                    lastX = endPt.x
                    lastY = endPt.y
                    view.cursorX = endPt.x
                    view.cursorY = endPt.y
                    view.rippleProgress = if (kind == ActionKind.TAP || kind == ActionKind.DONE) 0.55f else 0f
                    view.typingPhase = 0.5f
                    view.invalidate()
                    latch?.countDown()
                    mainHandler.postDelayed(autoHideRunnable, AUTO_HIDE_IDLE_MS)
                    return@post
                }

                val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = durationMs
                    interpolator = LinearInterpolator()
                    addUpdateListener { a ->
                        if (seqCounter.get() != mySeq) return@addUpdateListener
                        val f = a.animatedValue as Float
                        val p = interpolatePoint(startPt, endPt, f)
                        lastX = p.x
                        lastY = p.y
                        view.cursorX = p.x
                        view.cursorY = p.y
                        if ((kind == ActionKind.TAP || kind == ActionKind.DONE) && f >= 0.70f) {
                            view.rippleProgress = ((f - 0.70f) / 0.30f).coerceIn(0f, 1f)
                        } else if (kind == ActionKind.TYPE) {
                            view.typingPhase = f
                        }
                        view.invalidate()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            if (seqCounter.get() == mySeq) {
                                view.cursorX = endPt.x
                                view.cursorY = endPt.y
                                if (kind == ActionKind.TAP || kind == ActionKind.DONE) view.rippleProgress = 1f
                                view.invalidate()
                                mainHandler.postDelayed(autoHideRunnable, AUTO_HIDE_IDLE_MS)
                            }
                            latch?.countDown()
                        }

                        override fun onAnimationCancel(animation: Animator) {
                            latch?.countDown()
                        }
                    })
                }
                activeAnimator = anim
                anim.start()
            } catch (_: Throwable) {
                latch?.countDown()
                hideInternal()
            }
        }

        if (latch != null) {
            try {
                latch.await(360L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureViewAttached(svcCtx: Context): CursorCanvasView? {
        val existing = overlayView
        if (existing != null && existing.isAttachedToWindow) return existing
        hideInternal()
        return try {
            val wm = svcCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
            val view = CursorCanvasView(svcCtx)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                OverlayCoordinator.applyStandardParams(this, clampAlphaForTouchPassthrough = true)
            }
            OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.AI_CURSOR) { hideNow() }
            wm.addView(view, params)
            wmRef = wm
            overlayView = view
            view
        } catch (_: Throwable) {
            overlayView = null
            wmRef = null
            null
        }
    }

    private fun hideInternal() {
        activeAnimator?.cancel()
        activeAnimator = null
        activeLatch?.countDown()
        activeLatch = null
        mainHandler.removeCallbacks(autoHideRunnable)
        val v = overlayView
        val wm = wmRef
        overlayView = null
        wmRef = null
        if (v != null && wm != null) {
            try {
                wm.removeViewImmediate(v)
            } catch (_: Throwable) {
            }
        }
    }

    private class CursorCanvasView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private fun dp(v: Float): Float = v * density

        var actionKind: ActionKind = ActionKind.TAP
        var cursorX: Float = -100f
        var cursorY: Float = -100f
        var rippleProgress: Float = 0f
        var typingPhase: Float = 0f
        var showTrail: Boolean = false
        var trailStartX: Float = 0f
        var trailStartY: Float = 0f
        var pillText: String = ""

        private val colorCyan = Color.parseColor("#38BDF8")
        private val colorEmerald = Color.parseColor("#22C55E")
        private val colorStrokeCyan = Color.parseColor("#8038BDF8")
        private val colorStrokeEmerald = Color.parseColor("#9922C55E")

        private val arrowPath = Path().apply {
            moveTo(0f, 0f)
            lineTo(0f, dp(22f))
            lineTo(dp(6f), dp(17f))
            lineTo(dp(11f), dp(24f))
            lineTo(dp(14.5f), dp(22f))
            lineTo(dp(10f), dp(15f))
            lineTo(dp(17f), dp(14.5f))
            close()
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(6f)
            color = Color.parseColor("#4038BDF8")
            strokeJoin = Paint.Join.ROUND
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
            color = Color.parseColor("#0B0F17")
            strokeJoin = Paint.Join.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorCyan
        }
        private val tipDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#F8FAFC")
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = colorCyan
        }
        private val typingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorCyan
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(4f)
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor("#8838BDF8")
        }
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#E6141B29")
        }
        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
            color = colorStrokeCyan
        }
        private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8FAFC")
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, context.resources.displayMetrics)
            textAlign = Paint.Align.CENTER
        }
        private val pillRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (cursorX < 0f || cursorY < 0f) return

            val isDone = actionKind == ActionKind.DONE

            // 1. Scroll drag trail
            if (showTrail) {
                canvas.drawLine(trailStartX, trailStartY, cursorX, cursorY, trailPaint)
            }

            // 2. Expanding ripple ring on tap or DONE confirmation
            if (rippleProgress > 0.01f && rippleProgress < 1f) {
                val r = dp(6f) + dp(24f) * rippleProgress
                ripplePaint.color = if (isDone) colorEmerald else colorCyan
                ripplePaint.alpha = ((1f - rippleProgress) * 225f).toInt().coerceIn(0, 255)
                ripplePaint.strokeWidth = dp(2.4f - 1.2f * rippleProgress)
                canvas.drawCircle(cursorX, cursorY, r, ripplePaint)
            }

            // 2b. 3 pulsing typing indicator dots for ActionKind.TYPE
            if (actionKind == ActionKind.TYPE) {
                val baseDotY = cursorY - dp(10f)
                val gap = dp(7f)
                for (i in 0 until 3) {
                    val pulse = (sin((typingPhase * 2.0 * PI + i * 1.1)).toFloat() * 0.5f + 0.5f)
                    typingDotPaint.alpha = (110 + (pulse * 145f).toInt()).coerceIn(90, 255)
                    canvas.drawCircle(cursorX + (i - 1) * gap, baseDotY - dp(2.5f) * pulse, dp(2.4f), typingDotPaint)
                }
            }

            // 3. Glowing cursor arrow anchored at tip (cursorX, cursorY)
            fillPaint.color = if (isDone) colorEmerald else colorCyan
            canvas.save()
            canvas.translate(cursorX, cursorY)
            canvas.drawPath(arrowPath, glowPaint)
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, borderPaint)
            canvas.drawCircle(dp(2f), dp(2f), dp(1.8f), tipDotPaint)
            canvas.restore()

            // 4. Edge-aware floating action micro-pill
            if (pillText.isNotEmpty()) {
                val textW = pillTextPaint.measureText(pillText)
                val pillW = textW + dp(20f)
                val pillH = dp(26f)
                val anchor = computePillAnchor(
                    cursorX = cursorX,
                    cursorY = cursorY,
                    pillW = pillW,
                    pillH = pillH,
                    screenW = width,
                    screenH = height,
                    gapPx = dp(18f),
                    marginPx = dp(10f)
                )
                pillRect.set(anchor.x, anchor.y, anchor.x + pillW, anchor.y + pillH)
                pillStrokePaint.color = if (isDone) colorStrokeEmerald else colorStrokeCyan
                val corner = pillH / 2f
                canvas.drawRoundRect(pillRect, corner, corner, pillBgPaint)
                canvas.drawRoundRect(pillRect, corner, corner, pillStrokePaint)
                val textY = pillRect.centerY() - (pillTextPaint.descent() + pillTextPaint.ascent()) / 2f
                canvas.drawText(pillText, pillRect.centerX(), textY, pillTextPaint)
            }
        }
    }
}
