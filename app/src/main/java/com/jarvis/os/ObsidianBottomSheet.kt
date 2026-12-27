package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Obsidian Dark Design System v3.0 Bottom Sheet Container.
 * - 24dp top radius, #1E293B surface, 1dp #2E3E5C rim
 * - Drag handle, WindowInsetsCompat IME padding, optional FLAG_SECURE
 * - >=48dp touch targets, zero blur, built-in 5-state container helper
 */
object ObsidianBottomSheet {

    enum class SheetState {
        LOADING, EMPTY, CONTENT, ERROR, OFFLINE
    }

    class Handle(
        val dialog: BottomSheetDialog,
        val root: LinearLayout,
        val headerRow: LinearLayout,
        val stateHost: FrameLayout,
        val contentScroll: ScrollView,
        val contentContainer: LinearLayout,
        val footerContainer: LinearLayout
    ) {
        fun showState(
            activity: Activity,
            state: SheetState,
            message: String = "",
            actionLabel: String? = null,
            onAction: (() -> Unit)? = null
        ) {
            stateHost.removeAllViews()
            if (state == SheetState.CONTENT) {
                stateHost.visibility = View.GONE
                contentScroll.visibility = View.VISIBLE
                return
            }
            contentScroll.visibility = View.GONE
            stateHost.visibility = View.VISIBLE

            val accentHex = when (state) {
                SheetState.LOADING -> ObsidianSheetFactory.ACCENT_PRIMARY
                SheetState.EMPTY -> ObsidianSheetFactory.INK_SECONDARY
                SheetState.ERROR -> ObsidianSheetFactory.ACCENT_ERROR
                SheetState.OFFLINE -> ObsidianSheetFactory.ACCENT_WARNING
                SheetState.CONTENT -> ObsidianSheetFactory.ACCENT_PRIMARY
            }
            val defaultMsg = when (state) {
                SheetState.LOADING -> "جاري التحميل..."
                SheetState.EMPTY -> "لا توجد بيانات لعرضها حالياً."
                SheetState.ERROR -> "حدث خطأ غير متوقع."
                SheetState.OFFLINE -> "الوضع المحلي نشط — لا يوجد اتصال بالإنترنت."
                SheetState.CONTENT -> ""
            }
            val box = ObsidianSheetFactory.card(
                activity,
                fillHex = ObsidianSheetFactory.SURFACE_2,
                strokeHex = ObsidianSheetFactory.BORDER_HAIRLINE,
                paddingDp = 24,
                bottomMarginDp = 8
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            box.addView(TextView(activity).apply {
                text = message.ifBlank { defaultMsg }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(Color.parseColor(accentHex))
                gravity = Gravity.CENTER
                letterSpacing = 0f
                setLineSpacing(0f, 1.5f)
            })
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                val btn = ObsidianSheetFactory.secondaryButton(activity, actionLabel, onClick = onAction).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ObsidianSheetFactory.dp(activity, 12) }
                }
                box.addView(btn)
            }
            stateHost.addView(box)
        }
    }

    fun show(
        activity: Activity,
        title: String,
        subtitle: String? = null,
        secure: Boolean = false,
        contentBuilder: (Handle) -> Unit
    ): Handle {
        val dialog = BottomSheetDialog(activity, R.style.Theme_JarvisOS_BottomSheet)
        if (secure) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.window?.setDimAmount(0.64f)

        val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(ObsidianSheetFactory.SURFACE_3))
                cornerRadii = floatArrayOf(
                    d(24).toFloat(), d(24).toFloat(),
                    d(24).toFloat(), d(24).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setStroke(d(1).coerceAtLeast(1), Color.parseColor(ObsidianSheetFactory.BORDER_RIM))
            }
            setPadding(d(16), d(8), d(16), d(16))
        }

        // Drag handle (40x4dp pill)
        val handleBar = View(activity).apply {
            background = ObsidianSheetFactory.roundedBg(
                activity,
                fillHex = ObsidianSheetFactory.BORDER_STRONG,
                strokeHex = ObsidianSheetFactory.BORDER_STRONG,
                radiusDp = 999,
                strokeDp = 0
            )
            layoutParams = LinearLayout.LayoutParams(d(40), d(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = d(4)
                bottomMargin = d(12)
            }
        }
        root.addView(handleBar)

        // Header row with title/subtitle and >=48dp close button
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, 0, 0, d(12))
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
            letterSpacing = 0f
        })
        if (!subtitle.isNullOrBlank()) {
            titleCol.addView(TextView(activity).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                letterSpacing = 0f
                setPadding(0, d(2), 0, 0)
            })
        }
        val btnClose = TextView(activity).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
            gravity = Gravity.CENTER
            minimumWidth = d(48)
            minimumHeight = d(48)
            contentDescription = "إغلاق"
            isClickable = true
            isFocusable = true
            JarvisMotion.applyJarvisPressFeedback(this)
            setOnClickListener { dialog.dismiss() }
        }
        headerRow.addView(titleCol)
        headerRow.addView(btnClose)
        root.addView(headerRow)

        val stateHost = FrameLayout(activity).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(stateHost)

        val contentContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val contentScroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(contentContainer)
        }
        root.addView(contentScroll)

        val footerContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, d(8), 0, 0)
        }
        root.addView(footerContainer)

        // Apply WindowInsetsCompat for IME & navigation bar
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val bottomPad = maxOf(imeBottom, navBottom) + d(16)
            v.setPadding(d(16), d(8), d(16), bottomPad)
            insets
        }

        val handle = Handle(dialog, root, headerRow, stateHost, contentScroll, contentContainer, footerContainer)
        contentBuilder(handle)

        dialog.setContentView(root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnShowListener {
            ViewCompat.requestApplyInsets(root)
            JarvisMotion.springSheetOpen(root)
        }
        dialog.show()
        return handle
    }
}
