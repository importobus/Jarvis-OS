package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutomationSupervisorTest {
    @Before
    fun reset() {
        AutomationSupervisor.forceClear()
    }

    @Test
    fun acquireReleaseAndWrongOwnerProtection() {
        assertFalse(AutomationSupervisor.isBusy())
        assertTrue(AutomationSupervisor.tryAcquire("OWNER_A"))
        assertTrue(AutomationSupervisor.isBusy())
        assertEquals("OWNER_A", AutomationSupervisor.currentOwner())
        assertFalse(AutomationSupervisor.tryAcquire("OWNER_B"))

        // Wrong owner cannot release
        AutomationSupervisor.release("OWNER_B")
        assertTrue(AutomationSupervisor.isBusy())
        assertEquals("OWNER_A", AutomationSupervisor.currentOwner())

        // Correct owner releases
        AutomationSupervisor.release("OWNER_A")
        assertFalse(AutomationSupervisor.isBusy())
        assertNull(AutomationSupervisor.currentOwner())
    }
}
