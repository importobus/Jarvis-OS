package com.jarvis.os

import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickAndSearchAuditTest {

    @Test
    fun selectPreferredAppWindowIndex_picksFocusedHighestLayerMatchingExpectedPkg() {
        val pkg = "com.alibaba.intl.android.apps.poseidon"
        val windows = listOf(
            ActionEngine.WindowEntry(pkg, AccessibilityWindowInfo.TYPE_APPLICATION, layer = 0, isFocused = false, isActive = false),
            ActionEngine.WindowEntry(pkg, AccessibilityWindowInfo.TYPE_APPLICATION, layer = 5, isFocused = true, isActive = true),
            ActionEngine.WindowEntry(pkg, AccessibilityWindowInfo.TYPE_APPLICATION, layer = 2, isFocused = false, isActive = true)
        )
        val idx = ActionEngine.selectPreferredAppWindowIndex(windows, "com.jarvis.os", pkg)
        assertEquals(1, idx)
    }

    @Test
    fun selectPreferredAppWindowIndex_ignoresOwnAppAndIme() {
        val windows = listOf(
            ActionEngine.WindowEntry("com.jarvis.os", AccessibilityWindowInfo.TYPE_APPLICATION, layer = 10, isFocused = true, isActive = true),
            ActionEngine.WindowEntry("com.google.android.inputmethod.latin", AccessibilityWindowInfo.TYPE_INPUT_METHOD, layer = 9, isFocused = false, isActive = true),
            ActionEngine.WindowEntry("com.alibaba.intl.android.apps.poseidon", AccessibilityWindowInfo.TYPE_APPLICATION, layer = 1, isFocused = false, isActive = true)
        )
        val idx = ActionEngine.selectPreferredAppWindowIndex(windows, "com.jarvis.os", "")
        assertEquals(2, idx)
    }

    @Test
    fun nextTapStrategy_escalatesToGestureWhenSemanticClickNoOps() {
        assertEquals(
            ActionEngine.TapStrategy.GESTURE_BOUNDS,
            ActionEngine.nextTapStrategy(
                semanticClickAccepted = true,
                uiChangedAfterSemantic = false,
                hasValidBounds = true,
                hasBoundsPct = false
            )
        )
        assertEquals(
            ActionEngine.TapStrategy.SEMANTIC_CLICK,
            ActionEngine.nextTapStrategy(
                semanticClickAccepted = true,
                uiChangedAfterSemantic = true,
                hasValidBounds = true,
                hasBoundsPct = true
            )
        )
        assertEquals(
            ActionEngine.TapStrategy.GESTURE_BOUNDS_PCT,
            ActionEngine.nextTapStrategy(
                semanticClickAccepted = false,
                uiChangedAfterSemantic = false,
                hasValidBounds = false,
                hasBoundsPct = true
            )
        )
    }

    @Test
    fun screenSignature_detectsActivityEditableOrTextChange() {
        val base = ActionEngine.ScreenSignature("com.alibaba.intl.android.apps.poseidon", 1001, 42, false)
        assertFalse(base.changedFrom(base))
        assertTrue(base.copy(editablePresent = true).changedFrom(base))
        assertTrue(base.copy(textHash = 2002).changedFrom(base))
        assertTrue(base.copy(nodeCount = 46).changedFrom(base))
        assertFalse(base.copy(nodeCount = 43).changedFrom(base))
    }

    @Test
    fun classifySearchCandidate_acceptsWideAlibabaSearchBarWithQrHintAndRejectsSmallCameraIcon() {
        val wideSearchBar = ActionEngine.SearchCandidateInfo(
            id = "1",
            viewId = "com.alibaba.intl.android.apps.poseidon:id/home_search_bar",
            text = "Search products",
            contentDesc = "",
            hintText = "Search products or scan QR",
            isEditable = false,
            isClickable = true,
            isVisible = true,
            isPassword = false,
            left = 40,
            top = 120,
            right = 900,
            bottom = 220
        )
        val smallCameraIcon = ActionEngine.SearchCandidateInfo(
            id = "2",
            viewId = "com.alibaba.intl.android.apps.poseidon:id/camera_btn",
            text = "",
            contentDesc = "Camera search",
            hintText = "",
            isEditable = false,
            isClickable = true,
            isVisible = true,
            isPassword = false,
            left = 910,
            top = 120,
            right = 1010,
            bottom = 220
        )
        assertTrue(
            "Wide Alibaba search bar with QR hint must NOT be rejected",
            ActionEngine.classifySearchCandidate(wideSearchBar, 1080, 2400) > 0
        )
        assertEquals(
            "Small camera icon button must still be excluded",
            0,
            ActionEngine.classifySearchCandidate(smallCameraIcon, 1080, 2400)
        )
    }

    @Test
    fun boundsPctToScreenPoint_scalesAndClampsSafely() {
        val pt = ActionEngine.boundsPctToScreenPoint(listOf(10, 5, 90, 11), 1080, 2400)
        assertNotNull(pt)
        assertEquals(540f, pt!!.first, 1f)
        assertEquals(192f, pt.second, 1f)
    }

    @Test
    fun skillStepJson_roundTripsSlotKeyAndBoundsPctBackwardCompatibly() {
        val skill = AppSkillStore.AppSkill(
            id = "alibaba_search",
            packageName = "com.alibaba.intl.android.apps.poseidon",
            appLabel = "Alibaba",
            intentKey = "search",
            displayNameAr = "بحث علي بابا",
            steps = listOf(
                AppSkillStore.SkillStep(
                    action = AppSkillStore.StepAction.TAP_SLOT,
                    viewId = "home_search_bar",
                    slotKey = "SEARCH_TRIGGER",
                    boundsPct = listOf(4, 6, 86, 12)
                )
            )
        )
        val json = AppSkillStore.skillToJson(skill).toString()
        val parsed = AppSkillStore.parseSkillFromJson(json)
        assertNotNull(parsed)
        assertEquals("SEARCH_TRIGGER", parsed!!.steps.first().slotKey)
        assertEquals(listOf(4, 6, 86, 12), parsed.steps.first().boundsPct)
    }
}
