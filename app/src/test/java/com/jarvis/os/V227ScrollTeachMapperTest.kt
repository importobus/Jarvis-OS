package com.jarvis.os

import jarvis.core.TextNorm
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V227ScrollTeachMapperTest {

    @Test
    fun verticalScrollScoring_excludesViewPagerAndPrefersWhatsAppList() {
        val screenH = 1600
        val screenW = 720
        val viewPager = ActionEngine.ScrollableCandidate(
            className = "androidx.viewpager2.widget.ViewPager2",
            viewId = "pager",
            width = 720,
            height = 1400,
            isVisible = true,
            supportsScrollDown = false,
            supportsScrollUp = false,
            supportsScrollForward = true,
            supportsScrollBackward = true,
            supportsScrollLeft = true,
            supportsScrollRight = true
        )
        val waList = ActionEngine.ScrollableCandidate(
            className = "androidx.recyclerview.widget.RecyclerView",
            viewId = "list",
            width = 720,
            height = 1280,
            isVisible = true,
            supportsScrollDown = true,
            supportsScrollUp = true,
            supportsScrollForward = true,
            supportsScrollBackward = true,
            supportsScrollLeft = false,
            supportsScrollRight = false
        )
        val horizFilterRow = ActionEngine.ScrollableCandidate(
            className = "androidx.recyclerview.widget.RecyclerView",
            viewId = "filters",
            width = 720,
            height = 120,
            isVisible = true,
            supportsScrollDown = false,
            supportsScrollUp = false,
            supportsScrollForward = true,
            supportsScrollBackward = true,
            supportsScrollLeft = true,
            supportsScrollRight = true
        )

        val vpScore = ActionEngine.scoreVerticalScrollCandidate(viewPager, screenW, screenH, ActionEngine.ScrollDirection.DOWN)
        val listScore = ActionEngine.scoreVerticalScrollCandidate(waList, screenW, screenH, ActionEngine.ScrollDirection.DOWN)
        val filterScore = ActionEngine.scoreVerticalScrollCandidate(horizFilterRow, screenW, screenH, ActionEngine.ScrollDirection.DOWN)

        assertTrue("ViewPager2 must be rejected for vertical scroll", vpScore < 0)
        assertTrue("Short horizontal filter bar must be rejected", filterScore < 0)
        assertTrue("WhatsApp vertical :id/list RecyclerView must score high", listScore >= 100)
    }

    @Test
    fun cursorOverlay_horizontalScrollEndpointsAndLabels() {
        val w = 720
        val h = 1600
        val (leftStart, leftEnd) = AiCursorOverlay.computeScrollDragEndpoints(
            360f, 800f, w, h, ActionEngine.ScrollDirection.LEFT
        )
        assertTrue("Swipe LEFT moves finger right->left (startX > endX)", leftStart.x > leftEnd.x)
        assertEquals("Swipe LEFT stays horizontal", leftStart.y, leftEnd.y, 1f)
        assertTrue("Start X stays inside Android 15 edge-back-safe band", leftStart.x <= w * 0.85f)
        assertTrue("End X stays inside Android 15 edge-back-safe band", leftEnd.x >= w * 0.15f)

        val (rightStart, rightEnd) = AiCursorOverlay.computeScrollDragEndpoints(
            360f, 800f, w, h, ActionEngine.ScrollDirection.RIGHT
        )
        assertTrue("Swipe RIGHT moves finger left->right (startX < endX)", rightStart.x < rightEnd.x)
        assertEquals("Swipe RIGHT stays horizontal", rightStart.y, rightEnd.y, 1f)

        assertEquals("سحب ←", AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.SCROLL_LEFT, ""))
        assertEquals("سحب →", AiCursorOverlay.formatActionLabel(AiCursorOverlay.ActionKind.SCROLL_RIGHT, ""))
    }

    @Test
    fun skydiveParseStep_supports4WayScrollAndProtectsExplicitActions() {
        val rightStep = SkydiveEngine.parseStep("سوايب يمين")
        assertTrue(rightStep is SkydiveEngine.ParsedStep.Scroll)
        assertEquals(ActionEngine.ScrollDirection.RIGHT, (rightStep as SkydiveEngine.ParsedStep.Scroll).direction)

        val leftStep = SkydiveEngine.parseStep("سوايب يسار")
        assertTrue(leftStep is SkydiveEngine.ParsedStep.Scroll)
        assertEquals(ActionEngine.ScrollDirection.LEFT, (leftStep as SkydiveEngine.ParsedStep.Scroll).direction)

        val downStep = SkydiveEngine.parseStep("مرر للأسفل")
        assertTrue(downStep is SkydiveEngine.ParsedStep.Scroll)
        assertEquals(ActionEngine.ScrollDirection.DOWN, (downStep as SkydiveEngine.ParsedStep.Scroll).direction)

        val upStep = SkydiveEngine.parseStep("مرر للأعلى")
        assertTrue(upStep is SkydiveEngine.ParsedStep.Scroll)
        assertEquals(ActionEngine.ScrollDirection.UP, (upStep as SkydiveEngine.ParsedStep.Scroll).direction)

        val tapRight = SkydiveEngine.parseStep("اضغط يمين")
        assertFalse("Explicit tap command must not be hijacked as horizontal swipe", tapRight is SkydiveEngine.ParsedStep.Scroll)

        val mapperCmd = SkydiveEngine.parseStep("امسح تطبيق واتساب")
        assertTrue("AppUiMapper command must pass through to CommandGrammar", mapperCmd is SkydiveEngine.ParsedStep.Unknown)
    }

    @Test
    fun geminiLive_parseScrollDirection_maps4DirectionsCorrectly() {
        assertEquals(ActionEngine.ScrollDirection.DOWN, GeminiLiveClient.parseScrollDirection("down"))
        assertEquals(ActionEngine.ScrollDirection.UP, GeminiLiveClient.parseScrollDirection("up"))
        assertEquals(ActionEngine.ScrollDirection.LEFT, GeminiLiveClient.parseScrollDirection("left"))
        assertEquals(ActionEngine.ScrollDirection.RIGHT, GeminiLiveClient.parseScrollDirection("right"))
        assertEquals(ActionEngine.ScrollDirection.LEFT, GeminiLiveClient.parseScrollDirection("يسار"))
        assertEquals(ActionEngine.ScrollDirection.RIGHT, GeminiLiveClient.parseScrollDirection("يمين"))
        assertEquals(ActionEngine.ScrollDirection.UP, GeminiLiveClient.parseScrollDirection("للأعلى"))
    }

    @Test
    fun whatsappPackageOrderAndBilingualAliases() {
        val personalOrder = ActionEngine.preferredWhatsAppOrder("com.whatsapp")
        assertEquals("com.whatsapp", personalOrder.first())

        val bizOrder = ActionEngine.preferredWhatsAppOrder("com.whatsapp.w4b")
        assertEquals("com.whatsapp.w4b", bizOrder.first())

        val statusAliases = ActionEngine.uiLabelAliases(TextNorm.key("ماي ستيتس"))
        assertTrue("Arabic transliteration should include English 'my status'", statusAliases.contains(TextNorm.key("my status")))

        val nextAliases = ActionEngine.uiLabelAliases(TextNorm.key("نيكست"))
        assertTrue("Arabic 'نيكست' should include English 'next'", nextAliases.contains(TextNorm.key("next")))

        val updatesAliases = ActionEngine.uiLabelAliases(TextNorm.key("المستجدات"))
        assertTrue("Arabic 'المستجدات' should include English 'updates'", updatesAliases.contains(TextNorm.key("updates")))
    }

    @Test
    fun appUiMapper_scrubsPhonesAndEmailsAndBuildsValidJson() {
        val scrubbed = AppUiMapper.scrubSensitiveText("اتصل على +967 771 234 567 أو a@b.com فوراً")
        assertTrue(scrubbed.contains("[PHONE]"))
        assertTrue(scrubbed.contains("[EMAIL]"))
        assertFalse(scrubbed.contains("771"))

        val snap = AppUiMapper.ScreenSnapshot(
            screenIndex = 1,
            packageName = "com.whatsapp",
            screenW = 720,
            screenH = 1600,
            capturedAtMs = 123456L,
            nodes = listOf(
                AppUiMapper.MappedNode(
                    viewId = "list",
                    className = "RecyclerView",
                    text = "",
                    desc = "",
                    clickable = false,
                    scrollable = true,
                    editable = false,
                    scrollActions = listOf("DOWN", "UP"),
                    boundsPct = listOf(0, 12, 100, 92)
                )
            )
        )
        val jsonStr = AppUiMapper.buildExportJson("com.whatsapp", "WhatsApp", listOf(snap))
        val parsed = JSONObject(jsonStr)
        assertEquals("jarvis_app_ui_map_v1", parsed.getString("schema"))
        assertEquals("com.whatsapp", parsed.getString("packageName"))
        assertEquals(1, parsed.getInt("screenCount"))
    }
}
