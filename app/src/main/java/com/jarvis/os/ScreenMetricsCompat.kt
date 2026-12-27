package com.jarvis.os

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * API-safe full physical screen bounds and coordinate conversion helpers.
 * Uses WindowManager.maximumWindowMetrics on API 30+, Display.getRealSize on API 26-29,
 * and falls back to resources.displayMetrics.
 */
object ScreenMetricsCompat {

    fun realBounds(context: Context): Rect {
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val b = wm.maximumWindowMetrics.bounds
                    if (b.width() > 0 && b.height() > 0) {
                        return Rect(b)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val display = wm.defaultDisplay
                    if (display != null) {
                        val size = Point()
                        @Suppress("DEPRECATION")
                        display.getRealSize(size)
                        if (size.x > 0 && size.y > 0) {
                            return Rect(0, 0, size.x, size.y)
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Fall through to displayMetrics fallback
        }
        val dm = context.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
    }

    fun realWidth(context: Context): Int = realBounds(context).width().coerceAtLeast(1)

    fun realHeight(context: Context): Int = realBounds(context).height().coerceAtLeast(1)

    /**
     * Converts screen-space coordinates (e.g. MotionEvent.rawX/rawY) into View-local Canvas coordinates.
     */
    fun screenToView(view: View, rawX: Float, rawY: Float): Pair<Float, Float> {
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return (rawX - loc[0]) to (rawY - loc[1])
    }

    /**
     * Converts a 4-element bounds percentage list [left, top, right, bottom] (0..scale)
     * into the center pixel coordinate in full physical screen space.
     */
    fun pctCenterToScreen(
        boundsPct: List<Int>,
        context: Context,
        scale: Float = 100f
    ): Pair<Float, Float>? {
        if (boundsPct.size != 4 || scale <= 0f) return null
        val w = realWidth(context).toFloat()
        val h = realHeight(context).toFloat()
        val cx = (((boundsPct[0] + boundsPct[2]) / 2f) / scale).coerceIn(0f, 1f) * w
        val cy = (((boundsPct[1] + boundsPct[3]) / 2f) / scale).coerceIn(0f, 1f) * h
        return cx to cy
    }
}
