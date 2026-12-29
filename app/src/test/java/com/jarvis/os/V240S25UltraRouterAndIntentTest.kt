package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07PowerGovernor
import com.jarvis.os.ui.cp07.Cp07SystemState
import com.jarvis.os.ui.cp07.Cp07TypingIntent
import com.jarvis.os.ui.cp07.Cp07TypingIntentClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite for JARVIS OS v2.4.0:
 * - Cp07TypingIntentClassifier (Layer 0 local intent & colors)
 * - AppAwareIslandRouter (WhatsApp Business buying intent, Instagram DM-only, OTP SMS 8s TTL, Dedup, Call silence)
 * - ClipboardPulseObserver (4s CNY/USD currency & IMPORTO supplier capture)
 * - Cp07PowerGovernor (Reduce Motion / Power Save 0% GPU enforcement)
 */
class V240S25UltraRouterAndIntentTest {

    @Before
    fun resetState() {
        AppAwareIslandRouter.clearDedupCacheForTesting()
        ClipboardPulseObserver.resetForTesting()
    }

    @Test
    fun typingIntentClassifierMapsAllFourDomainsAndExactColors() {
        val wa = Cp07TypingIntentClassifier.classify("أرسل حملة واتساب لعملاء العطور")
        assertEquals(Cp07TypingIntent.WHATSAPP_COMMERCE, wa)
        assertEquals(0xFF22C55E.toInt(), wa.colorInt)

        val curr = Cp07TypingIntentClassifier.classify("كم سعر 500 يوان بالريال من مورد الصين")
        assertEquals(Cp07TypingIntent.CURRENCY_SOURCING, curr)
        assertEquals(0xFF818CF8.toInt(), curr.colorInt)

        val rem = Cp07TypingIntentClassifier.classify("ذكّرني بموعد شحنة الساعة 5")
        assertEquals(Cp07TypingIntent.REMINDER_SCHEDULE, rem)
        assertEquals(0xFFF59E0B.toInt(), rem.colorInt)

        val act = Cp07TypingIntentClassifier.classify("افتح تطبيق الملاحظات")
        assertEquals(Cp07TypingIntent.LOCAL_ACTION, act)
        assertEquals(0xFF38BDF8.toInt(), act.colorInt)

        val neutral = Cp07TypingIntentClassifier.classify("مرحبا")
        assertEquals(Cp07TypingIntent.NEUTRAL, neutral)
    }

    @Test
    fun appAwareRouterFlagsWhatsAppBusinessBuyingLeadForYShopAndImporto() {
        val yshopLead = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_WA_BUSINESS,
            title = "أحمد العميل",
            text = "بكم سعر عطر العود الملكي؟ أريد أحجز حبتين",
            nowMs = 10_000L,
            isInCall = false
        )
        assertNotNull(yshopLead)
        assertEquals(AppAwareIslandRouter.Channel.WHATSAPP_BUSINESS, yshopLead!!.channel)
        assertEquals(AppAwareIslandRouter.COLOR_WA_EMERALD, yshopLead.accentColor)
        assertTrue(yshopLead.isBuyingLead)
        assertEquals(DealBrand.Y_SHOP, yshopLead.detectedBrand)
        assertEquals("حفظ صفقة", yshopLead.actionLabel)

        val importoLead = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_WA_BUSINESS,
            title = "شركة الخليج",
            text = "نريد استيراد كارتون شحن من الصين عبر IMPORTO",
            nowMs = 11_000L,
            isInCall = false
        )
        assertNotNull(importoLead)
        assertTrue(importoLead!!.isBuyingLead)
        assertEquals(DealBrand.IMPORTO, importoLead.detectedBrand)
    }

    @Test
    fun appAwareRouterAllowsInstagramDmOnlyAndDropsLikesFollowsComments() {
        val likeNoise = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "Instagram",
            text = "ali_99 أعجب بمنشورك",
            nowMs = 20_000L,
            isInCall = false
        )
        assertNull("Instagram likes must be ignored", likeNoise)

        val followNoise = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "Instagram",
            text = "sara_shop started following you",
            nowMs = 21_000L,
            isInCall = false
        )
        assertNull("Instagram follows must be ignored", followNoise)

        val dm = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "noor_perfumes",
            text = "السلام عليكم هل العطر متوفر اليوم؟",
            nowMs = 22_000L,
            isInCall = false
        )
        assertNotNull("Instagram DM must pass through", dm)
        assertEquals(AppAwareIslandRouter.Channel.INSTAGRAM_DM, dm!!.channel)
        assertEquals(AppAwareIslandRouter.COLOR_IG_MAGENTA, dm.accentColor)
    }

    @Test
    fun appAwareRouterExtractsOtpSmsWith8SecondAutoHideAndArabicDigits() {
        val otp = AppAwareIslandRouter.evaluateNotification(
            packageName = "com.google.android.apps.messaging",
            title = "بنك الكريمي",
            text = "رمز التحقق الخاص بك هو ٤٨٢٩١٠ لا تشاركه مع أحد",
            nowMs = 30_000L,
            isInCall = false
        )
        assertNotNull(otp)
        assertEquals(AppAwareIslandRouter.Channel.OTP_SMS, otp!!.channel)
        assertEquals(AppAwareIslandRouter.COLOR_OTP_AMBER, otp.accentColor)
        assertEquals("482910", otp.extractedOtp)
        assertEquals(AppAwareIslandRouter.OTP_AUTO_HIDE_MS, otp.autoHideMs)
        assertEquals("نسخ الكود", otp.actionLabel)
    }

    @Test
    fun appAwareRouterEnforcesHashDedupAndCallStateSilence() {
        val first = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "maha",
            text = "مرحباً بخصوص الطلب",
            nowMs = 50_000L,
            isInCall = false
        )
        assertNotNull(first)

        val dup = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "maha",
            text = "مرحباً بخصوص الطلب",
            nowMs = 55_000L,
            isInCall = false
        )
        assertNull("Duplicate notification within 15s must be dropped", dup)

        val duringCall = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_WA_BUSINESS,
            title = "عميل جديد",
            text = "أريد شراء عطر الآن",
            nowMs = 70_000L,
            isInCall = true
        )
        assertNull("Active phone call must silence island notifications", duringCall)
    }

    @Test
    fun clipboardPulseObserverParsesForeignCurrencyAndSupplierPhoneWith4SecondTtl() {
        val currency = ClipboardPulseObserver.analyzeClipboardText("السعر 100 USD شحن", nowMs = 100_000L)
        assertNotNull(currency)
        assertEquals(ClipboardPulseObserver.Kind.CURRENCY_CONVERT, currency!!.kind)
        assertEquals(4_000L, currency.autoHideMs)

        val supplier = ClipboardPulseObserver.analyzeClipboardText("+8613800138000", nowMs = 101_000L)
        assertNotNull(supplier)
        assertEquals(ClipboardPulseObserver.Kind.SUPPLIER_PHONE, supplier!!.kind)
        assertEquals(4_000L, supplier.autoHideMs)

        ClipboardPulseObserver.markInternalCopy("50 USD")
        assertNull("Self-copied text must not re-trigger pulse", ClipboardPulseObserver.analyzeClipboardText("50 USD", nowMs = 102_000L))
    }

    @Test
    fun cp07PowerGovernorEnforcesZeroGpuOnReduceMotionOrPowerSave() {
        val tier = Cp07PowerGovernor.resolveFpsTier(
            isScreenOn = true,
            isCallYieldActive = false,
            isUserInteracting = true,
            hasActiveAnimation = true,
            systemState = Cp07SystemState.LISTENING,
            isReduceMotionOrPowerSave = true
        )
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, tier)
        assertEquals(0, tier.targetFps)
        assertFalse(Cp07PowerGovernor.shouldExitThermalGuard(44.0f, isCharging = false))
        assertTrue(Cp07PowerGovernor.shouldEnterThermalGuard(45.5f, 3.80f))
    }
}
