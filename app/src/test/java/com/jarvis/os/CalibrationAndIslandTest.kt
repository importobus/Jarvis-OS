package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CalibrationAndIslandTest {

    @Before
    fun setUp() {
        AppCalibrationStore.clearInMemory()
    }

    // --- 1. Tap Calibration & Lookup ---

    @Test
    fun findCalibratedTarget_exactMatchByIntent() {
        val t = CalibratedTarget(
            id = "t1",
            packageName = "com.whatsapp",
            intentName = "بحث",
            intentNorm = "بحث",
            labelAr = "زر البحث",
            viewId = "com.whatsapp:id/menuitem_search",
            boundsPct = listOf(80, 5, 95, 12),
            createdAtMs = 100L
        )
        AppCalibrationStore.putInMemory(t)
        val res = AppCalibrationStore.findCalibratedTarget("com.whatsapp", "بحث")
        assertTrue(res.found)
        assertNotNull(res.target)
        assertEquals("com.whatsapp:id/menuitem_search", res.target!!.viewId)
    }

    @Test
    fun findCalibratedTarget_normalizesArabicVariantsAndDiacritics() {
        val t = CalibratedTarget(
            id = "t2",
            packageName = "com.whatsapp",
            intentName = "إرسال",
            intentNorm = "",
            labelAr = "زِر الإِرْسَال",
            viewId = "com.whatsapp:id/send",
            createdAtMs = 200L
        )
        AppCalibrationStore.putInMemory(t)
        val res = AppCalibrationStore.findCalibratedTarget("com.whatsapp", "ارسال")
        assertTrue(res.found)
        assertEquals("t2", res.target?.id)
    }

    @Test
    fun findCalibratedTarget_excludesRestrictedZones() {
        val restricted = CalibratedTarget(
            id = "r1",
            packageName = "com.bank.app",
            intentName = "تحويل",
            intentNorm = "تحويل",
            labelAr = "تحويل",
            viewId = "com.bank.app:id/btn_transfer",
            isRestrictedZone = true
        )
        AppCalibrationStore.putInMemory(restricted)
        val res = AppCalibrationStore.findCalibratedTarget("com.bank.app", "تحويل")
        assertFalse(res.found)
        assertNull(res.target)
    }

    @Test
    fun findCalibratedTarget_scopedToPackageName() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget(
                id = "t3",
                packageName = "com.instagram.android",
                intentName = "قصتي",
                intentNorm = "قصتي",
                labelAr = "قصتي",
                viewId = "com.instagram.android:id/story_ring"
            )
        )
        assertTrue(AppCalibrationStore.findCalibratedTarget("com.instagram.android", "قصتي").found)
        assertFalse(AppCalibrationStore.findCalibratedTarget("com.whatsapp", "قصتي").found)
    }

    // --- 2. Red-Circle Restricted Zone Generalization ---

    @Test
    fun isRestrictedElement_matchesByFullOrPartialViewId() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget(
                id = "r_pay",
                packageName = "com.kuraimi.app",
                intentName = "تأكيد الدفع",
                intentNorm = "تاكيد الدفع",
                labelAr = "تأكيد الدفع",
                viewId = "com.kuraimi.app:id/btn_confirm_pay",
                isRestrictedZone = true
            )
        )
        val full = AppCalibrationStore.isRestrictedElement(
            packageName = "com.kuraimi.app",
            viewId = "com.kuraimi.app:id/btn_confirm_pay",
            contentDesc = "",
            text = ""
        )
        assertTrue(full.restricted)

        val partial = AppCalibrationStore.isRestrictedElement(
            packageName = "com.kuraimi.app",
            viewId = "btn_confirm_pay",
            contentDesc = "",
            text = ""
        )
        assertTrue(partial.restricted)
    }

    @Test
    fun isRestrictedElement_matchesByNormalizedContentDescOrText() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget(
                id = "r_del",
                packageName = "com.whatsapp",
                intentName = "حذف المحادثة",
                intentNorm = "حذف المحادثه",
                labelAr = "حذف المحادثة",
                contentDesc = "حذف نهائي",
                text = "Delete Chat",
                isRestrictedZone = true
            )
        )
        assertTrue(
            AppCalibrationStore.isRestrictedElement("com.whatsapp", "", "حذف نهائي", "").restricted
        )
        assertTrue(
            AppCalibrationStore.isRestrictedElement("com.whatsapp", "", "", "delete chat").restricted
        )
    }

    @Test
    fun isRestrictedElement_matchesByBoundsPct() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget(
                id = "r_bounds",
                packageName = "com.example.app",
                intentName = "زر خطر",
                intentNorm = "زر خطر",
                labelAr = "زر خطر",
                boundsPct = listOf(10, 80, 90, 95),
                isRestrictedZone = true
            )
        )
        assertTrue(
            AppCalibrationStore.isRestrictedElement("com.example.app", "", "", "", cxPct = 50, cyPct = 88).restricted
        )
        assertFalse(
            AppCalibrationStore.isRestrictedElement("com.example.app", "", "", "", cxPct = 50, cyPct = 40).restricted
        )
    }

    @Test
    fun isRestrictedElement_ignoresNonRestrictedCalibrationTargets() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget(
                id = "ok_search",
                packageName = "com.whatsapp",
                intentName = "بحث",
                intentNorm = "بحث",
                labelAr = "بحث",
                viewId = "com.whatsapp:id/menuitem_search",
                isRestrictedZone = false
            )
        )
        val check = AppCalibrationStore.isRestrictedElement(
            packageName = "com.whatsapp",
            viewId = "com.whatsapp:id/menuitem_search",
            contentDesc = "",
            text = ""
        )
        assertFalse(check.restricted)
    }

    // --- 3. Conversational Self-Correction Rules & WhatsApp contact_photo ---

    @Test
    fun whatsappContactPhoto_avoidedWhenOpeningChat() {
        assertTrue(
            AppCalibrationStore.shouldAvoidViewId(
                packageName = "com.whatsapp",
                rawIntent = "افتح محادثة أحمد",
                viewId = "com.whatsapp:id/contact_photo"
            )
        )
    }

    @Test
    fun whatsappContactPhoto_allowedWhenRequestingPhoto() {
        assertFalse(
            AppCalibrationStore.shouldAvoidViewId(
                packageName = "com.whatsapp",
                rawIntent = "افتح صورة البروفايل",
                viewId = "com.whatsapp:id/contact_photo"
            )
        )
        assertFalse(
            AppCalibrationStore.shouldAvoidViewId(
                packageName = "com.whatsapp",
                rawIntent = "show avatar photo",
                viewId = "com.whatsapp:id/contact_photo"
            )
        )
    }

    @Test
    fun recordCorrectionRule_storesAvoidAndPreferredViewIds() {
        val rule = AppCalibrationStore.recordCorrectionRule(
            context = null,
            packageName = "com.whatsapp",
            intentName = "افتح محادثة",
            wrongTarget = "com.whatsapp:id/contact_photo",
            correctTarget = "com.whatsapp:id/conversations_row_contact_name",
            ruleNote = "اضغط على اسم المحادثة وليس الصورة"
        )
        assertEquals("com.whatsapp:id/conversations_row_contact_name", rule.viewId)
        assertTrue(rule.avoidViewIds.contains("com.whatsapp:id/contact_photo"))
        assertTrue(
            AppCalibrationStore.shouldAvoidViewId(
                packageName = "com.whatsapp",
                rawIntent = "افتح محادثة",
                viewId = "com.whatsapp:id/contact_photo"
            )
        )
        assertFalse(
            AppCalibrationStore.shouldAvoidViewId(
                packageName = "com.whatsapp",
                rawIntent = "افتح محادثة",
                viewId = "com.whatsapp:id/conversations_row_contact_name"
            )
        )
    }

    @Test
    fun listForPackage_returnsOnlyMatchingPackageEntries() {
        AppCalibrationStore.putInMemory(
            CalibratedTarget("a", "com.pkg.one", "بحث", "بحث", "بحث")
        )
        AppCalibrationStore.putInMemory(
            CalibratedTarget("b", "com.pkg.two", "بحث", "بحث", "بحث")
        )
        val oneList = AppCalibrationStore.listForPackage("com.pkg.one")
        assertEquals(1, oneList.size)
        assertEquals("a", oneList[0].id)
    }

    // --- 4. DynamicIslandGeometry ---

    @Test
    fun dynamicIslandGeometry_compactAlignsWithCutoutAndOffsets() {
        val cfg = DynamicIslandConfig(enabled = true, offsetXPx = 6, offsetYPx = 4, compactWidthDp = 128)
        val rect = DynamicIslandGeometry.computePillRect(
            screenWidthPx = 1080,
            cutoutCenterXPx = 540,
            cutoutTopPx = 12,
            cutoutBottomPx = 80,
            statusBarHeightPx = 96,
            density = 2.0f,
            expanded = false,
            config = cfg
        )
        assertFalse(rect.isExpanded)
        assertEquals(256, rect.widthPx) // 128dp * 2
        assertEquals(540 + 6 - 128, rect.xPx)
        assertEquals(16, rect.yPx) // cutoutTop(12) + offsetY(4)
        assertTrue(rect.heightPx >= 68) // at least cutout height (80-12)
    }

    @Test
    fun dynamicIslandGeometry_expandedDropsBelowStatusBar() {
        val cfg = DynamicIslandConfig(enabled = true, expandedHeightDp = 112)
        val rect = DynamicIslandGeometry.computePillRect(
            screenWidthPx = 1080,
            cutoutCenterXPx = 540,
            cutoutTopPx = 10,
            cutoutBottomPx = 82,
            statusBarHeightPx = 96,
            density = 2.0f,
            expanded = true,
            config = cfg
        )
        assertTrue(rect.isExpanded)
        assertEquals(96 + 8, rect.yPx) // max(statusBar=96, cutoutBottom=82) + 4dp*2
        assertEquals(224, rect.heightPx) // 112dp * 2
        assertEquals(1080 - (24 * 2), rect.widthPx)
        assertEquals(24, rect.xPx)
    }
}
