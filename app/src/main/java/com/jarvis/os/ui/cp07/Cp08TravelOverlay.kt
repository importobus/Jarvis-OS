package com.jarvis.os.ui.cp07

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import com.jarvis.os.JarvisDynamicIslandOverlay
import com.jarvis.os.OrganismStateBus
import com.jarvis.os.OverlayCoordinator
import com.jarvis.os.R
import kotlin.math.roundToInt

/**
 * One transient, trusted, non-interactive window. The original CP07 renderer mirrors the
 * destination's visual state; it never owns a runtime task or a Gemini session. Using a
 * trusted accessibility overlay avoids Android's untrusted-touch obscuration restrictions.
 * No overlay permission is requested: without the existing service, callers use their local path.
 */
object Cp08TravelOverlay {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var active: Session? = null

    private class Session(
        val destination: Cp07LiquidCoreView, val host: AccessibilityService,
        val source: CoreScreenAnchor, val target: CoreScreenAnchor,
        val epoch: Long, val path: Cp08TransitionPath
    ) {
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val wm = host.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
        val root = FrameLayout(host).apply {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isClickable = false
            isFocusable = false
        }
        val core = Cp07LiquidCoreView(host).apply {
            alpha = 0f
            bindRuntimeTasks(false)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val originalAlpha = destination.alpha
        var frame = path.sample(0, true, epoch)!!
        var animator: ValueAnimator? = null
        var closed = false
        val onSafetyChange: (OrganismStateBus.State) -> Unit = {
            handler.post { if (active === this && !valid()) finish(this, "safety") }
        }
        val timeout = Runnable { if (active === this) finish(this, "window timeout") }

        fun valid(): Boolean = !closed && destination.canTravel(epoch) &&
            JarvisDynamicIslandOverlay.continuityTravelHost(destination.context) === host

        fun place(next: Cp08TransitionPath.Frame) {
            frame = next
            val pos = IntArray(2)
            root.getLocationOnScreen(pos)
            core.translationX = next.anchor.centerX - pos[0] - core.width * .5f
            core.translationY = next.anchor.centerY - pos[1] - core.height * .5f
            core.scaleX = next.anchor.width / core.width.coerceAtLeast(1)
            core.scaleY = next.anchor.height / core.height.coerceAtLeast(1)
        }
    }

    fun frameFor(view: Cp07LiquidCoreView): Cp08TransitionPath.Frame? =
        active?.takeIf { it.destination === view && !it.closed }?.frame

    fun start(destination: Cp07LiquidCoreView, source: CoreScreenAnchor, target: CoreScreenAnchor,
              epoch: Long, vx: Float, vy: Float): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val host = JarvisDynamicIslandOverlay.continuityTravelHost(destination.context) ?: return false
        if (!destination.canTravel(epoch)) return false
        cancelAll("superseded")
        val session = runCatching {
            Session(destination, host, source, target, epoch, Cp08TransitionPath(source,target,vx,vy,epoch=epoch))
        }.getOrNull() ?: return false
        active = session
        return try {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.LEFT
                setTitle("JARVIS CP08 visual transit")
                OverlayCoordinator.applyStandardParams(this, clampAlphaForTouchPassthrough = false)
            }
            session.root.addView(session.core, FrameLayout.LayoutParams(
                target.width.roundToInt().coerceAtLeast(1), target.height.roundToInt().coerceAtLeast(1),
                Gravity.TOP or Gravity.LEFT))
            session.core.onFirstRenderedFrame = { begin(session) }
            // Do not flash the endpoint before EGL is warm. Timeout always reveals the destination.
            destination.alpha = 0f
            session.wm.addView(session.root, params)
            session.core.initialize(R.raw.cp07_vert, R.raw.cp07_frag)
            check(session.core.coreRenderer.mirrorFrom(destination.coreRenderer))
            session.core.updatePowerTier(destination.transitFpsTier())
            session.core.onResume()
            OrganismStateBus.addListener(session.onSafetyChange)
            // Bound the lifetime even if EGL cannot create a context or the texture never swaps.
            handler.postDelayed(session.timeout, 500L)
            true
        } catch (_: Throwable) {
            finish(session, "window unavailable")
            false
        }
    }

    private fun begin(s: Session) {
        if (s.animator != null || s.closed) return
        if (active !== s || !s.valid() || s.core.width <= 0 || s.core.height <= 0) {
            finish(s, "invalid before first frame")
            return
        }
        handler.removeCallbacks(s.timeout)
        s.place(s.frame)
        s.core.alpha = 1f
        s.destination.alpha = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = LinearInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (active === s && !s.closed) finish(s, "animation ended")
                }
            })
            addUpdateListener {
                if (active !== s || !s.valid()) {
                    finish(s, "interrupted")
                    return@addUpdateListener
                }
                // If the island changes geometry during travel, keep its real layout authoritative.
                val target = s.destination.baseScreenAnchor()
                if (target == null || kotlin.math.abs(target.centerX-s.target.centerX) > 12f ||
                    kotlin.math.abs(target.centerY-s.target.centerY) > 12f ||
                    kotlin.math.abs(target.width-s.target.width) > 12f ||
                    kotlin.math.abs(target.height-s.target.height) > 12f) {
                    finish(s, "destination moved")
                    return@addUpdateListener
                }
                val next = s.path.sample(it.currentPlayTime, true, SharedCoreContinuity.safetyEpoch())
                if (next == null) { finish(s, "epoch revoked"); return@addUpdateListener }
                s.place(next)
                if (!s.core.coreRenderer.mirrorFrom(s.destination.coreRenderer)) {
                    finish(s, "mirror revoked")
                    return@addUpdateListener
                }
                // The actual TextureView pacer owns GPU cadence; do not bypass 24 FPS power mode.
                s.core.updatePowerTier(s.destination.transitFpsTier())
                if (next.finished) finish(s, "completed")
            }
        }
        s.animator = animator
        handler.postDelayed(s.timeout, 900L)
        animator.start()
    }

    fun cancelFor(view: Cp07LiquidCoreView, reason: String) {
        val session = active?.takeIf { it.destination === view } ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { if (active === session) finish(session, reason) }
        } else finish(session, reason)
    }

    fun cancelAll(reason: String) {
        val session = active ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { if (active === session) finish(session, reason) }
            return
        }
        finish(session, reason)
    }

    private fun finish(s: Session, reason: String) {
        if (s.closed) return
        s.closed = true
        if (active === s) active = null
        handler.removeCallbacks(s.timeout)
        OrganismStateBus.removeListener(s.onSafetyChange)
        s.animator?.cancel()
        s.core.onFirstRenderedFrame = null
        // Never leave the real view invisible, even after overlay revocation or EGL failure.
        s.destination.alpha = s.originalAlpha
        try {
            s.core.release()
        } finally {
            runCatching { s.wm.removeViewImmediate(s.root) }
        }
        Cp08TravelDiagnostics.record(reason, android.os.SystemClock.elapsedRealtime() - s.startedMs, s.core.frameDiagnostics())
    }
}
