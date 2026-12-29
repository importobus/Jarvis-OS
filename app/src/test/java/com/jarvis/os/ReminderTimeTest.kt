package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ReminderTimeTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()
    private val utc = ZoneId.of("UTC")
    @Test fun missedWeeksKeepWeekday() {
        val due = ms("2026-12-01T08:00:00Z")
        assertEquals(ms("2026-12-29T08:00:00Z"), ReminderTime.next(due, ms("2026-12-27T10:00:00Z"), "WEEKLY", 480, utc))
    }
    @Test fun exactBoundaryAdvances() {
        val due = ms("2026-12-01T08:00:00Z")
        assertEquals(due + 86400000L, ReminderTime.next(due, due, "DAILY", 480, utc))
    }
    @Test fun daylightSavingKeepsLocalHour() {
        val due = ms("2026-03-07T13:00:00Z")
        assertEquals(ms("2026-03-08T12:00:00Z"), ReminderTime.next(due, due, "DAILY", 480, ZoneId.of("America/New_York")))
    }
    @Test fun invalidRepeatAndSingleHaveNoSuccessor() {
        assertNull(ReminderTime.next(0, 0, "DAILY", 1440, utc))
        assertNull(ReminderTime.next(0, 0, "ONCE", 0, utc))
    }
    @Test fun countdownRoundsUpAndStopsAtZero() {
        assertEquals("00:00:01", ReminderTime.remaining(1001, 1000))
        assertEquals("حان الموعد / Due", ReminderTime.remaining(1000, 1000))
        assertEquals("48:00:00", ReminderTime.remaining(172800000, 0))
    }
    @Test fun storageThresholdHasRecoveryMargin() {
        assertEquals(true to false, AmbientDeviceRules.storage(10, 100, 10))
        assertEquals(false to false, AmbientDeviceRules.storage(12, 100, 10))
        assertEquals(false to true, AmbientDeviceRules.storage(13, 100, 10))
    }
    @Test fun cooldownUsesUserIntervalAndStillRequiresRecovery() {
        val previous = AmbientRuleState(false, 1000)
        assertFalse(AmbientDeviceRules.evaluate(previous, true, true, false, 6999, true, 6000).alert)
        assertTrue(AmbientDeviceRules.evaluate(previous, true, true, false, 7000, true, 6000).alert)
        assertFalse(AmbientDeviceRules.evaluate(previous.copy(active = true), true, true, false, 7000, true, 6000).alert)
    }
    @Test fun unavailablePageCannotConfirmTap() {
        val page = ActionEngine.ScreenSignature("browser", 42, 12, false)
        val missing = ActionEngine.ScreenSignature("", 0, 0, false)
        assertFalse(missing.changedFrom(page))
        assertFalse(page.changedFrom(missing))
        assertFalse(page.changedFrom(page))
        assertTrue(page.copy(textHash = 43).changedFrom(page))
    }
}
