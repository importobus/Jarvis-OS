package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillComposerTest {

    @Test
    fun composePlan_openSearchAndOpenFirst_chainsAllFivePrimitives() {
        val alibabaSlots = AppSelectorRegistry.builtInProfiles["com.alibaba.intl.android.apps.poseidon"]!!.slots
        val plan = SkillComposer.composePlan(
            appPkg = "com.alibaba.intl.android.apps.poseidon",
            intent = "open_search_and_open_first",
            params = mapOf("query" to "شوز"),
            lockedSlots = alibabaSlots,
            hasVerifiedSkill = false
        )
        assertTrue(plan.isExecutable)
        assertEquals(
            listOf(
                SkillComposer.AtomicId.OPEN_APP,
                SkillComposer.AtomicId.OPEN_SEARCH,
                SkillComposer.AtomicId.TYPE_QUERY,
                SkillComposer.AtomicId.SUBMIT_SEARCH,
                SkillComposer.AtomicId.OPEN_FIRST_RESULT
            ),
            plan.steps.map { it.atomicId }
        )
        assertTrue(plan.missingSlots.isEmpty())
    }

    @Test
    fun composePlan_prefersLockedSlotsAndMarksMissingAsHeuristicFallback() {
        val partialSlots = mapOf(
            AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER to AppSelectorRegistry.SlotMatcher(viewIds = listOf("search_bar")),
            AppSelectorRegistry.SelectorSlot.SEARCH_INPUT to AppSelectorRegistry.SlotMatcher(viewIds = listOf("et_search"))
        )
        val plan = SkillComposer.composePlan(
            appPkg = "com.example.shop",
            intent = "search_and_open_first",
            params = mapOf("query" to "كابل"),
            lockedSlots = partialSlots
        )
        assertTrue(plan.isExecutable)
        assertEquals(SkillComposer.ResolutionMode.LOCKED_SLOT, plan.steps[0].resolution)
        assertEquals(SkillComposer.ResolutionMode.LOCKED_SLOT, plan.steps[1].resolution)
        assertEquals(SkillComposer.ResolutionMode.HEURISTIC_FALLBACK, plan.steps[2].resolution)
        assertEquals(SkillComposer.ResolutionMode.HEURISTIC_FALLBACK, plan.steps[3].resolution)
        assertTrue(plan.missingSlots.contains("FIRST_RESULT"))
    }

    @Test
    fun composePlan_verifiedSkillTakesPrecedence() {
        val plan = SkillComposer.composePlan(
            appPkg = "com.whatsapp",
            intent = "search",
            params = mapOf("query" to "أحمد"),
            hasVerifiedSkill = true
        )
        assertTrue(plan.isExecutable)
        assertEquals(1, plan.steps.size)
        assertEquals(SkillComposer.ResolutionMode.VERIFIED_SKILL, plan.steps.first().resolution)
    }

    @Test
    fun composePlan_failsClosedOnMissingQuery() {
        val plan = SkillComposer.composePlan(
            appPkg = "com.alibaba.intl.android.apps.poseidon",
            intent = "open_and_search",
            params = emptyMap()
        )
        assertFalse(plan.isExecutable)
        assertTrue(plan.steps.isEmpty())
    }

    @Test
    fun composePlan_sensitiveSlotsAlwaysRequireConfirmGate() {
        val waSlots = AppSelectorRegistry.builtInProfiles["com.whatsapp.w4b"]!!.slots
        val plan = SkillComposer.composePlan(
            appPkg = "com.whatsapp.w4b",
            intent = "post_status",
            lockedSlots = waSlots
        )
        assertTrue(plan.isExecutable)
        val sendStep = plan.steps.last()
        assertEquals(SkillComposer.AtomicId.SEND_CONFIRMED, sendStep.atomicId)
        assertTrue(sendStep.requiresConfirm)
        assertEquals(AppSkillStore.StepAction.CONFIRM_GATE, sendStep.step!!.action)
    }

    @Test
    fun parseSlotQualifier_extractsArabicSlotAndAppName() {
        val (slot1, app1) = SkillComposer.parseSlotQualifier("بحث علي بابا")
        assertEquals(AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER, slot1)
        assertEquals("علي بابا", app1)

        val (slot2, app2) = SkillComposer.parseSlotQualifier("حالة واتساب")
        assertEquals(AppSelectorRegistry.SelectorSlot.MY_STATUS, slot2)
        assertEquals("واتساب", app2)

        val (slot3, app3) = SkillComposer.parseSlotQualifier("تيمو")
        assertEquals(null, slot3)
        assertEquals("تيمو", app3)
    }

    @Test
    fun skydiveParse_compoundSearchAndOpenFirst() {
        val step = SkydiveEngine.parseStep("ادخل على علي بابا وابحث عن شوز وافتح أول نتيجة")
        assertTrue(step is SkydiveEngine.ParsedStep.OpenAndSearch)
        val oas = step as SkydiveEngine.ParsedStep.OpenAndSearch
        assertEquals("شوز", oas.query)
        assertTrue(oas.openFirstResult)
    }
}
