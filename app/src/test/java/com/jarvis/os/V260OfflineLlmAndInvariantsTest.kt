package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V260OfflineLlmAndInvariantsTest {

    // ── E. OfflineLlmPolicy (10 tests) ──────────────────────────────────────

    @Test
    fun offlineLlm_thermalGate_dischargingBlocksAt42_5C_allowsAt42_4C() {
        val blocked = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 42.5f, isCharging = false, batteryPct = 60, voltageMv = 3900, availRamMb = 2500)
        )
        assertFalse(blocked.allowed)
        assertEquals(LocalLlmBlockReason.THERMAL_HIGH, blocked.reason)

        val allowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 42.4f, isCharging = false, batteryPct = 60, voltageMv = 3900, availRamMb = 2500)
        )
        assertTrue(allowed.allowed)
    }

    @Test
    fun offlineLlm_thermalGate_chargingStricterAt41_0C() {
        val blocked = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 41.0f, isCharging = true, batteryPct = 70, voltageMv = 4100, availRamMb = 2500)
        )
        assertFalse(blocked.allowed)
        assertEquals(LocalLlmBlockReason.THERMAL_HIGH_CHARGING, blocked.reason)

        val allowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 40.9f, isCharging = true, batteryPct = 70, voltageMv = 4100, availRamMb = 2500)
        )
        assertTrue(allowed.allowed)
    }

    @Test
    fun offlineLlm_batteryGate_blocksAt15Pct_allowsAt16PctWhenDischarging() {
        val blocked = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 15, voltageMv = 3750, availRamMb = 2400)
        )
        assertFalse(blocked.allowed)
        assertEquals(LocalLlmBlockReason.BATTERY_LOW, blocked.reason)

        val allowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 16, voltageMv = 3750, availRamMb = 2400)
        )
        assertTrue(allowed.allowed)

        val chargingAllowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = true, batteryPct = 15, voltageMv = 3750, availRamMb = 2400)
        )
        assertTrue(chargingAllowed.allowed)
    }

    @Test
    fun offlineLlm_voltageGate_blocksAt3550mV_allowsAt3560mV() {
        val blocked = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 50, voltageMv = 3550, availRamMb = 2400)
        )
        assertFalse(blocked.allowed)
        assertEquals(LocalLlmBlockReason.VOLTAGE_CRITICAL, blocked.reason)

        val allowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 50, voltageMv = 3560, availRamMb = 2400)
        )
        assertTrue(allowed.allowed)
    }

    @Test
    fun offlineLlm_ramGate_blocksBelow1800Mb_allowsAt1800Mb() {
        val blocked = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 50, voltageMv = 3900, availRamMb = 1799)
        )
        assertFalse(blocked.allowed)
        assertEquals(LocalLlmBlockReason.RAM_LOW, blocked.reason)

        val allowed = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 34.0f, isCharging = false, batteryPct = 50, voltageMv = 3900, availRamMb = 1800)
        )
        assertTrue(allowed.allowed)
    }

    @Test
    fun offlineLlm_textOnlyActionStripping_removesActionAndToolTags() {
        val raw = "مرحباً سعيد <action>send_whatsapp</action> [[TOOL:place_call]] ملخصك جاهز."
        val safe = OfflineLlmPolicy.sanitizeTextOnlyOutput(raw)
        assertTrue(safe.strippedUnsafeContent)
        assertFalse(safe.text.contains("<action>"))
        assertFalse(safe.text.contains("TOOL:"))
        assertTrue(safe.text.contains("مرحباً سعيد"))
        assertTrue(safe.text.contains("ملخصك جاهز."))
    }

    @Test
    fun offlineLlm_privateNotesRouting_alwaysForcesLocalOnly() {
        assertEquals(
            LocalLlmRouteMode.LOCAL_PRIVATE_STRICT,
            OfflineLlmPolicy.decideRoute("لخص ملاحظتي", VaultZone.PERSONAL, cloudAvailable = true, featureEnabled = false)
        )
        assertEquals(
            LocalLlmRouteMode.LOCAL_PRIVATE_STRICT,
            OfflineLlmPolicy.decideRoute("أوفلاين: رتب مهام اليوم", null, cloudAvailable = true, featureEnabled = true)
        )
        assertEquals(
            LocalLlmRouteMode.LOCAL_EMERGENCY_FALLBACK,
            OfflineLlmPolicy.decideRoute("كم سعر الصرف؟", null, cloudAvailable = false, featureEnabled = true)
        )
    }

    @Test
    fun offlineLlm_modelProfileSelection_qwen1_5B_vs_gemma1B() {
        assertEquals(
            LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M,
            OfflineLlmPolicy.recommendProfile(availRamMb = 3200, tempC = 35.0f)
        )
        assertEquals(
            LocalLlmModelProfile.GEMMA_3_1B_Q4_K_M,
            OfflineLlmPolicy.recommendProfile(availRamMb = 2000, tempC = 40.5f)
        )
    }

    @Test
    fun offlineLlm_idleUnloadTtl_unloadsAfterConfiguredIdleDuration() {
        assertFalse(OfflineLlmPolicy.shouldUnloadForIdle(lastActivityMs = 10_000L, nowMs = 30_000L, ttlMs = 35_000L))
        assertTrue(OfflineLlmPolicy.shouldUnloadForIdle(lastActivityMs = 10_000L, nowMs = 45_000L, ttlMs = 35_000L))
    }

    @Test
    fun offlineLlm_inCallOrHardStop_immediatelyForcesUnloadAndDeniesInference() {
        val inCall = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 33.0f, isCharging = false, batteryPct = 80, voltageMv = 4050, availRamMb = 3000, inPhoneCall = true)
        )
        assertFalse(inCall.allowed)
        assertTrue(inCall.forceUnload)
        assertEquals(LocalLlmBlockReason.IN_PHONE_CALL, inCall.reason)

        val hardStop = OfflineLlmPolicy.evaluateHardwareGate(
            LocalLlmHardwareInput(tempC = 47.0f, isCharging = false, batteryPct = 80, voltageMv = 4050, availRamMb = 3000)
        )
        assertFalse(hardStop.allowed)
        assertTrue(hardStop.forceUnload)
    }

    // ── F. Static Invariants (6 tests) ──────────────────────────────────────

    private fun resolveAppMainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main")
        )
        return candidates.first { it.exists() && it.isDirectory }
    }

    @Test
    fun invariant_layoutIds_coreIdsPresentAndZeroDuplicates() {
        val layoutDir = File(resolveAppMainDir(), "res/layout")
        val idRegex = Regex("""android:id="@\+id/([A-Za-z0-9_]+)"""")
        val idLocations = mutableMapOf<String, MutableList<String>>()
        layoutDir.listFiles { f -> f.extension == "xml" }?.sortedBy { it.name }?.forEach { file ->
            idRegex.findAll(file.readText()).forEach { match ->
                val id = match.groupValues[1]
                idLocations.getOrPut(id) { mutableListOf() }.add(file.name)
            }
        }
        val duplicates = idLocations.filterValues { it.size > 1 }
        assertTrue("Duplicate android:id values across layouts: $duplicates", duplicates.isEmpty())

        val requiredCoreIds = listOf(
            "mainRootContainer", "topBarContainer", "tvTitle", "tvStatusPills",
            "statusPillButton", "tabContentHost", "navBarContainer",
            "btnTabHome", "btnTabWa", "btnTabTools", "btnTabSystem",
            "tabHome", "tabWhatsapp", "tabTools", "tabSystem",
            "btnOpenAutoReplyRules", "btnOpenSupplierRelay"
        )
        val missing = requiredCoreIds.filterNot { it in idLocations.keys }
        assertTrue("Missing required core layout IDs: $missing", missing.isEmpty())
    }

    @Test
    fun invariant_sqlDdl_zeroFts5VirtualTablesInMainSources() {
        val javaDir = File(resolveAppMainDir(), "java")
        val ftsRegex = Regex("""(?i)\busing\s+fts[345]?\b""")
        val hits = mutableListOf<String>()
        javaDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && ftsRegex.containsMatchIn(line)) {
                    hits.add("${f.name}:${idx + 1}")
                }
            }
        }
        assertTrue("Forbidden SQL FTS virtual tables found: $hits", hits.isEmpty())
    }

    @Test
    fun invariant_rendering_zeroRenderEffectUsageInMainSources() {
        val javaDir = File(resolveAppMainDir(), "java")
        val blurRegex = Regex("""\b(RenderEffect|setRenderEffect|createBlurEffect)\b""")
        val hits = mutableListOf<String>()
        javaDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*") && blurRegex.containsMatchIn(line)) {
                    hits.add("${f.name}:${idx + 1}")
                }
            }
        }
        assertTrue("Forbidden live blur RenderEffect found: $hits", hits.isEmpty())
    }

    @Test
    fun invariant_theme_zeroLegacyLoudHexColorsInLayouts() {
        val layoutDir = File(resolveAppMainDir(), "res/layout")
        val banned = Regex("""(?i)#(FF0000|00FF00|0000FF|FFFF00|FF00FF|00FFFF|DC2626|B91C1C|16A34A|00E676|FF1744|D500F9|F97316)\b""")
        val hits = mutableListOf<String>()
        layoutDir.listFiles { f -> f.extension == "xml" }?.forEach { f ->
            f.readLines().forEachIndexed { idx, line ->
                if (banned.containsMatchIn(line)) {
                    hits.add("${f.name}:${idx + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue("Legacy loud hex colors found in layouts: $hits", hits.isEmpty())
    }

    @Test
    fun invariant_manifest_noDebuggableTrueForced() {
        val manifest = File(resolveAppMainDir(), "AndroidManifest.xml").readText()
        assertFalse("Manifest must not hardcode android:debuggable=\"true\"", manifest.contains("android:debuggable=\"true\""))
    }

    @Test
    fun invariant_healthPolicy_tvStatusPillsUsesHealthSeverityPolicy() {
        val mainActivity = File(resolveAppMainDir(), "java/com/jarvis/os/MainActivity.kt").readText()
        assertTrue(
            "MainActivity must compute status pills battery dot via HealthSeverityPolicy.evaluate",
            mainActivity.contains("HealthSeverityPolicy.evaluate(")
        )
    }
}
