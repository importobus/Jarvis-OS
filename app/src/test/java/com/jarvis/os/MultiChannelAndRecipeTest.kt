package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiChannelAndRecipeTest {

    // 1) ChannelAdapters
    @Test
    fun instagramMimeValidation_rejectsWildcardsAndAllowsConcrete() {
        assertTrue(ChannelAdapters.isAllowedInstagramMime("image/jpeg"))
        assertTrue(ChannelAdapters.isAllowedInstagramMime("video/mp4"))
        assertFalse(ChannelAdapters.isAllowedInstagramMime("image/*"))
        assertFalse(ChannelAdapters.isAllowedInstagramMime("*/*"))
        assertFalse(ChannelAdapters.isAllowedInstagramMime(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildLaunchConfig_instagramRejectsWildcardMime() {
        ChannelAdapters.buildLaunchConfig(
            channel = ChannelAdapters.Channel.INSTAGRAM,
            profile = "PRIMARY",
            mimeType = "image/*"
        )
    }

    @Test
    fun buildLaunchConfig_instagramAcceptsConcreteMimeAndPackage() {
        val cfg = ChannelAdapters.buildLaunchConfig(
            channel = ChannelAdapters.Channel.INSTAGRAM,
            profile = "TWIN",
            mimeType = "image/png"
        )
        assertEquals(ChannelAdapters.PKG_INSTAGRAM, cfg.packageName)
        assertEquals("UserHandle{999}", cfg.userHandleLabel)
        assertEquals("image/png", cfg.mimeType)
    }

    @Test
    fun buildLaunchConfig_telegramUsesMultipleActionAndPriorityOrder() {
        val cfg = ChannelAdapters.buildLaunchConfig(
            channel = ChannelAdapters.Channel.TELEGRAM,
            profile = "PRIMARY",
            mimeType = "image/jpeg",
            multipleAttachments = true
        )
        assertEquals(ChannelAdapters.PKG_TELEGRAM, cfg.packageName)
        assertEquals(ChannelAdapters.ACTION_SEND_MULTIPLE, cfg.intentAction)
        assertEquals(listOf("contentDesc", "boundsPct", "viewId"), cfg.selectorPriority)
    }

    @Test
    fun buildLaunchConfig_whatsappUsesProfileResolver() {
        val cfgPrimary = ChannelAdapters.buildLaunchConfig(ChannelAdapters.Channel.WHATSAPP, "PRIMARY")
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP, cfgPrimary.packageName)
        assertEquals("UserHandle{0}", cfgPrimary.userHandleLabel)

        val cfgTwin = ChannelAdapters.buildLaunchConfig(ChannelAdapters.Channel.WHATSAPP, "TWIN")
        assertEquals(WhatsAppProfileResolver.PKG_WHATSAPP_BUSINESS, cfgTwin.packageName)
        assertEquals("UserHandle{999}", cfgTwin.userHandleLabel)
    }

    // 2) BrandAccountGuard
    @Test
    fun brandAccountGuard_allowsMatchingPackageAndAccount() {
        val res = BrandAccountGuard.verifyTarget(
            expectedPackage = "com.whatsapp",
            actualPackage = "com.whatsapp",
            expectedAccountLabel = "الشركة الأساسية",
            actualAccountLabel = "الشركه الاساسيه"
        )
        assertTrue(res.allowed)
    }

    @Test
    fun brandAccountGuard_blocksPackageMismatch() {
        val res = BrandAccountGuard.verifyTarget(
            expectedPackage = "com.whatsapp",
            actualPackage = "com.whatsapp.w4b",
            expectedAccountLabel = "الأساسي",
            actualAccountLabel = "الأساسي"
        )
        assertFalse(res.allowed)
        assertTrue(res.reasonAr.contains("الحزمة"))
    }

    @Test
    fun brandAccountGuard_blocksAccountLabelMismatch() {
        val res = BrandAccountGuard.verifyTarget(
            expectedPackage = "com.instagram.android",
            actualPackage = "com.instagram.android",
            expectedAccountLabel = "Brand A",
            actualAccountLabel = "Brand B"
        )
        assertFalse(res.allowed)
        assertTrue(res.reasonAr.contains("الحساب"))
    }

    // 3) AbstractRecipeEngine
    @Test
    fun canPromoteToVerified_requiresDryRunOrVerified() {
        assertFalse(AbstractRecipeEngine.canPromoteToVerified(AbstractRecipeEngine.RecipeState.DRAFT))
        assertTrue(AbstractRecipeEngine.canPromoteToVerified(AbstractRecipeEngine.RecipeState.DRY_RUN))
        assertTrue(AbstractRecipeEngine.canPromoteToVerified(AbstractRecipeEngine.RecipeState.VERIFIED))
    }

    @Test
    fun expandForEachTarget_skipsExcludedAndArchivedAndSubstitutesParams() {
        val steps = AbstractRecipeEngine.expandForEachTarget(
            template = "أرسل {msg} إلى {target}",
            targets = listOf("قروب 1", "قروب مستبعد", "قروب مؤرشف", "قروب 2"),
            params = mapOf("msg" to "عرض جديد"),
            excludedTargets = setOf("قروب مستبعد"),
            archivedRowTargets = setOf("قروب مؤرشف")
        )
        assertEquals(2, steps.size)
        assertEquals("أرسل عرض جديد إلى قروب 1", steps[0].renderedCommand)
        assertEquals("أرسل عرض جديد إلى قروب 2", steps[1].renderedCommand)
        assertEquals(0, steps[0].targetIndex)
        assertEquals(1, steps[1].targetIndex)
    }

    @Test
    fun remainingSteps_resumesFromCheckpoint() {
        val all = listOf(
            AbstractRecipeEngine.ExpandedStep(0, "T0", "cmd0"),
            AbstractRecipeEngine.ExpandedStep(1, "T1", "cmd1"),
            AbstractRecipeEngine.ExpandedStep(2, "T2", "cmd2")
        )
        val cp = AbstractRecipeEngine.RecipeCheckpoint(recipeId = "r1", lastCompletedIndex = 0, totalTargets = 3)
        assertFalse(cp.isComplete())
        assertEquals(1, cp.nextIndex())
        val rem = AbstractRecipeEngine.remainingSteps(all, cp)
        assertEquals(listOf("T1", "T2"), rem.map { it.target })

        val doneCp = AbstractRecipeEngine.RecipeCheckpoint(recipeId = "r1", lastCompletedIndex = 2, totalTargets = 3)
        assertTrue(doneCp.isComplete())
        assertTrue(AbstractRecipeEngine.remainingSteps(all, doneCp).isEmpty())
    }

    @Test
    fun resolveDraftCommandOwner_disambiguatesSkillVsRecipe() {
        assertEquals(
            AbstractRecipeEngine.DraftOwner.RECIPE,
            AbstractRecipeEngine.resolveDraftCommandOwner("SKILL", "اعتمد وصفة")
        )
        assertEquals(
            AbstractRecipeEngine.DraftOwner.SKILL,
            AbstractRecipeEngine.resolveDraftCommandOwner("RECIPE", "احفظ المهارة")
        )
        assertEquals(
            AbstractRecipeEngine.DraftOwner.RECIPE,
            AbstractRecipeEngine.resolveDraftCommandOwner("RECIPE", "موافق")
        )
        assertEquals(
            AbstractRecipeEngine.DraftOwner.NONE,
            AbstractRecipeEngine.resolveDraftCommandOwner(null, "موافق")
        )
    }

    // 4) CommandGrammarPrecedence
    @Test
    fun classifyRoute_emergencyStopAlwaysHighestRank() {
        assertEquals(CommandGrammarPrecedence.RouteLayer.EMERGENCY_STOP, CommandGrammarPrecedence.classifyRoute("طارئ"))
        assertEquals(CommandGrammarPrecedence.RouteLayer.EMERGENCY_STOP, CommandGrammarPrecedence.classifyRoute("إيقاف طارئ"))
        assertEquals(CommandGrammarPrecedence.RouteLayer.P7_RECIPES, CommandGrammarPrecedence.classifyRoute("علّم وصفة نشر"))
        assertEquals(CommandGrammarPrecedence.RouteLayer.SKILL_RECORDER, CommandGrammarPrecedence.classifyRoute("علّم جارفيس علي بابا"))
        assertEquals(CommandGrammarPrecedence.RouteLayer.P4_GROUP_CATEGORIES, CommandGrammarPrecedence.classifyRoute("تصنيفات القروبات"))
        assertEquals(CommandGrammarPrecedence.RouteLayer.P1_WORK_VAULT, CommandGrammarPrecedence.classifyRoute("أغلق إذن الذكاء"))
        assertTrue(
            CommandGrammarPrecedence.RouteLayer.EMERGENCY_STOP.rank <
                CommandGrammarPrecedence.RouteLayer.P7_RECIPES.rank
        )
    }

    // 5) JarvisDbV7Schema
    @Test
    fun jarvisDbV7Schema_hasAllTablesAndZeroFts5() {
        val stmts = JarvisDbV7Schema.getMigrationV7Statements()
        assertEquals(7, JarvisDbV7Schema.TARGET_DB_VERSION)
        assertFalse(JarvisDbV7Schema.containsForbiddenFts(stmts))
        val joined = stmts.joinToString("\n")
        val requiredTables = listOf(
            "vault_entities",
            "vault_items",
            "vault_bundles",
            "vault_bundle_items",
            "vault_entity_rules",
            "ai_consent_audit",
            "learned_templates",
            "business_asset_cache",
            "routing_stats",
            "scheduled_media_campaigns",
            "recipe_definitions",
            "recipe_runs"
        )
        for (tbl in requiredTables) {
            assertTrue("Missing table $tbl", joined.contains(tbl))
        }
    }
}
