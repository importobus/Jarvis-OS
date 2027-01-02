package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V250FeatureFlagsAndContextTest {

    // --- JarvisFeatureFlags Snapshot Logic ---

    @Test
    fun featureFlagsDefaultsKeepDrivingAutoReplyStrictlyOff() {
        val snap = FeatureFlagsSnapshot()
        assertEquals(Cp07CoreMode.OFF_CLASSIC_NAV, snap.cp07CoreMode)
        assertTrue(snap.dynamicIslandMaster)
        assertTrue(snap.capsuleWaBusinessLeads)
        assertTrue(snap.capsuleInstagramDm)
        assertTrue(snap.capsuleBankOtp)
        assertTrue(snap.clipboardCurrencyPulse)
        assertTrue(snap.batteryCareReminders)
        assertTrue(snap.routineReminders)
        assertTrue(snap.phoneStateAutoAdapt)
        assertFalse("Driving Auto-Reply MUST default to OFF", snap.drivingAutoReply)
        assertFalse(snap.zeroGpuModeOverride)
    }

    @Test
    fun featureFlagsMasterOffDisablesAllIslandChannelsAndClipboard() {
        val snap = FeatureFlagsSnapshot(dynamicIslandMaster = false)
        assertFalse(snap.isChannelEnabled(AppAwareIslandRouter.Channel.WHATSAPP_BUSINESS))
        assertFalse(snap.isChannelEnabled(AppAwareIslandRouter.Channel.INSTAGRAM_DM))
        assertFalse(snap.isChannelEnabled(AppAwareIslandRouter.Channel.OTP_SMS))
        assertFalse(snap.isClipboardPulseEnabled())
    }

    @Test
    fun featureFlagsEffectiveCp07ModeHonorsZeroGpuAndClassicNav() {
        val classic = FeatureFlagsSnapshot(cp07CoreMode = Cp07CoreMode.OFF_CLASSIC_NAV)
        assertEquals(Cp07CoreMode.OFF_CLASSIC_NAV, classic.effectiveCp07Mode(false, false))

        val zeroGpu = FeatureFlagsSnapshot(cp07CoreMode = Cp07CoreMode.ON, zeroGpuModeOverride = true)
        assertEquals(Cp07CoreMode.STATIC_VECTOR, zeroGpu.effectiveCp07Mode(false, false))

        val normal = FeatureFlagsSnapshot(cp07CoreMode = Cp07CoreMode.ON)
        assertEquals(Cp07CoreMode.STATIC_VECTOR, normal.effectiveCp07Mode(systemReduceMotion = true, powerSaveMode = false))
        assertEquals(Cp07CoreMode.STATIC_VECTOR, normal.effectiveCp07Mode(systemReduceMotion = false, powerSaveMode = true))
        assertEquals(Cp07CoreMode.ON, normal.effectiveCp07Mode(systemReduceMotion = false, powerSaveMode = false))
    }

    // --- DeviceContextPolicyResolver 10-Level Priority Matrix ---

    @Test
    fun inCallBeatsEveryOtherState() {
        val snap = DeviceContextSnapshot(
            isInCall = true,
            drivingProfile = DrivingProfile.BIKE,
            batteryTempC = 46.0f,
            batteryPct = 10,
            networkState = NetworkState.OFFLINE
        )
        val pol = DeviceContextPolicyResolver.resolve(snap, DeviceContextPolicyResolver.HysteresisState(true, true))
        assertEquals(ResolvedContextMode.IN_CALL, pol.mode)
        assertEquals(0, pol.cp07FpsCap)
        assertEquals(IslandPolicy.HIDDEN, pol.islandPolicy)
        assertEquals(AudioTtsPolicy.MUTED, pol.audioTtsPolicy)
        assertFalse(pol.allowBackgroundAutomation)
    }

    @Test
    fun bikeModeBeatsCarAndThermalAndHidesIsland() {
        val snap = DeviceContextSnapshot(
            drivingProfile = DrivingProfile.BIKE,
            batteryTempC = 46.0f,
            batteryPct = 12
        )
        val pol = DeviceContextPolicyResolver.resolve(snap, DeviceContextPolicyResolver.HysteresisState(true, true))
        assertEquals(ResolvedContextMode.DRIVING_BIKE, pol.mode)
        assertEquals(IslandPolicy.VOICE_ONLY, pol.islandPolicy)
        assertEquals(AudioTtsPolicy.HEADSET_OR_BT_ONLY, pol.audioTtsPolicy)
    }

    @Test
    fun carModeBeatsThermalAndBatteryCritical() {
        val snap = DeviceContextSnapshot(
            drivingProfile = DrivingProfile.CAR,
            batteryTempC = 45.5f,
            batteryPct = 12
        )
        val pol = DeviceContextPolicyResolver.resolve(snap, DeviceContextPolicyResolver.HysteresisState(true, true))
        assertEquals(ResolvedContextMode.DRIVING_CAR, pol.mode)
        assertEquals(AudioTtsPolicy.CAR_BT_PRIORITY, pol.audioTtsPolicy)
    }

    @Test
    fun thermalHysteresisTripsAt45AndClearsBelow41() {
        val hot = DeviceContextSnapshot(batteryTempC = 45.2f)
        val h1 = DeviceContextPolicyResolver.updateHysteresis(DeviceContextPolicyResolver.HysteresisState(), hot)
        assertTrue(h1.thermalLatched)

        // Still latched at 42.5C (prevents oscillation)
        val warm = DeviceContextSnapshot(batteryTempC = 42.5f)
        val h2 = DeviceContextPolicyResolver.updateHysteresis(h1, warm)
        assertTrue(h2.thermalLatched)

        // Clears at 40.5C
        val cool = DeviceContextSnapshot(batteryTempC = 40.5f)
        val h3 = DeviceContextPolicyResolver.updateHysteresis(h2, cool)
        assertFalse(h3.thermalLatched)
    }

    @Test
    fun batteryCriticalHysteresisTripsOnLowPctOrLowVoltage() {
        val lowVolt = DeviceContextSnapshot(batteryPct = 40, batteryVoltageMv = 3520)
        val h1 = DeviceContextPolicyResolver.updateHysteresis(DeviceContextPolicyResolver.HysteresisState(), lowVolt)
        assertTrue(h1.thermalLatched)

        val recovered = DeviceContextSnapshot(batteryPct = 40, batteryVoltageMv = 3700)
        val h2 = DeviceContextPolicyResolver.updateHysteresis(h1, recovered)
        assertFalse(h2.thermalLatched)

        val lowPct = DeviceContextSnapshot(batteryPct = 14)
        val h3 = DeviceContextPolicyResolver.updateHysteresis(DeviceContextPolicyResolver.HysteresisState(), lowPct)
        assertTrue(h3.batteryLatched)
    }

    @Test
    fun offlineForcesLocalLayer0AndKeepsUiResponsive() {
        val snap = DeviceContextSnapshot(networkState = NetworkState.OFFLINE)
        val pol = DeviceContextPolicyResolver.resolve(snap, DeviceContextPolicyResolver.HysteresisState())
        assertEquals(ResolvedContextMode.OFFLINE, pol.mode)
        assertTrue(pol.forceLocalLayer0)
    }

    @Test
    fun bluetoothClassifierDetectsCarVsEarbuds() {
        assertEquals(AudioOutputRoute.BT_CAR, DeviceContextPolicyResolver.classifyBluetoothName("Toyota Camry Audio"))
        assertEquals(AudioOutputRoute.BT_CAR, DeviceContextPolicyResolver.classifyBluetoothName("Unknown Device", isCarUiMode = true))
        assertEquals(AudioOutputRoute.BT_EARBUDS, DeviceContextPolicyResolver.classifyBluetoothName("Galaxy Buds2"))
    }

    @Test
    fun gamingPackageDetectorRecognizesPubgAndYoutube() {
        assertTrue(DeviceContextPolicyResolver.isLikelyGamingOrVideoPackage("com.tencent.ig"))
        assertTrue(DeviceContextPolicyResolver.isLikelyGamingOrVideoPackage("com.google.android.youtube"))
        assertFalse(DeviceContextPolicyResolver.isLikelyGamingOrVideoPackage("com.whatsapp.w4b"))
    }
}
