package com.jarvis.os.ui.cp07

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.jarvis.os.DynamicIslandCp07Mapper
import com.jarvis.os.IslandState
import com.jarvis.os.OrganismStateBus
import java.io.File

class V290CoreC7ParityTest {

    private fun resolveLayoutDir(): File {
        val fromRoot = File("app/src/main/res/layout")
        if (fromRoot.isDirectory) return fromRoot
        val fromApp = File("src/main/res/layout")
        if (fromApp.isDirectory) return fromApp
        throw IllegalStateException(
            "Could not locate res/layout from working directory: ${File(".").absolutePath}"
        )
    }

    private fun readLayout(name: String): String {
        val file = File(resolveLayoutDir(), name)
        assertTrue("Missing layout file: ${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun extractElementBlock(xml: String, id: String): String {
        val idToken = "android:id=\"@+id/$id\""
        val idIdx = xml.indexOf(idToken)
        assertTrue("Missing id $idToken", idIdx >= 0)
        val openIdx = xml.lastIndexOf('<', idIdx)
        val closeIdx = xml.indexOf("/>", idIdx).let { selfClose ->
            val gt = xml.indexOf('>', idIdx)
            if (selfClose >= 0 && (gt < 0 || selfClose < gt)) selfClose + 2 else gt + 1
        }
        return xml.substring(openIdx, closeIdx)
    }

    @Test
    fun normalizedMaterialFactor_staysWithinUnitShaderRange() {
        for (state in Cp07SystemState.values()) {
            val mat = Cp07UniformMath.normalizedMaterialFactor(state)
            assertTrue("State $state mat=$mat out of [0,1]", mat in 0f..1f)
        }
        assertEquals(0.00f, Cp07UniformMath.normalizedMaterialFactor(Cp07SystemState.IDLE), 1e-4f)
        assertEquals(0.28f, Cp07UniformMath.normalizedMaterialFactor(Cp07SystemState.LISTENING), 1e-4f)
        assertEquals(0.12f, Cp07UniformMath.normalizedMaterialFactor(Cp07SystemState.THINKING), 1e-4f)
        assertEquals(0.35f, Cp07UniformMath.normalizedMaterialFactor(Cp07SystemState.SPEAKING), 1e-4f)
    }

    @Test
    fun dampDragDisplacement_neverExceedsMaxDragRadius() {
        val maxR = 170f
        assertEquals(0f, Cp07UniformMath.dampDragDisplacement(0f, maxR), 1e-4f)
        val mid = Cp07UniformMath.dampDragDisplacement(170f, maxR)
        assertTrue("Expected tanh(1)*170 (~129.5), got $mid", mid in 125f..135f)
        val extreme = Cp07UniformMath.dampDragDisplacement(10_000f, maxR)
        assertTrue("Extreme pull must stay <= maxR", extreme <= maxR)
        assertEquals(0f, Cp07UniformMath.dampDragDisplacement(Float.NaN, maxR), 1e-4f)
    }

    @Test
    fun resLayout_containsExactSixCanonicalLayoutFiles() {
        val layoutFiles = resolveLayoutDir()
            .listFiles { f -> f.isFile && f.extension == "xml" }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()
        val expected = listOf(
            "activity_assist_overlay.xml",
            "activity_main.xml",
            "tab_home.xml",
            "tab_system.xml",
            "tab_tools.xml",
            "tab_whatsapp.xml"
        )
        assertEquals(expected, layoutFiles)
    }

    @Test
    fun allLayouts_containZeroBannedHexColorsAndZeroRenderEffect() {
        val banned = listOf("#64748B", "#0EA5E9", "#7C3AED", "RenderEffect")
        val layoutFiles = resolveLayoutDir().listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty()
        assertTrue("Expected layout xml files", layoutFiles.isNotEmpty())
        for (file in layoutFiles) {
            val content = file.readText(Charsets.UTF_8)
            for (token in banned) {
                assertFalse(
                    "Found banned token '$token' in ${file.name}",
                    content.contains(token, ignoreCase = true)
                )
            }
        }
    }

    @Test
    fun activityMain_hasCoreC7ChromeAndPreservesLegacyIds() {
        val xml = readLayout("activity_main.xml")
        val requiredIds = listOf(
            "btnTopMenu",
            "btnTopProfile",
            "floatingDockContainer",
            "dockScrimView",
            "btnDockHome",
            "btnDockTools",
            "tvTitle",
            "statusPillButton",
            "tvStatusPills",
            "navBarContainer"
        )
        for (id in requiredIds) {
            assertTrue("activity_main.xml missing @+id/$id", xml.contains("android:id=\"@+id/$id\""))
        }
    }

    @Test
    fun tabHome_hasHiddenCommandCapsuleHostAndPreservesCommandControls() {
        val xml = readLayout("tab_home.xml")
        val capsuleBlock = extractElementBlock(xml, "commandCapsuleHost")
        assertTrue(
            "commandCapsuleHost must have android:visibility=\"gone\"",
            capsuleBlock.contains("android:visibility=\"gone\"")
        )
        for (id in listOf("etCommand", "btnMic", "btnRunCommand")) {
            assertTrue("tab_home.xml missing @+id/$id", xml.contains("android:id=\"@+id/$id\""))
        }
    }

    @Test
    fun activityAssistOverlay_embedsCp07LiquidCoreViewAndPreservesOrbAssist() {
        val xml = readLayout("activity_assist_overlay.xml")
        assertTrue(
            "activity_assist_overlay.xml must embed Cp07LiquidCoreView",
            xml.contains("Cp07LiquidCoreView")
        )
        assertTrue(
            "activity_assist_overlay.xml missing @+id/cp07VoiceCore",
            xml.contains("android:id=\"@+id/cp07VoiceCore\"")
        )
        assertTrue(
            "activity_assist_overlay.xml missing @+id/orbAssist",
            xml.contains("android:id=\"@+id/orbAssist\"")
        )
    }

    @Test
    fun tabTools_hasSegmentedBarSplitCardsAndGlowCta() {
        val xml = readLayout("tab_tools.xml")
        for (id in listOf("toolsSegBar", "toolsSegThumb", "toolsSplitCards", "btnToolsGlowCta")) {
            assertTrue("tab_tools.xml missing @+id/$id", xml.contains("android:id=\"@+id/$id\""))
        }
    }

    @Test
    fun tabWhatsapp_hasHitlContainerSegThumbAnd48dpBrandButtons() {
        val xml = readLayout("tab_whatsapp.xml")
        for (id in listOf("waHitlContainer", "waBrandSegThumb")) {
            assertTrue("tab_whatsapp.xml missing @+id/$id", xml.contains("android:id=\"@+id/$id\""))
        }
        for (id in listOf("btnBrandYshop", "btnBrandImporto")) {
            val block = extractElementBlock(xml, id)
            assertTrue("$id must have layout_height=\"48dp\"", block.contains("android:layout_height=\"48dp\""))
            assertFalse("$id must not use layout_height=\"40dp\"", block.contains("android:layout_height=\"40dp\""))
        }
    }

    @Test
    fun tabSystem_hasSplitStatCardsGlowAndWhitePillsNoDuplicateIds() {
        val xml = readLayout("tab_system.xml")
        assertTrue(xml.contains("android:clipToPadding=\"false\""))
        assertTrue(xml.contains("android:paddingStart=\"20dp\""))
        assertTrue(xml.contains("android:paddingEnd=\"20dp\""))
        assertTrue(xml.contains("android:paddingBottom=\"104dp\""))
        assertTrue(xml.contains("@drawable/bg_stat_card_featured"))
        assertTrue(xml.contains("@drawable/bg_stat_card"))
        assertTrue(xml.contains("@drawable/bg_glow_cta"))
        assertTrue(xml.contains("@drawable/bg_white_cta_pill"))
        assertTrue(xml.contains("@drawable/bg_hitl_card"))

        val ids = Regex("""android:id="@\+id/([^"]+)"""").findAll(xml).map { it.groupValues[1] }.toList()
        val duplicates = ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue("Duplicate IDs in tab_system.xml: $duplicates", duplicates.isEmpty())
    }

    @Test
    fun organismStateAndPreset_supportApprovalAndSpeakingSpec() {
        val approval = Cp07SystemState.values().firstOrNull { it.name == "APPROVAL" }
        assertTrue("Cp07SystemState.APPROVAL must exist", approval != null)

        val speakingPreset = Cp07OrganismPreset.forState(Cp07SystemState.SPEAKING)
        assertEquals(5f, speakingPreset.morphType, 1e-4f)
        assertEquals(0.72f, speakingPreset.semTint, 1e-4f)
    }

    @Test
    fun dynamicIslandCp07Mapper_mapsAllCoreC7ExpressionsAndSleepGuards() {
        val neutral = OrganismStateBus.State()

        val listening = DynamicIslandCp07Mapper.resolve(IslandState.LIVE_VOICE, neutral, audioRms = 0.02f)
        assertEquals(Cp07SystemState.LISTENING, listening.systemState)
        assertEquals(Cp07MorphGlyph.NONE, listening.morphGlyph)
        assertEquals(Cp07FpsTier.ACTIVE_60, listening.fpsTier)

        val speaking = DynamicIslandCp07Mapper.resolve(IslandState.LIVE_VOICE, neutral, audioRms = 0.45f)
        assertEquals(Cp07SystemState.SPEAKING, speaking.systemState)
        assertEquals(Cp07FpsTier.ACTIVE_60, speaking.fpsTier)

        val consent = DynamicIslandCp07Mapper.resolve(IslandState.AI_CONSENT_SESSION, neutral)
        assertEquals(Cp07SystemState.APPROVAL, consent.systemState)
        assertEquals(Cp07MorphGlyph.QUESTION_AR, consent.morphGlyph)
        assertTrue("Glyph anchor should shift down to prevent clipping", consent.orbNormY < 0f)

        val alarm = DynamicIslandCp07Mapper.resolve(IslandState.TIMER_ALARM, neutral)
        assertEquals(Cp07SystemState.REMINDER_ALERT, alarm.systemState)
        assertEquals(Cp07MorphGlyph.EXCLAMATION, alarm.morphGlyph)
        assertEquals(Cp07FpsTier.ACTIVE_60, alarm.fpsTier)

        val thermal = DynamicIslandCp07Mapper.resolve(
            IslandState.ACTIVE_TASK,
            neutral.copy(thermalWarning = true)
        )
        assertEquals(Cp07SystemState.THERMAL_GUARD, thermal.systemState)
        assertEquals(Cp07MorphGlyph.EXCLAMATION, thermal.morphGlyph)
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, thermal.fpsTier)

        val campaign = DynamicIslandCp07Mapper.resolve(
            IslandState.CAMPAIGN_PROGRESS,
            neutral,
            progressPct = 65
        )
        assertEquals(Cp07SystemState.APPROVAL, campaign.systemState)
        assertEquals(0.65f, campaign.progress, 1e-4f)

        val waiting = DynamicIslandCp07Mapper.resolve(
            IslandState.SILENT_COMPANION,
            neutral.copy(emotion = OrganismStateBus.Emotion.WAITING)
        )
        assertEquals(Cp07SystemState.THINKING, waiting.systemState)
        assertEquals(Cp07MorphGlyph.QUESTION_AR, waiting.morphGlyph)

        val reduced = DynamicIslandCp07Mapper.resolve(
            IslandState.LIVE_VOICE,
            neutral,
            isReducedMotionOrPowerSave = true
        )
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, reduced.fpsTier)
    }

    @Test
    fun incomingNotification_ownsExpressionDespiteUnrelatedOrganismState() {
        val staleStates = listOf(
            OrganismStateBus.State(emotion = OrganismStateBus.Emotion.WAITING),
            OrganismStateBus.State(emotion = OrganismStateBus.Emotion.SURPRISED),
            OrganismStateBus.State(lowBatteryAlert = true, lowVoltageAlert = true),
            OrganismStateBus.State(reminderActive = true, xRayActive = true)
        )
        for (state in staleStates) {
            val notification = DynamicIslandCp07Mapper.resolve(IslandState.INCOMING_NOTIFICATION, state)
            assertEquals(Cp07SystemState.IDLE, notification.systemState)
            assertEquals(Cp07MorphGlyph.NONE, notification.morphGlyph)
            assertEquals(Cp07FpsTier.IDLE_24, notification.fpsTier)
        }
    }

    @Test
    fun incomingNotification_preservesThermalAndSleepFrameGuards() {
        val hot = OrganismStateBus.State(thermalWarning = true)
        val notification = DynamicIslandCp07Mapper.resolve(IslandState.INCOMING_NOTIFICATION, hot)
        assertEquals(Cp07SystemState.IDLE, notification.systemState)
        assertEquals(Cp07MorphGlyph.NONE, notification.morphGlyph)
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, notification.fpsTier)
        val sleeping = DynamicIslandCp07Mapper.resolve(
            IslandState.INCOMING_NOTIFICATION, hot.copy(screenOffHibernated = true)
        )
        assertEquals(Cp07SystemState.SLEEP_TUCKED, sleeping.systemState)
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, sleeping.fpsTier)
    }

    @Test
    fun dynamicIslandOverlay_embedsCp07LiquidCoreWithCleanEglRelease() {
        val overlayFile = listOf(
            File("app/src/main/java/com/jarvis/os/JarvisDynamicIslandOverlay.kt"),
            File("src/main/java/com/jarvis/os/JarvisDynamicIslandOverlay.kt")
        ).firstOrNull { it.isFile }
        assertTrue("JarvisDynamicIslandOverlay.kt not found", overlayFile != null)
        val src = overlayFile!!.readText(Charsets.UTF_8)
        assertTrue("Must embed Cp07LiquidCoreView", src.contains("Cp07LiquidCoreView(overlayCtx)"))
        assertTrue("Must initialize cp07_frag", src.contains("R.raw.cp07_frag"))
        assertTrue("Must pause EGL on hide", src.contains("core?.onPause()"))
        assertTrue("Must release EGL on hide", src.contains("core?.release()"))
    }
}
