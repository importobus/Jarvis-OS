package com.jarvis.os

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V232UpgradeTest {

    @After
    fun tearDown() {
        AmbientCompanionEngine.disarm()
    }

    // --- ArabicTtsNormalizer ---

    @Test
    fun arabicTtsNormalizer_convertsUsdCurrency() {
        val out = ArabicTtsNormalizer.normalize("السعر \$150 فقط")
        assertTrue("Expected spoken dollars in: $out", out.contains("150 دولار"))
        assertFalse("Dollar sign should be removed in: $out", out.contains("$"))
    }

    @Test
    fun arabicTtsNormalizer_convertsSarCurrency() {
        val out = ArabicTtsNormalizer.normalize("الإجمالي 150 ر.س")
        assertTrue("Expected spoken riyals in: $out", out.contains("150 ريال"))
    }

    @Test
    fun arabicTtsNormalizer_convertsTimeExpression() {
        val out = ArabicTtsNormalizer.normalize("المنبه الساعة 12:30")
        assertTrue("Expected spoken time in: $out", out.contains("12 و30 دقيقة"))
    }

    @Test
    fun arabicTtsNormalizer_convertsPercentage() {
        val out = ArabicTtsNormalizer.normalize("البطارية 85%")
        assertTrue("Expected spoken percentage in: $out", out.contains("85 بالمئة"))
        assertFalse("Percent symbol should be removed in: $out", out.contains("%"))
    }

    @Test
    fun arabicTtsNormalizer_stripsMarkdownAndEmojis() {
        val out = ArabicTtsNormalizer.normalize("**مرحباً** 🚀\n- ✅ جاهز")
        assertFalse("Markdown asterisks should be stripped: $out", out.contains("*"))
        assertFalse("Emoji should be stripped: $out", out.contains("🚀"))
        assertFalse("Checkmark emoji should be stripped: $out", out.contains("✅"))
        assertTrue("Arabic text should remain: $out", out.contains("مرحباً") && out.contains("جاهز"))
    }

    // --- UniversalCardParser ---

    @Test
    fun universalCardParser_classifyRegion_mapsCornersAndCenter() {
        assertEquals(SpatialRegion.TOP_LEFT, UniversalCardParser.classifyRegion(100f, 100f, 1080, 2400))
        assertEquals(SpatialRegion.CENTER, UniversalCardParser.classifyRegion(540f, 1200f, 1080, 2400))
        assertEquals(SpatialRegion.BOTTOM_RIGHT, UniversalCardParser.classifyRegion(980f, 2250f, 1080, 2400))
    }

    @Test
    fun universalCardParser_inferTextRole_priceAndMoq() {
        assertEquals(SemanticRole.PRICE, UniversalCardParser.inferTextRole("\$12.50", "tv_price", false))
        assertEquals(SemanticRole.MOQ, UniversalCardParser.inferTextRole("Min. order: 50 pieces", "tv_moq", false))
    }

    @Test
    fun universalCardParser_inferTextRole_durationAndViewCount() {
        assertEquals(SemanticRole.DURATION, UniversalCardParser.inferTextRole("12:34", "time_overlay", false))
        assertEquals(SemanticRole.VIEW_COUNT, UniversalCardParser.inferTextRole("1.2M views", "subtitle", false))
    }

    @Test
    fun universalCardParser_inferTextRole_avatarPreview() {
        assertEquals(
            SemanticRole.AVATAR_PREVIEW,
            UniversalCardParser.inferTextRole("صورة أحمد", "contact_photo", false)
        )
    }

    // --- VoiceEngineRouter ---

    @Test
    fun voiceEngineRouter_selectActiveMode_onlineKeepsGeminiLive() {
        val mode = VoiceEngineRouter.selectActiveMode(
            preferred = VoiceEngineMode.GEMINI_LIVE,
            isOnline = true,
            hasSherpaTts = true,
            hasLocalWhisper = true
        )
        assertEquals(VoiceEngineMode.GEMINI_LIVE, mode)
    }

    @Test
    fun voiceEngineRouter_selectActiveMode_offlineFallsBackToWhisperThenSherpaThenAndroid() {
        assertEquals(
            VoiceEngineMode.LOCAL_WHISPER_BRIDGE,
            VoiceEngineRouter.selectActiveMode(
                preferred = VoiceEngineMode.GEMINI_LIVE,
                isOnline = false,
                hasSherpaTts = true,
                hasLocalWhisper = true
            )
        )
        assertEquals(
            VoiceEngineMode.PIPER_SHERPA_OFFLINE,
            VoiceEngineRouter.selectActiveMode(
                preferred = VoiceEngineMode.GEMINI_LIVE,
                isOnline = false,
                hasSherpaTts = true,
                hasLocalWhisper = false
            )
        )
        assertEquals(
            VoiceEngineMode.ANDROID_OFFLINE,
            VoiceEngineRouter.selectActiveMode(
                preferred = VoiceEngineMode.GEMINI_LIVE,
                isOnline = false,
                hasSherpaTts = false,
                hasLocalWhisper = false
            )
        )
    }

    @Test
    fun voiceEngineRouter_selectActiveMode_honorsMissingLocalEngines() {
        assertEquals(
            VoiceEngineMode.ANDROID_OFFLINE,
            VoiceEngineRouter.selectActiveMode(
                preferred = VoiceEngineMode.PIPER_SHERPA_OFFLINE,
                isOnline = true,
                hasSherpaTts = false,
                hasLocalWhisper = false
            )
        )
        assertEquals(
            VoiceEngineMode.PIPER_SHERPA_OFFLINE,
            VoiceEngineRouter.selectActiveMode(
                preferred = VoiceEngineMode.LOCAL_WHISPER_BRIDGE,
                isOnline = false,
                hasSherpaTts = true,
                hasLocalWhisper = false
            )
        )
    }

    // --- AmbientCompanionEngine ---

    @Test
    fun ambientCompanion_ignoresInputWhenOff() {
        AmbientCompanionEngine.disarm()
        assertFalse(AmbientCompanionEngine.isArmed())
        assertEquals(CompanionMode.OFF, AmbientCompanionEngine.currentMode())
        AmbientCompanionEngine.appendObservedText("YouTube", "line ignored while off")
        assertEquals(0, AmbientCompanionEngine.bufferSize())
        assertNull(AmbientCompanionEngine.buildManualSummaryPrompt())
    }

    @Test
    fun ambientCompanion_deduplicatesConsecutiveIdenticalLines() {
        AmbientCompanionEngine.arm(CompanionMode.VIDEO_NOTES)
        AmbientCompanionEngine.appendObservedText("YouTube", "First subtitle")
        AmbientCompanionEngine.appendObservedText("YouTube", "First subtitle")
        AmbientCompanionEngine.appendObservedText("YouTube", "Second subtitle")
        AmbientCompanionEngine.appendObservedText("YouTube", "First subtitle")
        // v2.3.3 upgraded AmbientCompanionEngine to a rolling 12-item dedupe window
        assertEquals(2, AmbientCompanionEngine.bufferSize())
        val lines = AmbientCompanionEngine.snapshotLines()
        assertEquals("[YouTube] First subtitle", lines[0])
        assertEquals("[YouTube] Second subtitle", lines[1])
    }

    @Test
    fun ambientCompanion_capsBufferAtSixtyItems() {
        AmbientCompanionEngine.arm(CompanionMode.CHAT_SUMMARY)
        for (i in 1..85) {
            AmbientCompanionEngine.appendObservedText("WA", "message $i")
        }
        assertEquals(AmbientCompanionEngine.MAX_BUFFER_ITEMS, AmbientCompanionEngine.bufferSize())
        val lines = AmbientCompanionEngine.snapshotLines()
        assertEquals("[WA] message 26", lines.first())
        assertEquals("[WA] message 85", lines.last())
    }

    @Test
    fun ambientCompanion_disarmWipesBufferCompletely() {
        AmbientCompanionEngine.arm(CompanionMode.VIDEO_NOTES)
        AmbientCompanionEngine.appendObservedText("YT", "important point")
        val prompt = AmbientCompanionEngine.buildManualSummaryPrompt()
        assertNotNull(prompt)
        assertTrue(prompt!!.contains("important point"))

        AmbientCompanionEngine.disarm()
        assertFalse(AmbientCompanionEngine.isArmed())
        assertEquals(CompanionMode.OFF, AmbientCompanionEngine.currentMode())
        assertEquals(0, AmbientCompanionEngine.bufferSize())
        assertNull(AmbientCompanionEngine.buildManualSummaryPrompt())
    }

    // --- IslandPriority ---

    @Test
    fun islandPriority_rankOrderingMatchesContract() {
        assertTrue(IslandPriority.CALL_OR_ALARM.rank > IslandPriority.CALIBRATION.rank)
        assertTrue(IslandPriority.CALIBRATION.rank > IslandPriority.LIVE_VOICE_OR_SILENT.rank)
        assertTrue(IslandPriority.LIVE_VOICE_OR_SILENT.rank > IslandPriority.AMBIENT_COMPANION.rank)
        assertTrue(IslandPriority.AMBIENT_COMPANION.rank > IslandPriority.ACTIVE_TASK.rank)
        assertTrue(IslandPriority.ACTIVE_TASK.rank > IslandPriority.INCOMING_NOTIFICATION.rank)
    }

    // --- GeminiLiveClient Tool Schema ---

    @Test
    fun geminiLiveClient_declaresTwentySixToolsIncludingV232Upgrades() {
        val decls = GeminiLiveClient.buildToolDeclarations()
        assertEquals(26, decls.length())
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        val added = listOf(
            "set_system_alarm",
            "tap_screen_element",
            "set_silent_mode",
            "show_latest_notification_island",
            "open_voice_packs"
        )
        for (tool in added) {
            assertTrue("Missing v2.3.2 Live tool: $tool", names.contains(tool))
        }
    }
}
