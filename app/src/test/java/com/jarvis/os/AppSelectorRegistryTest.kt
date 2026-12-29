package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSelectorRegistryTest {

    @Test
    fun roundTripSerializeAndParseProfile() {
        val original = AppSelectorRegistry.builtInProfiles["com.alibaba.intl.android.apps.poseidon"]!!
        val json = AppSelectorRegistry.profileToJson(original)
        val parsed = AppSelectorRegistry.parseProfileJson(json)
        assertNotNull(parsed)
        assertEquals(original.packageName, parsed!!.packageName)
        assertEquals(AppSelectorRegistry.AppEngineType.WEEX_HYBRID, parsed.appEngineType)
        assertTrue(parsed.slots[AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER]!!.preferGestureTap)
        assertEquals(listOf(4, 6, 86, 12), parsed.slots[AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER]!!.boundsPct)
    }

    @Test
    fun parseRejectsInvalidOrWrongSchemaJson() {
        assertNull(AppSelectorRegistry.parseProfileJson(""))
        assertNull(AppSelectorRegistry.parseProfileJson("{not_json"))
        assertNull(AppSelectorRegistry.parseProfileJson("""{"schema":"wrong","packageName":"com.x"}"""))
    }

    @Test
    fun proposeProfileFromUiMap_classifiesSlotsAndFiltersBlockedTerms() {
        val snap = AppUiMapper.ScreenSnapshot(
            screenIndex = 1,
            packageName = "com.alibaba.intl.android.apps.poseidon",
            screenW = 1080,
            screenH = 2400,
            capturedAtMs = 1000L,
            nodes = listOf(
                AppUiMapper.MappedNode("search_edit_text", "EditText", "Search", "", false, false, true, emptyList(), listOf(10, 5, 82, 11)),
                AppUiMapper.MappedNode("feed_list", "RecyclerView", "", "", false, true, false, listOf("DOWN", "UP"), listOf(0, 14, 100, 92)),
                AppUiMapper.MappedNode("send_btn", "Button", "Send", "", true, false, false, emptyList(), listOf(78, 80, 96, 90)),
                AppUiMapper.MappedNode("danger_pay", "Button", "Pay with Mastercard", "", true, false, false, emptyList(), listOf(20, 70, 80, 78)),
                AppUiMapper.MappedNode("danger_del", "Button", "حذف الحساب", "", true, false, false, emptyList(), listOf(20, 60, 80, 68))
            )
        )
        val rawMap = AppUiMapper.buildExportJson("com.alibaba.intl.android.apps.poseidon", "Alibaba", listOf(snap))
        val proposal = AppSelectorRegistry.proposeProfileFromUiMap(rawMap, existing = null)
        assertNotNull(proposal)
        assertEquals(AppSelectorRegistry.ApprovalState.PENDING_APPROVAL, proposal!!.approvalState)
        assertTrue(proposal.proposedProfile.slots.containsKey(AppSelectorRegistry.SelectorSlot.SEARCH_INPUT))
        assertTrue(proposal.proposedProfile.slots.containsKey(AppSelectorRegistry.SelectorSlot.CHAT_LIST))
        assertTrue(proposal.proposedProfile.slots.containsKey(AppSelectorRegistry.SelectorSlot.SEND_BTN))
        assertTrue("Blocked safety nodes must be filtered out", proposal.blockedCount >= 2)
        assertTrue(proposal.diffs.any { it.slot == AppSelectorRegistry.SelectorSlot.SEARCH_INPUT && it.changeType == "ADDED" })
    }

    @Test
    fun proposeProfileFromUiMap_detectsModifiedDiffAgainstExisting() {
        val existing = AppSelectorRegistry.builtInProfiles["com.whatsapp.w4b"]!!
        val snap = AppUiMapper.ScreenSnapshot(
            screenIndex = 1,
            packageName = "com.whatsapp.w4b",
            screenW = 1080,
            screenH = 2400,
            capturedAtMs = 2000L,
            nodes = listOf(
                AppUiMapper.MappedNode("new_send_v2", "ImageButton", "Send", "", true, false, false, emptyList(), listOf(82, 82, 98, 92))
            )
        )
        val rawMap = AppUiMapper.buildExportJson("com.whatsapp.w4b", "WhatsApp Business", listOf(snap))
        val proposal = AppSelectorRegistry.proposeProfileFromUiMap(rawMap, existing = existing)
        assertNotNull(proposal)
        assertEquals(existing.version, proposal!!.baseVersion)
        assertEquals(existing.version + 1, proposal.proposedProfile.version)
        val sendDiff = proposal.diffs.firstOrNull { it.slot == AppSelectorRegistry.SelectorSlot.SEND_BTN }
        assertNotNull(sendDiff)
        assertEquals("MODIFIED", sendDiff!!.changeType)
        assertEquals("new_send_v2", sendDiff.proposed.viewIds.first())
    }

    @Test
    fun builtInStarterProfiles_coverAllEightAppsWithSafeLocators() {
        val expectedPackages = listOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.alibaba.intl.android.apps.poseidon",
            "com.einnovation.temu",
            "com.zzkko",
            "com.zhiliaoapp.musically",
            "com.instagram.android",
            "com.android.chrome"
        )
        for (pkg in expectedPackages) {
            val profile = AppSelectorRegistry.builtInProfiles[pkg]
            assertNotNull("Starter profile missing for $pkg", profile)
            assertTrue("Starter profile $pkg must have slots", profile!!.slots.isNotEmpty())
            for ((_, m) in profile.slots) {
                assertTrue(m.hasAnyLocator())
                assertFalse((m.viewIds + m.contentDescs + m.texts).any { WaSelectorConfig.isBlockedSafetyText(it) })
            }
        }
    }
}
