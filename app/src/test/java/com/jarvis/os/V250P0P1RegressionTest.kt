package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07CloseSequencer
import com.jarvis.os.ui.cp07.Cp07DesignTokens
import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07GeometryMath
import com.jarvis.os.ui.cp07.Cp07MorphGlyph
import com.jarvis.os.ui.cp07.Cp07PowerGovernor
import com.jarvis.os.ui.cp07.Cp07SystemState
import com.jarvis.os.ui.cp07.Cp07UniformMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V250P0P1RegressionTest {

    // --- CP07 P0/P1 Math & Geometry Fixes ---

    @Test
    fun cp07ExclamationMorphGlyphHasCorrectUniformType() {
        assertEquals(3.0f, Cp07MorphGlyph.EXCLAMATION.uniformType, 0.001f)
        assertTrue(Cp07MorphGlyph.EXCLAMATION.semanticTint in 0.85f..1.0f)
    }

    @Test
    fun cp07UniformMathBoundsHarmonicsAndRippleAgainstHighRms() {
        val h = Cp07UniformMath.computeHarmonics(rawRms = 10.0f)
        val r = Cp07UniformMath.computeRipple(rawRms = 10.0f, elapsedSec = 4.2f)
        val sum = kotlin.math.abs(h.h1) + kotlin.math.abs(h.h2) + kotlin.math.abs(h.h3) + kotlin.math.abs(r.amp)
        assertTrue("Expected bounded deformation <= 0.08f, got $sum", sum <= Cp07UniformMath.MAX_DR_SUM + 0.001f)
        assertTrue(h.h1 >= 0f && h.h2 >= 0f && h.h3 >= 0f && r.amp >= 0f)
    }

    @Test
    fun cp07UniformMathZeroRmsProducesQuietIdleRipple() {
        val h = Cp07UniformMath.computeHarmonics(0f)
        val r = Cp07UniformMath.computeRipple(0f, 1.0f)
        assertEquals(0f, h.h1, 0.0001f)
        assertEquals(0f, r.amp, 0.0001f)
    }

    @Test
    fun cp07GeometryMathAlignsTetherCenterYWithOrbCenter() {
        val cy = Cp07GeometryMath.computeTetherCenterY(
            tetherHeightPx = 630f,
            orbBottomMarginPx = 54f,
            orbHeightPx = 228f
        )
        assertEquals(462f, cy, 0.01f)
    }

    @Test
    fun cp07CloseSequencerClearsTethersOnlyOnFirstDroplet() {
        assertTrue(Cp07CloseSequencer.shouldClearTethers(0))
        assertFalse(Cp07CloseSequencer.shouldClearTethers(1))
        assertFalse(Cp07CloseSequencer.shouldClearTethers(2))
        assertFalse(Cp07CloseSequencer.shouldClearTethers(3))
        assertEquals(4, Cp07DesignTokens.CLOSE_STAGGER_MS.size)
    }

    @Test
    fun cp07ThermalGuardFreezesFpsToZero() {
        val tier = Cp07PowerGovernor.resolveFpsTier(
            isScreenOn = true,
            isCallYieldActive = false,
            isUserInteracting = true,
            hasActiveAnimation = true,
            systemState = Cp07SystemState.THERMAL_GUARD,
            isReduceMotionOrPowerSave = false
        )
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, tier)
        assertTrue(Cp07PowerGovernor.shouldEnterThermalGuard(45.1f, 3.9f))
        assertTrue(Cp07PowerGovernor.shouldEnterThermalGuard(35.0f, 3.50f))
        assertFalse(Cp07PowerGovernor.shouldExitThermalGuard(42.0f, isCharging = false))
        assertTrue(Cp07PowerGovernor.shouldExitThermalGuard(40.8f, isCharging = false))
    }

    // --- WorkVault 15-Minute Cap & Monotonic Clock ---

    @Test
    fun workVaultSessionCapStrictlyEnforces15MinutesMax() {
        assertEquals(15L * 60L * 1_000L, AiConsentGate.MAX_SESSION_TTL_MS)
        assertEquals(setOf(15), AiConsentGate.ALLOWED_TTL_MINUTES)

        val gate = AiConsentGate()
        val item = VaultItem(
            id = "v250-1",
            zone = VaultZone.WORK,
            entityType = VaultEntityType.CLIENT,
            title = "طلب عطر",
            content = "سعر عطر عود"
        )
        assertEquals(ConsentDecision.ALLOWED, gate.grantSessionGroup(listOf(item), 60, 1000L))
        // Even if caller requests 60 min, gate MUST cap expiration strictly at 15 min
        assertEquals(ConsentDecision.ALLOWED, gate.consumeForAi(listOf(item), 1000L + 14L * 60_000L))
        assertEquals(ConsentDecision.DENIED_EXPIRED, gate.consumeForAi(listOf(item), 1000L + 15L * 60_000L + 1L))
    }

    @Test
    fun workVaultSessionStrictlyDeniesPersonalZone() {
        val gate = AiConsentGate()
        val personal = VaultItem(
            id = "v250-2",
            zone = VaultZone.PERSONAL,
            entityType = VaultEntityType.PERSONAL,
            title = "خاص",
            content = "ملاحظة شخصية"
        )
        assertEquals(ConsentDecision.DENIED_PERSONAL_CONFIRM_REQUIRED, gate.grantSessionGroup(listOf(personal), 15, 1000L))
    }

    // --- AppAwareIslandRouter P0 Instagram & In-Call Guards ---

    @Test
    fun instagramNonMessagingStyleIsBlockedEvenWithoutNoiseKeywords() {
        val blocked = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "saeed_perfume_v250",
            text = "مرحبا v250",
            nowMs = 10_000L,
            isInCall = false,
            isMessageStyleOrCategory = false
        )
        assertNull("Non-MessagingStyle Instagram notification must be dropped", blocked)

        val allowed = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_INSTAGRAM,
            title = "saeed_perfume_v250_dm",
            text = "مرحبا بكم السعر؟",
            nowMs = 11_000L,
            isInCall = false,
            isMessageStyleOrCategory = true
        )
        assertNotNull(allowed)
        assertEquals(AppAwareIslandRouter.Channel.INSTAGRAM_DM, allowed?.channel)
    }

    @Test
    fun waBusinessLeadDetectedAndSuppressedDuringCall() {
        val suppressed = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_WA_BUSINESS,
            title = "أحمد_v250",
            text = "بكم عطر عود؟",
            nowMs = 20_000L,
            isInCall = true
        )
        assertNull(suppressed)

        val lead = AppAwareIslandRouter.evaluateNotification(
            packageName = AppAwareIslandRouter.PKG_WA_BUSINESS,
            title = "أحمد_v250",
            text = "بكم عطر عود؟",
            nowMs = 21_000L,
            isInCall = false
        )
        assertNotNull(lead)
        assertTrue(lead!!.isBuyingLead)
        assertEquals(DealBrand.Y_SHOP, lead.detectedBrand)
    }
}
