package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSkillStoreTest {

    @Test
    fun jsonRoundTrip_preservesStepsAndMetadata() {
        val skill = AppSkillStore.AppSkill(
            id = "com.alibaba_search",
            packageName = "com.alibaba.intl.android.apps.poseidon",
            appLabel = "Alibaba",
            intentKey = "search",
            displayNameAr = "بحث علي بابا",
            state = AppSkillStore.SkillState.DRY_RUN,
            steps = listOf(
                AppSkillStore.SkillStep(
                    action = AppSkillStore.StepAction.CLICK,
                    viewId = "tv_rotating_keyword",
                    text = "Search",
                    waitMs = 600L,
                    hintAr = "اضغط شريط البحث"
                ),
                AppSkillStore.SkillStep(
                    action = AppSkillStore.StepAction.INPUT_TEXT,
                    viewId = "search_edit",
                    inputTemplate = "{{query}}",
                    waitMs = 500L,
                    hintAr = "اكتب كلمة البحث"
                )
            )
        )
        val raw = AppSkillStore.skillToJson(skill).toString()
        val parsed = AppSkillStore.parseSkillFromJson(raw, forceDraft = false)
        assertNotNull(parsed)
        assertEquals(skill.packageName, parsed!!.packageName)
        assertEquals(skill.intentKey, parsed.intentKey)
        assertEquals(AppSkillStore.SkillState.DRY_RUN, parsed.state)
        assertEquals(2, parsed.steps.size)
        assertEquals("{{query}}", parsed.steps[1].inputTemplate)
    }

    @Test
    fun importForcesDraft_evenIfJsonClaimsVerified() {
        val raw = """
            {
              "packageName": "com.instagram.android",
              "intentKey": "search",
              "displayNameAr": "بحث انستقرام",
              "state": "VERIFIED",
              "steps": [
                {"action": "CLICK", "viewId": "search_tab", "text": "Search"}
              ]
            }
        """.trimIndent()
        val imported = AppSkillStore.parseSkillFromJson(raw, forceDraft = true)
        assertNotNull(imported)
        assertEquals(AppSkillStore.SkillState.DRAFT, imported!!.state)
    }

    @Test
    fun malformedOrEmptyStepsJson_failsClosed() {
        assertNull(AppSkillStore.parseSkillFromJson("{not json}", forceDraft = true))
        assertNull(AppSkillStore.parseSkillFromJson("""{"packageName":"com.a","intentKey":"search","steps":[]}""", forceDraft = true))
        assertNull(AppSkillStore.parseSkillFromJson("""{"packageName":"","intentKey":"search","steps":[{"action":"CLICK"}]}""", forceDraft = true))
        assertNull(AppSkillStore.parseSkillFromJson("""{"packageName":"com.a","intentKey":"search","steps":[{"action":"UNKNOWN_OP"}]}""", forceDraft = true))
    }

    @Test
    fun promotionGuard_requiresDryRunBeforeVerified() {
        assertFalse(AppSkillStore.canPromoteToVerified(AppSkillStore.SkillState.DRAFT))
        assertTrue(AppSkillStore.canPromoteToVerified(AppSkillStore.SkillState.DRY_RUN))
        assertTrue(AppSkillStore.canPromoteToVerified(AppSkillStore.SkillState.VERIFIED))
    }

    @Test
    fun resolveTemplate_singlePassAndFailsClosedOnMissingParam() {
        val ok = AppSkillStore.resolveTemplate(
            "بحث عن {{query}} في {{group}}",
            mapOf("query" to "شوز {{group}}", "group" to "مجموعة السوق")
        )
        // Single-pass: {{group}} inside query's value must NOT be re-substituted
        assertEquals("بحث عن شوز {{group}} في مجموعة السوق", ok)

        val missing = AppSkillStore.resolveTemplate("{{query}}", emptyMap())
        assertNull(missing)
    }

    @Test
    fun dangerousAndBlockedSteps_autoUpgradeToConfirmGate() {
        val raw = """
            {
              "packageName": "com.whatsapp.w4b",
              "intentKey": "wa_status",
              "steps": [
                {"action": "CLICK", "text": "تأكيد الطلب"},
                {"action": "CLICK", "text": "Always"},
                {"action": "CLICK", "text": "بحث"}
              ]
            }
        """.trimIndent()
        val parsed = AppSkillStore.parseSkillFromJson(raw, forceDraft = true)
        assertNotNull(parsed)
        assertEquals(AppSkillStore.StepAction.CONFIRM_GATE, parsed!!.steps[0].action)
        assertEquals(AppSkillStore.StepAction.CONFIRM_GATE, parsed.steps[1].action)
        assertEquals(AppSkillStore.StepAction.CLICK, parsed.steps[2].action)
    }

    @Test
    fun waSelectorConfig_blocksAlwaysAndDangerousTerms() {
        assertTrue(WaSelectorConfig.isBlockedSafetyText("Always"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("دائماً"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("New business broadcast"))
        assertFalse(WaSelectorConfig.isBlockedSafetyText("My status"))
    }
}
