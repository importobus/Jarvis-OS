package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V260UiAndCoveragePolicyTest {

    // ── A. HealthSeverityPolicy (7 tests) ───────────────────────────────────

    @Test
    fun health_criticalScreenshotCase_5pct_3330mV_43_5C_neverGreen() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 43.5f,
            batteryPct = 5,
            voltageMv = 3330,
            charging = false,
            hardStop = false,
            batteryOptExempt = true,
            healthOk = true
        )
        assertEquals(HealthSeverity.CRITICAL, eval.severity)
        assertNotEquals(HealthSeverityPolicy.HEX_HEALTHY, eval.accentColorHex)
        assertNotEquals("✅ كل الأنظمة مستقرة (0% عبء غير لازم)", eval.headlineAr)
        assertEquals("🔴", eval.dotEmoji)
    }

    @Test
    fun health_batteryOptExemptFalse_aloneYieldsWarningNotHealthy() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 33.0f,
            batteryPct = 80,
            voltageMv = 4050,
            charging = false,
            batteryOptExempt = false
        )
        assertEquals(HealthSeverity.WARNING, eval.severity)
        assertEquals(HealthSeverityPolicy.HEX_WARNING, eval.accentColorHex)
    }

    @Test
    fun health_lowVoltageOnly_3500mV_atHighPct_triggersCritical() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 35.0f,
            batteryPct = 45,
            voltageMv = 3500,
            charging = false,
            batteryOptExempt = true
        )
        assertEquals(HealthSeverity.CRITICAL, eval.severity)
    }

    @Test
    fun health_thermalWarning_43_5C_whileDischarging_notGreen() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 43.5f,
            batteryPct = 70,
            voltageMv = 3950,
            charging = false,
            batteryOptExempt = true
        )
        assertTrue(eval.severity == HealthSeverity.WARNING || eval.severity == HealthSeverity.CRITICAL)
        assertNotEquals(HealthSeverityPolicy.HEX_HEALTHY, eval.accentColorHex)
    }

    @Test
    fun health_thermalHardStop_47C_overridesChargingAndExemption() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 47.0f,
            batteryPct = 95,
            voltageMv = 4200,
            charging = true,
            hardStop = true,
            batteryOptExempt = true
        )
        assertEquals(HealthSeverity.CRITICAL, eval.severity)
        assertEquals("THERMAL_CRITICAL", eval.reasonTag)
    }

    @Test
    fun health_chargingAtSafeMetrics_returnsHealthyGreen() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 34.0f,
            batteryPct = 55,
            voltageMv = 3980,
            charging = true,
            batteryOptExempt = true
        )
        assertEquals(HealthSeverity.HEALTHY, eval.severity)
        assertEquals(HealthSeverityPolicy.HEX_HEALTHY, eval.accentColorHex)
        assertEquals("🟢", eval.dotEmoji)
    }

    @Test
    fun health_invalidVoltageSentinel_0mV_doesNotFalseAlarm() {
        val eval = HealthSeverityPolicy.evaluate(
            tempC = 32.0f,
            batteryPct = 60,
            voltageMv = 0,
            charging = false,
            batteryOptExempt = true
        )
        assertEquals(HealthSeverity.HEALTHY, eval.severity)
    }

    // ── B. ChatBubbleDedupPolicy (6 tests) ──────────────────────────────────

    @Test
    fun dedup_duplicateAssistantBubbleWithinWindow_isDropped() {
        val p = ChatBubbleDedupPolicy(windowMs = 3_000L)
        assertTrue(p.acceptAndRecord("تم فتح Instagram ✅", isUser = false, nowMs = 1_000L))
        assertFalse(p.acceptAndRecord("تم فتح Instagram ✅", isUser = false, nowMs = 2_200L))
        assertEquals(1, p.snapshot().size)
    }

    @Test
    fun dedup_duplicateAfterWindowExpires_isAllowed() {
        val p = ChatBubbleDedupPolicy(windowMs = 3_000L)
        assertTrue(p.acceptAndRecord("تم فتح Instagram ✅", isUser = false, nowMs = 1_000L))
        assertTrue(p.acceptAndRecord("تم فتح Instagram ✅", isUser = false, nowMs = 4_500L))
        assertEquals(2, p.snapshot().size)
    }

    @Test
    fun dedup_whitespaceAndTrimNormalization_matchesDuplicate() {
        val p = ChatBubbleDedupPolicy(windowMs = 3_000L)
        assertTrue(p.acceptAndRecord("  تم فتح   Instagram ✅ ", isUser = false, nowMs = 1_000L))
        assertFalse(p.acceptAndRecord("تم فتح Instagram ✅", isUser = false, nowMs = 1_500L))
    }

    @Test
    fun dedup_userBubbleSameCommand_isNeverSuppressedByAssistantRule() {
        val p = ChatBubbleDedupPolicy(windowMs = 3_000L)
        assertTrue(p.acceptAndRecord("افتح انستغرام", isUser = true, nowMs = 1_000L))
        assertTrue(p.acceptAndRecord("افتح انستغرام", isUser = false, nowMs = 1_200L))
        assertEquals(2, p.snapshot().size)
    }

    @Test
    fun dedup_emptyOrBlankText_alwaysDropped() {
        val p = ChatBubbleDedupPolicy()
        assertFalse(p.acceptAndRecord("", isUser = false, nowMs = 1_000L))
        assertFalse(p.acceptAndRecord("    \n\t ", isUser = true, nowMs = 1_100L))
    }

    @Test
    fun dedup_maxVisibleBubblesCap_evictsOldestAtFour() {
        val p = ChatBubbleDedupPolicy(maxVisible = 4)
        for (i in 1..5) {
            assertTrue(p.acceptAndRecord("msg-$i", isUser = false, nowMs = i * 5_000L))
        }
        val snap = p.snapshot()
        assertEquals(4, snap.size)
        assertEquals("msg-2", snap.first().text)
        assertEquals("msg-5", snap.last().text)
    }

    // ── C. BackNavStateMachine (5 tests) ────────────────────────────────────

    @Test
    fun back_cp07OpenOnHomeTab_returnsCloseCp07() {
        assertEquals(BackNavAction.CLOSE_CP07, BackNavStateMachine.resolve(cp07Open = true, currentTabIndex = 0))
    }

    @Test
    fun back_cp07OpenOnNonHomeTab_closesCp07BeforeSwitchingTab() {
        assertEquals(BackNavAction.CLOSE_CP07, BackNavStateMachine.resolve(cp07Open = true, currentTabIndex = 2))
    }

    @Test
    fun back_cp07ClosedOnNonHomeTab_returnsGoHome() {
        assertEquals(BackNavAction.GO_HOME, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = 1))
        assertEquals(BackNavAction.GO_HOME, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = 2))
        assertEquals(BackNavAction.GO_HOME, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = 3))
    }

    @Test
    fun back_cp07ClosedOnHomeTab_returnsExit() {
        assertEquals(BackNavAction.EXIT, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = 0))
    }

    @Test
    fun back_negativeOrOutOfBoundsTabIndex_normalizesSafely() {
        assertEquals(BackNavAction.EXIT, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = -1))
        assertEquals(BackNavAction.GO_HOME, BackNavStateMachine.resolve(cp07Open = false, currentTabIndex = 99))
    }

    // ── D. ShadowDealLedger & RemoteInput Guardrails (6 tests) ──────────────

    @Test
    fun shadowDeal_isClosedTrueOnlyForClosedAndLost() {
        val base = ShadowDeal(
            id = 1L,
            brand = DealBrand.Y_SHOP,
            counterparty = "عميل تجريبي",
            itemSummary = "عطر عود",
            amountYer = 15_000L,
            status = DealStatus.OPEN,
            followUpDueMs = 0L,
            createdAtMs = 1_000L,
            updatedAtMs = 1_000L
        )
        assertFalse(base.copy(status = DealStatus.OPEN).isClosed)
        assertFalse(base.copy(status = DealStatus.FOLLOW_UP).isClosed)
        assertTrue(base.copy(status = DealStatus.CLOSED).isClosed)
        assertTrue(base.copy(status = DealStatus.LOST).isClosed)
    }

    @Test
    fun shadowDeal_detectStaleLoops_ordersByMostOverdueAndIgnoresClosed() {
        val now = 100_000_000_000L
        val d1 = ShadowDeal(
            id = 1L, brand = DealBrand.Y_SHOP, counterparty = "أحمد",
            itemSummary = "عطر", amountYer = 12_000L, status = DealStatus.FOLLOW_UP,
            followUpDueMs = now - 3_600_000L, createdAtMs = now - 10_000_000L, updatedAtMs = now - 5_000_000L
        )
        val d2 = ShadowDeal(
            id = 2L, brand = DealBrand.IMPORTO, counterparty = "مورد ييوو",
            itemSummary = "شحنة", amountYer = 250_000L, status = DealStatus.FOLLOW_UP,
            followUpDueMs = now - 7_200_000L, createdAtMs = now - 20_000_000L, updatedAtMs = now - 10_000_000L
        )
        val dClosed = d2.copy(id = 3L, status = DealStatus.CLOSED)
        val stale = ShadowDealLedger.detectStaleLoops(listOf(d1, d2, dClosed), now)
        assertEquals(2, stale.size)
        assertEquals(2L, stale.first().deal.id)
    }

    @Test
    fun shadowDeal_formatDynamicIslandReminder_formatsBrandAndYerPrice() {
        val now = 100_000_000_000L
        val deal = ShadowDeal(
            id = 7L, brand = DealBrand.IMPORTO, counterparty = "مصنع شينزن",
            itemSummary = "شاشة LED", amountYer = 450_000L, status = DealStatus.FOLLOW_UP,
            followUpDueMs = now - 3_600_000L, createdAtMs = now - 10_000_000L, updatedAtMs = now - 5_000_000L
        )
        val stale = ShadowDealLedger.detectStaleLoops(listOf(deal), now)
        val formatted = ShadowDealLedger.formatDynamicIslandReminder(stale)
        assertNotNull(formatted)
        assertTrue(formatted!!.title.contains("IMPORTO") || formatted.subtitle.contains("450,000"))
        assertNull(ShadowDealLedger.formatDynamicIslandReminder(emptyList()))
    }

    @Test
    fun nls_isTwinHandle_distinguishesPrimaryVsTwin() {
        assertFalse(JarvisNotificationService.isTwinHandle("UserHandle{0}"))
        assertFalse(JarvisNotificationService.isTwinHandle(""))
        assertTrue(JarvisNotificationService.isTwinHandle("UserHandle{999}"))
    }

    @Test
    fun nls_cleanGroupTitle_stripsArabicAndEnglishMessageCounts() {
        assertEquals("أحمد", JarvisNotificationService.cleanGroupTitle("أحمد (5 رسائل)"))
        assertEquals("VIP", JarvisNotificationService.cleanGroupTitle("VIP (12 messages)"))
        assertEquals("مجموعة", JarvisNotificationService.cleanGroupTitle("مجموعة (1 رسالة)"))
    }

    @Test
    fun nls_normalizeArabicDigits_convertsIndicAndPersianDigitsForOtpGuard() {
        val indic = JarvisNotificationService.normalizeArabicDigits("رمز التحقق ٤٨٢٩١٠")
        val persian = JarvisNotificationService.normalizeArabicDigits("کد ۴۸۲۹۱۰")
        assertTrue(indic.contains("482910"))
        assertTrue(persian.contains("482910"))
    }
}
