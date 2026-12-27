package com.jarvis.os

import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import java.util.concurrent.ConcurrentHashMap

/**
 * App-Aware Dynamic Island Notification Router (v2.4.0).
 * Pure-JVM routing core + Android dispatch bridge to JarvisDynamicIslandOverlay & OrganismStateBus.
 *
 * Rules:
 * - Hash deduplication within 15s window.
 * - Instant silence during active phone calls (CallStateObserver).
 * - WhatsApp Business (com.whatsapp.w4b): emerald #22C55E + buying-intent lead badge + ShadowDealLedger save.
 * - Instagram (com.instagram.android): magenta #E1306C for DMs ONLY (strictly ignores likes/follows/comments/reels).
 * - OTP SMS: amber #F59E0B + local OTP extraction + 1-tap copy + 8-second privacy auto-hide.
 */
object AppAwareIslandRouter {

    const val PKG_WA_PERSONAL = "com.whatsapp"
    const val PKG_WA_BUSINESS = "com.whatsapp.w4b"
    const val PKG_INSTAGRAM = "com.instagram.android"

    const val COLOR_WA_EMERALD = 0xFF22C55E.toInt()
    const val COLOR_IG_MAGENTA = 0xFFE1306C.toInt()
    const val COLOR_OTP_AMBER = 0xFFF59E0B.toInt()
    const val COLOR_CLIPBOARD_INDIGO = 0xFF818CF8.toInt()

    const val DEDUP_WINDOW_MS = 15_000L
    const val OTP_AUTO_HIDE_MS = 8_000L
    const val DEFAULT_AUTO_HIDE_MS = 6_000L

    enum class Channel {
        WHATSAPP_BUSINESS,
        WHATSAPP_PERSONAL,
        INSTAGRAM_DM,
        OTP_SMS,
        GENERIC_MESSAGE
    }

    data class RoutedCapsule(
        val channel: Channel,
        val accentColor: Int,
        val title: String,
        val subtitle: String,
        val badgeLabel: String,
        val actionLabel: String,
        val extractedOtp: String? = null,
        val isBuyingLead: Boolean = false,
        val detectedBrand: DealBrand? = null,
        val autoHideMs: Long = DEFAULT_AUTO_HIDE_MS,
        val dedupHash: Int = 0
    )

    private val recentHashes = ConcurrentHashMap<String, Long>()

    private val igNoiseKeywords = listOf(
        "أعجب بـ", "أعجب ب", "أعجبت ب", "إعجاب", "اعجاب",
        "بدأ متابعتك", "بدأت متابعتك", "تابعك", "متابعة",
        "علّق على", "علق على", "ذكرَكَ في تعليق", "أشار إليك في تعليق",
        "نشر ريل", "بث مباشر", "قصة جديدة",
        "liked your", "liked a", "started following", "followed you",
        "commented:", "commented on", "posted a reel", "went live",
        "added to their story", "suggested for you"
    )

    private val otpContextKeywords = listOf(
        "كود", "رمز", "تحقق", "التحقق", "تفعيل", "تأكيد", "كلمة مرور لمرة واحدة",
        "otp", "verification", "verify", "passcode", "security code", "auth code",
        "بنك", "الكريمي", "كاك", "تضامن", "العمقي", "bank", "transaction"
    )

    private val smsPackages = setOf(
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.transsion.mms",
        "com.itel.mms"
    )

    private val otpCodeRegex = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

    private val importoKeywords = listOf(
        "استيراد", "الصين", "يوان", "شحن", "مورد", "جملة", "كارتون", "حاوية", "importo", "امبورتو", "إمبورتو", "alibaba", "1688"
    )

    private val yShopKeywords = listOf(
        "عطر", "عطور", "عود", "بخور", "مسك", "بكم", "كم السعر", "احجز", "اطلب", "طلب", "توصيل", "y-shop", "yshop"
    )

    fun clearDedupCacheForTesting() {
        recentHashes.clear()
    }

    fun normalizeDigits(raw: String): String {
        if (raw.isEmpty()) return raw
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            sb.append(
                when (ch) {
                    in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                    in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    fun extractOtpCode(title: String, text: String): String? {
        val combined = normalizeDigits("$title $text")
        val lower = combined.lowercase()
        // Bank and transaction names alone are not verification instructions:
        // otherwise a 4–8 digit invoice/order number is falsely exposed as a copyable OTP.
        val verificationCues = listOf("كود", "رمز", "تحقق", "التحقق", "تفعيل",
            "كلمة مرور لمرة واحدة", "otp", "verification", "verify", "passcode",
            "security code", "auth code", "one-time", "one time")
        if (verificationCues.none { lower.contains(it) }) return null
        return otpCodeRegex.find(combined)?.groupValues?.getOrNull(1)
    }

    fun isInstagramNonDmNoise(title: String, text: String): Boolean {
        val combined = "$title $text".lowercase()
        return igNoiseKeywords.any { combined.contains(it) }
    }

    fun detectLeadBrand(text: String): DealBrand? {
        val lower = text.lowercase()
        if (importoKeywords.any { lower.contains(it) }) return DealBrand.IMPORTO
        if (yShopKeywords.any { lower.contains(it) }) return DealBrand.Y_SHOP
        return null
    }

    @Synchronized fun evaluateNotification(
        packageName: String,
        title: String,
        text: String,
        nowMs: Long = MonotonicTtlClock.nowMs(),
        isInCall: Boolean = CallStateObserver.isInCall(),
        isMessageStyleOrCategory: Boolean = true,
        accountScope: String = "",
        group: Boolean = false,
        decision: CommunicationIntelligence.Decision = CommunicationIntelligence.assess(text, group),
        allowGeneric: Boolean = false
    ): RoutedCapsule? {
        if (isInCall) return null
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return null

        if (decision.silent) return null
        val sensitive = decision.kind == CommunicationIntelligence.Kind.SECURITY ||
            CommunicationIntelligence.assess("$cleanTitle $cleanText").kind == CommunicationIntelligence.Kind.SECURITY
        val visibleTitle = if (sensitive) "رسالة حساسة" else cleanTitle
        val visibleText = if (sensitive) "محتوى مخفي — افتح التطبيق" else cleanText
        // Length-prefix fields to avoid delimiter ambiguity; don't retain message content in the cache.
        val canonical = listOf(accountScope, packageName, cleanTitle, cleanText)
            .joinToString("") { "${it.length}:$it" }
        val dedupKey = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val dedupHash = dedupKey.hashCode() // legacy presentation identifier only
        val prevMs = recentHashes[dedupKey]
        if (prevMs != null && kotlin.math.abs(nowMs - prevMs) < DEDUP_WINDOW_MS) {
            return null
        }

        val capsule: RoutedCapsule? = when {
            // 1. WhatsApp Business
            packageName == PKG_WA_BUSINESS -> {
                if (!isMessageStyleOrCategory) return null
                val isLead = decision.lead && !group && !sensitive
                val brand = if (isLead) detectLeadBrand(cleanText) else null
                val leadBadge = when {
                    brand == DealBrand.IMPORTO -> "عميل محتمل • IMPORTO"
                    brand == DealBrand.Y_SHOP -> "عميل محتمل • Y-SHOP"
                    isLead -> "عميل محتمل"
                    else -> decision.kind.label
                }
                RoutedCapsule(
                    channel = Channel.WHATSAPP_BUSINESS,
                    accentColor = COLOR_WA_EMERALD,
                    title = if (isLead) "🟢 $leadBadge: $visibleTitle" else "واتساب أعمال: $visibleTitle",
                    subtitle = visibleText,
                    badgeLabel = leadBadge,
                    actionLabel = if (isLead && brand != null) "حفظ صفقة" else "فتح المحادثة",
                    isBuyingLead = isLead,
                    detectedBrand = brand,
                    autoHideMs = if(decision.score >= 80) 12_000L else DEFAULT_AUTO_HIDE_MS,
                    dedupHash = dedupHash
                )
            }

            // Personal messages never enter commerce classification or automatic reply.
            packageName == PKG_WA_PERSONAL -> {
                if(!isMessageStyleOrCategory) null
                else RoutedCapsule(Channel.WHATSAPP_PERSONAL,COLOR_WA_EMERALD,
                    "واتساب: $visibleTitle","رسالة جديدة",decision.kind.label,"فتح المحادثة",
                    autoHideMs=if(decision.score >= 80) 12_000L else DEFAULT_AUTO_HIDE_MS,dedupHash=dedupHash)
            }
            // 2. Instagram (DMs ONLY — strictly ignore likes/follows/comments/reels)
            packageName == PKG_INSTAGRAM -> {
                if (!isMessageStyleOrCategory || isInstagramNonDmNoise(cleanTitle, cleanText)) {
                    null
                } else {
                    RoutedCapsule(
                        channel = Channel.INSTAGRAM_DM,
                        accentColor = COLOR_IG_MAGENTA,
                        title = "رسالة إنستقرام: $visibleTitle",
                        subtitle = visibleText,
                        badgeLabel = "خاص IG",
                        actionLabel = "فتح الخاص",
                        autoHideMs = DEFAULT_AUTO_HIDE_MS,
                        dedupHash = dedupHash
                    )
                }
            }

            // 3. Banking / Verification OTP SMS
            else -> {
                val isSmsLike = packageName in smsPackages || packageName.contains("sms", ignoreCase = true) || packageName.contains("mms", ignoreCase = true)
                val otp = extractOtpCode(cleanTitle, cleanText)
                if (otp != null && (isSmsLike || otpContextKeywords.any { "$cleanTitle $cleanText".lowercase().contains(it) })) {
                    RoutedCapsule(
                        channel = Channel.OTP_SMS,
                        accentColor = COLOR_OTP_AMBER,
                        title = "🔐 رمز تحقق",
                        subtitle = "رسالة تحقق — الرمز مخفي",
                        badgeLabel = "OTP • 8ث",
                        actionLabel = "نسخ الكود",
                        extractedOtp = otp,
                        autoHideMs = OTP_AUTO_HIDE_MS,
                        dedupHash = dedupHash
                    )
                } else if (allowGeneric && isMessageStyleOrCategory) {
                    RoutedCapsule(Channel.GENERIC_MESSAGE, 0xFF819AB2.toInt(),
                        visibleTitle.ifBlank { "رسالة جديدة" },
                        visibleText,
                        decision.kind.label, "فتح", autoHideMs = if(decision.score >= 80) 12_000L else DEFAULT_AUTO_HIDE_MS,
                        dedupHash = dedupHash)
                } else {
                    null
                }
            }
        }

        if (capsule != null) {
            if (recentHashes.size > 200) {
                val cutoff = nowMs - DEDUP_WINDOW_MS
                recentHashes.entries.removeIf { it.value < cutoff }
            }
            if(recentHashes.size>=256) recentHashes.entries.minByOrNull{it.value}?.let{recentHashes.remove(it.key)}
            recentHashes[dedupKey] = nowMs
        }
        return capsule
    }

    fun dispatchToIsland(
        context: Context,
        packageName: String,
        title: String,
        text: String,
        pendingIntent: PendingIntent? = null,
        isMessageStyleOrCategory: Boolean = true,
        accountScope: String = "",
        group: Boolean = false
    ) {
        val appCtx = context.applicationContext
        val flags = JarvisFeatureFlags.ensureLoaded(appCtx)
        if (!flags.dynamicIslandMaster) return
        if ((appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isDeviceLocked != false) return
        val decision = CommunicationPreferences.assess(appCtx,packageName,accountScope,title,text,group)
        if (packageName == PKG_WA_BUSINESS && !flags.capsuleWaBusinessLeads) return
        if (packageName == PKG_INSTAGRAM && !flags.capsuleInstagramDm) return
        if(packageName==PKG_WA_PERSONAL && (!flags.capsuleWaPersonal ||
            (appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isDeviceLocked != false)) return
        val capsule = evaluateNotification(
            packageName = packageName,
            title = title,
            text = text,
            isMessageStyleOrCategory = isMessageStyleOrCategory,
            accountScope = accountScope, group = group, decision = decision,
            allowGeneric = CommunicationPreferences.genericEnabled(appCtx)
        ) ?: return
        if (capsule.channel != Channel.GENERIC_MESSAGE && !flags.isChannelEnabled(capsule.channel)) return
        if (!DrivingModePolicy.shouldShowIslandCapsule(DrivingModeController.currentProfile(), capsule.channel)) return

        // Event-owned presentation: do not mutate persistent organism reminder/emotion state.
        // The overlay retains its own accent and TTL; notification removal cannot reset an unrelated task.
        val onAction: () -> Unit = when (capsule.channel) {
            Channel.OTP_SMS -> {
                {
                    val code = capsule.extractedOtp.orEmpty()
                    if (code.isNotBlank()) {
                        ClipboardPulseObserver.markInternalCopy(code)
                        val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("JARVIS OTP", code))
                        Toast.makeText(appCtx, "تم نسخ رمز التحقق", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            Channel.WHATSAPP_BUSINESS -> {
                {
                    if (capsule.isBuyingLead && capsule.detectedBrand != null) {
                        JarvisExecutors.uiDb.execute {
                            runCatching {
                                val db = JarvisDb.getInstance(appCtx)
                                val now = System.currentTimeMillis()
                                ShadowDealLedger.upsertDeal(
                                    jarvisDb = db,
                                    deal = ShadowDeal(
                                        brand = capsule.detectedBrand,
                                        counterparty = title.ifBlank { "عميل واتساب" },
                                        itemSummary = text.take(120),
                                        amountYer = 0L,
                                        rawQuote = text,
                                        status = DealStatus.OPEN,
                                        followUpDueMs = now + 24L * 3_600_000L,
                                        createdAtMs = now,
                                        updatedAtMs = now
                                    )
                                )
                            }
                        }
                        Toast.makeText(appCtx, "تم حفظ العميل في دفتر الصفقات الذكي ✅", Toast.LENGTH_SHORT).show()
                    } else {
                        runCatching { pendingIntent?.send() }
                    }
                }
            }

            Channel.WHATSAPP_PERSONAL -> { { runCatching { pendingIntent?.send() }; Unit } }

            Channel.INSTAGRAM_DM, Channel.GENERIC_MESSAGE -> {
                { runCatching { pendingIntent?.send() } }
            }
        }

        JarvisDynamicIslandOverlay.showAppAwareCapsule(
            context = appCtx,
            title = capsule.title,
            subtitle = capsule.subtitle,
            accentColor = capsule.accentColor,
            actionLabel = capsule.actionLabel,
            autoHideMs = capsule.autoHideMs,
            pendingIntent = pendingIntent,
            onAction = onAction,
            socialExpression = CommunicationIntelligence.presentation(decision)
        )
    }
}
