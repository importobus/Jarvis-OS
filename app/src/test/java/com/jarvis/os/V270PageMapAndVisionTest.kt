package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JARVIS OS v2.7.0 Pure-JVM Unit Tests (22 tests):
 * - 12 tests for AppPageMapEngine (page classification, slot detection, signature stability, reset & label parsing)
 * - 10 tests for VisualScreenLocator (JSON parser, markdown fences, clamping, pixel math, remote eligibility)
 */
class V270PageMapAndVisionTest {

    // -------------------------------------------------------------------------
    // AppPageMapEngine (12 tests)
    // -------------------------------------------------------------------------

    @Test
    fun pageMap_classifiesAlibabaHomeScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(viewId = "com.alibaba:id/home_search_bar", text = "Search", clickable = true, boundsPct = listOf(4, 6, 86, 12)),
            AppPageMapEngine.PageNodeSignal(text = "Home", boundsPct = listOf(0, 90, 22, 99)),
            AppPageMapEngine.PageNodeSignal(text = "Messenger", boundsPct = listOf(40, 90, 60, 99)),
            AppPageMapEngine.PageNodeSignal(text = "My Alibaba", boundsPct = listOf(78, 90, 99, 99))
        )
        val res = AppPageMapEngine.classifyPage("com.alibaba.intl.android.apps.poseidon", nodes, "Alibaba")
        assertEquals(AppPageMapEngine.AppPageKind.HOME, res.kind)
        assertNull(res.unknownPromptAr)
        assertTrue(AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER in res.detectedSlots)
        assertTrue(AppSelectorRegistry.SelectorSlot.CHAT_LIST in res.detectedSlots)
    }

    @Test
    fun pageMap_classifiesSearchResultsScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(viewId = "id/search_src_text", text = "perfume bottles", editable = true, boundsPct = listOf(8, 5, 82, 11)),
            AppPageMapEngine.PageNodeSignal(text = "Filter", clickable = true, boundsPct = listOf(75, 13, 95, 18)),
            AppPageMapEngine.PageNodeSignal(text = "Suppliers", clickable = true, boundsPct = listOf(40, 13, 68, 18)),
            AppPageMapEngine.PageNodeSignal(className = "RecyclerView", scrollable = true, boundsPct = listOf(0, 20, 100, 95))
        )
        val res = AppPageMapEngine.classifyPage("com.alibaba.intl.android.apps.poseidon", nodes, "Alibaba")
        assertEquals(AppPageMapEngine.AppPageKind.SEARCH_RESULTS, res.kind)
    }

    @Test
    fun pageMap_classifiesMessengerInboxScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(text = "Messenger", boundsPct = listOf(5, 4, 50, 10)),
            AppPageMapEngine.PageNodeSignal(text = "Unread", clickable = true, boundsPct = listOf(20, 12, 45, 17)),
            AppPageMapEngine.PageNodeSignal(viewId = "id/thread_list", scrollable = true, boundsPct = listOf(0, 18, 100, 90))
        )
        val res = AppPageMapEngine.classifyPage("com.alibaba.intl.android.apps.poseidon", nodes, "Alibaba")
        assertEquals(AppPageMapEngine.AppPageKind.MESSENGER_INBOX, res.kind)
    }

    @Test
    fun pageMap_classifiesChatThreadScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(viewId = "id/message_input", text = "اكتب رسالة", editable = true, boundsPct = listOf(10, 88, 80, 96)),
            AppPageMapEngine.PageNodeSignal(viewId = "id/btn_send", desc = "Send", clickable = true, boundsPct = listOf(82, 88, 96, 96))
        )
        val res = AppPageMapEngine.classifyPage("com.facebook.orca", nodes, "Messenger")
        assertEquals(AppPageMapEngine.AppPageKind.CHAT_THREAD, res.kind)
        assertTrue(AppSelectorRegistry.SelectorSlot.SEND_BTN in res.detectedSlots)
    }

    @Test
    fun pageMap_classifiesProductDetailScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(text = "100ml Glass Perfume Bottle", boundsPct = listOf(4, 48, 96, 56)),
            AppPageMapEngine.PageNodeSignal(text = "MOQ: 500 pcs", boundsPct = listOf(4, 58, 50, 63)),
            AppPageMapEngine.PageNodeSignal(text = "Chat Now", clickable = true, boundsPct = listOf(4, 90, 48, 98)),
            AppPageMapEngine.PageNodeSignal(text = "Send Inquiry", clickable = true, boundsPct = listOf(52, 90, 96, 98))
        )
        val res = AppPageMapEngine.classifyPage("com.alibaba.intl.android.apps.poseidon", nodes, "Alibaba")
        assertEquals(AppPageMapEngine.AppPageKind.PRODUCT_DETAIL, res.kind)
    }

    @Test
    fun pageMap_classifiesPopupAdScreen() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(viewId = "id/promo_banner", text = "Special Discount Coupon", boundsPct = listOf(10, 20, 90, 75)),
            AppPageMapEngine.PageNodeSignal(viewId = "id/iv_close", desc = "Close", clickable = true, boundsPct = listOf(82, 18, 92, 24))
        )
        val res = AppPageMapEngine.classifyPage("com.alibaba.intl.android.apps.poseidon", nodes, "Alibaba")
        assertEquals(AppPageMapEngine.AppPageKind.POPUP_AD, res.kind)
    }

    @Test
    fun pageMap_returnsUnknownWithArabicPromptOnEmptyOrUnrecognizedScreen() {
        val emptyRes = AppPageMapEngine.classifyPage("com.example.app", emptyList(), "تطبيق تجريبي")
        assertEquals(AppPageMapEngine.AppPageKind.UNKNOWN, emptyRes.kind)
        assertNotNull(emptyRes.unknownPromptAr)
        assertTrue(emptyRes.unknownPromptAr!!.contains("تطبيق تجريبي"))
    }

    @Test
    fun pageMap_signatureKeyIsDeterministicAndDistinctPerPackage() {
        val nodes = listOf(
            AppPageMapEngine.PageNodeSignal(viewId = "com.app:id/search_bar", clickable = true),
            AppPageMapEngine.PageNodeSignal(className = "RecyclerView", scrollable = true)
        )
        val s1 = AppPageMapEngine.buildSignatureKey("com.alibaba.intl.android.apps.poseidon", nodes)
        val s2 = AppPageMapEngine.buildSignatureKey("com.alibaba.intl.android.apps.poseidon", nodes.reversed())
        val s3 = AppPageMapEngine.buildSignatureKey("com.facebook.orca", nodes)
        assertEquals(s1, s2)
        assertNotEquals(s1, s3)
    }

    @Test
    fun pageMap_parsesResetAllCommandsInArabicAndEnglish() {
        assertTrue(AppPageMapEngine.parseResetCommand("صفر جميع التطبيقات") is AppPageMapEngine.ResetCommand.ResetAll)
        assertTrue(AppPageMapEngine.parseResetCommand("تصفير التطبيقات") is AppPageMapEngine.ResetCommand.ResetAll)
        assertTrue(AppPageMapEngine.parseResetCommand("reset all apps") is AppPageMapEngine.ResetCommand.ResetAll)
    }

    @Test
    fun pageMap_parsesResetSingleAppCommand() {
        val cmd = AppPageMapEngine.parseResetCommand("صفر تطبيق علي بابا")
        assertTrue(cmd is AppPageMapEngine.ResetCommand.ResetSingle)
        assertTrue((cmd as AppPageMapEngine.ResetCommand.ResetSingle).appQuery.contains("علي"))
    }

    @Test
    fun pageMap_parsesManualPageLabelCommands() {
        assertEquals(AppPageMapEngine.AppPageKind.MESSENGER_INBOX, AppPageMapEngine.parseManualPageLabelCommand("هذه صفحة الماسنجر"))
        assertEquals(AppPageMapEngine.AppPageKind.SEARCH_RESULTS, AppPageMapEngine.parseManualPageLabelCommand("هذه صفحة نتائج البحث"))
        assertEquals(AppPageMapEngine.AppPageKind.PRODUCT_DETAIL, AppPageMapEngine.parseManualPageLabelCommand("هذه صفحة المنتج"))
        assertEquals(AppPageMapEngine.AppPageKind.HOME, AppPageMapEngine.parseManualPageLabelCommand("هذه صفحة الرئيسية"))
    }

    @Test
    fun pageMap_recognizesCalibratePageTrigger() {
        assertTrue(AppPageMapEngine.isCalibratePageTrigger("حدد هذه الصفحة"))
        assertTrue(AppPageMapEngine.isCalibratePageTrigger("تحديد الصفحة"))
        assertFalse(AppPageMapEngine.isCalibratePageTrigger("افتح واتساب"))
    }

    // -------------------------------------------------------------------------
    // VisualScreenLocator (10 tests)
    // -------------------------------------------------------------------------

    @Test
    fun visionParser_parsesCleanJson() {
        val r = VisualScreenLocator.VisualLocatorParser.parse(
            """{"found":true,"x_pct":50,"y_pct":94,"page_type":"HOME","reason":"Messenger tab"}"""
        )
        assertTrue(r.found)
        assertEquals(50, r.xPct)
        assertEquals(94, r.yPct)
        assertEquals("HOME", r.pageType)
    }

    @Test
    fun visionParser_stripsMarkdownCodeFences() {
        val fenced = "```json\n{\"found\":true,\"x_pct\":45,\"y_pct\":9,\"page_type\":\"HOME\",\"reason\":\"Search bar\"}\n```"
        val r = VisualScreenLocator.VisualLocatorParser.parse(fenced)
        assertTrue(r.found)
        assertEquals(45, r.xPct)
        assertEquals(9, r.yPct)
    }

    @Test
    fun visionParser_clampsOutOfRangePercentages() {
        val r = VisualScreenLocator.VisualLocatorParser.parse(
            """{"found":true,"x_pct":145,"y_pct":-12,"page_type":"SEARCH_RESULTS","reason":"edge"}"""
        )
        assertTrue(r.found)
        assertEquals(100, r.xPct)
        assertEquals(0, r.yPct)
    }

    @Test
    fun visionParser_handlesFoundFalseCleanly() {
        val r = VisualScreenLocator.VisualLocatorParser.parse(
            """{"found":false,"x_pct":0,"y_pct":0,"page_type":"POPUP_AD","reason":"blocked by promo"}"""
        )
        assertFalse(r.found)
        assertEquals("POPUP_AD", r.pageType)
        assertEquals("blocked by promo", r.reason)
    }

    @Test
    fun visionParser_handlesNullEmptyAndMalformedJsonSafely() {
        assertFalse(VisualScreenLocator.VisualLocatorParser.parse(null).found)
        assertFalse(VisualScreenLocator.VisualLocatorParser.parse("").found)
        assertFalse(VisualScreenLocator.VisualLocatorParser.parse("not json at all").found)
        assertFalse(VisualScreenLocator.VisualLocatorParser.parse("{broken").found)
    }

    @Test
    fun visionParser_handlesMissingCoordinatesAsNotFound() {
        val r = VisualScreenLocator.VisualLocatorParser.parse("""{"found":true,"page_type":"HOME"}""")
        assertFalse(r.found)
    }

    @Test
    fun visionMath_convertsPercentagesToScreenPixels() {
        val (cx, cy) = VisualScreenLocator.toScreenPx(50, 95, 1080, 2400)
        assertEquals(540f, cx, 0.5f)
        assertEquals(2280f, cy, 0.5f)
    }

    @Test
    fun visionMath_clampsNegativeAndOvershootPixels() {
        val (cx, cy) = VisualScreenLocator.toScreenPx(-10, 120, 1080, 2400)
        assertEquals(0f, cx, 0.1f)
        assertEquals(2400f, cy, 0.1f)
    }

    @Test
    fun visionGate_requiresOnlineAndNonBlankApiKey() {
        assertTrue(VisualScreenLocator.canInvokeRemote(true, "AIzaSyTestKey"))
        assertFalse(VisualScreenLocator.canInvokeRemote(false, "AIzaSyTestKey"))
        assertFalse(VisualScreenLocator.canInvokeRemote(true, null))
        assertFalse(VisualScreenLocator.canInvokeRemote(true, "   "))
    }

    @Test
    fun visionPrompt_includesTargetAndAppName() {
        val prompt = VisualScreenLocator.buildLocatePrompt("Messenger", "Alibaba")
        assertTrue(prompt.contains("Messenger"))
        assertTrue(prompt.contains("Alibaba"))
        assertTrue(prompt.contains("x_pct"))
    }
}
