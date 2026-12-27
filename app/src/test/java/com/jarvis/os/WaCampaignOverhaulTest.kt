package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaCampaignOverhaulTest {

    // 1) ClusteredMentionPlanner
    @Test
    fun extractSharedPrefix_stripsTrailingLatinDigitsAndPunctuation() {
        assertEquals("عروض الرياض", ClusteredMentionPlanner.extractSharedPrefix("عروض الرياض 12"))
        assertEquals("قروب المبيعات", ClusteredMentionPlanner.extractSharedPrefix("قروب المبيعات - 3"))
    }

    @Test
    fun extractSharedPrefix_stripsTrailingArabicIndicDigits() {
        assertEquals("مجموعة أخبار", ClusteredMentionPlanner.extractSharedPrefix("مجموعة أخبار ٢١"))
        assertEquals("VIP", ClusteredMentionPlanner.extractSharedPrefix("VIP (٣)"))
    }

    @Test
    fun planBatches_clustersSharedPrefixAndPreservesSingletons() {
        val groups = listOf(
            "عروض الرياض 1",
            "عروض الرياض 2",
            "عروض الرياض 3",
            "فريق التصميم"
        )
        val batches = ClusteredMentionPlanner.planBatches(groups, maxBatchSize = 5)
        assertEquals(2, batches.size)
        val cluster = batches.first { it.isClustered }
        assertEquals("عروض الرياض", cluster.searchPrefix)
        assertEquals(3, cluster.targets.size)
        val solo = batches.first { !it.isClustered }
        assertEquals(listOf("فريق التصميم"), solo.targets)
    }

    @Test
    fun planBatches_chunksLargeClustersByMaxBatchSize() {
        val groups = (1..7).map { "متجر النخبة $it" }
        val batches = ClusteredMentionPlanner.planBatches(groups, maxBatchSize = 5)
        assertEquals(2, batches.size)
        assertEquals(5, batches[0].targets.size)
        assertEquals(2, batches[1].targets.size)
        assertTrue(batches.all { it.isClustered })
    }

    @Test
    fun planBatches_dropsExcludedNamesAndKeywordsNormalized() {
        val groups = listOf("أخبار الشركة 1", "أخبار الشركة 2", "قروب العائلة خاص", "شخص مستثنى")
        val batches = ClusteredMentionPlanner.planBatches(
            groupNames = groups,
            excludedNames = setOf("شخص مستثني"),
            excludeKeywords = setOf("العائله")
        )
        assertEquals(1, batches.size)
        assertEquals(listOf("أخبار الشركة 1", "أخبار الشركة 2"), batches[0].targets)
    }

    // 2) MentionSelectionVerifier
    @Test
    fun hasVerifiedDelta_requiresStrictIncrease() {
        assertTrue(MentionSelectionVerifier.hasVerifiedDelta(beforeCount = 2, afterCount = 3))
        assertFalse(MentionSelectionVerifier.hasVerifiedDelta(beforeCount = 2, afterCount = 2))
        assertFalse(MentionSelectionVerifier.hasVerifiedDelta(beforeCount = 3, afterCount = 2))
    }

    @Test
    fun missingBackfillCount_neverReturnsNegative() {
        assertEquals(2, MentionSelectionVerifier.missingBackfillCount(selectedCount = 3, expectedCount = 5))
        assertEquals(0, MentionSelectionVerifier.missingBackfillCount(selectedCount = 5, expectedCount = 5))
        assertEquals(0, MentionSelectionVerifier.missingBackfillCount(selectedCount = 6, expectedCount = 5))
    }

    @Test
    fun evaluateMentionDoneGate_prioritizesImeThenBackfillThenAllow() {
        assertEquals(
            MentionSelectionVerifier.GateDecision.WAIT_DISMISS_IME,
            MentionSelectionVerifier.evaluateMentionDoneGate(imeVisible = true, selectedCount = 5, expectedCount = 5)
        )
        assertEquals(
            MentionSelectionVerifier.GateDecision.TRIGGER_BACKFILL,
            MentionSelectionVerifier.evaluateMentionDoneGate(imeVisible = false, selectedCount = 3, expectedCount = 5)
        )
        assertEquals(
            MentionSelectionVerifier.GateDecision.ALLOW,
            MentionSelectionVerifier.evaluateMentionDoneGate(imeVisible = false, selectedCount = 5, expectedCount = 5)
        )
    }

    @Test
    fun evaluatePostSendCooldownGate_waitsUntilComposerCloses() {
        assertEquals(
            MentionSelectionVerifier.GateDecision.WAIT_COMPOSER_CLOSE,
            MentionSelectionVerifier.evaluatePostSendCooldownGate(composerActivityOpen = true)
        )
        assertEquals(
            MentionSelectionVerifier.GateDecision.ALLOW,
            MentionSelectionVerifier.evaluatePostSendCooldownGate(composerActivityOpen = false)
        )
    }

    // 3) GroupCategoryEngine
    @Test
    fun normalizeCategory_normalizesArabicLettersAndBlankDefault() {
        assertEquals(GroupCategoryEngine.DEFAULT_CATEGORY, GroupCategoryEngine.normalizeCategory("   "))
        assertEquals(GroupCategoryEngine.DEFAULT_CATEGORY, GroupCategoryEngine.normalizeCategory(null))
        assertEquals("اداره عامه", GroupCategoryEngine.normalizeCategory("  إدارة   عامّة "))
        assertEquals("مستشفي", GroupCategoryEngine.normalizeCategory("مستشفى"))
    }

    @Test
    fun filterForCampaign_filtersEnabledAndMatchesNormalizedCategory() {
        val groups = listOf(
            GroupCategoryEngine.CategorizedGroup("G1", "إعلانات", enabled = true),
            GroupCategoryEngine.CategorizedGroup("G2", "اعلانات", enabled = true),
            GroupCategoryEngine.CategorizedGroup("G3", "اعلانات", enabled = false),
            GroupCategoryEngine.CategorizedGroup("G4", "مبيعات", enabled = true)
        )
        val filtered = GroupCategoryEngine.filterForCampaign(groups, "اعلانات")
        assertEquals(listOf("G1", "G2"), filtered.map { it.name })
    }

    // 4) WhatsAppProfileResolver
    @Test
    fun resolve_primaryDefaultsToComWhatsappAndUserHandle0() {
        val resolved = WhatsAppProfileResolver.resolve(" primary ")
        assertEquals(WhatsAppProfileResolver.Profile.PRIMARY, resolved.profile)
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP, resolved.packageName)
        assertEquals("UserHandle{0}", resolved.userHandleLabel)

        val candidates = WhatsAppProfileResolver.candidatePackages("PRIMARY")
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP, candidates.first())
    }

    @Test
    fun resolve_twinDefaultsToW4bAndUserHandle999AndHonorsOverride() {
        val resolvedDefault = WhatsAppProfileResolver.resolve("twin")
        assertEquals(WhatsAppProfileResolver.Profile.TWIN, resolvedDefault.profile)
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP_BUSINESS, resolvedDefault.packageName)
        assertEquals("UserHandle{999}", resolvedDefault.userHandleLabel)

        val resolvedOverride = WhatsAppProfileResolver.resolve("TWIN", configuredTwinPkg = "com.whatsapp")
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP, resolvedOverride.packageName)
    }
}
