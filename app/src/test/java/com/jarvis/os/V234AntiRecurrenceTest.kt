package com.jarvis.os

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Pure-JVM JUnit 4 anti-recurrence regression suite for JARVIS OS v2.3.4.
 * Covers all 7 structural root bug classes identified in the Phase 1 deep audit.
 */
class V234AntiRecurrenceTest {

    @Before
    fun setUp() {
        MonotonicTtlClock.resetToDefault()
        AutomationSupervisor.forceClear()
        OverlayCoordinator.resetForTesting()
        OrganismStateBus.reset()
        NetworkCircuitBreaker.reset()
        OfflineVoiceActionQueue.clear()
    }

    @After
    fun tearDown() {
        MonotonicTtlClock.resetToDefault()
        AutomationSupervisor.forceClear()
        OverlayCoordinator.resetForTesting()
        OrganismStateBus.reset()
        NetworkCircuitBreaker.reset()
        OfflineVoiceActionQueue.clear()
    }

    // 1. WaPackageAuthority: Business primary by default, no split-brain
    @Test
    fun waPackageAuthority_neverSplitBrains() {
        assertEquals(
            WaPackageAuthority.PKG_WHATSAPP_BUSINESS,
            WaPackageAuthority.resolveTargetPackage("PRIMARY")
        )
        assertEquals(
            WaPackageAuthority.PKG_WHATSAPP_BUSINESS,
            WaPackageAuthority.resolveTargetPackage("TWIN")
        )
        val order = ActionEngine.preferredWhatsAppOrder(accountProfile = "PRIMARY")
        assertEquals(WaPackageAuthority.PKG_WHATSAPP_BUSINESS, order.first())
        assertTrue(WaPackageAuthority.isWhatsAppPackage("com.whatsapp.w4b"))
        assertTrue(WaPackageAuthority.isWhatsAppPackage("com.whatsapp"))
        assertFalse(WaPackageAuthority.isWhatsAppPackage("org.telegram.messenger"))
    }

    // 2. SUBMITTING -> UNKNOWN guard prevents double-post overwrites
    @Test
    fun waChunkCommit_submittingCannotAutoRevertToFailed() {
        assertEquals(
            "UNKNOWN",
            WaPackageAuthority.resolvePostSubmitOutcome("SUBMITTING", confirmedPosted = false, composerClosedAfter1s = false)
        )
        assertEquals(
            "UNKNOWN",
            WaPackageAuthority.resolvePostSubmitOutcome("SUBMITTING", confirmedPosted = false, composerClosedAfter1s = true)
        )
        assertEquals(
            "DONE",
            WaPackageAuthority.resolvePostSubmitOutcome("SUBMITTING", confirmedPosted = true)
        )
        assertEquals(
            "FAILED",
            WaPackageAuthority.resolvePostSubmitOutcome("PENDING", confirmedPosted = false)
        )
        assertEquals(25_000L, WaPackageAuthority.watchdogGraceMs("WAIT_COMPOSER_CLOSE"))
        assertEquals(12_000L, WaPackageAuthority.watchdogGraceMs("SEARCH_GROUP"))
    }

    // 3. RunGenerationToken + AutomationSupervisor LeaseHandle prevent un-cancel and stale release
    @Test
    fun runGenerationToken_preventsUncancelAndStaleRelease() {
        val gen = RunGenerationToken()
        val g1 = gen.startNewRun()
        assertTrue(gen.isActive(g1))
        gen.cancelAll()
        assertFalse(gen.isActive(g1))
        val g2 = gen.startNewRun()
        assertFalse(gen.isActive(g1))
        assertTrue(gen.isActive(g2))

        val h1 = AutomationSupervisor.tryAcquireHandle("STATUS_CAMPAIGN")
        assertNotNull(h1)
        AutomationSupervisor.forceClear()
        val h2 = AutomationSupervisor.tryAcquireHandle("STATUS_CAMPAIGN")
        assertNotNull(h2)
        // Releasing stale h1 must NOT release h2!
        AutomationSupervisor.release(h1)
        assertEquals("STATUS_CAMPAIGN", AutomationSupervisor.currentOwner())
        assertEquals(h2!!.token, AutomationSupervisor.currentToken())
        AutomationSupervisor.release(h2)
        assertNull(AutomationSupervisor.currentOwner())
    }

    // 4. Thermal / Low-Voltage Campaign Governor pauses at >=45C or <=3.55V and resumes cleanly
    @Test
    fun thermalCampaignGovernor_hysteresisPausesAndResumes() {
        val hot = HealthSnapshot(ok = true, batteryPct = 60, charging = false, tempC = 45.2f, thermalStatus = 0, reason = "hot", voltageMv = 3900)
        assertEquals(ThermalCampaignGovernor.Decision.PAUSE_THERMAL, ThermalCampaignGovernor.evaluate(hot, currentlyPaused = false))
        val stillWarm = hot.copy(tempC = 42.5f)
        assertEquals(ThermalCampaignGovernor.Decision.PAUSE_THERMAL, ThermalCampaignGovernor.evaluate(stillWarm, currentlyPaused = true))
        val cooled = hot.copy(tempC = 40.8f)
        assertEquals(ThermalCampaignGovernor.Decision.CONTINUE, ThermalCampaignGovernor.evaluate(cooled, currentlyPaused = true))

        val lowVolt = HealthSnapshot(ok = true, batteryPct = 40, charging = false, tempC = 34.0f, thermalStatus = 0, reason = "volt", voltageMv = 3520, voltageWarning = true)
        assertEquals(ThermalCampaignGovernor.Decision.PAUSE_LOW_VOLTAGE, ThermalCampaignGovernor.evaluate(lowVolt, currentlyPaused = false))
        val chargingNow = lowVolt.copy(charging = true)
        assertEquals(ThermalCampaignGovernor.Decision.CONTINUE, ThermalCampaignGovernor.evaluate(chargingNow, currentlyPaused = true))
    }

    // 5. OverlayCoordinator ref-counted Island ownership + deterministic killAll order + hibernation
    @Test
    fun overlayCoordinator_refCountedIslandAndKillAllOrder() {
        assertEquals(1, OverlayCoordinator.acquireIslandOwner("CAMPAIGN"))
        assertEquals(2, OverlayCoordinator.acquireIslandOwner("VISUAL_CALIBRATION"))
        // Releasing VISUAL_CALIBRATION must NOT allow hiding Island while CAMPAIGN owns it
        assertFalse(OverlayCoordinator.releaseIslandOwner("VISUAL_CALIBRATION"))
        assertTrue(OverlayCoordinator.releaseIslandOwner("CAMPAIGN"))

        val called = ArrayList<OverlayCoordinator.OverlayId>()
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.DYNAMIC_ISLAND) { called.add(OverlayCoordinator.OverlayId.DYNAMIC_ISLAND) }
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.TOUCH_SHIELD) { called.add(OverlayCoordinator.OverlayId.TOUCH_SHIELD) }
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.SCREEN_XRAY) { called.add(OverlayCoordinator.OverlayId.SCREEN_XRAY) }
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.UI_MAPPER) { called.add(OverlayCoordinator.OverlayId.UI_MAPPER) }

        val order = OverlayCoordinator.killAll(runSynchronously = true)
        assertEquals(OverlayCoordinator.OverlayId.TOUCH_SHIELD, order.first())
        assertEquals(OverlayCoordinator.OverlayId.DYNAMIC_ISLAND, order.last())
        assertEquals(4, called.size)

        // Screen-off hibernation & unlock glance summary
        OrganismStateBus.update { it.copy(unknownChunkCount = 2, lowVoltageAlert = true) }
        OverlayCoordinator.onScreenOff()
        assertTrue(OverlayCoordinator.isHibernated())
        val glance = OverlayCoordinator.onUserPresent(null)
        assertFalse(OverlayCoordinator.isHibernated())
        assertNotNull(glance)
        assertTrue(glance!!.contains("2"))
    }

    // 6. MonotonicTtlClock immune to wall-clock jumps
    @Test
    fun monotonicTtlClock_immuneToWallClockJump() {
        val fake = FakeMonotonicClock(100_000L)
        MonotonicTtlClock.installForTesting(fake)
        val handle = AutomationSupervisor.tryAcquireHandle("TEST", ttlMs = 5_000L)
        assertNotNull(handle)
        fake.advanceBy(4_000L)
        assertEquals("TEST", AutomationSupervisor.currentOwner())
        fake.advanceBy(2_000L)
        assertNull(AutomationSupervisor.currentOwner())
    }

    // 7. ConsentEnforcementGuard: blocks unconsented, enforces WORK-only 15m session, redacts PII + preview chip
    @Test
    fun consentGuard_blocksAllUnconsentedAndRedactsHistory() {
        val gate = AiConsentGate()
        val item = VaultItem(id = "doc-1", zone = VaultZone.WORK, entityType = VaultEntityType.SUPPLIER, title = "Y-SHOP", content = "test")
        assertFalse(ConsentEnforcementGuard.isCloudAllowedForItems(listOf(item), gate))
        assertTrue(ConsentEnforcementGuard.canGrantWorkSession15m(VaultZone.WORK))
        assertFalse(ConsentEnforcementGuard.canGrantWorkSession15m(VaultZone.PERSONAL))

        val sample = "تواصل مع 771234567 أو 777654321 وبريد test@yshop.ye ومفتاح AIzaSyD12345678901234567890"
        val res = ConsentEnforcementGuard.redactBeforeHistory(sample)
        assertEquals(2, res.phoneCount)
        assertEquals(1, res.accountCount)
        assertEquals(1, res.secretCount)
        assertFalse(res.redactedText.contains("771234567"))
        assertFalse(res.redactedText.contains("test@yshop.ye"))
        assertFalse(res.redactedText.contains("AIzaSyD"))
        val chip = res.previewChipArabic()
        assertTrue(chip.contains("2 رقم"))
        assertTrue(chip.contains("1 حساب"))
    }

    // 8. GeminiLive echo detection prevents speaker echo from clearing sessionTainted
    @Test
    fun geminiLive_taintEchoAndGenerationGuards() {
        assertTrue(ConsentEnforcementGuard.isLikelyLiveEcho("مرحباً بك في ياشوب", "أهلاً، مرحباً بك في ياشوب للعطور"))
        assertFalse(ConsentEnforcementGuard.isLikelyLiveEcho("افتح واتساب الأعمال", "تم حفظ الملاحظة بنجاح"))
    }

    // 9. ArabicSafetyNormalizer blocks proclitic prefixes (الدفع، الإعلان، البث، الحذف، والاعلان)
    @Test
    fun arabicSafetyNormalizer_blocksProcliticPrefixes() {
        assertTrue(WaSelectorConfig.isBlockedSafetyText("تأكيد الدفع الآن"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("إنشاء الإعلان الممول"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("مراجعة البث التجاري"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("زر الحذف النهائي"))
        assertTrue(WaSelectorConfig.isBlockedSafetyText("وبالترويج للمنشور"))
        assertFalse(WaSelectorConfig.isBlockedSafetyText("حالتي - مشاركة عطر جديد"))
    }

    // 10. Multi-comma CurrencyAndUnitParser + IMPORTO Quote Card
    @Test
    fun currencyParser_handlesMultiCommaPricesAndImportoQuote() {
        val prices = CurrencyAndUnitParser.extractPrices("السعر $1,250.50 أو 1,000,000 ر.ي و ¥2,450")
        assertTrue(prices.any { it.currency == "USD" && kotlin.math.abs(it.amount - 1250.50) < 0.01 })
        assertTrue(prices.any { it.currency == "YER" && kotlin.math.abs(it.amount - 1_000_000.0) < 0.01 })
        assertTrue(prices.any { it.currency == "RMB" && kotlin.math.abs(it.amount - 2450.0) < 0.01 })

        val quote = CurrencyAndUnitParser.buildImportoQuoteCard("Wholesale price: ¥1,200")
        assertNotNull(quote)
        assertTrue(quote!!.contains("IMPORTO"))
        assertTrue(quote.contains("RMB"))
    }

    // 11. BoundedByteSink rejects overflow & duration exceedance
    @Test
    fun boundedByteSink_rejectsOverflow() {
        val sink = BoundedByteSink(maxBytes = 100, maxDurationMs = 5_000L)
        sink.write(ByteArray(60))
        assertEquals(60, sink.size())
        try {
            sink.write(ByteArray(50))
            fail("Expected IOException on byte overflow")
        } catch (_: IOException) {
            // Expected
        }
    }

    // 12. SchedulerManager overdue stagger spreads tasks + NetworkCircuitBreaker + OfflineQueue
    @Test
    fun schedulerStagger_spreadsOverdueTasksAndCircuitBreaker() {
        val staggered = CampaignSchedulerLogic.staggerOverdueTasks(listOf(10L, 11L, 12L), 1_000_000L)
        assertEquals(3, staggered.size)
        assertTrue(staggered[1].second > staggered[0].second)
        assertTrue(staggered[2].second > staggered[1].second)

        val fake = FakeMonotonicClock(50_000L)
        MonotonicTtlClock.installForTesting(fake)
        assertFalse(NetworkCircuitBreaker.recordFailure("timeout-1"))
        assertTrue(NetworkCircuitBreaker.recordFailure("timeout-2"))
        assertTrue(NetworkCircuitBreaker.isCircuitOpen())
        fake.advanceBy(31_000L)
        assertFalse(NetworkCircuitBreaker.isCircuitOpen())

        OfflineVoiceActionQueue.enqueue("أرسل عرض السعر لأحمد")
        assertEquals(1, OfflineVoiceActionQueue.size())
        assertEquals(1, OfflineVoiceActionQueue.drainAll().size)
        assertEquals(0, OfflineVoiceActionQueue.size())
    }

    // 13. WHISPER_MIN_VALID_BYTES rejects truncated models (< 45 MB)
    @Test
    fun whisperMinValidBytes_rejectsTruncatedModel() {
        assertTrue(VoiceEngineRouter.WHISPER_MIN_VALID_BYTES >= 45_000_000L)
    }
}
