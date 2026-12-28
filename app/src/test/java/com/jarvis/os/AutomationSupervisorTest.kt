package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class AutomationSupervisorTest {
    @Before
    fun reset() {
        AutomationSupervisor.forceClear()
        EmergencyLatch.resume()
    }

    @After
    fun cleanup() {
        AutomationSupervisor.forceClear()
        EmergencyLatch.resume()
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

    @Test
    fun emergencyRejectsAcquisitionEvenWhenIdle() {
        EmergencyLatch.stop()
        assertNull(AutomationSupervisor.tryAcquireHandle("INDEX_GROUPS"))
        assertFalse(AutomationSupervisor.isBusy())
        EmergencyLatch.resume()
        assertTrue(AutomationSupervisor.tryAcquire("INDEX_GROUPS"))
    }

    @Test
    fun staleHandleCannotReleaseReplacementOwner() {
        val first = requireNotNull(AutomationSupervisor.tryAcquireHandle("STATUS_CAMPAIGN"))
        AutomationSupervisor.release(first)
        val second = requireNotNull(AutomationSupervisor.tryAcquireHandle("STATUS_CAMPAIGN"))
        AutomationSupervisor.release(first)
        assertEquals(second.token, AutomationSupervisor.currentToken())
        assertEquals(second.owner, AutomationSupervisor.currentOwner())
        AutomationSupervisor.release(second)
        assertEquals("IDLE", AutomationSupervisor.summary())
    }
    @Test
    fun snapshotRetainsOriginalOwnerAndToken() {
        val first = requireNotNull(AutomationSupervisor.tryAcquireHandle("SKYDIVE"))
        val snapshot = AutomationSupervisor.currentHandle()
        assertEquals(first, snapshot)
        AutomationSupervisor.release(first)
        val replacement = requireNotNull(AutomationSupervisor.tryAcquireHandle("SKYDIVE"))
        AutomationSupervisor.release(snapshot)
        assertEquals(replacement, AutomationSupervisor.currentHandle())
    }

}
