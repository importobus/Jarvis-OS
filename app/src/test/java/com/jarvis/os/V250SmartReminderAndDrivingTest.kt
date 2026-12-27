package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V250SmartReminderAndDrivingTest {

    // --- BatteryCareReminderRule Tests ---

    @Test
    fun batteryCareFiresLowAt20AndCriticalAt15Or355V() {
        val rule = BatteryCareReminderRule(chargeStopTargetPct = 85)
        val low = rule.evaluate(
            pct = 19,
            isCharging = false,
            wasCharging = false,
            tempC = 32f,
            voltageMv = 3750,
            currentMa = 0,
            isQuietHours = false,
            nowMs = 10_000L
        )
        assertNotNull(low)
        assertEquals("BAT_LOW_20", low?.ruleId)

        val crit = rule.evaluate(
            pct = 14,
            isCharging = false,
            wasCharging = false,
            tempC = 32f,
            voltageMv = 3540,
            currentMa = 0,
            isQuietHours = false,
            nowMs = 20_000L
        )
        assertNotNull(crit)
        assertEquals("BAT_CRIT_15", crit?.ruleId)
        assertEquals(ReminderPriority.URGENT, crit?.priority)
    }

    @Test
    fun batteryCareFiresThermalPrewarnAndChargeStopAtConfigurableTarget() {
        val rule = BatteryCareReminderRule(chargeStopTargetPct = 85)
        val thermal = rule.evaluate(
            pct = 60,
            isCharging = true,
            wasCharging = true,
            tempC = 43.0f,
            voltageMv = 4100,
            currentMa = 1500,
            isQuietHours = false,
            nowMs = 30_000L
        )
        assertNotNull(thermal)
        assertEquals("THERMAL_WARN_425", thermal?.ruleId)

        val chargeStop = rule.evaluate(
            pct = 86,
            isCharging = true,
            wasCharging = true,
            tempC = 34.0f,
            voltageMv = 4250,
            currentMa = 800,
            isQuietHours = false,
            nowMs = 40_000L
        )
        assertNotNull(chargeStop)
        assertEquals("BAT_CHARGE_STOP", chargeStop?.ruleId)
    }

    @Test
    fun batteryCareCooldownPreventsSpamOnRepeatedBroadcasts() {
        val rule = BatteryCareReminderRule(chargeStopTargetPct = 85)
        val first = rule.evaluate(19, false, false, 30f, 3700, 0, false, 100_000L)
        val second = rule.evaluate(18, false, false, 30f, 3690, 0, false, 105_000L)
        assertEquals("BAT_LOW_20", first?.ruleId)
        assertNull("Cooldown/latch must block duplicate BAT_LOW_20", second)
    }

    // --- SmartReminderPolicy Tests ---

    @Test
    fun smartReminderDefersNormalDuringCallAndAllowsUrgentNotification() {
        val normalInCall = SmartReminderPolicy.evaluateDelivery(
            category = ReminderCategory.GENERAL,
            priority = ReminderPriority.NORMAL,
            isInCall = true,
            isQuietHours = false,
            drivingProfile = DrivingProfile.OFF,
            batteryCareEnabled = true,
            routineRemindersEnabled = true
        )
        assertTrue(normalInCall.deferToUnlockOrQuietEnd)
        assertFalse(normalInCall.speakTts)
        assertFalse(normalInCall.deliverIsland)

        val urgentInCall = SmartReminderPolicy.evaluateDelivery(
            category = ReminderCategory.BATTERY_CARE,
            priority = ReminderPriority.URGENT,
            isInCall = true,
            isQuietHours = false,
            drivingProfile = DrivingProfile.OFF,
            batteryCareEnabled = true,
            routineRemindersEnabled = true
        )
        assertTrue(urgentInCall.deliverNotification)
        assertFalse(urgentInCall.speakTts)
    }

    @Test
    fun smartReminderRespectsDisabledFlagsAndSnoozeLimit() {
        val disabled = SmartReminderPolicy.evaluateDelivery(
            category = ReminderCategory.BATTERY_CARE,
            priority = ReminderPriority.URGENT,
            isInCall = false,
            isQuietHours = false,
            drivingProfile = DrivingProfile.OFF,
            batteryCareEnabled = false,
            routineRemindersEnabled = true
        )
        assertFalse(disabled.deliverNotification)
        assertFalse(disabled.deliverIsland)
        assertTrue(SmartReminderPolicy.canSnooze(0))
        assertFalse(SmartReminderPolicy.canSnooze(SmartReminderPolicy.MAX_SNOOZE_COUNT))
        assertTrue(SmartReminderPolicy.requestCodeForReminder(1L) >= SmartReminderPolicy.REMINDER_REQ_CODE_BASE)
    }

    // --- DrivingModePolicy Tests ---

    @Test
    fun drivingModeParsesLayer0ArabicVoiceCommands() {
        assertEquals(DrivingVoiceCommand.ACTIVATE_CAR, DrivingModePolicy.parseLayer0ArabicCommand("فعّل وضع السيارة"))
        assertEquals(DrivingVoiceCommand.ACTIVATE_CAR, DrivingModePolicy.parseLayer0ArabicCommand("وضع القيادة"))
        assertEquals(DrivingVoiceCommand.ACTIVATE_BIKE, DrivingModePolicy.parseLayer0ArabicCommand("فعّل وضع السيكل"))
        assertEquals(DrivingVoiceCommand.ACTIVATE_BIKE, DrivingModePolicy.parseLayer0ArabicCommand("وضع الدراجة"))
        assertEquals(DrivingVoiceCommand.DEACTIVATE, DrivingModePolicy.parseLayer0ArabicCommand("أوقف وضع القيادة"))
        assertEquals(DrivingVoiceCommand.NONE, DrivingModePolicy.parseLayer0ArabicCommand("كم سعر عطر العود؟"))
    }

    @Test
    fun drivingModeThermalKeepScreenOnHysteresis() {
        assertTrue(DrivingModePolicy.shouldKeepCarScreenOn(DrivingProfile.CAR, 41.0f, currentlyOn = true, lowVoltageLatched = false))
        assertFalse(DrivingModePolicy.shouldKeepCarScreenOn(DrivingProfile.CAR, 43.2f, currentlyOn = true, lowVoltageLatched = false))
        assertFalse(DrivingModePolicy.shouldKeepCarScreenOn(DrivingProfile.CAR, 42.0f, currentlyOn = false, lowVoltageLatched = false))
        assertTrue(DrivingModePolicy.shouldKeepCarScreenOn(DrivingProfile.CAR, 40.2f, currentlyOn = false, lowVoltageLatched = false))
        assertFalse(DrivingModePolicy.shouldKeepCarScreenOn(DrivingProfile.BIKE, 30.0f, currentlyOn = true, lowVoltageLatched = false))
    }

    @Test
    fun drivingModeAutoReplyStrictlyBlocksGroupsOtpsAndDuplicateSenders() {
        val replied = HashMap<String, Long>()
        assertFalse(
            DrivingModePolicy.shouldAllowAutoReply(
                profile = DrivingProfile.CAR,
                autoReplyEnabled = false,
                isGroup = false,
                isBroadcast = false,
                hasMultipleSenders = false,
                isOtpOrSecret = false,
                isAmbiguousTwin = false,
                senderName = "أحمد",
                sessionKey = "s1",
                repliedSenders = replied,
                nowMs = 10_000L
            )
        )
        assertFalse(
            DrivingModePolicy.shouldAllowAutoReply(
                profile = DrivingProfile.CAR,
                autoReplyEnabled = true,
                isGroup = true,
                isBroadcast = false,
                hasMultipleSenders = false,
                isOtpOrSecret = false,
                isAmbiguousTwin = false,
                senderName = "مجموعة العائلة",
                sessionKey = "s1",
                repliedSenders = replied,
                nowMs = 10_000L
            )
        )
        assertFalse(
            DrivingModePolicy.shouldAllowAutoReply(
                profile = DrivingProfile.CAR,
                autoReplyEnabled = true,
                isGroup = false,
                isBroadcast = false,
                hasMultipleSenders = false,
                isOtpOrSecret = true,
                isAmbiguousTwin = false,
                senderName = "الكريمي",
                sessionKey = "s1",
                repliedSenders = replied,
                nowMs = 10_000L
            )
        )
        assertTrue(
            DrivingModePolicy.shouldAllowAutoReply(
                profile = DrivingProfile.CAR,
                autoReplyEnabled = true,
                isGroup = false,
                isBroadcast = false,
                hasMultipleSenders = false,
                isOtpOrSecret = false,
                isAmbiguousTwin = false,
                senderName = "أحمد",
                sessionKey = "s1",
                repliedSenders = replied,
                nowMs = 10_000L
            )
        )
        assertFalse(
            "Second reply to same sender in same session must be blocked",
            DrivingModePolicy.shouldAllowAutoReply(
                profile = DrivingProfile.CAR,
                autoReplyEnabled = true,
                isGroup = false,
                isBroadcast = false,
                hasMultipleSenders = false,
                isOtpOrSecret = false,
                isAmbiguousTwin = false,
                senderName = "أحمد",
                sessionKey = "s1",
                repliedSenders = replied,
                nowMs = 20_000L
            )
        )
    }

    @Test
    fun bikeModeHidesAllIslandsAndAnnouncesOnlyVipOrRepeatedUrgentCalls() {
        assertFalse(DrivingModePolicy.shouldShowIslandCapsule(DrivingProfile.BIKE, AppAwareIslandRouter.Channel.WHATSAPP_BUSINESS))
        assertFalse(DrivingModePolicy.shouldShowIslandCapsule(DrivingProfile.BIKE, AppAwareIslandRouter.Channel.OTP_SMS))

        val ringBuf = HashMap<String, java.util.ArrayDeque<Long>>()
        assertFalse(DrivingModePolicy.recordAndCheckRepeatedUrgentCall("777123456", 10_000L, ringBuf))
        assertTrue(DrivingModePolicy.recordAndCheckRepeatedUrgentCall("777123456", 70_000L, ringBuf))

        assertTrue(
            DrivingModePolicy.shouldAnnounceInBikeMode(
                isVipContact = true,
                isRepeatedUrgentCall = false,
                isCriticalBattery = false,
                earpieceConnected = true
            )
        )
        assertFalse(
            DrivingModePolicy.shouldAnnounceInBikeMode(
                isVipContact = true,
                isRepeatedUrgentCall = true,
                isCriticalBattery = true,
                earpieceConnected = false
            )
        )
    }
}
