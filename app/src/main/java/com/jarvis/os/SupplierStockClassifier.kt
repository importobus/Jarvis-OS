package com.jarvis.os

import jarvis.core.TextNorm

/**
 * Pure-JVM Yemeni/Arabic supplier stock classifier and relay policy engine.
 * ZERO android.* imports so Agent 4 can unit-test directly on JVM.
 */
object SupplierStockClassifier {

    const val STATE_PENDING_SUPPLIER = "PENDING_SUPPLIER"
    const val STATE_QUEUED_LOCKED = "QUEUED_LOCKED"
    const val STATE_BACKUP_ASKED = "BACKUP_ASKED"
    const val STATE_AWAITING_CONFIRM = "AWAITING_CONFIRM"
    const val STATE_CONFIRMED_SENT = "CONFIRMED_SENT"
    const val STATE_OUT_OF_STOCK = "OUT_OF_STOCK"
    const val STATE_AMBIGUOUS = "AMBIGUOUS"
    const val STATE_EXPIRED = "EXPIRED"
    const val STATE_CANCELLED = "CANCELLED"

    const val MODE_CONFIRM = "CONFIRM"               // Mode A (default): 1-tap confirm
    const val MODE_AUTO_AVAILABLE = "AUTO_AVAILABLE" // Mode B: auto-reply ONLY on AVAILABLE

    const val CACHE_HIT_WINDOW_MS = 10L * 60L * 1000L
    const val SUPPLIER_COOLDOWN_MS = 60L * 1000L
    const val BACKUP_TIMEOUT_MS = 5L * 60L * 1000L
    const val STALE_CUTOFF_MS = 30L * 60L * 1000L
    const val HOLD_REPLY_WINDOW_MS = 30L * 60L * 1000L
    const val SUPPLIER_HOURLY_CAP = 20
    const val SUPPLIER_DAILY_CAP = 80

    enum class StockVerdict {
        AVAILABLE,
        OUT_OF_STOCK,
        AMBIGUOUS
    }

    enum class RelayDecisionAction {
        ASK_SUPPLIER,
        COALESCED_WAIT,
        CACHE_HIT,
        HOLD_ONLY,
        SKIP_RATE_LIMIT
    }

    data class SupplierClassification(
        val verdict: StockVerdict,
        val extractedQty: Int? = null,
        val extractedWholesaleCost: Double? = null,
        val matchedCue: String = ""
    )

    data class RelayPolicyInput(
        val nowMs: Long,
        val hasInFlightForBinding: Boolean = false,
        val lastConfirmedVerdict: StockVerdict? = null,
        val lastConfirmedAtMs: Long = 0L,
        val lastSupplierAskedAtMs: Long = 0L,
        val supplierAsksLastHour: Int = 0,
        val supplierAsksLastDay: Int = 0,
        val lastHoldSentToCustomerAtMs: Long = 0L
    )

    data class RelayPolicyDecision(
        val action: RelayDecisionAction,
        val sendHoldReplyToCustomer: Boolean,
        val cachedVerdict: StockVerdict? = null,
        val reason: String = ""
    )

    enum class PendingReplyResolution {
        NO_PENDING,
        MATCH_SINGLE,
        AMBIGUOUS_MULTI_PENDING,
        STALE_EXPIRED
    }

    // Negation cues MUST be checked BEFORE positive cues so "غير متوفر" never matches "متوفر".
    private val NEGATION_CUES = listOf(
        "غير متوفر", "مو متوفر", "مش متوفر", "ليس متوفر", "ما هو متوفر", "ماهو متوفر",
        "غير موجود", "مو موجود", "مش موجود", "ليس موجود", "ما هو موجود",
        "غير متاح", "مو متاح", "مش متاح", "لا يوجد", "لايوجد", "خارج المخزون",
        "ما في", "مافي", "مابش", "مبش", "ما بش", "ما شي", "ماشي", "ماعندي", "ما عندي",
        "مخلص", "خلصت", "خلص", "انتهى", "انتهت", "منتهي", "منتهيه", "نفد", "نفذ", "نفدت",
        "مقطوع", "فاضي", "صفر", "انباع", "نباع", "تم بيعه", "لا للاسف", "للاسف ما"
    ).map { it to TextNorm.key(it) }

    // Conditional / uncertain cues -> AMBIGUOUS (must never auto-reply)
    private val CONDITIONAL_CUES = listOf(
        "بشوف", "باشوف", "اشوف", "أشوف", "شوف لك",
        "اتأكد", "أتأكد", "اتاكد", "بتأكد", "بتاكد",
        "بكرا", "بكرة", "غدا", "غداً", "بعدين", "لاحقا", "لاحقاً",
        "يمكن", "ممكن", "احتمال", "ربما", "مش متاكد", "مو متاكد", "غير متاكد",
        "انتظر", "دقيقة", "دقيقه", "شوي", "شوية", "شويه", "ثواني", "باسأل", "بسأل", "اسأل"
    ).map { it to TextNorm.key(it) }

    // Positive cues checked ONLY after negation & conditional cues
    private val AVAILABLE_CUES = listOf(
        "متوفر", "متوفرة", "متوفره", "موجود", "موجودة", "موجوده", "متاح", "جاهز",
        "ايوة", "أيوه", "ايوه", "ايه", "أجل", "اجل", "نعم", "باقي", "باقيه", "باقية",
        "حاضر", "تمام", "اكيد", "أكيد", "مضبوط", "تفضل", "يب"
    ).map { it to TextNorm.key(it) }

    private val QTY_REGEX = Regex("(?:الكمية|الكميه|باقي|عندنا|عندي|متوفر|موجود|qty|pcs)?\\s*(\\d{1,5})\\s*(?:حبة|حبه|قطعة|قطعه|كرتون|كراتين|درزن|طقم|حبات|قطع|pcs|units?|x)?")
    private val COST_KEYWORD_REGEX = Regex("(?:جملة|جمله|التكلفة|التكلفه|سعر الجملة|سعر الجمله|علينا|يكلف|بـ|ب|cost|wholesale)\\s*[:=]?\\s*(\\d+(?:[.,]\\d{1,2})?)")

    fun classifySupplierReply(rawText: String): SupplierClassification {
        val digitsNormalized = WaAutoReplyPolicy.normalizeDigits(rawText)
        val norm = TextNorm.key(digitsNormalized)
        if (norm.isEmpty()) {
            return SupplierClassification(StockVerdict.AMBIGUOUS, matchedCue = "empty")
        }

        val qty = extractQuantity(digitsNormalized)
        val wholesaleCost = extractWholesaleCost(digitsNormalized)

        // 1) Negation-first check
        for ((label, cueNorm) in NEGATION_CUES) {
            if (cueNorm.isNotEmpty() && containsCue(norm, cueNorm)) {
                return SupplierClassification(
                    verdict = StockVerdict.OUT_OF_STOCK,
                    extractedQty = 0,
                    extractedWholesaleCost = wholesaleCost,
                    matchedCue = label
                )
            }
        }

        // 2) Conditional / question-mark check
        if (rawText.contains('؟') || rawText.contains('?')) {
            return SupplierClassification(
                verdict = StockVerdict.AMBIGUOUS,
                extractedQty = qty,
                extractedWholesaleCost = wholesaleCost,
                matchedCue = "question_mark"
            )
        }
        for ((label, cueNorm) in CONDITIONAL_CUES) {
            if (cueNorm.isNotEmpty() && containsCue(norm, cueNorm)) {
                return SupplierClassification(
                    verdict = StockVerdict.AMBIGUOUS,
                    extractedQty = qty,
                    extractedWholesaleCost = wholesaleCost,
                    matchedCue = label
                )
            }
        }

        // 3) Available check
        for ((label, cueNorm) in AVAILABLE_CUES) {
            if (cueNorm.isNotEmpty() && containsCue(norm, cueNorm)) {
                return SupplierClassification(
                    verdict = StockVerdict.AVAILABLE,
                    extractedQty = qty,
                    extractedWholesaleCost = wholesaleCost,
                    matchedCue = label
                )
            }
        }

        return SupplierClassification(
            verdict = StockVerdict.AMBIGUOUS,
            extractedQty = qty,
            extractedWholesaleCost = wholesaleCost,
            matchedCue = "unclassified"
        )
    }

    private fun containsCue(haystackNorm: String, cueNorm: String): Boolean {
        if (cueNorm.contains(' ')) return haystackNorm.contains(cueNorm)
        val tokens = haystackNorm.split(' ')
        return tokens.any { it == cueNorm }
    }

    internal fun extractQuantity(digitsNormalized: String): Int? {
        // Prefer explicit quantity unit patterns first
        val unitRegex = Regex("(\\d{1,5})\\s*(?:حبة|حبه|حبات|قطعة|قطعه|قطع|كرتون|كراتين|درزن|طقم|pcs|unit|units)")
        unitRegex.find(digitsNormalized.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            if (it in 0..50_000) return it
        }
        val leadRegex = Regex("(?:باقي|عندنا|عندي|متوفر|موجود|الكمية|الكميه)\\s*[:=]?\\s*(\\d{1,5})(?!\\d)")
        leadRegex.find(digitsNormalized.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            if (it in 0..50_000) return it
        }
        // Fallback only if text is very short and contains a standalone small count
        if (digitsNormalized.length <= 16) {
            QTY_REGEX.find(digitsNormalized.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                if (it in 0..999 && !digitsNormalized.contains("ريال") && !digitsNormalized.contains("دولار") && !digitsNormalized.contains("$")) {
                    return it
                }
            }
        }
        return null
    }

    internal fun extractWholesaleCost(digitsNormalized: String): Double? {
        val low = digitsNormalized.lowercase()
        COST_KEYWORD_REGEX.find(low)?.groupValues?.getOrNull(1)
            ?.replace(',', '.')
            ?.toDoubleOrNull()
            ?.let { if (it > 0.0) return it }
        val currencyRegex = Regex("(\\d+(?:[.,]\\d{1,2})?)\\s*(?:ريال|ر\\.ي|ر\\.س|دولار|\\$|usd|yer|sar)")
        currencyRegex.find(low)?.groupValues?.getOrNull(1)
            ?.replace(',', '.')
            ?.toDoubleOrNull()
            ?.let { if (it > 0.0) return it }
        return null
    }

    /**
     * Evaluates customer campaign inquiry using Pure-JVM relay policy:
     * - 10-min CACHE_HIT
     * - In-flight coalescing (COALESCED_WAIT)
     * - 60s supplier cooldown
     * - 20/hr & 80/day supplier caps
     * - 1 hold-reply per customer per 30 minutes
     */
    fun evaluateCustomerTrigger(input: RelayPolicyInput): RelayPolicyDecision {
        val canSendHold = input.lastHoldSentToCustomerAtMs <= 0L ||
            (input.nowMs - input.lastHoldSentToCustomerAtMs) >= HOLD_REPLY_WINDOW_MS

        // 1) 10-min cache hit
        if (input.lastConfirmedVerdict != null &&
            input.lastConfirmedVerdict != StockVerdict.AMBIGUOUS &&
            input.lastConfirmedAtMs > 0L &&
            (input.nowMs - input.lastConfirmedAtMs) < CACHE_HIT_WINDOW_MS
        ) {
            return RelayPolicyDecision(
                action = RelayDecisionAction.CACHE_HIT,
                sendHoldReplyToCustomer = false,
                cachedVerdict = input.lastConfirmedVerdict,
                reason = "cache_hit_10m"
            )
        }

        // 2) In-flight coalescing
        if (input.hasInFlightForBinding) {
            return RelayPolicyDecision(
                action = RelayDecisionAction.COALESCED_WAIT,
                sendHoldReplyToCustomer = canSendHold,
                reason = "coalesced_in_flight"
            )
        }

        // 3) Supplier hourly / daily caps
        if (input.supplierAsksLastHour >= SUPPLIER_HOURLY_CAP || input.supplierAsksLastDay >= SUPPLIER_DAILY_CAP) {
            return RelayPolicyDecision(
                action = RelayDecisionAction.SKIP_RATE_LIMIT,
                sendHoldReplyToCustomer = canSendHold,
                reason = "supplier_rate_cap"
            )
        }

        // 4) 60s supplier cooldown
        if (input.lastSupplierAskedAtMs > 0L && (input.nowMs - input.lastSupplierAskedAtMs) < SUPPLIER_COOLDOWN_MS) {
            return RelayPolicyDecision(
                action = RelayDecisionAction.HOLD_ONLY,
                sendHoldReplyToCustomer = canSendHold,
                reason = "supplier_cooldown_60s"
            )
        }

        return RelayPolicyDecision(
            action = RelayDecisionAction.ASK_SUPPLIER,
            sendHoldReplyToCustomer = canSendHold,
            reason = "ask_supplier"
        )
    }

    /**
     * Multi-pending ambiguity guard & 30-min stale cutoff when a supplier replies.
     */
    fun resolvePendingSupplierReply(
        pendingCountForSupplier: Int,
        oldestPendingAgeMs: Long,
        staleCutoffMs: Long = STALE_CUTOFF_MS
    ): PendingReplyResolution {
        if (pendingCountForSupplier <= 0) return PendingReplyResolution.NO_PENDING
        if (oldestPendingAgeMs > staleCutoffMs) return PendingReplyResolution.STALE_EXPIRED
        if (pendingCountForSupplier >= 2) return PendingReplyResolution.AMBIGUOUS_MULTI_PENDING
        return PendingReplyResolution.MATCH_SINGLE
    }

    /**
     * Mode B safety rule: Full Auto-Reply is ONLY allowed on AVAILABLE verdict.
     * OUT_OF_STOCK and AMBIGUOUS always require 1-tap human confirmation.
     */
    fun canAutoReplyCustomer(autoReplyMode: String, verdict: StockVerdict): Boolean {
        return autoReplyMode.equals(MODE_AUTO_AVAILABLE, ignoreCase = true) && verdict == StockVerdict.AVAILABLE
    }

    /**
     * Renders customer-facing reply strictly WITHOUT any wholesale cost or supplier identity.
     */
    fun renderCustomerSafeReply(
        template: String,
        campaignName: String,
        priceYer: Double? = null,
        priceUsd: Double? = null,
        currency: String = "YER",
        verdict: StockVerdict = StockVerdict.AVAILABLE
    ): String {
        val priceLabel = when {
            currency.equals("USD", ignoreCase = true) && priceUsd != null && priceUsd > 0.0 -> "${formatNumber(priceUsd)} دولار"
            priceYer != null && priceYer > 0.0 -> "${formatNumber(priceYer)} ريال"
            priceUsd != null && priceUsd > 0.0 -> "${formatNumber(priceUsd)} دولار"
            else -> ""
        }
        val defaultText = when (verdict) {
            StockVerdict.AVAILABLE -> if (priceLabel.isNotEmpty()) {
                "متوفر ✅ $campaignName بسعر $priceLabel. تحب نعتمد لك الطلب؟"
            } else {
                "متوفر ✅ $campaignName. تحب نعتمد لك الطلب؟"
            }
            StockVerdict.OUT_OF_STOCK -> "عذراً، $campaignName غير متوفر حالياً. نبلغك أول ما يتوفر إن شاء الله."
            StockVerdict.AMBIGUOUS -> "لحظة من فضلك، جاري التأكد من توفر $campaignName وبأرد لك خبر."
        }
        val base = template.trim().ifEmpty { defaultText }
        return base
            .replace("{product}", campaignName)
            .replace("{campaign}", campaignName)
            .replace("{price}", priceLabel)
            .replace("{price_yer}", if (priceYer != null && priceYer > 0.0) formatNumber(priceYer) else "")
            .replace("{price_usd}", if (priceUsd != null && priceUsd > 0.0) formatNumber(priceUsd) else "")
            .replace(Regex("\\{wholesale[^}]*\\}", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    private fun formatNumber(value: Double): String {
        return if (value % 1.0 == 0.0) value.toLong().toString() else String.format(java.util.Locale.US, "%.2f", value)
    }
}
