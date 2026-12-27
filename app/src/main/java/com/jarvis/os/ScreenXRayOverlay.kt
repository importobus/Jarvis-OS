package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure-JVM currency detector and offline FX converter for Screen X-Ray.
 * Zero AI tokens required.
 */
object CurrencyAndUnitParser {
    data class ExtractedPrice(
        val amount: Double,
        val currency: String,
        val raw: String
    )

    private const val NUM_PAT = """(?:[0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]+)?|[0-9]+(?:[.,][0-9]+)?)"""

    private val PRICE_PATTERNS: List<Pair<String, Regex>> = listOf(
        "RMB" to Regex("""(?:¥|￥|\bRMB\b|\bCNY\b)\s*($NUM_PAT)|($NUM_PAT)\s*(?:¥|￥|\bRMB\b|\bCNY\b|يوان|رممبي)""".replace("\$NUM_PAT", NUM_PAT), RegexOption.IGNORE_CASE),
        "USD" to Regex("""(?:\$|\bUSD\b)\s*($NUM_PAT)|($NUM_PAT)\s*(?:\$|\bUSD\b|دولار)""".replace("\$NUM_PAT", NUM_PAT), RegexOption.IGNORE_CASE),
        "SAR" to Regex("""(?:\bSAR\b|ر\.س|ريال\s*سعودي)\s*($NUM_PAT)|($NUM_PAT)\s*(?:\bSAR\b|ر\.س|ريال\s*سعودي)""".replace("\$NUM_PAT", NUM_PAT), RegexOption.IGNORE_CASE),
        "YER" to Regex("""(?:\bYER\b|ر\.ي|ريال\s*يمني)\s*($NUM_PAT)|($NUM_PAT)\s*(?:\bYER\b|ر\.ي|ريال\s*يمني)""".replace("\$NUM_PAT", NUM_PAT), RegexOption.IGNORE_CASE)
    )

    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0' + (ch - '٠')))
                in '۰'..'۹' -> sb.append(('0' + (ch - '۰')))
                '،' -> sb.append(',')
                '٫' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun extractPrices(text: String): List<ExtractedPrice> {
        if (text.isBlank()) return emptyList()
        val normalized = normalizeDigits(text)
        val out = mutableListOf<ExtractedPrice>()
        val seen = mutableSetOf<String>()

        for ((currency, regex) in PRICE_PATTERNS) {
            for (match in regex.findAll(normalized)) {
                val numRaw = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
                    ?: continue
                val cleanNum = if (numRaw.contains(',') && !numRaw.contains('.')) {
                    val parts = numRaw.split(',')
                    if (parts.last().length == 3) numRaw.replace(",", "") else numRaw.replace(',', '.')
                } else {
                    numRaw.replace(",", "")
                }
                val value = cleanNum.toDoubleOrNull() ?: continue
                if (value <= 0.0) continue
                val key = "$currency:${"%.2f".format(Locale.US, value)}"
                if (seen.add(key)) {
                    out.add(ExtractedPrice(amount = value, currency = currency, raw = match.value.trim()))
                }
            }
        }
        return out
    }

    fun convertToYer(
        amount: Double,
        currency: String,
        rmbToYer: Double = 75.0,
        usdToYer: Double = 535.0,
        sarToYer: Double = 142.0
    ): Double = when (currency.uppercase(Locale.US)) {
        "RMB", "CNY" -> amount * rmbToYer
        "USD" -> amount * usdToYer
        "SAR" -> amount * sarToYer
        "YER" -> amount
        else -> amount
    }

    fun applyMargin(baseCost: Double, marginPct: Double): Double =
        baseCost * (1.0 + (marginPct / 100.0))

    /**
     * 1-Tap IMPORTO Supplier Quote Card formatter:
     * Parses copied WeChat/1688/Alibaba supplier price text, applies RMB/USD->YER + freight buffer + margin,
     * and returns a clean Arabic WhatsApp-ready quote.
     */
    fun buildImportoQuoteCard(
        rawSupplierText: String,
        freightBufferPct: Double = 12.0,
        marginPct: Double = 20.0,
        rmbToYer: Double = 75.0,
        usdToYer: Double = 535.0
    ): String? {
        val prices = extractPrices(rawSupplierText)
        if (prices.isEmpty()) return null
        val first = prices.first()
        val baseYer = convertToYer(first.amount, first.currency, rmbToYer = rmbToYer, usdToYer = usdToYer)
        val landedYer = applyMargin(baseYer, freightBufferPct)
        val sellYer = applyMargin(landedYer, marginPct)
        return "📦 عرض سعر IMPORTO الجاهز\n" +
            "• سعر المورّد: ${"%.2f".format(Locale.US, first.amount)} ${first.currency}\n" +
            "• التكلفة مع الشحن (+${freightBufferPct.toInt()}%): ${"%,.0f".format(Locale.US, landedYer)} ر.ي\n" +
            "• سعر البيع المقترح (+${marginPct.toInt()}%): ${"%,.0f".format(Locale.US, sellYer)} ر.ي"
    }
}

/**
 * Zero-blur Obsidian Dark floating strip for instant price extraction and YER margin calculation.
 * Mali-G57 MP1 safe: solid translucent surface + 1dp cyan border, no RenderEffect blur.
 */
object ScreenXRayOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var overlayView: View? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var activeMarginPct: Double = 0.0

    fun showFromCurrentScreen(context: Context) {
        val appCtx = context.applicationContext
        val map = UniversalCardParser.getCachedMap()
        val fg = runCatching { ActionEngine.getForegroundContext(appCtx) }.getOrNull()

        val corpus = buildString {
            if (map != null) {
                for (c in map.cards) {
                    if (c.summary.isNotBlank()) append(c.summary).append('\n')
                }
                for (e in map.elements) {
                    if (e.label.isNotBlank()) append(e.label).append('\n')
                }
            }
        }

        val prices = CurrencyAndUnitParser.extractPrices(corpus)
        val sourcePkg = map?.packageName?.takeIf { it.isNotBlank() }
            ?: fg?.packageName?.takeIf { it.isNotBlank() }
            ?: "الشاشة الحالية"

        mainHandler.post {
            showStrip(context, sourcePkg, prices)
        }
    }

    fun dismiss() {
        mainHandler.post {
            val v = overlayView
            val wm = wmRef
            overlayView = null
            wmRef = null
            if (v != null && wm != null) {
                runCatching { wm.removeView(v) }
            }
        }
    }

    private fun showStrip(
        context: Context,
        sourcePkg: String,
        prices: List<CurrencyAndUnitParser.ExtractedPrice>
    ) {
        val hostCtx: Context = when {
            context is AccessibilityService -> context
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Settings.canDrawOverlays(context) -> context.applicationContext
            else -> {
                Toast.makeText(context, "فعّل إذن الظهور فوق التطبيقات لتشغيل X-Ray", Toast.LENGTH_SHORT).show()
                return
            }
        }

        dismissNow()

        val wm = hostCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = hostCtx.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        activeMarginPct = 0.0
        val primaryPrice = prices.firstOrNull()

        val container = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#F2141B29"))
                setStroke(dp(1).coerceAtLeast(1), Color.parseColor("#38BDF8"))
            }
        }

        val headerRow = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleTv = TextView(hostCtx).apply {
            text = "🔎 X-Ray الأسعار (0 Tokens) • ${shortPkg(sourcePkg)}"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = TextView(hostCtx).apply {
            text = "✕"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(2), dp(6), dp(2))
            setOnClickListener { dismiss() }
        }

        headerRow.addView(titleTv)
        headerRow.addView(closeBtn)
        container.addView(headerRow)

        val resultTv = TextView(hostCtx).apply {
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            setPadding(0, dp(6), 0, dp(6))
        }

        fun formatSummary(marginPct: Double): String {
            if (primaryPrice == null) {
                return "لا يوجد سعر واضح في ذاكرة الشاشة الحالية.\nافتح صفحة المنتج (AliBaba / 1688 / WA) ثم أعد المحاولة."
            }
            val lines = prices.take(3).map { p ->
                val baseYer = CurrencyAndUnitParser.convertToYer(p.amount, p.currency)
                val finalYer = CurrencyAndUnitParser.applyMargin(baseYer, marginPct)
                val marginTag = if (marginPct > 0.0) " (+${marginPct.toInt()}%)" else ""
                "${p.raw}  ≈  ${formatNum(finalYer)} ر.ي$marginTag"
            }
            return lines.joinToString("\n")
        }

        resultTv.text = formatSummary(0.0)
        container.addView(resultTv)

        val btnRow = LinearLayout(hostCtx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionChip(label: String, bgHex: String, onClick: () -> Unit): TextView =
            TextView(hostCtx).apply {
                text = label
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(6)
                }
                layoutParams = lp
                setOnClickListener { onClick() }
            }

        btnRow.addView(makeActionChip("صافي", "#1E293B") {
            activeMarginPct = 0.0
            resultTv.text = formatSummary(0.0)
        })
        btnRow.addView(makeActionChip("+25%", "#0369A1") {
            activeMarginPct = 25.0
            resultTv.text = formatSummary(25.0)
        })
        btnRow.addView(makeActionChip("+40%", "#1E293B") {
            activeMarginPct = 40.0
            resultTv.text = formatSummary(40.0)
        })
        btnRow.addView(makeActionChip("نسخ", "#334155") {
            val textToCopy = resultTv.text?.toString().orEmpty()
            val cm = hostCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("JARVIS X-Ray", textToCopy))
            Toast.makeText(hostCtx, "تم نسخ التسعيرة إلى الحافظة", Toast.LENGTH_SHORT).show()
        })

        container.addView(btnRow)

        val windowType = when {
            hostCtx is AccessibilityService -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = 0
            y = dp(76)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        OverlayCoordinator.applyStandardParams(params, clampAlphaForTouchPassthrough = false)
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.SCREEN_XRAY) { dismissNow() }
        runCatching {
            wm.addView(container, params)
            overlayView = container
            wmRef = wm
        }.onFailure {
            Toast.makeText(context, "تعذّر عرض شريط X-Ray: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dismissNow() {
        val v = overlayView
        val wm = wmRef
        overlayView = null
        wmRef = null
        if (v != null && wm != null) {
            runCatching { wm.removeView(v) }
        }
    }

    private fun formatNum(value: Double): String =
        "%,d".format(Locale.US, value.roundToLong())

    private fun shortPkg(pkg: String): String = when {
        pkg.contains("alibaba") -> "Alibaba"
        pkg.contains("1688") -> "1688"
        pkg.contains("w4b") -> "WA Business"
        pkg.contains("whatsapp") -> "WhatsApp"
        pkg.contains("instagram") -> "Instagram"
        else -> pkg.substringAfterLast('.').ifBlank { "Screen" }
    }
}
