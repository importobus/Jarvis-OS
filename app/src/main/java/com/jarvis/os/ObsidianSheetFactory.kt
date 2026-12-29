package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Shared programmatic view builders for Obsidian Dark Design System v3.0 sheets.
 * Zero blur, 8dp grid, 4 radii (24/16/12/999dp), WCAG AA/AAA inks, >=48dp touch targets.
 */
object ObsidianSheetFactory {
    const val SURFACE_0 = "#111217"
    const val SURFACE_1 = "#1B1D25"
    const val SURFACE_2 = "#222530"
    const val SURFACE_3 = "#2A2D3A"
    const val SURFACE_4 = "#343849"

    const val BORDER_HAIRLINE = "#14FFFFFF"
    const val BORDER_RIM = "#24FFFFFF"
    const val BORDER_STRONG = "#33FFFFFF"

    const val INK_PRIMARY = "#F7F7F9"
    const val INK_SECONDARY = "#B4B7C4"
    const val INK_MUTED = "#7C8091"
    const val INK_ON_ACCENT = "#111217"

    const val ACCENT_PRIMARY = "#38BDF8"
    const val ACCENT_AI = "#818CF8"
    const val ACCENT_SUCCESS = "#22C55E"
    const val ACCENT_WARNING = "#F59E0B"
    const val ACCENT_ERROR = "#EF4444"
    const val ACCENT_DANGER = "#FB7185"

    const val TINT_SUCCESS = "#1A22C55E"
    const val TINT_WARNING = "#1AF59E0B"
    const val TINT_DANGER = "#1AFB7185"
    const val TINT_ACCENT = "#1A38BDF8"

    fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    fun roundedBg(
        activity: Activity,
        fillHex: String = SURFACE_2,
        strokeHex: String = BORDER_HAIRLINE,
        radiusDp: Int = 16,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        cornerRadius = dp(activity, radiusDp).toFloat()
        if (strokeDp > 0) {
            setStroke(dp(activity, strokeDp).coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    fun card(
        activity: Activity,
        fillHex: String = SURFACE_2,
        strokeHex: String = BORDER_HAIRLINE,
        paddingDp: Int = 16,
        bottomMarginDp: Int = 12
    ): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = roundedBg(activity, fillHex, strokeHex, radiusDp = 16)
        val pad = dp(activity, paddingDp)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, bottomMarginDp) }
    }

    fun pill(
        activity: Activity,
        label: String,
        textColorHex: String = ACCENT_PRIMARY,
        fillHex: String = TINT_ACCENT,
        strokeHex: String = BORDER_HAIRLINE
    ): TextView = TextView(activity).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(Color.parseColor(textColorHex))
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6))
        background = roundedBg(activity, fillHex, strokeHex, radiusDp = 999)
    }

    fun row(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        trailing: View? = null,
        onClick: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        minimumHeight = dp(activity, 48)
        setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8))
        background = roundedBg(activity, SURFACE_2, BORDER_HAIRLINE, radiusDp = 12)
        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(activity).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor(INK_PRIMARY))
            letterSpacing = 0f
        })
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(activity).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor(INK_SECONDARY))
                letterSpacing = 0f
                setPadding(0, dp(activity, 2), 0, 0)
            })
        }
        addView(textCol)
        if (trailing != null) {
            addView(trailing)
        }
        if (onClick != null) {
            isClickable = true
            isFocusable = true
            JarvisMotion.applyJarvisPressFeedback(this)
            setOnClickListener { onClick() }
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(activity, 8) }
    }

    fun primaryButton(
        activity: Activity,
        label: String,
        onClick: () -> Unit
    ): TextView = TextView(activity).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Color.parseColor(INK_ON_ACCENT))
        gravity = Gravity.CENTER
        letterSpacing = 0f
        minimumHeight = dp(activity, 48)
        setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
        background = roundedBg(activity, ACCENT_PRIMARY, ACCENT_PRIMARY, radiusDp = 12, strokeDp = 0)
        isClickable = true
        isFocusable = true
        JarvisMotion.applyJarvisPressFeedback(this)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun secondaryButton(
        activity: Activity,
        label: String,
        textColorHex: String = INK_PRIMARY,
        fillHex: String = SURFACE_4,
        strokeHex: String = BORDER_RIM,
        onClick: () -> Unit
    ): TextView = TextView(activity).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Color.parseColor(textColorHex))
        gravity = Gravity.CENTER
        letterSpacing = 0f
        minimumHeight = dp(activity, 48)
        setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
        background = roundedBg(activity, fillHex, strokeHex, radiusDp = 12)
        isClickable = true
        isFocusable = true
        JarvisMotion.applyJarvisPressFeedback(this)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
