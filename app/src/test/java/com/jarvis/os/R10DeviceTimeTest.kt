package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test

class R10DeviceTimeTest {
    @Test fun countdownPauseDoesNotConsumeTime() {
        val paused = CountdownSnapshot(1, "PAUSED", 60000, 20000)
        assertEquals(40000L, paused.remainingMs(1000000))
        assertEquals(1040000L, CountdownPolicy.deadline(1000000, paused.remainingMs(1000000)))
    }
    @Test fun runningAndTerminalCountdown() {
        assertEquals(1000L, CountdownSnapshot(1,"PENDING",3000,0).remainingMs(2000))
        assertEquals(0L, CountdownSnapshot(1,"PENDING",3000,0).remainingMs(4000))
        assertEquals(0L, CountdownSnapshot(1,"DONE",3000,0).remainingMs(2000))
        assertEquals("00:00:01",CountdownPolicy.display(1))
        assertEquals("00:00:00",CountdownPolicy.display(0))
    }
    @Test fun deadlineRejectsInvalidInputAndOverflow() {
        assertNull(CountdownPolicy.deadline(1000,0))
        assertNull(CountdownPolicy.deadline(1000,CountdownPolicy.MAX_MS+1))
        assertNull(CountdownPolicy.deadline(Long.MAX_VALUE,1000))
        assertEquals(2000L, CountdownPolicy.deadline(1000,1000))
    }
    @Test fun customChargeAndThermalHysteresis() {
        assertEquals(true to false, AmbientDeviceRules.charge(85,true,80))
        assertEquals(false to false, AmbientDeviceRules.charge(79,true,80))
        assertEquals(false to true, AmbientDeviceRules.charge(75,true,80))
        assertEquals(true to false, AmbientDeviceRules.thermal(43f,43))
        assertEquals(false to false, AmbientDeviceRules.thermal(42f,43))
        assertEquals(false to true, AmbientDeviceRules.thermal(40f,43))
        assertEquals(null to false, AmbientDeviceRules.thermal(Float.NaN,43))
    }
    @Test fun explicitRecoveryClearsUnknownConditionAndQuietDoesNotConsumeAlert() {
        val active = AmbientRuleState(true,100)
        assertFalse(AmbientDeviceRules.evaluate(active,true,null,true,200,true).state.active)
        val quiet = AmbientDeviceRules.evaluate(AmbientRuleState(),true,true,false,200,false)
        assertFalse(quiet.alert)
        assertTrue(AmbientDeviceRules.evaluate(quiet.state,true,true,false,201,true).alert)
    }
}
