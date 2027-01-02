package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Floating Skydive & Gemini Live Co-Pilot status pill (TYPE_ACCESSIBILITY_OVERLAY).
 * Requires AccessibilityService context on Android 15 (passed via ActionEngine.getServiceContext()).
 * Uses split status text + dedicated Stop button to prevent accidental stops,
 * and automatically offsets below TouchShieldOverlay when both are active.
 */
object SkydiveOverlayPill {
    enum class PillTone(val borderHex: String) {
        ACTING("#38BDF8"),
        WAITING("#818CF8"),
        SUCCESS("#22C55E"),
        ERROR("#EF4444"),
        LIVE("#EF4444")
    }

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var pillView: LinearLayout? = null
    @Volatile private var statusTv: TextView? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var pillBg: GradientDrawable? = null
    private val stopTriggered = AtomicBoolean(false)

    fun isShowing(): Boolean = pillView != null

    private fun statusBarHeightPx(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(context, 32)
    }

    fun show(
        context: Context,
        text: String,
        tone: PillTone = PillTone.ACTING,
        onStopClick: () -> Unit
    ) {
        mainHandler.post {
            try {
                hideInternal()
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                wmRef = wm

                val bg = GradientDrawable().apply {
                    setColor(Color.parseColor("#F01B2436"))
                    cornerRadius = dp(context, 24).toFloat()
                    setStroke(dp(context, 1).coerceAtLeast(1), Color.parseColor(tone.borderHex))
                }
                pillBg = bg

                val container = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(context, 12), dp(context, 6), dp(context, 8), dp(context, 6))
                    background = bg
                    elevation = dp(context, 6).toFloat()
                }

                val tv = TextView(context).apply {
                    this.text = text
                    setTextColor(Color.parseColor("#F8FAFC"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 2
                    maxWidth = (context.resources.displayMetrics.widthPixels * 0.62f).toInt()
                    setPadding(dp(context, 4), dp(context, 2), dp(context, 8), dp(context, 2))
                }

                val stopBtn = TextView(context).apply {
                    this.text = "إيقاف ✕"
                    setTextColor(Color.parseColor("#FCA5A5"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#33EF4444"))
                        cornerRadius = dp(context, 16).toFloat()
                    }
                    setOnClickListener { if (stopTriggered.compareAndSet(false, true)) onStopClick() }
                }

                container.addView(tv)
                container.addView(stopBtn)

                stopTriggered.set(false)
                val type = if (context is AccessibilityService) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else if (Settings.canDrawOverlays(context)) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else return@post
                val params = OverlayCoordinator.applyStandardParams(
                    WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        y = dp(context, 72)
                    },
                    clampAlphaForTouchPassthrough = false
                )
                OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.SKYDIVE_PILL) { hide() }
                wm.addView(container, params)
                pillView = container
                statusTv = tv
            } catch (_: Throwable) {
                pillView = null
                statusTv = null
                pillBg = null
            }
        }
    }

    fun update(text: String, tone: PillTone = PillTone.ACTING) {
        mainHandler.post {
            try {
                statusTv?.text = text
                val v = pillView
                pillBg?.setStroke(
                    if (v != null) dp(v.context, 1).coerceAtLeast(1) else 2,
                    Color.parseColor(tone.borderHex)
                )
            } catch (_: Throwable) {
            }
        }
    }

    fun hide(service: AccessibilityService? = null) {
        mainHandler.post {
            hideInternal()
        }
    }

    private fun hideInternal() {
        val v = pillView
        val wm = wmRef
        pillView = null
        statusTv = null
        pillBg = null
        if (v != null && wm != null) {
            try {
                wm.removeViewImmediate(v)
            } catch (_: Throwable) {
                try {
                    wm.removeView(v)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
