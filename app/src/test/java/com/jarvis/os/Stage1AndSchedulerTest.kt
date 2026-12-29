package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class Stage1AndSchedulerTest {

    @Test
    fun t01_contactSheetPlannerBuilds3x3Grid() {
        val sheets = ContactSheetPlanner.planSheets(10)
        assertEquals(2, sheets.size)
        assertEquals(9, sheets[0].cells.size)
        assertEquals(1, sheets[1].cells.size)
        assertEquals(3 * 768, sheets[0].widthPx)
        assertEquals(3 * 768, sheets[0].heightPx)
        assertEquals(768, sheets[0].cells[1].xPx)
        assertEquals(768, sheets[0].cells[3].yPx)
    }

    @Test
    fun t02_contactSheetPlannerEmptyInputReturnsEmpty() {
        assertTrue(ContactSheetPlanner.planSheets(0).isEmpty())
        assertEquals(0, ContactSheetPlanner.estimateSavings(0).savedTokens)
    }

    @Test
    fun t03_contactSheetSavingsComputesAccurateReduction() {
        val savings = ContactSheetPlanner.estimateSavings(9, 258)
        assertEquals(9, savings.imageCount)
        assertEquals(1, savings.sheetCount)
        assertEquals(9 * 258, savings.rawTokens)
        assertEquals(258, savings.contactSheetTokens)
        assertEquals(8 * 258, savings.savedTokens)
        assertTrue(savings.savingsPercent > 88.0)
    }

    @Test
    fun t04_stage1TemplateMatcherHitsExactAndNormalizedArabic() {
        val matcher = Stage1TemplateMatcher(
            listOf(
                Stage1Template("t_inbox", "READ_INBOX", listOf("الرسائل غير المقروءة", "ملخص الواتساب"))
            )
        )
        val res = matcher.match("الرَّسَائِلُ غَيْرُ الْمَقْرُوءَةِ")
        assertTrue(res.matched)
        assertEquals("t_inbox", res.templateId)
        assertEquals("READ_INBOX", res.intent)
        assertFalse(res.escalatedToCloud)
    }

    @Test
    fun t05_stage1TemplateMatcherEscalatesUnknownQuery() {
        val matcher = Stage1TemplateMatcher(
            listOf(Stage1Template("t_health", "DEVICE_STATUS", listOf("حالة الجهاز")))
        )
        val res = matcher.match("اشرح لي استراتيجية التسعير للربع القادم")
        assertFalse(res.matched)
        assertTrue(res.escalatedToCloud)
    }

    @Test
    fun t06_stage1TemplateMatcherTracksRoutingStats() {
        val matcher = Stage1TemplateMatcher(
            listOf(Stage1Template("t_ok", "DAILY_DIGEST", listOf("ملخص اليوم")))
        )
        matcher.match("ملخص اليوم")
        matcher.match("سؤال عام عشوائي")
        val stats = matcher.stats()
        assertEquals(2, stats.totalQueries)
        assertEquals(1, stats.stage1Hits)
        assertEquals(1, stats.cloudEscalations)
        assertEquals(50.0, stats.stage1HitRatePercent, 0.01)
    }

    @Test
    fun t07_campaignRequestCodesAreDisjointAndBounded() {
        val c1 = CampaignSchedulerLogic.campaignRequestCode(1L)
        val c2 = CampaignSchedulerLogic.campaignRequestCode(2L)
        val cBig = CampaignSchedulerLogic.campaignRequestCode(50_001L)
        assertTrue(c1 >= CampaignSchedulerLogic.CAMPAIGN_REQ_CODE_BASE)
        assertTrue(c1 < CampaignSchedulerLogic.CAMPAIGN_REQ_CODE_BASE + CampaignSchedulerLogic.CAMPAIGN_REQ_CODE_MOD)
        assertTrue(c1 != c2)
        assertEquals(c1, cBig)
    }

    @Test
    fun t08_parseArabicAbsoluteTimeHandlesPmAndTomorrow() {
        val tz = TimeZone.getTimeZone("Asia/Aden")
        val base = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 25, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val evening = CampaignSchedulerLogic.parseArabicAbsoluteTime("الساعة ٨:٣٠ مساءً", base, tz)
        assertNotNull(evening)
        val calEv = Calendar.getInstance(tz).apply { timeInMillis = evening!! }
        assertEquals(25, calEv.get(Calendar.DAY_OF_MONTH))
        assertEquals(20, calEv.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, calEv.get(Calendar.MINUTE))

        val tomorrow = CampaignSchedulerLogic.parseArabicAbsoluteTime("بكرة الساعة 9 صباحا", base, tz)
        assertNotNull(tomorrow)
        val calTm = Calendar.getInstance(tz).apply { timeInMillis = tomorrow!! }
        assertEquals(26, calTm.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, calTm.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun t09_parseArabicAbsoluteTimeReturnsNullWhenNoTimeFound() {
        assertNull(CampaignSchedulerLogic.parseArabicAbsoluteTime("لا يوجد وقت هنا", 1_000_000L))
    }

    @Test
    fun t10_evaluateDeferralDefersThenDropsAtMaxRetries() {
        val now = 100_000L
        val d1 = CampaignSchedulerLogic.evaluateDeferral(0, now)
        assertEquals(DeferralAction.DEFER, d1.action)
        assertEquals(1, d1.nextRetryCount)
        assertEquals(now + CampaignSchedulerLogic.DEFERRAL_DELAY_MS, d1.nextTriggerMs)

        val dDrop = CampaignSchedulerLogic.evaluateDeferral(CampaignSchedulerLogic.MAX_DEFERRAL_RETRIES, now)
        assertEquals(DeferralAction.DROP_MAX_RETRIES, dDrop.action)
        assertNull(dDrop.nextTriggerMs)
    }

    @Test
    fun t11_staggerOverdueTasksUsesFirstDelayAndStep() {
        val boot = 1_000_000L
        val staggered = CampaignSchedulerLogic.staggerOverdueTasks(listOf(10L, 20L, 30L), boot)
        assertEquals(3, staggered.size)
        assertEquals(10L to (boot + 30_000L), staggered[0])
        assertEquals(20L to (boot + 30_000L + 90_000L), staggered[1])
        assertEquals(30L to (boot + 30_000L + 180_000L), staggered[2])
    }
}
