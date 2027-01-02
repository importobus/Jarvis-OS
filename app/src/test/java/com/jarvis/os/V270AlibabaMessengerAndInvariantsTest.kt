package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JARVIS OS v2.7.0 Pure-JVM Unit Tests (13 tests):
 * - 8 tests for Alibaba Direct Search Deep-Link, Messenger aliases/slots, and PopupDismisser safety
 * - 5 tests for v2.7.0 Hard Invariants (OFF_CLASSIC_NAV default, 136/136 R.id.*, 0 FTS5, 0 RenderEffect, 0 loud hexes)
 */
class V270AlibabaMessengerAndInvariantsTest {

    // -------------------------------------------------------------------------
    // Alibaba, Messenger & PopupDismisser (8 tests)
    // -------------------------------------------------------------------------

    @Test
    fun alibabaDeepLink_encodesArabicAndEnglishQueries() {
        val urlEn = AppLauncherHelper.buildAlibabaSearchDeepLink("perfume glass bottle")
        assertEquals("https://www.alibaba.com/trade/search?SearchText=perfume%20glass%20bottle", urlEn)
        val urlAr = AppLauncherHelper.buildAlibabaSearchDeepLink("زجاجات عطور")
        assertNotNull(urlAr)
        assertTrue(urlAr!!.startsWith("https://www.alibaba.com/trade/search?SearchText="))
        assertFalse(urlAr.contains(" "))
    }

    @Test
    fun alibabaDeepLink_returnsNullForBlankQuery() {
        assertNull(AppLauncherHelper.buildAlibabaSearchDeepLink(""))
        assertNull(AppLauncherHelper.buildAlibabaSearchDeepLink("   "))
    }

    @Test
    fun launcherAliases_resolveMessengerAndMessengerLiteBeforeFacebook() {
        assertEquals("com.facebook.orca", AppLauncherHelper.resolveKnownPackage("الماسنجر"))
        assertEquals("com.facebook.orca", AppLauncherHelper.resolveKnownPackage("ماسنجر"))
        assertEquals("com.facebook.orca", AppLauncherHelper.resolveKnownPackage("messenger"))
        assertEquals("com.facebook.mlite", AppLauncherHelper.resolveKnownPackage("ماسنجر لايت"))
        assertEquals("com.alibaba.intl.android.apps.poseidon", AppLauncherHelper.resolveKnownPackage("علي بابا"))
    }

    @Test
    fun selectorRegistry_hasAlibabaChatListAndMessengerProfiles() {
        val alibaba = AppSelectorRegistry.builtInProfiles["com.alibaba.intl.android.apps.poseidon"]
        assertNotNull(alibaba)
        val chatSlot = alibaba!!.slots[AppSelectorRegistry.SelectorSlot.CHAT_LIST]
        assertNotNull(chatSlot)
        assertTrue(chatSlot!!.preferGestureTap)
        assertEquals(4, chatSlot.boundsPct.size)

        val messenger = AppSelectorRegistry.builtInProfiles["com.facebook.orca"]
        assertNotNull(messenger)
        assertNotNull(messenger!!.slots[AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER])
        assertNotNull(AppSelectorRegistry.builtInProfiles["com.facebook.mlite"])
    }

    @Test
    fun popupDismisser_matchesSafeCloseAndSkipLabels() {
        assertTrue(PopupDismisser.isCloseLabel("Close"))
        assertTrue(PopupDismisser.isCloseLabel("Skip"))
        assertTrue(PopupDismisser.isCloseLabel("✕"))
        assertTrue(PopupDismisser.isCloseLabel("إغلاق"))
        assertTrue(PopupDismisser.isCloseLabel("تخطي"))
        assertTrue(PopupDismisser.isCloseLabel("", "com.alibaba:id/iv_close"))
    }

    @Test
    fun popupDismisser_strictlyRejectsDangerousPaymentOrBuyLabels() {
        assertFalse(PopupDismisser.isCloseLabel("Pay Now"))
        assertFalse(PopupDismisser.isCloseLabel("Checkout"))
        assertFalse(PopupDismisser.isCloseLabel("Buy Now"))
        assertFalse(PopupDismisser.isCloseLabel("دفع"))
        assertFalse(PopupDismisser.isCloseLabel("شراء"))
        assertEquals(
            0,
            PopupDismisser.scoreDismissCandidate(
                PopupDismisser.DismissCandidate("Pay & Close", "id/btn_pay", listOf(70, 80, 95, 92), true)
            )
        )
    }

    @Test
    fun popupDismisser_scoresCornerCloseButtonHigh() {
        val score = PopupDismisser.scoreDismissCandidate(
            PopupDismisser.DismissCandidate("✕", "com.alibaba:id/iv_close", listOf(84, 15, 94, 21), true)
        )
        assertTrue("Expected high dismiss score >= 100, got $score", score >= 100)
    }

    @Test
    fun alibabaPackageHelper_identifiesPoseidonAndWireless() {
        assertTrue(AppLauncherHelper.isAlibabaPackage("com.alibaba.intl.android.apps.poseidon"))
        assertTrue(AppLauncherHelper.isAlibabaPackage("com.alibaba.wireless"))
        assertFalse(AppLauncherHelper.isAlibabaPackage("com.facebook.orca"))
    }

    // -------------------------------------------------------------------------
    // v2.7.0 Hard Invariants (5 tests)
    // -------------------------------------------------------------------------

    @Test
    fun v270DefaultFlags_useClassicNavAndMinimalHome() {
        val snap = FeatureFlagsSnapshot()
        assertEquals(Cp07CoreMode.OFF_CLASSIC_NAV, snap.cp07CoreMode)
        assertFalse(snap.nowContextStrip)
        assertEquals(Cp07CoreMode.OFF_CLASSIC_NAV, snap.effectiveCp07Mode(false, false))
    }

    @Test
    fun v270ManifestAndAccessibility_declareScreenshotAndTargetPackages() {
        val root = findProjectRoot()
        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("com.alibaba.intl.android.apps.poseidon"))
        assertTrue(manifest.contains("com.facebook.orca"))
        val a11y = File(root, "app/src/main/res/xml/accessibility_service_config.xml").readText()
        assertTrue(a11y.contains("android:canTakeScreenshot=\"true\""))
    }

    @Test
    fun v270Invariant_zeroFts5InKotlinSources() {
        val root = findProjectRoot()
        val srcDir = File(root, "app/src/main/java")
        val hits = srcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("USING fts5", ignoreCase = true) }
            .toList()
        assertTrue("Found forbidden FTS5 in: ${hits.map { it.name }}", hits.isEmpty())
    }

    @Test
    fun v270Invariant_zeroRenderEffectBlurInSources() {
        val root = findProjectRoot()
        val srcDir = File(root, "app/src/main/java")
        val hits = srcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("RenderEffect.createBlurEffect") }
            .toList()
        assertTrue("Found forbidden RenderEffect blur in: ${hits.map { it.name }}", hits.isEmpty())
    }

    @Test
    fun v270Invariant_coreLayoutIdsPresentZeroDuplicatesAndZeroLoudHexes() {
        val root = findProjectRoot()
        val layoutDir = File(root, "app/src/main/res/layout")
        val idRegex = Regex("""android:id="@\+id/([A-Za-z0-9_]+)"""")
        val idLocations = mutableMapOf<String, MutableList<String>>()
        layoutDir.listFiles()?.filter { it.extension == "xml" }?.sortedBy { it.name }?.forEach { f ->
            idRegex.findAll(f.readText()).forEach { m ->
                val id = m.groupValues[1]
                idLocations.getOrPut(id) { mutableListOf() }.add(f.name)
            }
        }
        val duplicates = idLocations.filterValues { it.size > 1 }
        assertTrue("Duplicate layout R.id.* found: $duplicates", duplicates.isEmpty())

        val requiredCoreIds = listOf(
            "mainRootContainer", "tabContentHost", "navBarContainer", "tvStatusPills",
            "btnTabHome", "btnTabWa", "btnTabTools", "btnTabSystem",
            "tabHome", "tabWhatsapp", "tabTools", "tabSystem"
        )
        val missing = requiredCoreIds.filterNot { it in idLocations.keys }
        assertTrue("Missing required core layout IDs: $missing", missing.isEmpty())

        val loudHexes = listOf("#7C3AED", "#FF00FF", "#00FF00", "#10B981")
        val layoutText = layoutDir.listFiles()?.filter { it.extension == "xml" }?.joinToString("\n") { it.readText() }.orEmpty()
        for (hex in loudHexes) {
            assertFalse("Found forbidden loud hex $hex in layouts", layoutText.contains(hex, ignoreCase = true))
        }
    }

    private fun findProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(4) {
            if (File(dir, "app/src/main/AndroidManifest.xml").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return File(".")
    }
}
