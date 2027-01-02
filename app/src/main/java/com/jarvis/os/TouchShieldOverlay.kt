package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView

/**
 * Slim floating Obsidian capsule Touch Shield during Accessibility automation.
 * Positioned just below the status bar so it NEVER obscures WhatsApp's search bar.
 * Tapping the capsule itself ALWAYS stops automation immediately.
 */
object TouchShieldOverlay {
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var bannerView: TextView? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var lastAppCtx: Context? = null
    @Volatile private var onHumanInterrupt: (() -> Unit)? = null
    @Volatile private var ignoreOutsideUntilMs: Long = 0L
    @Volatile private var outsideTouchStops: Boolean = false

    fun isShowing(): Boolean = bannerView != null

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).toInt()

    private fun statusBarHeightPx(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(context, 28f)
    }

    private fun capsuleBg(context: Context, rescue: Boolean): GradientDrawable {
        val fill = if (rescue) Color.parseColor("#E678350F") else Color.parseColor("#D90F172A")
        val stroke = if (rescue) Color.parseColor("#F59E0B") else Color.parseColor("#2E3E5C")
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 999f).toFloat()
            setColor(fill)
            setStroke(dp(context, 1f).coerceAtLeast(1), stroke)
        }
    }

    fun show(
        context: Context,
        statusText: String,
        stopOnOutsideTouch: Boolean = false,
        onInterrupt: () -> Unit
    ) {
        onHumanInterrupt = onInterrupt
        outsideTouchStops = stopOnOutsideTouch
        val isA11yCtx = context is AccessibilityService
        val appCtx = context.applicationContext
        val overlayCtx = if (isA11yCtx) context else appCtx
        lastAppCtx = appCtx
        val canDrawAppOverlay = Settings.canDrawOverlays(appCtx)
        if (!isA11yCtx && !canDrawAppOverlay) return

        mainHandler.post {
            try {
                val existing = bannerView
                if (existing != null && existing.isAttachedToWindow) {
                    existing.text = statusText
                    existing.isSingleLine = true
                    existing.maxLines = 1
                    existing.setTextColor(Color.parseColor("#38BDF8"))
                    existing.background = capsuleBg(appCtx, rescue = false)
                    return@post
                }
                if (existing != null) {
                    bannerView = null
                }
                val wm = overlayCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                val tv = TextView(overlayCtx).apply {
                    text = statusText
                    setTextColor(Color.parseColor("#38BDF8"))
                    background = capsuleBg(appCtx, rescue = false)
                    textSize = 11.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    maxWidth = (appCtx.resources.displayMetrics.widthPixels * 0.88f).toInt()
                    minHeight = dp(appCtx, 36f)
                    setPadding(dp(appCtx, 14f), dp(appCtx, 7f), dp(appCtx, 14f), dp(appCtx, 7f))
                    gravity = Gravity.CENTER
                    setOnTouchListener { _, ev ->
                        if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                            if (outsideTouchStops && System.currentTimeMillis() > ignoreOutsideUntilMs) {
                                onHumanInterrupt?.invoke()
                            }
                            false
                        } else if (ev.action == MotionEvent.ACTION_DOWN) {
                            true
                        } else if (ev.action == MotionEvent.ACTION_UP) {
                            onHumanInterrupt?.invoke()
                            true
                        } else {
                            false
                        }
                    }
                }
                val type = if (isA11yCtx && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }
                val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                val finalFlags = if (stopOnOutsideTouch) {
                    baseFlags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                } else {
                    baseFlags
                }
                val lp = OverlayCoordinator.applyStandardParams(
                    WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        finalFlags,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        y = statusBarHeightPx(appCtx) + dp(appCtx, 4f)
                    },
                    clampAlphaForTouchPassthrough = false
                )
                OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.TOUCH_SHIELD) { hideAny() }
                ignoreOutsideUntilMs = System.currentTimeMillis() + 1_200L
                wm.addView(tv, lp)
                wmRef = wm
                bannerView = tv
            } catch (_: Throwable) {
            }
        }
    }

    fun setStopOnOutsideTouch(enabled: Boolean) {
        outsideTouchStops = enabled
    }

    /**
     * Temporarily makes the top capsule touch-transparent (FLAG_NOT_TOUCHABLE) while
     * JARVIS dispatches a synthetic tap gesture, preventing TouchShieldOverlay from
     * intercepting taps on Alibaba/Temu/Shein top search bars.
     */
    fun setTemporarilyPassThrough(passThrough: Boolean) {
        mainHandler.post {
            val v = bannerView ?: return@post
            val wm = wmRef ?: return@post
            try {
                val lp = v.layoutParams as? WindowManager.LayoutParams ?: return@post
                lp.flags = if (passThrough) {
                    lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                } else {
                    lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                }
                v.alpha = if (passThrough) 0.28f else 1.0f
                wm.updateViewLayout(v, lp)
            } catch (_: Throwable) {
            }
        }
    }

    fun update(statusText: String) {
        mainHandler.post {
            bannerView?.apply {
                text = statusText
                setTextColor(Color.parseColor("#38BDF8"))
                lastAppCtx?.let { background = capsuleBg(it, rescue = false) }
            }
        }
    }

    fun setRescueMode(enabled: Boolean, bannerText: String) {
        if (enabled) outsideTouchStops = false
        mainHandler.post {
            bannerView?.apply {
                text = bannerText
                if (enabled) {
                    setTextColor(Color.parseColor("#FDE047"))
                    lastAppCtx?.let { background = capsuleBg(it, rescue = true) }
                } else {
                    setTextColor(Color.parseColor("#38BDF8"))
                    lastAppCtx?.let { background = capsuleBg(it, rescue = false) }
                }
            }
        }
    }

    fun suppressOutsideTouchBriefly(ms: Long = 1_500L) {
        ignoreOutsideUntilMs = System.currentTimeMillis() + ms
    }

    fun hide(context: Context) {
        val appCtx = context.applicationContext
        mainHandler.post {
            val tv = bannerView ?: return@post
            bannerView = null
            onHumanInterrupt = null
            outsideTouchStops = false
            val wm = wmRef ?: (appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            wmRef = null
            try {
                wm?.removeViewImmediate(tv)
            } catch (_: Throwable) {
            }
        }
    }

    fun hideAny() {
        val ctx = lastAppCtx
        if (ctx != null) {
            hide(ctx)
            return
        }
        mainHandler.post {
            val tv = bannerView ?: return@post
            val wm = wmRef
            bannerView = null
            wmRef = null
            onHumanInterrupt = null
            outsideTouchStops = false
            try {
                wm?.removeViewImmediate(tv)
            } catch (_: Throwable) {
            }
        }
    }
}
