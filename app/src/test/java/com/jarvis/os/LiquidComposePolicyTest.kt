package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07SystemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidComposePolicyTest {
    @Test
    fun campaignFractionIsBoundedAndHandlesEmptyCampaigns() {
        assertEquals(0f, LiquidPresentationPolicy.campaignFraction(0, 0), 0.0001f)
        assertEquals(0.5f, LiquidPresentationPolicy.campaignFraction(2, 4), 0.0001f)
        assertEquals(1f, LiquidPresentationPolicy.campaignFraction(9, 4), 0.0001f)
        assertEquals(0f, LiquidPresentationPolicy.campaignFraction(-2, 4), 0.0001f)
    }

    @Test
    fun gpuCanBeDisabledWithoutDisablingTheVectorCore() {
        assertFalse(LiquidPresentationPolicy.supportsOpenGlEs3(0x00020000))
        assertTrue(LiquidPresentationPolicy.supportsOpenGlEs3(0x00030000))
        assertTrue(
            LiquidPresentationPolicy.shouldUseGpu(
                zeroGpuOverride = false,
                reducedMotion = false,
                powerSaveMode = false
            )
        )
        assertFalse(
            LiquidPresentationPolicy.shouldUseGpu(true, false, false)
        )
        assertFalse(
            LiquidPresentationPolicy.shouldUseGpu(false, true, false)
        )
        assertFalse(
            LiquidPresentationPolicy.shouldUseGpu(false, false, true)
        )
    }

    @Test
    fun audioIsFiniteAndBounded() {
        assertEquals(0f, LiquidPresentationPolicy.boundedAudioRms(Float.NaN), 0.0001f)
        assertEquals(0f, LiquidPresentationPolicy.boundedAudioRms(-1f), 0.0001f)
        assertEquals(1f, LiquidPresentationPolicy.boundedAudioRms(2f), 0.0001f)
        assertEquals(0.4f, LiquidPresentationPolicy.boundedAudioRms(0.4f), 0.0001f)
    }

    @Test
    fun healthAlertsTakePrecedenceOverIdlePresentation() {
        val hot = LiquidDashboard(
            health = HealthSnapshot(
                ok = false,
                batteryPct = 80,
                charging = false,
                tempC = 48f,
                thermalStatus = 2,
                reason = "thermal",
                hardStop = true
            )
        )
        assertEquals(
            Cp07SystemState.THERMAL_GUARD,
            LiquidPresentationPolicy.coreStateForDashboard(hot, Cp07SystemState.IDLE)
        )
        val lowBattery = LiquidDashboard(
            health = HealthSnapshot(
                ok = false,
                batteryPct = 10,
                charging = false,
                tempC = 30f,
                thermalStatus = 0,
                reason = "battery",
                lowBatteryLatched = true
            )
        )
        assertEquals(
            Cp07SystemState.LOW_BATTERY,
            LiquidPresentationPolicy.coreStateForDashboard(lowBattery, Cp07SystemState.IDLE)
        )
        assertEquals(
            Cp07SystemState.SLEEP_TUCKED,
            LiquidPresentationPolicy.coreStateForDashboard(hot, Cp07SystemState.SLEEP_TUCKED)
        )
    }

    @Test
    fun fpsTierFollowsActivityAndVoice() {
        assertEquals(
            Cp07FpsTier.ACTIVE_60,
            LiquidPresentationPolicy.fpsTierFor(Cp07SystemState.SPEAKING, 0f, true)
        )
        assertEquals(
            Cp07FpsTier.ACTIVE_60,
            LiquidPresentationPolicy.fpsTierFor(Cp07SystemState.IDLE, 0.5f, true)
        )
        assertEquals(
            Cp07FpsTier.IDLE_24,
            LiquidPresentationPolicy.fpsTierFor(Cp07SystemState.IDLE, 0f, true)
        )
        assertEquals(
            Cp07FpsTier.STATIC_SLEEP_0,
            LiquidPresentationPolicy.fpsTierFor(Cp07SystemState.SPEAKING, 1f, false)
        )
        assertEquals(
            Cp07FpsTier.STATIC_SLEEP_0,
            LiquidPresentationPolicy.fpsTierFor(Cp07SystemState.THERMAL_GUARD, 1f, true)
        )
    }

    @Test
    fun offlinePresentationRequiresTheOfflineAssistantFlag() {
        val queued = LiquidDashboard(offlineMode = true, unhandledCount = 2)
        assertEquals(
            Cp07SystemState.OFFLINE_LOCAL,
            LiquidPresentationPolicy.coreStateForDashboard(queued, Cp07SystemState.IDLE)
        )
        assertEquals(
            Cp07SystemState.IDLE,
            LiquidPresentationPolicy.coreStateForDashboard(
                queued.copy(offlineMode = false),
                Cp07SystemState.IDLE
            )
        )
    }

    @Test
    fun healthPresentationUsesGuardLatchesNotRawUiThresholds() {
        val normal = HealthSnapshot(
            ok = true,
            batteryPct = 20,
            charging = false,
            tempC = 42f,
            thermalStatus = 0,
            reason = "normal"
        )
        assertFalse(LiquidPresentationPolicy.healthAlertNeeded(normal))
        assertEquals(
            Cp07SystemState.IDLE,
            LiquidPresentationPolicy.coreStateForDashboard(
                LiquidDashboard(health = normal),
                Cp07SystemState.IDLE
            )
        )

        val lowBattery = normal.copy(ok = false, batteryPct = 18, lowBatteryLatched = true)
        assertTrue(LiquidPresentationPolicy.healthAlertNeeded(lowBattery))
        assertEquals(
            Cp07SystemState.LOW_BATTERY,
            LiquidPresentationPolicy.coreStateForDashboard(
                LiquidDashboard(health = lowBattery),
                Cp07SystemState.IDLE
            )
        )

        val thermal = normal.copy(ok = false, tempC = 43f, thermalLatched = true)
        assertTrue(LiquidPresentationPolicy.healthAlertNeeded(thermal))
        assertEquals(
            Cp07SystemState.THERMAL_GUARD,
            LiquidPresentationPolicy.coreStateForDashboard(
                LiquidDashboard(health = thermal),
                Cp07SystemState.IDLE
            )
        )

        val overridden = normal.copy(overridden = true)
        assertTrue(LiquidPresentationPolicy.healthAlertNeeded(overridden))
        assertEquals(
            Cp07SystemState.IDLE,
            LiquidPresentationPolicy.coreStateForDashboard(
                LiquidDashboard(health = overridden),
                Cp07SystemState.IDLE
            )
        )
    }

    @Test
    fun audioGenerationRejectsPausedAndStaleEvents() {
        assertFalse(LiquidPresentationPolicy.shouldAcceptAudio(4L, 4L, false))
        assertFalse(LiquidPresentationPolicy.shouldAcceptAudio(3L, 4L, true))
        assertTrue(LiquidPresentationPolicy.shouldAcceptAudio(4L, 4L, true))
        assertTrue(LiquidPresentationPolicy.shouldAcceptAudio(5L, 4L, true))
    }

    @Test
    fun hardStopCannotBeHiddenByAnOverride() {
        val hardStop = HealthSnapshot(
            ok = false,
            batteryPct = 80,
            charging = false,
            tempC = 50f,
            thermalStatus = 3,
            reason = "hard stop",
            overridden = true,
            hardStop = true,
            thermalLatched = true
        )
        assertTrue(LiquidPresentationPolicy.healthAlertNeeded(hardStop))
        assertEquals(
            Cp07SystemState.THERMAL_GUARD,
            LiquidPresentationPolicy.coreStateForDashboard(
                LiquidDashboard(health = hardStop),
                Cp07SystemState.IDLE
            )
        )
    }

    @Test
    fun pageIndicesRemainCompatibleWithLegacyTabs() {
        assertEquals(LiquidPage.CORE, LiquidPage.fromLegacyIndex(0))
        assertEquals(LiquidPage.WHATSAPP, LiquidPage.fromLegacyIndex(1))
        assertEquals(LiquidPage.TOOLS, LiquidPage.fromLegacyIndex(2))
        assertEquals(LiquidPage.SYSTEM, LiquidPage.fromLegacyIndex(3))
        assertEquals(LiquidPage.CORE, LiquidPage.fromLegacyIndex(99))
    }
}
