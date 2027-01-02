package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CalibrationMode { DEFINE, RESTRICT }

/**
 * Programmatic TYPE_APPLICATION_OVERLAY for:
 * - DEFINE (Projector-style tap calibration)
 * - RESTRICT (Red-circle approval zone — extracts real UI element inside the drawn circle)
 * Zero XML edits, Obsidian Dark (#0B0F17 / #161E2E / #38BDF8 cyan / #EF4444 red).
 */
object VisualCalibrationOverlay {

    private val BG_OBSIDIAN = Color.parseColor("#0B0F17")
    private val CARD_OBSIDIAN = Color.parseColor("#F5141B29")
    private val ACCENT_CYAN = Color.parseColor("#38BDF8")
    private val ACCENT_RED = Color.parseColor("#EF4444")
    private val TEXT_PRIMARY = Color.parseColor("#F8FAFC")
    private val TEXT_SECONDARY = Color.parseColor("#94A3B8")
    private val CHIP_BG = Color.parseColor("#1E293B")

    private val QUICK_INTENT_CHIPS = listOf("بحث", "محادثات", "قصتي", "رجوع", "إرسال")

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var active = false
    @Volatile private var currentView: View? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var currentMode: CalibrationMode = CalibrationMode.DEFINE
    @Volatile private var hintIntent: String = ""

    private data class InspectedNode(
        val packageName: String,
        val viewId: String,
        val contentDesc: String,
        val text: String,
        val boundsPct: List<Int>,
        val screenBounds: Rect
    )

    fun isActive(): Boolean = active

    fun start(context: Context, mode: CalibrationMode, targetIntentHint: String = "") {
        val appCtx = context.applicationContext
        AppCalibrationStore.init(appCtx)
        if (context !is AccessibilityService && !Settings.canDrawOverlays(appCtx)) {
            return
        }
        mainHandler.post {
            stopInternal()
            currentMode = mode
            hintIntent = targetIntentHint.trim()
            active = true

            val wm = (if (context is AccessibilityService) context else appCtx)
                .getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
                active = false
                return@post
            }
            wmRef = wm

            val overlayCtx = if (context is AccessibilityService) context else appCtx
            val canvasView = CalibrationCanvasView(
                context = overlayCtx,
                mode = mode,
                onTapPoint = { x, y -> handleDefineTap(overlayCtx, x, y) },
                onCircleBounds = { rect -> handleRestrictCircle(overlayCtx, rect) },
                onCancel = { stop() }
            )

            val params = fullScreenOverlayParams(overlayCtx, focusable = false)
            try {
                wm.addView(canvasView, params)
                currentView = canvasView
                JarvisDynamicIslandOverlay.show(
                    overlayCtx,
                    IslandState.CALIBRATION_MODE,
                    title = if (mode == CalibrationMode.DEFINE) "وضع المعايرة" else "منطقة محظورة",
                    subtitle = if (mode == CalibrationMode.DEFINE) "اضغط على العنصر المطلوب" else "ارسم دائرة حول العنصر"
                )
            } catch (_: Throwable) {
                stopInternal()
            }
        }
    }

    fun stop() {
        mainHandler.post {
            stopInternal()
            if (OverlayCoordinator.releaseIslandOwner("VISUAL_CALIBRATION")) {
                JarvisDynamicIslandOverlay.hide()
            }
        }
    }

    private fun stopInternal() {
        active = false
        removeCurrentView()
    }

    private fun removeCurrentView() {
        val v = currentView
        val wm = wmRef
        currentView = null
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

    // --- DEFINE (Projector-style tap calibration) ---

    private fun handleDefineTap(context: Context, xPx: Float, yPx: Float) {
        // Temporarily hide overlay so Accessibility inspects the underlying app window cleanly
        currentView?.visibility = View.GONE
        mainHandler.postDelayed({
            if (!active) return@postDelayed
            val inspected = inspectNodeAtPoint(context, xPx, yPx)
            removeCurrentView()
            if (inspected == null) {
                showToastLikeBanner(context, "لم يتم العثور على عنصر في هذه النقطة — أعد المحاولة.") {
                    start(context, CalibrationMode.DEFINE, hintIntent)
                }
                return@postDelayed
            }
            showSaveDialog(context, CalibrationMode.DEFINE, inspected)
        }, 80L)
    }

    // --- RESTRICT (Red-circle approval zone) ---

    private fun handleRestrictCircle(context: Context, drawnRect: RectF) {
        currentView?.visibility = View.GONE
        mainHandler.postDelayed({
            if (!active) return@postDelayed
            val inspected = inspectNodeInRect(context, drawnRect)
            removeCurrentView()
            if (inspected == null) {
                showToastLikeBanner(context, "تعذر استخراج العنصر داخل الدائرة — ارسم دائرة أوضح.") {
                    start(context, CalibrationMode.RESTRICT, hintIntent)
                }
                return@postDelayed
            }
            showSaveDialog(context, CalibrationMode.RESTRICT, inspected)
        }, 80L)
    }

    // --- Accessibility Tree Inspection ---

    private fun inspectNodeAtPoint(context: Context, xPx: Float, yPx: Float): InspectedNode? {
        val svc = (ActionEngine.getServiceContext() as? AccessibilityService) ?: return null
        val root = try { svc.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val w = ScreenMetricsCompat.realWidth(context)
        val h = ScreenMetricsCompat.realHeight(context)
        val x = xPx.roundToInt()
        val y = yPx.roundToInt()

        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        var bestRect = Rect()

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return
            if (!rect.contains(x, y)) return

            val area = rect.width().toLong() * rect.height().toLong()
            val hasIdentity = !node.viewIdResourceName.isNullOrBlank() ||
                !node.contentDescription.isNullOrBlank() ||
                !node.text.isNullOrBlank() ||
                node.isClickable
            if (hasIdentity && area < bestArea) {
                bestArea = area
                bestNode = node
                bestRect = Rect(rect)
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }

        traverse(root)
        val chosen = bestNode ?: root.also { it.getBoundsInScreen(bestRect) }
        val pkg = chosen.packageName?.toString()
            ?: root.packageName?.toString()
            ?: return null
        return toInspectedNode(pkg, chosen, bestRect, w, h)
    }

    private fun inspectNodeInRect(context: Context, drawn: RectF): InspectedNode? {
        val svc = (ActionEngine.getServiceContext() as? AccessibilityService) ?: return null
        val root = try { svc.rootInActiveWindow } catch (_: Throwable) { null } ?: return null
        val w = ScreenMetricsCompat.realWidth(context)
        val h = ScreenMetricsCompat.realHeight(context)

        val targetRect = Rect(
            drawn.left.roundToInt().coerceIn(0, w),
            drawn.top.roundToInt().coerceIn(0, h),
            drawn.right.roundToInt().coerceIn(0, w),
            drawn.bottom.roundToInt().coerceIn(0, h)
        )
        val drawnArea = max(1, targetRect.width()) * max(1, targetRect.height()).toFloat()

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = -1f
        var bestRect = Rect(targetRect)

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return
            if (!Rect.intersects(rect, targetRect)) return

            val inter = Rect(rect)
            if (inter.intersect(targetRect)) {
                val interArea = inter.width().toFloat() * inter.height().toFloat()
                val nodeArea = max(1, rect.width()) * max(1, rect.height()).toFloat()
                // Prefer high overlap with the drawn circle + tight fit around the element
                val iou = interArea / max(1f, drawnArea + nodeArea - interArea)
                val hasIdBonus = if (!node.viewIdResourceName.isNullOrBlank()) 0.15f else 0f
                val clickableBonus = if (node.isClickable) 0.1f else 0f
                val score = iou + hasIdBonus + clickableBonus
                if (score > bestScore) {
                    bestScore = score
                    bestNode = node
                    bestRect = Rect(rect)
                }
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }

        traverse(root)
        val chosen = bestNode
        val pkg = chosen?.packageName?.toString()
            ?: root.packageName?.toString()
            ?: return null
        return if (chosen != null) {
            toInspectedNode(pkg, chosen, bestRect, w, h)
        } else {
            InspectedNode(
                packageName = pkg,
                viewId = "",
                contentDesc = "",
                text = "",
                boundsPct = listOf(
                    (targetRect.left * 100f / w).roundToInt().coerceIn(0, 100),
                    (targetRect.top * 100f / h).roundToInt().coerceIn(0, 100),
                    (targetRect.right * 100f / w).roundToInt().coerceIn(0, 100),
                    (targetRect.bottom * 100f / h).roundToInt().coerceIn(0, 100)
                ),
                screenBounds = targetRect
            )
        }
    }

    private fun toInspectedNode(
        pkg: String,
        node: AccessibilityNodeInfo,
        rect: Rect,
        screenW: Int,
        screenH: Int
    ): InspectedNode {
        val lPct = (rect.left * 100f / screenW).roundToInt().coerceIn(0, 100)
        val tPct = (rect.top * 100f / screenH).roundToInt().coerceIn(0, 100)
        val rPct = (rect.right * 100f / screenW).roundToInt().coerceIn(0, 100)
        val bPct = (rect.bottom * 100f / screenH).roundToInt().coerceIn(0, 100)
        return InspectedNode(
            packageName = pkg,
            viewId = node.viewIdResourceName?.toString().orEmpty(),
            contentDesc = node.contentDescription?.toString().orEmpty(),
            text = node.text?.toString().orEmpty(),
            boundsPct = listOf(lPct, tPct, rPct, bPct),
            screenBounds = rect
        )
    }

    // --- Floating Save Confirmation Dialog ---

    private fun showSaveDialog(
        context: Context,
        mode: CalibrationMode,
        node: InspectedNode
    ) {
        val wm = wmRef ?: return
        val accent = if (mode == CalibrationMode.DEFINE) ACCENT_CYAN else ACCENT_RED
        val elementSummary = node.text.ifBlank {
            node.contentDesc.ifBlank {
                node.viewId.substringAfter(":id/", node.viewId).ifBlank { "العنصر" }
            }
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
            background = GradientDrawable().apply {
                setColor(CARD_OBSIDIAN)
                cornerRadius = dp(context, 20).toFloat()
                setStroke(dp(context, 1).coerceAtLeast(1), accent)
            }
            elevation = dp(context, 12).toFloat()
        }

        val titleTv = TextView(context).apply {
            text = if (mode == CalibrationMode.DEFINE) {
                "حفظ هدف المعايرة"
            } else {
                "حفظ [$elementSummary] كمنطقة محظورة تحتاج موافقتك دائماً؟"
            }
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, 0, 0, dp(context, 6))
        }
        root.addView(titleTv)

        val metaTv = TextView(context).apply {
            val shortId = node.viewId.substringAfter(":id/", node.viewId)
            text = buildString {
                append("التطبيق: ").append(node.packageName)
                if (shortId.isNotEmpty()) append("\nالمعرّف: ").append(shortId)
                if (node.contentDesc.isNotEmpty()) append("\nالوصف: ").append(node.contentDesc)
                if (node.text.isNotEmpty()) append("\nالنص: ").append(node.text)
                append("\nالنطاق: ").append(node.boundsPct.joinToString(",", "[", "]"))
            }
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, 0, 0, dp(context, 10))
        }
        root.addView(metaTv)

        val input = EditText(context).apply {
            hint = if (mode == CalibrationMode.DEFINE) "اسم الأمر بالعربية (مثال: بحث)" else "سبب الحظر (مثال: إرسال مبلغ)"
            setText(
                if (hintIntent.isNotEmpty()) hintIntent
                else if (mode == CalibrationMode.RESTRICT) elementSummary
                else ""
            )
            setTextColor(TEXT_PRIMARY)
            setHintTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(BG_OBSIDIAN)
                cornerRadius = dp(context, 12).toFloat()
                setStroke(1, Color.parseColor("#334155"))
            }
        }
        root.addView(input)

        if (mode == CalibrationMode.DEFINE) {
            val scroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, dp(context, 10), 0, dp(context, 4))
            }
            val chipRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (chipLabel in QUICK_INTENT_CHIPS) {
                val chip = TextView(context).apply {
                    text = chipLabel
                    setTextColor(ACCENT_CYAN)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6))
                    background = GradientDrawable().apply {
                        setColor(CHIP_BG)
                        cornerRadius = dp(context, 99).toFloat()
                        setStroke(1, ACCENT_CYAN)
                    }
                    setOnClickListener { input.setText(chipLabel) }
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(context, 6) }
                chipRow.addView(chip, lp)
            }
            scroll.addView(chipRow)
            root.addView(scroll)
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 14), 0, 0)
        }

        val saveBtn = TextView(context).apply {
            text = "حفظ وموافقة"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0B0F17"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(context, 12).toFloat()
            }
            setOnClickListener {
                val chosenName = input.text?.toString()?.trim().orEmpty()
                    .ifBlank { elementSummary }
                val target = CalibratedTarget(
                    id = "cal_${UUID.randomUUID().toString().take(8)}",
                    packageName = node.packageName,
                    intentName = chosenName,
                    intentNorm = AppCalibrationStore.normalizeText(chosenName),
                    labelAr = chosenName,
                    viewId = node.viewId,
                    contentDesc = node.contentDesc,
                    text = node.text,
                    boundsPct = node.boundsPct,
                    preferGestureTap = true,
                    isRestrictedZone = (mode == CalibrationMode.RESTRICT),
                    createdAtMs = System.currentTimeMillis()
                )
                AppCalibrationStore.save(context, target)
                removeCurrentView()
                if (mode == CalibrationMode.DEFINE) {
                    showInstantTestDialog(context, target, node.screenBounds)
                } else {
                    stop()
                }
            }
        }

        val cancelBtn = TextView(context).apply {
            text = "إلغاء"
            gravity = Gravity.CENTER
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(CHIP_BG)
                cornerRadius = dp(context, 12).toFloat()
            }
            setOnClickListener { stop() }
        }

        btnRow.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f).apply {
            marginEnd = dp(context, 8)
        })
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow)

        val params = floatingCardParams(context, focusable = true)
        try {
            wm.addView(root, params)
            currentView = root
        } catch (_: Throwable) {
            stop()
        }
    }

    // --- Instant Test Dialog after saving a DEFINE target ---

    private fun showInstantTestDialog(
        context: Context,
        savedTarget: CalibratedTarget,
        screenBounds: Rect
    ) {
        val wm = wmRef ?: return
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
            background = GradientDrawable().apply {
                setColor(CARD_OBSIDIAN)
                cornerRadius = dp(context, 20).toFloat()
                setStroke(dp(context, 1).coerceAtLeast(1), ACCENT_CYAN)
            }
            elevation = dp(context, 12).toFloat()
        }

        val msg = TextView(context).apply {
            text = "تم الحفظ! تبغانا نجرب نضغط عليه الآن للتأكيد؟"
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setPadding(0, 0, 0, dp(context, 14))
        }
        card.addView(msg)

        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

        val testNowBtn = TextView(context).apply {
            text = "جرّب الآن"
            gravity = Gravity.CENTER
            setTextColor(BG_OBSIDIAN)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(ACCENT_CYAN)
                cornerRadius = dp(context, 12).toFloat()
            }
            setOnClickListener {
                removeCurrentView()
                val cx = if (screenBounds.width() > 0 && screenBounds.height() > 0) {
                    screenBounds.exactCenterX()
                } else if (savedTarget.boundsPct.size == 4) {
                    ((savedTarget.boundsPct[0] + savedTarget.boundsPct[2]) / 200f) * ScreenMetricsCompat.realWidth(context)
                } else 0f
                val cy = if (screenBounds.width() > 0 && screenBounds.height() > 0) {
                    screenBounds.exactCenterY()
                } else if (savedTarget.boundsPct.size == 4) {
                    ((savedTarget.boundsPct[1] + savedTarget.boundsPct[3]) / 200f) * ScreenMetricsCompat.realHeight(context)
                } else 0f

                val svc = ActionEngine.getServiceContext() as? AccessibilityService
                if (svc != null && cx > 0f && cy > 0f) {
                    Thread {
                        try {
                            ActionEngine.dispatchTapGestureSynced(svc, cx, cy, 70L)
                        } catch (_: Throwable) {
                        }
                        mainHandler.post { stop() }
                    }.start()
                } else {
                    stop()
                }
            }
        }

        val doneBtn = TextView(context).apply {
            text = "تم"
            gravity = Gravity.CENTER
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(CHIP_BG)
                cornerRadius = dp(context, 12).toFloat()
            }
            setOnClickListener { stop() }
        }

        row.addView(testNowBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
            marginEnd = dp(context, 8)
        })
        row.addView(doneBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)

        try {
            wm.addView(card, floatingCardParams(context, focusable = true))
            currentView = card
        } catch (_: Throwable) {
            stop()
        }
    }

    private fun showToastLikeBanner(context: Context, message: String, onRetry: () -> Unit) {
        val wm = wmRef ?: return
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            background = GradientDrawable().apply {
                setColor(CARD_OBSIDIAN)
                cornerRadius = dp(context, 18).toFloat()
                setStroke(1, ACCENT_RED)
            }
        }
        val tv = TextView(context).apply {
            text = message
            setTextColor(TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, 0, 0, dp(context, 10))
        }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val retryBtn = TextView(context).apply {
            text = "إعادة المحاولة"
            gravity = Gravity.CENTER
            setTextColor(BG_OBSIDIAN)
            setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
            background = GradientDrawable().apply {
                setColor(ACCENT_CYAN)
                cornerRadius = dp(context, 10).toFloat()
            }
            setOnClickListener {
                removeCurrentView()
                onRetry()
            }
        }
        val closeBtn = TextView(context).apply {
            text = "إغلاق"
            gravity = Gravity.CENTER
            setTextColor(TEXT_SECONDARY)
            setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
            background = GradientDrawable().apply {
                setColor(CHIP_BG)
                cornerRadius = dp(context, 10).toFloat()
            }
            setOnClickListener { stop() }
        }
        row.addView(retryBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
            marginEnd = dp(context, 8)
        })
        row.addView(closeBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(tv)
        box.addView(row)
        try {
            wm.addView(box, floatingCardParams(context, focusable = true))
            currentView = box
        } catch (_: Throwable) {
            stop()
        }
    }

    // --- Interactive Canvas View (Crosshair / Red-Circle Drawing) ---

    @SuppressLint("ViewConstructor")
    private class CalibrationCanvasView(
        context: Context,
        private val mode: CalibrationMode,
        private val onTapPoint: (Float, Float) -> Unit,
        private val onCircleBounds: (RectF) -> Unit,
        private val onCancel: () -> Unit
    ) : View(context) {

        private val scrimPaint = Paint().apply {
            color = if (mode == CalibrationMode.DEFINE) Color.parseColor("#440B0F17") else Color.parseColor("#33140A0A")
            style = Paint.Style.FILL
        }
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (mode == CalibrationMode.DEFINE) ACCENT_CYAN else ACCENT_RED
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 2).toFloat()
        }
        private val circleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#33EF4444")
            style = Paint.Style.FILL
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT_PRIMARY
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, context.resources.displayMetrics)
            textAlign = Paint.Align.CENTER
        }
        private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E6141B29")
            style = Paint.Style.FILL
        }

        private val drawPath = Path()
        private var touchX = -1f
        private var touchY = -1f
        private var minX = Float.MAX_VALUE
        private var minY = Float.MAX_VALUE
        private var maxX = Float.MIN_VALUE
        private var maxY = Float.MIN_VALUE
        private var isDrawing = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

            // Top instruction pill
            val pillTop = dp(context, 64).toFloat()
            val pillRect = RectF(dp(context, 24).toFloat(), pillTop, width - dp(context, 24).toFloat(), pillTop + dp(context, 48))
            canvas.drawRoundRect(pillRect, dp(context, 24).toFloat(), dp(context, 24).toFloat(), hintBgPaint)
            canvas.drawRoundRect(pillRect, dp(context, 24).toFloat(), dp(context, 24).toFloat(), guidePaint)
            val text = if (mode == CalibrationMode.DEFINE) {
                "اضغط بدقة على العنصر المطلوب معايرته"
            } else {
                "ارسم دائرة حمراء حول العنصر المحظور"
            }
            val textY = pillRect.centerY() - ((labelPaint.descent() + labelPaint.ascent()) / 2f)
            canvas.drawText(text, pillRect.centerX(), textY, labelPaint)

            if (mode == CalibrationMode.DEFINE && touchX >= 0f && touchY >= 0f) {
                val r = dp(context, 26).toFloat()
                canvas.drawLine(0f, touchY, width.toFloat(), touchY, guidePaint)
                canvas.drawLine(touchX, 0f, touchX, height.toFloat(), guidePaint)
                canvas.drawCircle(touchX, touchY, r, guidePaint)
            } else if (mode == CalibrationMode.RESTRICT && isDrawing) {
                canvas.drawPath(drawPath, circleFillPaint)
                canvas.drawPath(drawPath, guidePaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val rawX = event.rawX
            val rawY = event.rawY
            val (viewX, viewY) = ScreenMetricsCompat.screenToView(this, rawX, rawY)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchX = viewX
                    touchY = viewY
                    isDrawing = true
                    drawPath.reset()
                    drawPath.moveTo(viewX, viewY)
                    minX = rawX
                    minY = rawY
                    maxX = rawX
                    maxY = rawY
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    touchX = viewX
                    touchY = viewY
                    if (mode == CalibrationMode.RESTRICT) {
                        drawPath.lineTo(viewX, viewY)
                        minX = min(minX, rawX)
                        minY = min(minY, rawY)
                        maxX = max(maxX, rawX)
                        maxY = max(maxY, rawY)
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    isDrawing = false
                    if (mode == CalibrationMode.DEFINE) {
                        onTapPoint(rawX, rawY)
                    } else {
                        val w = abs(maxX - minX)
                        val h = abs(maxY - minY)
                        if (w < dp(context, 16) && h < dp(context, 16)) {
                            onCancel()
                        } else {
                            val pad = dp(context, 4).toFloat()
                            onCircleBounds(RectF(minX - pad, minY - pad, maxX + pad, maxY + pad))
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isDrawing = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    // --- WindowManager LayoutParams Helpers ---

    private fun overlayWindowType(context: Context): Int = when {
        context is AccessibilityService -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun fullScreenOverlayParams(context: Context, focusable: Boolean): WindowManager.LayoutParams {
        val flags = (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        return WindowManager.LayoutParams(
            ScreenMetricsCompat.realWidth(context),
            ScreenMetricsCompat.realHeight(context),
            overlayWindowType(context),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun floatingCardParams(context: Context, focusable: Boolean): WindowManager.LayoutParams {
        val flags = (if (focusable) WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        val width = (ScreenMetricsCompat.realWidth(context) * 0.90f).roundToInt()
        return WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(context),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
