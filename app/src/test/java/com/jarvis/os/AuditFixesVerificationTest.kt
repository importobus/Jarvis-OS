package com.jarvis.os

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AuditFixesVerificationTest {

    @Before
    fun resetSupervisor() {
        AutomationSupervisor.forceClear()
    }

    @Test
    fun parseStep_arabicTapVariantsWithoutAla_allResolveToTapText() {
        val cases = mapOf(
            "انقر البحث" to "البحث",
            "انقر على البحث" to "البحث",
            "دوس أحمد" to "أحمد",
            "دوس على أحمد" to "أحمد",
            "كبس على المنتج" to "المنتج",
            "اكبس التالي" to "التالي",
            "اختار الأول" to "الأول",
            "اضغط المتجر" to "المتجر"
        )
        for ((cmd, expected) in cases) {
            val step = SkydiveEngine.parseStep(cmd)
            assertTrue("Expected TapText for '$cmd', got $step", step is SkydiveEngine.ParsedStep.TapText)
            assertEquals(expected, (step as SkydiveEngine.ParsedStep.TapText).targetText)
        }
    }

    @Test
    fun parseStep_tapContainingScrollWord_notHijackedAsScroll() {
        val step = SkydiveEngine.parseStep("اضغط على الملابس التحتية")
        assertTrue("Expected TapText, got $step", step is SkydiveEngine.ParsedStep.TapText)
        assertEquals("الملابس التحتية", (step as SkydiveEngine.ParsedStep.TapText).targetText)
    }

    @Test
    fun parseStep_jsonSkillPayloadWithScrollWord_defersToCommandGrammar() {
        val cmd = """تجربة هذا الملف {"packageName":"com.alibaba.intl.android.apps.poseidon","intentKey":"search","steps":[{"action":"SCROLL_DOWN","hintAr":"انزل تحت"}]}"""
        val step = SkydiveEngine.parseStep(cmd)
        assertTrue("JSON import must defer to CommandGrammar, got $step", step is SkydiveEngine.ParsedStep.Unknown)
    }

    @Test
    fun parseStep_skillCommands_deferToCommandGrammar() {
        for (cmd in listOf("علّم جارفيس علي بابا", "جرب ملف مهارة", "احفظ المهارة", "مهارات التطبيقات")) {
            val step = SkydiveEngine.parseStep(cmd)
            assertTrue("'$cmd' must defer to CommandGrammar, got $step", step is SkydiveEngine.ParsedStep.Unknown)
        }
    }

    @Test
    fun automationSupervisor_tokenCheckedReleasePreventsAbaClear() {
        assertTrue(AutomationSupervisor.tryAcquire("INDEX_GROUPS"))
        val t1 = AutomationSupervisor.currentToken()
        assertNotNull(t1)
        AutomationSupervisor.forceClear()
        assertTrue(AutomationSupervisor.tryAcquire("INDEX_GROUPS"))
        val t2 = AutomationSupervisor.currentToken()
        assertNotNull(t2)
        assertNotEquals(t1, t2)
        AutomationSupervisor.release("INDEX_GROUPS", t1)
        assertEquals("INDEX_GROUPS", AutomationSupervisor.currentOwner())
        AutomationSupervisor.release("INDEX_GROUPS", t2)
        assertNull(AutomationSupervisor.currentOwner())
    }

    @Test
    fun skydiveHandoff_acquiresLeaseWhenSkydiveIdle() {
        assertTrue(AutomationSupervisor.tryAcquire("SKYDIVE"))
        assertEquals("SKYDIVE", AutomationSupervisor.currentOwner())
        val acquired = ActionEngine.tryAcquireWithSkydiveHandoff("INDEX_GROUPS")
        assertTrue("Expected handoff from idle SKYDIVE to succeed", acquired)
        assertEquals("INDEX_GROUPS", AutomationSupervisor.currentOwner())
    }

    @Test
    fun waGroupIndexing_stalePageSignatureLogic() {
        assertFalse(ActionEngine.shouldIncrementStale("", "قروب أ|قروب ب"))
        assertFalse(ActionEngine.shouldIncrementStale("قروب أ|قروب ب", "قروب ج|قروب د"))
        assertTrue(ActionEngine.shouldIncrementStale("قروب أ|قروب ب", "قروب أ|قروب ب"))
        assertFalse(ActionEngine.shouldIncrementStale("قروب أ", ""))
    }

    @Test
    fun selectPreferredAppWindowIndex_ignoresJarvisAndImePrefersTarget() {
        val wins = listOf(
            ActionEngine.WindowEntry("com.jarvis.os", 1, 10, true, true),
            ActionEngine.WindowEntry("com.alibaba.intl.android.apps.poseidon", 1, 5, false, false),
            ActionEngine.WindowEntry("com.google.android.inputmethod.latin", 2, 12, true, false),
            ActionEngine.WindowEntry("com.whatsapp.w4b", 1, 6, false, true)
        )
        assertEquals(1, ActionEngine.selectPreferredAppWindowIndex(wins, "com.jarvis.os", "com.alibaba.intl.android.apps.poseidon"))
        assertEquals(3, ActionEngine.selectPreferredAppWindowIndex(wins, "com.jarvis.os", ""))
    }
}
