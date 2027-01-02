package com.jarvis.os

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite for JARVIS OS v2.4.0 Phase 2 modules:
 * OrganismFrameGovernor, OrganismThemeTokens, ShadowDealLedger, Dynamic Island CP07 state mapping,
 * and ConsentEnforcementGuard WORK-only gating.
 */
class V240OrganismUiTest {

    @Before
    fun setUp() {
        MonotonicTtlClock.resetToDefault()
        OverlayCoordinator.resetForTesting()
        OrganismStateBus.reset()
        OfflineVoiceActionQueue.clear()
    }

    @After
    fun tearDown() {
        MonotonicTtlClock.resetToDefault()
        OverlayCoordinator.resetForTesting()
        OrganismStateBus.reset()
        OfflineVoiceActionQueue.clear()
    }

    @Test
    fun frameGovernor_steps60To24To0FpsAndRespectsHardLocks() {
        val gov = OrganismFrameGovernor(highToMidIdleMs = 2_500L, midToSleepIdleMs = 8_000L)
        assertEquals(
            OrganismFrameGovernor.FpsTier.ACTIVE_60,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 1_000L, interactive = true)).tier
        )
        assertEquals(
            OrganismFrameGovernor.FpsTier.AMBIENT_24,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 4_000L, interactive = false)).tier
        )
        assertEquals(
            OrganismFrameGovernor.FpsTier.SLEEP_0,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 10_000L, interactive = false)).tier
        )
        assertEquals(
            0,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 11_000L, interactive = true, inPhoneCall = true)).targetFps
        )
        assertEquals(
            0,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 11_000L, interactive = true, screenOff = true)).targetFps
        )
        assertEquals(
            0,
            gov.evaluate(OrganismFrameGovernor.Inputs(nowMs = 11_000L, interactive = true, reduceMotion = true)).targetFps
        )
    }

    @Test
    fun audioRmsSmoother_fastAttackBelow16msAndSmoothRelease() {
        val smoother = OrganismFrameGovernor.AudioRmsSmoother()
        val afterOneFrame = smoother.update(1.0f, dtMs = 16f)
        assertTrue("Attack should rise sharply within 16ms", afterOneFrame > 0.70f)
        val afterDecay = smoother.update(0.08f, dtMs = 16f)
        assertTrue("Release should decay smoothly without instant drop", afterDecay > 0.50f && afterDecay < afterOneFrame)
    }

    @Test
    fun audioRmsSmoother_resetSilenceClearsStaleVoiceEnergy() {
        val smoother = OrganismFrameGovernor.AudioRmsSmoother()
        smoother.update(1.0f, dtMs = 16f)
        smoother.resetSilence()
        assertEquals(0f, smoother.value(), 0.0001f)
        assertEquals(0f, smoother.update(0f, dtMs = 16f), 0.0001f)
    }

    @Test
    fun frameGovernor_lowVoltagePulsesThenLocksSolidAmberAt0Fps() {
        val startMs = 10_000L
        assertEquals(
            OrganismFrameGovernor.VoltageMode.NONE,
            OrganismFrameGovernor.evaluateVoltageMode(false, startMs, startMs + 500L)
        )
        assertEquals(
            OrganismFrameGovernor.VoltageMode.PULSING,
            OrganismFrameGovernor.evaluateVoltageMode(true, startMs, startMs + 1_799L)
        )
        val locked = OrganismFrameGovernor.evaluateVoltageMode(true, startMs, startMs + 1_800L)
        assertEquals(OrganismFrameGovernor.VoltageMode.SOLID_AMBER_LOCK, locked)
        assertEquals(0, OrganismFrameGovernor.resolveFpsCap(false, false, locked, animatingOrbit = true))
    }

    @Test
    fun themeTokens_dualThemesAndFourEmotionsQuickGlyphs() {
        assertEquals(OrganismThemeTokens.Mode.OBSIDIAN_DARK, OrganismThemeTokens.Mode.fromKey("unknown"))
        assertEquals(OrganismThemeTokens.Mode.CERAMIC_DAYLIGHT, OrganismThemeTokens.Mode.fromKey("ceramic_daylight"))
        assertEquals(0xFF0B0F17.toInt(), OrganismThemeTokens.OBSIDIAN_DARK.bgRoot)
        assertEquals(0xFFF4F6F9.toInt(), OrganismThemeTokens.CERAMIC_DAYLIGHT.bgRoot)

        assertEquals("!", OrganismThemeTokens.quickGlyphForEmotion(OrganismStateBus.Emotion.SURPRISED))
        assertEquals("?", OrganismThemeTokens.quickGlyphForEmotion(OrganismStateBus.Emotion.WAITING))
        assertEquals("×", OrganismThemeTokens.quickGlyphForEmotion(OrganismStateBus.Emotion.SAD))
        assertEquals("✓", OrganismThemeTokens.quickGlyphForEmotion(OrganismStateBus.Emotion.HAPPY))
    }

    @Test
    fun shadowDealLedger_detectsStaleLoopsAndFormatsIslandReminder() {
        val now = 100L * 60L * 60L * 1000L // 100h
        val deals = listOf(
            ShadowDeal(
                id = 1L, brand = DealBrand.IMPORTO, counterparty = "مورّد كوانزو",
                itemSummary = "زجاجات عطر 100ml", amountYer = 450_000L,
                status = DealStatus.FOLLOW_UP, followUpDueMs = now - 5L * 3_600_000L,
                createdAtMs = now - 48L * 3_600_000L, updatedAtMs = now - 24L * 3_600_000L
            ),
            ShadowDeal(
                id = 2L, brand = DealBrand.Y_SHOP, counterparty = "أحمد",
                itemSummary = "عطر عود ملكي", amountYer = 28_000L,
                status = DealStatus.OPEN, followUpDueMs = 0L,
                createdAtMs = now - 30L * 3_600_000L, updatedAtMs = now - 26L * 3_600_000L
            ),
            ShadowDeal(
                id = 3L, brand = DealBrand.Y_SHOP, counterparty = "عميل مغلق",
                itemSummary = "مسك", amountYer = 15_000L,
                status = DealStatus.CLOSED, followUpDueMs = now - 10L * 3_600_000L,
                createdAtMs = now - 50L * 3_600_000L, updatedAtMs = now - 50L * 3_600_000L
            )
        )
        val alerts = ShadowDealLedger.detectStaleLoops(deals, nowMs = now)
        assertEquals(2, alerts.size)
        assertEquals(1L, alerts.first().deal.id)
        assertEquals("FOLLOW_UP_DUE_PASSED", alerts.first().reason)

        val reminder = ShadowDealLedger.formatDynamicIslandReminder(alerts)
        assertNotNull(reminder)
        assertTrue(reminder!!.title.contains("2"))
        assertTrue(reminder.subtitle.contains("مورّد كوانزو"))
    }

    @Test
    fun islandVisualSpec_mapsLiquidOrbit14Of50AndClampsBoundaries() {
        val state = OrganismStateBus.State(
            emotion = OrganismStateBus.Emotion.WAITING,
            orbitProgress = OrganismFrameGovernor.computeOrbitFraction(14, 50),
            orbitLabel = OrganismFrameGovernor.formatOrbitLabel(14, 50)
        )
        val spec = OrganismFrameGovernor.mapStateToVisualSpec(state, lowVoltageStartedMs = 0L, nowMs = 1_000L)
        assertTrue(spec.showOrbitArc)
        assertEquals(0.28f, spec.orbitFraction, 0.001f)
        assertEquals("14/50", spec.orbitLabel)
        assertEquals("?", spec.quickGlyph)
        assertEquals(30, spec.renderFpsCap)

        assertEquals("0/0", OrganismFrameGovernor.formatOrbitLabel(5, 0))
        assertEquals("50/50", OrganismFrameGovernor.formatOrbitLabel(75, 50))
    }

    @Test
    fun islandVisualSpec_surfacesAllFiveSystemBadges() {
        val state = OrganismStateBus.State(
            lowVoltageAlert = true,
            reminderActive = true,
            offlineQueueCount = 4,
            thermalWarning = true,
            xRayActive = true
        )
        val spec = OrganismFrameGovernor.mapStateToVisualSpec(state, lowVoltageStartedMs = 100L, nowMs = 2_500L)
        assertEquals(5, spec.badges.size)
        assertTrue(spec.badges.any { it.kind == SystemBadgeKind.OFFLINE_QUEUE && it.text == "طابور أوفلاين (4)" })
        assertTrue(spec.badges.any { it.kind == SystemBadgeKind.THERMAL_WARNING })
        assertTrue(spec.badges.any { it.kind == SystemBadgeKind.X_RAY })
        assertEquals(OrganismFrameGovernor.VoltageMode.SOLID_AMBER_LOCK, spec.voltageMode)
        assertEquals(0, spec.renderFpsCap)
    }

    @Test
    fun consentGuard_enforcesWorkOnly15mAndRefusesMixedZone() {
        val now = 10_000L
        assertTrue(ConsentEnforcementGuard.canGrantWorkSession15m(VaultZone.WORK))
        assertFalse(ConsentEnforcementGuard.canGrantWorkSession15m(VaultZone.PERSONAL))

        val gate = AiConsentGate()
        val workItem = VaultItem(id = "w1", zone = VaultZone.WORK, entityType = VaultEntityType.SUPPLIER, title = "IMPORTO", content = "quote")
        val personalItem = VaultItem(id = "p1", zone = VaultZone.PERSONAL, entityType = VaultEntityType.CLIENT, title = "Personal", content = "private")
        gate.grantSessionGroup(listOf(workItem), ttlMinutes = 15, nowMs = now)
        assertTrue(ConsentEnforcementGuard.isCloudAllowedForItems(listOf(workItem), gate, nowMs = now + 1_000L))
        assertFalse(ConsentEnforcementGuard.isCloudAllowedForItems(listOf(workItem, personalItem), gate, nowMs = now + 1_000L))
    }
}
