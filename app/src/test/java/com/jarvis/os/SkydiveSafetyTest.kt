package com.jarvis.os

import jarvis.core.TextNorm

import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveSafetyTest {

    @Test
    fun parseOpenAndSearch_arabic() {
        val step = SkydiveEngine.parseStep("روح لكروم وابحث عن أسباب الزكام المزمن")
        assertTrue(step is SkydiveEngine.ParsedStep.OpenAndSearch)
        val s = step as SkydiveEngine.ParsedStep.OpenAndSearch
        assertTrue(s.appName.contains("كروم"))
        assertTrue(s.query.contains("الزكام"))
    }

    @Test
    fun parseOpenAndSearch_instagramArabic() {
        val step = SkydiveEngine.parseStep("افتح انستغرام وابحث عن متجر عطور")
        assertTrue(step is SkydiveEngine.ParsedStep.OpenAndSearch)
        val s = step as SkydiveEngine.ParsedStep.OpenAndSearch
        assertTrue(s.appName.contains("انستغرام"))
        assertTrue(s.query.contains("عطور"))
    }

    @Test
    fun parseSearchOnly_arabic() {
        val step = SkydiveEngine.parseStep("ابحث عن أسلاك إنترنت")
        assertTrue(step is SkydiveEngine.ParsedStep.Search)
    }

    @Test
    fun parseOpenApp_alibaba() {
        val step = SkydiveEngine.parseStep("ادخل على علي بابا")
        assertTrue(step is SkydiveEngine.ParsedStep.OpenApp)
    }

    @Test
    fun parseStop_closesSession() {
        assertTrue(SkydiveEngine.parseStep("خلاص") is SkydiveEngine.ParsedStep.Stop)
        assertTrue(SkydiveEngine.parseStep("طارئ") is SkydiveEngine.ParsedStep.Stop)
    }

    @Test
    fun dangerousLabels_areBlocked() {
        assertTrue(SkydiveEngine.isDangerousLabel("تأكيد الطلب"))
        assertTrue(SkydiveEngine.isDangerousLabel("Buy Now"))
        assertTrue(SkydiveEngine.isDangerousLabel("دفع الآن"))
        assertTrue(SkydiveEngine.isDangerousLabel("Delete Account"))
        assertFalse(SkydiveEngine.isDangerousLabel("بحث"))
        assertFalse(SkydiveEngine.isDangerousLabel("أسلاك إنترنت"))
    }

    @Test
    fun broadcastAndPaymentScreens_areBlocked() {
        assertTrue(ActionEngine.isForbiddenBroadcastText("New business broadcast", myStatusVisible = false))
        assertFalse(ActionEngine.isForbiddenBroadcastText("New business broadcast", myStatusVisible = true))
        assertTrue(ActionEngine.isForbiddenBroadcastText("Estimated total $19.19", myStatusVisible = true))
        assertTrue(ActionEngine.isForbiddenBroadcastText("MasterCard 6668", myStatusVisible = true))
        assertTrue(ActionEngine.isForbiddenBroadcastText("Suggested audiences", myStatusVisible = true))
        assertTrue(ActionEngine.isForbiddenBroadcastText("Ad account restricted", myStatusVisible = false))
        assertTrue(ActionEngine.isForbiddenBroadcastText("بث تجاري جديد", myStatusVisible = false))
        assertFalse(ActionEngine.isForbiddenBroadcastText("My status", myStatusVisible = true))
        assertFalse(ActionEngine.isForbiddenBroadcastText("حالتي", myStatusVisible = true))
    }

    @Test
    fun callParsing_spokenSimAndDirectNumber() {
        val phone = CommandGrammar.extractDirectPhoneNumber("+966 50 437 0319 من شريحة واحد")
        assertTrue(phone == "+966504370319")
        val p1 = CommandGrammar.parseCallForTest("حبي من شريحة واحد")
        assertTrue(p1.simSlot == 1)
        val p2 = CommandGrammar.parseCallForTest("حبي من شريحة اثنين")
        assertTrue(p2.simSlot == 2)
    }

    @Test
    fun parseOpenApp_extendedArabicPrefixes() {
        assertTrue(SkydiveEngine.parseStep("شغل تطبيق علي بابا") is SkydiveEngine.ParsedStep.OpenApp)
        assertTrue(SkydiveEngine.parseStep("افتح لي كروم") is SkydiveEngine.ParsedStep.OpenApp)
    }

    @Test
    fun geminiLiveSetup_enforcesAudioOnlyAndTopLevelTranscription() {
        val setup = GeminiLiveClient.buildSetupJson("gemini-live-1").getJSONObject("setup")
        assertTrue(setup.getString("model") == "models/gemini-live-1")
        val mods = setup.getJSONObject("generationConfig").getJSONArray("responseModalities")
        assertTrue(mods.length() == 1 && mods.getString(0) == "AUDIO")
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertTrue(setup.has("tools"))
        assertTrue(setup.has("contextWindowCompression"))

        val decls = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        var checkedZeroArg = false
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            if (fn.getString("name") == "device_status" || fn.getString("name") == "list_pending_replies") {
                assertFalse(fn.has("parameters"))
                checkedZeroArg = true
            }
        }
        assertTrue(checkedZeroArg)

        val binFrame = "{\"setupComplete\":{}}".encodeUtf8()
        assertTrue(GeminiLiveClient.decodeFrameText(binFrame).contains("setupComplete"))
    }

    @Test
    fun scriptBoundarySpacerAndBestSearchToken_v152() {
        val spaced = ActionEngine.splitScriptBoundaries("1السوق المفتوحOM Group")
        assertTrue(spaced.contains("1 السوق"))
        assertTrue(spaced.contains("المفتوح OM"))
        val token = ActionEngine.extractBestSearchToken("1️⃣السوق المفتوحOM Group")
        assertTrue(token == "السوق المفتوح")
        val tatweel1 = ActionEngine.cleanSearchQueryPreserveTatweel("حـراج عــدن")
        assertTrue(tatweel1 == "حـراج عــدن")
        val tatweel2 = ActionEngine.cleanSearchQueryPreserveTatweel("حـراج شـبوة 🛒")
        assertTrue(tatweel2 == "حـراج شـبوة")
    }

    @Test
    fun skydiveContextualInAppSearch_extractsCleanQuery() {
        val step = SkydiveEngine.parseStep("ابحث في تطبيق علي بابا اللي هو مفتوح الان عن شوز")
        assertTrue(step is SkydiveEngine.ParsedStep.Search)
        assertTrue((step as SkydiveEngine.ParsedStep.Search).query == "شوز")
    }

    @Test
    fun bilingualAppLauncher_transliterationAndSimilarity() {
        val latin = AppLauncherHelper.toCompactLatin("تيمو")
        assertTrue(latin.isNotEmpty())
        assertTrue(AppLauncherHelper.normalizedSimilarity("temu", "temu") == 1.0)
        assertTrue(AppLauncherHelper.normalizedSimilarity("alibaba", "alibba") >= 0.72)
        assertFalse(AppLauncherHelper.normalizedSimilarity("chrome", "whatsapp") >= 0.72)
    }

    @Test
    fun appLauncherMatchesAlias_wordBoundaryPreventsFalsePositives() {
        assertTrue(AppLauncherHelper.matchesAlias(TextNorm.key("انستغرام"), "انستغرام"))
        assertTrue(AppLauncherHelper.matchesAlias(TextNorm.key("افتح x"), "x"))
        assertFalse(AppLauncherHelper.matchesAlias(TextNorm.key("excel"), "x"))
        assertFalse(AppLauncherHelper.matchesAlias(TextNorm.key("figma"), "ig"))
        assertTrue(AppLauncherHelper.matchesAlias(TextNorm.key("ig"), "ig"))
    }

    @Test
    fun screenCacheFreshness_respectsTtlAndPackage() {
        assertTrue(ActionEngine.isScreenCacheFresh(10_000L, 50_000L, 90_000L, "com.whatsapp.w4b", ""))
        assertFalse(ActionEngine.isScreenCacheFresh(10_000L, 120_000L, 90_000L, "com.whatsapp.w4b", ""))
        assertFalse(ActionEngine.isScreenCacheFresh(0L, 50_000L, 90_000L, "com.whatsapp.w4b", ""))
    }

    @Test
    fun notifDedupContentHash_isDeterministicAcrossWhitespace() {
        val h1 = JarvisDb.computeContentHash("UserHandle{0}", "com.whatsapp.w4b", "أحمد", "مرحبا بك")
        val h2 = JarvisDb.computeContentHash("UserHandle{0}", "com.whatsapp.w4b", "احمد", "مرحبا   بك")
        assertTrue(h1.length == 64 && h1 == h2)
    }

    @Test
    fun alibabaRotatingSearchBarDetectedByTier4() {
        val candidates = listOf(
            ActionEngine.SearchCandidateInfo(
                id = "cam", viewId = "com.alibaba:id/iv_camera_search", text = "", contentDesc = "Camera search",
                isEditable = false, isClickable = true, isVisible = true, left = 40, top = 120, right = 130, bottom = 210
            ),
            ActionEngine.SearchCandidateInfo(
                id = "bar", viewId = "com.alibaba:id/tv_rotating_keyword", text = "cloud managed switch", contentDesc = "",
                isEditable = false, isClickable = true, isVisible = true, left = 60, top = 110, right = 1000, bottom = 220
            )
        )
        val best = ActionEngine.pickBestSearchCandidate(candidates, 1080, 2400)
        assertNotNull(best)
        assertEquals("bar", best?.id)
    }

    @Test
    fun editableFieldBeatsViewIdAndTier4() {
        val candidates = listOf(
            ActionEngine.SearchCandidateInfo(
                id = "tier4", viewId = "com.app:id/bar", text = "shoes", contentDesc = "",
                isEditable = false, isClickable = true, isVisible = true, left = 50, top = 120, right = 1000, bottom = 220
            ),
            ActionEngine.SearchCandidateInfo(
                id = "edit", viewId = "com.app:id/input", text = "", contentDesc = "",
                isEditable = true, isClickable = true, isVisible = true, left = 50, top = 120, right = 900, bottom = 220
            )
        )
        val best = ActionEngine.pickBestSearchCandidate(candidates, 1080, 2400)
        assertEquals("edit", best?.id)
    }

    @Test
    fun invisibleAndExcludedIconsAreRejected() {
        val invisible = ActionEngine.SearchCandidateInfo(
            id = "inv", viewId = "com.app:id/search_bar", text = "Search", contentDesc = "Search",
            isEditable = true, isClickable = true, isVisible = false, left = 50, top = 120, right = 900, bottom = 220
        )
        val mic = ActionEngine.SearchCandidateInfo(
            id = "mic", viewId = "com.app:id/voice_search_btn", text = "", contentDesc = "Voice search",
            isEditable = false, isClickable = true, isVisible = true, left = 800, top = 120, right = 920, bottom = 220
        )
        assertEquals(0, ActionEngine.classifySearchCandidate(invisible, 1080, 2400))
        assertEquals(0, ActionEngine.classifySearchCandidate(mic, 1080, 2400))
    }

    @Test
    fun voiceErrorMapperReturnsCleanArabicForSocketException() {
        val msg = VoiceErrorMapper.mapThrowable(java.net.SocketException("Software caused connection abort"))
        assertTrue(msg.contains("انقطع الاتصال"))
        assertTrue(VoiceErrorMapper.isRetryableNetwork(java.net.SocketException("reset")))
    }

    @Test
    fun aiCursorOverlay_cubicEaseOutAndInterpolation() {
        assertEquals(0f, AiCursorOverlay.cubicEaseOut(0f), 0.001f)
        assertEquals(1f, AiCursorOverlay.cubicEaseOut(1f), 0.001f)
        assertTrue(AiCursorOverlay.cubicEaseOut(0.5f) > 0.8f)
        val mid = AiCursorOverlay.interpolatePoint(
            AiCursorOverlay.Point2F(0f, 0f),
            AiCursorOverlay.Point2F(100f, 200f),
            1f
        )
        assertEquals(100f, mid.x, 0.01f)
        assertEquals(200f, mid.y, 0.01f)
    }

    @Test
    fun aiCursorOverlay_clampingAndWindowOriginOffset() {
        val clamped = AiCursorOverlay.clampToScreen(-50f, 3000f, 1080, 2400, marginPx = 10f)
        assertEquals(10f, clamped.x, 0.01f)
        assertEquals(2390f, clamped.y, 0.01f)
        val shifted = AiCursorOverlay.applyWindowOriginOffset(540f, 1200f, 0, 80)
        assertEquals(540f, shifted.x, 0.01f)
        assertEquals(1120f, shifted.y, 0.01f)
    }

    @Test
    fun aiCursorOverlay_pillAnchorFlipsAtEdges() {
        val nearRightBottom = AiCursorOverlay.computePillAnchor(
            cursorX = 1040f, cursorY = 2360f, pillW = 240f, pillH = 64f,
            screenW = 1080, screenH = 2400
        )
        assertTrue(nearRightBottom.x + 240f <= 1080f)
        assertTrue(nearRightBottom.y + 64f <= 2400f)
        assertTrue(nearRightBottom.x >= 0f && nearRightBottom.y >= 0f)
    }

    @Test
    fun aiCursorOverlay_scrollEndpointsAndDuration() {
        val (downStart, downEnd) = AiCursorOverlay.computeScrollDragEndpoints(1080, 2400, forward = true)
        assertTrue(downStart.y > downEnd.y)
        val (upStart, upEnd) = AiCursorOverlay.computeScrollDragEndpoints(1080, 2400, forward = false)
        assertTrue(upStart.y < upEnd.y)
        assertEquals(0L, AiCursorOverlay.resolveGlideDurationMs(500f, fastMode = false, reducedMotion = true))
        assertTrue(AiCursorOverlay.resolveGlideDurationMs(800f, fastMode = true) < AiCursorOverlay.resolveGlideDurationMs(800f, fastMode = false))
    }

    @Test
    fun aiCursorOverlay_formatActionLabelArabic() {
        assertTrue(AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.TAP, "بحث").contains("بحث"))
        assertTrue(AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.TYPE, "عطور").contains("عطور"))
        assertTrue(AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.SCROLL_DOWN, null).contains("تمرير"))
    }

    @Test
    fun multiWindowSelection_prefersExpectedExternalApp() {
        val appType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        val imeType = android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
        val windows = listOf(
            ActionEngine.WindowEntry("com.jarvis.os", appType, 3, isFocused = false, isActive = false),
            ActionEngine.WindowEntry("com.google.android.inputmethod.latin", imeType, 4, isFocused = true, isActive = true),
            ActionEngine.WindowEntry("com.instagram.android", appType, 2, isFocused = true, isActive = true)
        )
        val idx = ActionEngine.selectPreferredAppWindowIndex(windows, "com.jarvis.os", "com.instagram.android")
        assertEquals(2, idx)
    }

    @Test
    fun aiVoiceOrbView_rmsAndPcmAmplitudeNormalization() {
        assertEquals(0.10f, AiVoiceOrbView.normalizeRmsDb(-2f), 0.001f)
        assertEquals(1f, AiVoiceOrbView.normalizeRmsDb(10f), 0.001f)
        val mid = AiVoiceOrbView.normalizeRmsDb(4f)
        assertTrue(mid in 0.4f..0.6f)

        val silence = ByteArray(64)
        assertEquals(0.08f, AiVoiceOrbView.computePcm16RmsNormalized(silence, silence.size), 0.001f)

        // Loud 16-bit little-endian PCM signal (~16000)
        val loud = ByteArray(64)
        for (i in 0 until 64 step 2) {
            loud[i] = 0x80.toByte()
            loud[i + 1] = 0x3E.toByte()
        }
        assertTrue(AiVoiceOrbView.computePcm16RmsNormalized(loud, loud.size) > 0.7f)
    }

    @Test
    fun aiCursorOverlay_backAndDoneLabels() {
        assertTrue(AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.BACK, null).contains("رجوع"))
        assertTrue(AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.DONE, "تم البحث").contains("تم البحث"))
    }

    @Test
    fun skydive_tapFirstResultAndNoBareDirectionHijack() {
        val firstRes = SkydiveEngine.parseStep("افتح أول نتيجة")
        assertTrue(firstRes is SkydiveEngine.ParsedStep.TapFirstResult)

        val memorySentence = SkydiveEngine.parseStep("تذكر الموعد تحت المكتب غداً")
        assertTrue(memorySentence is SkydiveEngine.ParsedStep.Unknown)
    }

    @Test
    fun phoneDedupKey_andCleanGroupTitle() {
        assertEquals(
            PhoneContactsHelper.phoneDedupKey("+967 771 234 567"),
            PhoneContactsHelper.phoneDedupKey("0771-234-567")
        )
        assertEquals(
            "عروض صنعاء",
            JarvisNotificationService.cleanGroupTitle("عروض صنعاء (3 messages)")
        )
    }

    @Test
    fun searchCandidate_hintTextBoostsEditableSearchField() {
        val withHint = ActionEngine.SearchCandidateInfo(
            id = "h1", viewId = "", text = "", contentDesc = "",
            isEditable = true, isClickable = true, isVisible = true,
            left = 40, top = 120, right = 900, bottom = 220,
            hintText = "ابحث عن منتجات"
        )
        assertTrue(ActionEngine.classifySearchCandidate(withHint, 1080, 2400) >= 85)
    }

    @Test
    fun skydiveNeedsExternalForeground_classifiesStepsCorrectly() {
        assertTrue(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.Search("شوز")))
        assertTrue(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.TapText("بحث")))
        assertTrue(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.Scroll(true)))
        assertTrue(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.GoBack))
        assertTrue(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.ReadScreen))
        assertFalse(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.OpenApp("علي بابا")))
        assertFalse(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.OpenAndSearch("علي بابا", "شوز")))
        assertFalse(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.WhereAmI))
        assertFalse(SkydiveEngine.needsExternalForeground(SkydiveEngine.ParsedStep.Stop))
    }

    @Test
    fun stopSession_releasesAutomationSupervisorLeaseImmediately() {
        AutomationSupervisor.forceClear()
        assertTrue(AutomationSupervisor.tryAcquire("SKYDIVE"))
        assertEquals("SKYDIVE", AutomationSupervisor.currentOwner())
        SkydiveEngine.stopSession(null, "test release")
        assertFalse(AutomationSupervisor.isBusy())
    }

    @Test
    fun actionEngineHandoff_takesOverIdleSkydiveLeaseCleanly() {
        AutomationSupervisor.forceClear()
        SkydiveEngine.stopSession(null, "idle")
        assertTrue(AutomationSupervisor.tryAcquire("SKYDIVE"))
        assertTrue(ActionEngine.tryAcquireWithSkydiveHandoff("INDEX_GROUPS"))
        assertEquals("INDEX_GROUPS", AutomationSupervisor.currentOwner())
        AutomationSupervisor.forceClear()
    }
}
