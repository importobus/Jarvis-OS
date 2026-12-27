package com.jarvis.os

import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.*
import org.junit.Test

class R09WindowInteractionTest {
    @Test fun missingExplicitTargetNeverFallsBackToAnotherApp() {
        val other = ActionEngine.WindowEntry("other.app", AccessibilityWindowInfo.TYPE_APPLICATION, 10, true, true)
        assertEquals(-1, ActionEngine.selectPreferredAppWindowIndex(listOf(other), "com.jarvis.os", "target.app"))
        assertEquals(0, ActionEngine.selectPreferredAppWindowIndex(listOf(other), "com.jarvis.os", ""))
    }
    @Test fun scrollCandidateIsScoredRelativeToPane() {
        val candidate = ActionEngine.ScrollableCandidate("android.webkit.WebView", "", 500, 340,
            true, true, true, false, false, false, false)
        assertTrue(ActionEngine.scoreVerticalScrollCandidate(candidate, 500, 700, ActionEngine.ScrollDirection.DOWN) > 0)
        assertEquals(-1, ActionEngine.scoreVerticalScrollCandidate(candidate, 1080, 2000, ActionEngine.ScrollDirection.DOWN))
    }
    @Test fun hybridUsesGestureWithoutASecondSemanticTap() {
        assertTrue(HybridTapPolicy.preferGesture("com.alibaba.intl.android.apps.poseidon", emptyList()))
        assertTrue(HybridTapPolicy.preferGesture("browser.app", listOf("android.webkit.WebView")))
        assertFalse(HybridTapPolicy.preferGesture("native.app", listOf("android.widget.ListView")))
    }
}
