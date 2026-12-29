package com.jarvis.os.ui.cp07

import org.junit.Assert.*
import org.junit.Test

class Cp01FramePacerTest {
    @Test fun idle24On60Hz() {
        val pacer = Cp07FramePacer()
        val count = (0 until 600).count { pacer.shouldRender(it * 1_000_000_000L / 60, Cp07FpsTier.IDLE_24) }
        assertEquals(240, count)
    }
    @Test fun active60On120Hz() {
        val pacer = Cp07FramePacer()
        val count = (0 until 1200).count { pacer.shouldRender(it * 1_000_000_000L / 120, Cp07FpsTier.ACTIVE_60) }
        assertEquals(600, count)
    }
    @Test fun noCatchUpOrSleepWork() {
        val p = Cp07FramePacer()
        assertTrue(p.shouldRender(0, Cp07FpsTier.IDLE_24))
        assertTrue(p.shouldRender(2_000_000_000L, Cp07FpsTier.IDLE_24))
        assertFalse(p.shouldRender(2_000_000_001L, Cp07FpsTier.IDLE_24))
        assertFalse(p.shouldRender(3_000_000_000L, Cp07FpsTier.STATIC_SLEEP_0))
        assertTrue(p.shouldRender(4_000_000_000L, Cp07FpsTier.ACTIVE_60))
    }
    @Test fun classicAndOrbNavigationHaveSameDestinationLabel() {
        assertEquals("واتساب", Cp07Tab.TASKS.arabicLabel)
        assertEquals(1, Cp07Tab.TASKS.index)
    }
}
