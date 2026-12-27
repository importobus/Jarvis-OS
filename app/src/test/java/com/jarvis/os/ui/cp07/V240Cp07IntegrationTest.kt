package com.jarvis.os.ui.cp07

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 regression suite for JARVIS OS v2.4.0 CP07 Integration Pack.
 * Compatible with v2.3.4 Gradle 8.7 + Kotlin 1.9.24 + testOptions.unitTests.isReturnDefaultValues = true.
 */
class V240Cp07IntegrationTest {

    @Test
    fun `spring converges cleanly with asymmetric damping`() {
        val spring = Cp07Spring(stiffness = 280f, dampingRatioIn = 0.66f, dampingRatioOut = 0.90f, initialValue = 0f)
        spring.target = 1.0f
        repeat(120) { spring.step(0.016f) }
        assertTrue("Spring should settle near 1.0", kotlin.math.abs(spring.value - 1.0f) < 0.01f)

        spring.target = 0.0f
        repeat(120) { spring.step(0.016f) }
        assertTrue("Spring should settle back near 0.0", kotlin.math.abs(spring.value) < 0.01f)
    }

    @Test
    fun `tether geometry hides at rest, shows mid-extrusion, and pinches off after 0_92`() {
        val hiddenStart = Cp07TetherMath.compute(0f, -100f, 0.02f, 140f, 140f, 2f)
        assertFalse(hiddenStart.visible)

        val mid = Cp07TetherMath.compute(80f, -120f, 0.45f, 140f, 140f, 2f)
        assertTrue("Tether must be visible during extrusion", mid.visible)
        assertTrue("Tether opacity must be > 0.8 before fade", mid.opacity > 0.8f)

        val pinched = Cp07TetherMath.compute(80f, -120f, 0.94f, 140f, 140f, 2f)
        assertFalse("Tether must pinch off completely at >= 0.92", pinched.visible)

        val reduced = Cp07TetherMath.compute(80f, -120f, 0.45f, 140f, 140f, 2f, reducedMotion = true)
        assertFalse("Reduced motion must suppress tethers", reduced.visible)
    }

    @Test
    fun `power governor enforces 60fps active, 24fps idle, and 0fps hibernation`() {
        assertEquals(
            Cp07FpsTier.ACTIVE_60,
            Cp07PowerGovernor.resolveFpsTier(true, false, true, false, Cp07SystemState.IDLE)
        )
        assertEquals(
            Cp07FpsTier.IDLE_24,
            Cp07PowerGovernor.resolveFpsTier(true, false, false, false, Cp07SystemState.IDLE)
        )
        assertEquals(
            Cp07FpsTier.STATIC_SLEEP_0,
            Cp07PowerGovernor.resolveFpsTier(false, false, true, true, Cp07SystemState.LISTENING)
        )
        assertEquals(
            Cp07FpsTier.STATIC_SLEEP_0,
            Cp07PowerGovernor.resolveFpsTier(true, true, true, true, Cp07SystemState.SPEAKING)
        )
    }

    @Test
    fun `organism bridge enforces thermal guard, consent gate, call yield, and alpha cap`() {
        var lastState = Cp07SystemState.IDLE
        var lastTier = Cp07FpsTier.IDLE_24
        var lastAlpha = 1f

        val bridge = Cp07OrganismBridge(
            onStateChanged = { s, t -> lastState = s; lastTier = t },
            onOverlayAlphaClamped = { a -> lastAlpha = a }
        )

        // X-Ray blocked without WORK consent
        assertFalse(bridge.requestState(Cp07SystemState.XRAY_LENS))
        bridge.setWorkConsentActive(true)
        assertTrue(bridge.requestState(Cp07SystemState.XRAY_LENS))
        assertEquals(Cp07SystemState.XRAY_LENS, lastState)

        // Thermal Guard >= 45C
        bridge.onThermalTelemetry(tempCelsius = 45.2f, voltageV = 3.85f, isCharging = false)
        assertEquals(Cp07SystemState.THERMAL_GUARD, lastState)

        // Emergency Volume-Down killAll -> 0 FPS
        bridge.onEmergencyKillAll()
        assertEquals(Cp07SystemState.SLEEP_TUCKED, lastState)
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, lastTier)

        // Overlay alpha <= 0.78f
        assertEquals(0.78f, bridge.applyOverlayAlpha(0.95f), 0.0001f)
        assertEquals(0.78f, lastAlpha, 0.0001f)
    }

    @Test
    fun `droplet arc and RTL tab order match design freeze`() {
        assertEquals(4, Cp07DesignTokens.ARC_DEG.size)
        assertEquals("القيادة", Cp07Tab.COMMAND.arabicLabel)
        assertEquals(Cp07Tab.TASKS, Cp07Tab.COMMAND.next())
        assertEquals(Cp07Tab.SYSTEM, Cp07Tab.COMMAND.prev())
        assertEquals(0f, Cp07TetherMath.dropletLabelAlpha(0.50f), 0.0001f)
        assertTrue(Cp07TetherMath.dropletLabelAlpha(0.90f) > 0.9f)
    }
}
