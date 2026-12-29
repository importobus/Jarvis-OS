package com.jarvis.os

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Smart Clipboard Pulse Observer (v2.4.0).
 * Locally inspects copied amounts (CNY/USD/SAR) via CurrencyAndUnitParser or supplier phone numbers
 * and surfaces a 4-second quick suggestion in the Dynamic Island (0 API calls).
 */
object ClipboardPulseObserver {

    const val AUTO_HIDE_MS = 4_000L
    private const val DEDUP_WINDOW_MS = 10_000L

    enum class Kind { CURRENCY_CONVERT, SUPPLIER_PHONE }

    data class ClipboardSuggestion(
        val kind: Kind,
        val title: String,
        val subtitle: String,
        val actionLabel: String,
        val copyResultText: String,
        val supplierRaw: String = "",
        val autoHideMs: Long = AUTO_HIDE_MS
    )

    @Volatile private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    @Volatile private var lastHash: Int = 0
    @Volatile private var lastTsMs: Long = 0L
    @Volatile private var ignoredInternalHash: Int = 0

    private val supplierPhoneRx = Regex("""(?<!\d)(?:\+?86[\s-]?1\d{10}|\+?967[\s-]?7\d{8}|0086\d{11}|7\d{8})(?!\d)""")

    fun markInternalCopy(text: String) {
        ignoredInternalHash = text.trim().hashCode()
    }

    fun resetForTesting() {
        lastHash = 0
        lastTsMs = 0L
        ignoredInternalHash = 0
    }

    fun analyzeClipboardText(
        rawText: String,
        nowMs: Long = MonotonicTtlClock.nowMs()
    ): ClipboardSuggestion? {
        val clean = rawText.trim()
        if (clean.isEmpty() || clean.length > 240) return null
        val h = clean.hashCode()
        if (h == ignoredInternalHash) return null
        if (h == lastHash && kotlin.math.abs(nowMs - lastTsMs) < DEDUP_WINDOW_MS) return null

        // 1. Check CNY / USD / SAR currency amounts via local CurrencyAndUnitParser
        val prices = CurrencyAndUnitParser.extractPrices(clean)
        val foreign = prices.firstOrNull { it.currency != "YER" && it.amount > 0.0 }
        if (foreign != null) {
            val yer = CurrencyAndUnitParser.convertToYer(foreign.amount, foreign.currency)
            val yerRounded = yer.roundToLong()
            val formattedYer = "%,d".format(Locale.US, yerRounded)
            val summary = "${foreign.amount} ${foreign.currency} ≈ $formattedYer ر.ي"
            lastHash = h
            lastTsMs = nowMs
            return ClipboardSuggestion(
                kind = Kind.CURRENCY_CONVERT,
                title = "💱 تحويل فوري: $formattedYer ر.ي",
                subtitle = summary,
                actionLabel = "نسخ بالريال",
                copyResultText = summary,
                autoHideMs = AUTO_HIDE_MS
            )
        }

        // 2. Check China / Yemen supplier phone number
        val phoneMatch = supplierPhoneRx.find(AppAwareIslandRouter.normalizeDigits(clean))
        if (phoneMatch != null) {
            val phone = phoneMatch.value
            lastHash = h
            lastTsMs = nowMs
            return ClipboardSuggestion(
                kind = Kind.SUPPLIER_PHONE,
                title = "📦 رقم مورد IMPORTO",
                subtitle = phone,
                actionLabel = "حفظ كمورد",
                copyResultText = phone,
                supplierRaw = phone,
                autoHideMs = AUTO_HIDE_MS
            )
        }

        return null
    }

    fun start(context: Context) {
        if (listener != null) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            if (CallStateObserver.isInCall() ||
                OverlayCoordinator.isHibernated() ||
                DrivingModeController.isActive() ||
                !JarvisFeatureFlags.ensureLoaded(appCtx).isClipboardPulseEnabled()
            ) return@OnPrimaryClipChangedListener
            val clipText = runCatching {
                cm.primaryClip?.getItemAt(0)?.coerceToText(appCtx)?.toString().orEmpty()
            }.getOrDefault("")
            val suggestion = analyzeClipboardText(clipText) ?: return@OnPrimaryClipChangedListener
            JarvisDynamicIslandOverlay.showAppAwareCapsule(
                context = appCtx,
                title = suggestion.title,
                subtitle = suggestion.subtitle,
                accentColor = AppAwareIslandRouter.COLOR_CLIPBOARD_INDIGO,
                actionLabel = suggestion.actionLabel,
                autoHideMs = suggestion.autoHideMs,
                pendingIntent = null
            ) {
                when (suggestion.kind) {
                    Kind.CURRENCY_CONVERT -> {
                        markInternalCopy(suggestion.copyResultText)
                        runCatching {
                            cm.setPrimaryClip(ClipData.newPlainText("JARVIS YER", suggestion.copyResultText))
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching {
                                Toast.makeText(appCtx, "تم نسخ التحويل: ${suggestion.copyResultText}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    Kind.SUPPLIER_PHONE -> {
                        JarvisExecutors.uiDb.execute {
                            runCatching {
                                val db = JarvisDb.getInstance(appCtx)
                                val now = System.currentTimeMillis()
                                ShadowDealLedger.upsertDeal(
                                    jarvisDb = db,
                                    deal = ShadowDeal(
                                        brand = DealBrand.IMPORTO,
                                        counterparty = "مورد ${suggestion.supplierRaw}",
                                        itemSummary = "رقم مورد من الحافظة",
                                        amountYer = 0L,
                                        rawQuote = suggestion.supplierRaw,
                                        status = DealStatus.OPEN,
                                        followUpDueMs = now + 24L * 3_600_000L,
                                        createdAtMs = now,
                                        updatedAtMs = now
                                    )
                                )
                            }
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching {
                                Toast.makeText(appCtx, "تم حفظ الرقم كمورد IMPORTO ✅", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
        listener = l
        runCatching { cm.addPrimaryClipChangedListener(l) }
    }

    fun stop(context: Context) {
        val l = listener ?: return
        listener = null
        val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { cm?.removePrimaryClipChangedListener(l) }
    }
}
