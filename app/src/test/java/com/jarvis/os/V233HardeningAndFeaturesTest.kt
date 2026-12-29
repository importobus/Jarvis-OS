package com.jarvis.os

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite for JARVIS OS v2.3.3 hardening & features.
 * Zero Android runtime dependencies.
 */
class V233HardeningAndFeaturesTest {

    @After
    fun tearDown() {
        AmbientCompanionEngine.disarm()
    }

    // --- 1. HumanGestureEngine ---

    @Test
    fun humanGestureEngine_easeInOutQuint_endpointsAndMidpoint() {
        assertEquals(0f, HumanGestureEngine.easeInOutQuint(0f), 0.0001f)
        assertEquals(1f, HumanGestureEngine.easeInOutQuint(1f), 0.0001f)
        val mid = HumanGestureEngine.easeInOutQuint(0.5f)
        assertEquals(0.5f, mid, 0.001f)
    }

    @Test
    fun humanGestureEngine_cubicBezier_endpoints() {
        val p0 = HumanGestureEngine.Point2F(0f, 100f)
        val p1 = HumanGestureEngine.Point2F(250f, 120f)
        val p2 = HumanGestureEngine.Point2F(750f, 180f)
        val p3 = HumanGestureEngine.Point2F(1000f, 200f)
        val start = HumanGestureEngine.cubicBezier(p0, p1, p2, p3, 0f)
        val end = HumanGestureEngine.cubicBezier(p0, p1, p2, p3, 1f)
        assertEquals(0f, start.x, 0.001f)
        assertEquals(100f, start.y, 0.001f)
        assertEquals(1000f, end.x, 0.001f)
        assertEquals(200f, end.y, 0.001f)
    }

    @Test
    fun humanGestureEngine_clampXOutsideEdgeZones_respects48dpMargin() {
        val screenWidth = 1080
        val density = 2.0f
        val minMargin = 48f * density // 96px

        val clampedLeft = HumanGestureEngine.clampXOutsideEdgeZones(10f, screenWidth, density)
        val clampedRight = HumanGestureEngine.clampXOutsideEdgeZones(screenWidth - 10f, screenWidth, density)
        val center = HumanGestureEngine.clampXOutsideEdgeZones(screenWidth / 2f, screenWidth, density)

        assertTrue("Left edge must be >= $minMargin px, got $clampedLeft", clampedLeft >= minMargin)
        assertTrue(
            "Right edge must be <= ${screenWidth - minMargin} px, got $clampedRight",
            clampedRight <= screenWidth - minMargin
        )
        assertEquals(screenWidth / 2f, center, 0.001f)
    }

    @Test
    fun humanGestureEngine_computeVoiceCancelDirection_matchesLayoutDirection() {
        assertTrue(
            "RTL cancel drag should move right (> 0)",
            HumanGestureEngine.computeVoiceCancelDirection(true) > 0f
        )
        assertTrue(
            "LTR cancel drag should move left (< 0)",
            HumanGestureEngine.computeVoiceCancelDirection(false) < 0f
        )
    }

    @Test
    fun humanGestureEngine_computeSwipeToReplyVector_directionAndSafeEdges() {
        val screenWidth = 1080
        val density = 2.0f
        val minMargin = 48f * density // 96px

        val (rtlStart, rtlEnd) = HumanGestureEngine.computeSwipeToReplyVector(
            bubbleLeft = 200f,
            bubbleRight = 900f,
            bubbleCenterY = 1200f,
            screenW = screenWidth,
            density = density,
            isRtl = true
        )
        assertTrue("RTL swipe-to-reply must move left (endX < startX)", rtlEnd.x < rtlStart.x)
        assertTrue("RTL startX must stay outside edge zone", rtlStart.x >= minMargin && rtlStart.x <= screenWidth - minMargin)
        assertTrue("RTL endX must stay outside edge zone", rtlEnd.x >= minMargin && rtlEnd.x <= screenWidth - minMargin)

        val (ltrStart, ltrEnd) = HumanGestureEngine.computeSwipeToReplyVector(
            bubbleLeft = 200f,
            bubbleRight = 900f,
            bubbleCenterY = 1200f,
            screenW = screenWidth,
            density = density,
            isRtl = false
        )
        assertTrue("LTR swipe-to-reply must move right (endX > startX)", ltrEnd.x > ltrStart.x)
        assertTrue("LTR startX must stay outside edge zone", ltrStart.x >= minMargin && ltrStart.x <= screenWidth - minMargin)
        assertTrue("LTR endX must stay outside edge zone", ltrEnd.x >= minMargin && ltrEnd.x <= screenWidth - minMargin)
    }

    @Test
    fun humanGestureEngine_resolveLongPressDurationMs_withinHumanRange() {
        val duration = HumanGestureEngine.resolveLongPressDurationMs()
        assertTrue(
            "Long press duration must be in 650..850ms, got $duration",
            duration in 650L..850L
        )
    }

    // --- 2. ArabicTtsNormalizer.splitForTts ---

    @Test
    fun arabicTtsNormalizer_splitForTts_splitsLongTextWithoutDataLoss() {
        val sentence = "مرحباً بك في نظام جارفيس الذكي لإدارة الأعمال والطلبات اليومية بسرعة عالية ودقة ممتازة."
        val longText = (1..8).joinToString(" ") { sentence }
        assertTrue("Test input must exceed 500 chars", longText.length > 500)

        val chunks = ArabicTtsNormalizer.splitForTts(longText, maxChunkChars = 220)
        assertTrue("Expected multiple chunks for long text", chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("Chunk length ${chunk.length} exceeds 220 chars: $chunk", chunk.length <= 220)
            assertTrue("Chunk should not be blank", chunk.isNotBlank())
        }

        val rejoined = chunks.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        val expected = ArabicTtsNormalizer.normalize(longText).replace(Regex("\\s+"), " ").trim()
        assertEquals("Rejoined chunks must preserve full content", expected, rejoined)
    }

    // --- 3. VoiceEngineRouter.selectSttChain ---

    @Test
    fun voiceEngineRouter_selectSttChain_offlineExcludesGeminiLive() {
        val chain = VoiceEngineRouter.selectSttChain(
            preferred = SttEngineMode.GEMINI_LIVE,
            isOnline = false,
            hasWhisperNative = false,
            hasWhisperBridge = true,
            hasAndroidOnDevice = true
        )
        assertTrue("Offline chain must include WHISPER_LOCAL", chain.any { it.name.contains("WHISPER") })
        assertTrue("Offline chain must include ANDROID_OFFLINE", chain.any { it.name.contains("ANDROID_OFFLINE") })
        assertFalse("Offline chain must NOT include GEMINI_LIVE", chain.any { it.name.contains("GEMINI_LIVE") })
        assertTrue(
            "WHISPER_LOCAL should precede ANDROID_OFFLINE",
            chain.indexOfFirst { it.name.contains("WHISPER") } <
                chain.indexOfFirst { it.name.contains("ANDROID_OFFLINE") }
        )
    }

    @Test
    fun voiceEngineRouter_selectSttChain_onlineIncludesGeminiLive() {
        val chain = VoiceEngineRouter.selectSttChain(
            preferred = SttEngineMode.GEMINI_LIVE,
            isOnline = true,
            hasWhisperNative = false,
            hasWhisperBridge = true,
            hasAndroidOnDevice = true
        )
        assertTrue("Online chain should be non-empty", chain.isNotEmpty())
        assertTrue("Online chain should include GEMINI_LIVE", chain.any { it.name.contains("GEMINI_LIVE") })
    }

    // --- 4. WaSelectorConfig.isBlockedSafetyText ---

    @Test
    fun waSelectorConfig_isBlockedSafetyText_distinguishesDisplayFromBlockedTerms() {
        assertFalse("\"display\" must NOT be falsely blocked", WaSelectorConfig.isBlockedSafetyText("display"))
        assertTrue("\"pay\" must be blocked", WaSelectorConfig.isBlockedSafetyText("pay"))
        assertTrue("\"دفع\" must be blocked", WaSelectorConfig.isBlockedSafetyText("دفع"))
        assertTrue("\"broadcast\" must be blocked", WaSelectorConfig.isBlockedSafetyText("broadcast"))
        assertTrue("\"بث\" must be blocked", WaSelectorConfig.isBlockedSafetyText("بث"))
    }

    // --- 5. CurrencyAndUnitParser ---

    @Test
    fun currencyAndUnitParser_extractPrices_parsesRmbAndUsd() {
        val prices = CurrencyAndUnitParser.extractPrices("100ml bottle 18.5¥ or \$12")
        assertTrue("Expected at least 2 extracted prices, got $prices", prices.size >= 2)

        val hasRmb = prices.any { it.currency == "RMB" && kotlin.math.abs(it.amount - 18.5) < 0.001 }
        val hasUsd = prices.any { it.currency == "USD" && kotlin.math.abs(it.amount - 12.0) < 0.001 }
        assertTrue("Expected 18.5 RMB in $prices", hasRmb)
        assertTrue("Expected 12.0 USD in $prices", hasUsd)
    }

    @Test
    fun currencyAndUnitParser_convertToYerAndApplyMargin() {
        val yerFromUsd = CurrencyAndUnitParser.convertToYer(10.0, "USD")
        val yerFromRmb = CurrencyAndUnitParser.convertToYer(10.0, "RMB")
        assertTrue("Expected positive YER conversion for USD", yerFromUsd > 0.0)
        assertTrue("Expected positive YER conversion for RMB", yerFromRmb > 0.0)

        val withMargin = CurrencyAndUnitParser.applyMargin(1000.0, 25.0)
        assertEquals(1250.0, withMargin, 0.001)
    }

    // --- 6. WaCommerceController.scoreBuyingIntent ---

    @Test
    fun waCommerceController_scoreBuyingIntent_classifiesArabicQueries() {
        assertEquals("PRICE_ASK", WaCommerceController.scoreBuyingIntent("بكم العطر؟"))
        assertEquals("ORDER_SHIPPING", WaCommerceController.scoreBuyingIntent("عندكم توصيل صنعاء؟"))
        assertEquals("B2B_IMPORTO", WaCommerceController.scoreBuyingIntent("أبغى استيراد جملة من الصين"))
        assertNull(WaCommerceController.scoreBuyingIntent("السلام عليكم"))
    }

    // --- 7. AmbientCompanionEngine.scrubPrivacyForBuffer ---

    @Test
    fun ambientCompanionEngine_scrubPrivacyForBuffer_scrubsOtpPhoneAndTruncates() {
        val raw = "رمز التحقق ١٢٣٤٥٦ ورقم الهاتف 771234567 " + "أ".repeat(300)
        val scrubbed = AmbientCompanionEngine.scrubPrivacyForBuffer(raw)

        assertFalse("Arabic-Indic OTP must be scrubbed: $scrubbed", scrubbed.contains("١٢٣٤٥٦"))
        assertFalse("Normalized OTP must be scrubbed: $scrubbed", scrubbed.contains("123456"))
        assertFalse("Phone number must be scrubbed: $scrubbed", scrubbed.contains("771234567"))
        assertTrue("Scrubbed buffer entry must be <= 240 chars, got ${scrubbed.length}", scrubbed.length <= 240)
    }

    // --- 8. JarvisNotificationService.normalizeArabicDigits ---

    @Test
    fun jarvisNotificationService_normalizeArabicDigits_convertsArabicIndic() {
        assertEquals(
            "كود التفعيل 123456",
            JarvisNotificationService.normalizeArabicDigits("كود التفعيل ١٢٣٤٥٦")
        )
    }

    // --- 9. WorkVaultRepository.isSafeFileName ---

    @Test
    fun workVaultRepository_isSafeFileName_blocksTraversalAndEmpty() {
        assertTrue(WorkVaultRepository.isSafeFileName("invoice_1.pdf"))
        assertFalse(WorkVaultRepository.isSafeFileName("../secret.db"))
        assertFalse(WorkVaultRepository.isSafeFileName("a/b.txt"))
        assertFalse(WorkVaultRepository.isSafeFileName(""))
    }

    // --- 10. JarvisDb.containsWholeToken ---

    @Test
    fun jarvisDb_containsWholeToken_matchesExactWordBoundary() {
        assertTrue(JarvisDb.containsWholeToken("محمد علي احمد", "علي"))
        assertFalse(JarvisDb.containsWholeToken("تعليم ومعلومات على الورق", "علي"))
    }
}
