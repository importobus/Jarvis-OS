package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class WorkVaultAndConsentTest {

    private fun workItem(
        id: String,
        title: String = "مورد $id",
        content: String = "تفاصيل $id",
        status: VaultRecordStatus = VaultRecordStatus.CURATED
    ) = VaultItem(
        id = id,
        zone = VaultZone.WORK,
        entityType = VaultEntityType.SUPPLIER,
        title = title,
        content = content,
        status = status
    )

    private fun personalItem(
        id: String,
        title: String = "خاص $id",
        content: String = "محتوى خاص $id"
    ) = VaultItem(
        id = id,
        zone = VaultZone.PERSONAL,
        entityType = VaultEntityType.PERSONAL,
        title = title,
        content = content,
        status = VaultRecordStatus.CURATED
    )

    @Test
    fun t01_normalizerStripsTashkeelTatweelAndUnifiesArabic() {
        val raw = "  أَإِآلشَّـرِكَةُ   إِلَى  ٠١٢٣٤٥٦٧٨٩  "
        assertEquals("ااالشركه الي 0123456789", WorkVaultNormalizer.normalize(raw))
    }

    @Test
    fun t02_defaultModeIsLockedAndDeniesAi() {
        val gate = AiConsentGate()
        assertEquals(AiConsentMode.LOCKED_LOCAL, gate.currentMode)
        assertEquals(ConsentDecision.DENIED_LOCKED, gate.consumeForAi(listOf(workItem("w1")), 1_000L))
    }

    @Test
    fun t03_singleItemGrantAllowsExactlyOnce() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        assertEquals(ConsentDecision.ALLOWED, gate.grantSingleItem(w1, 1_000L))
        assertEquals(AiConsentMode.SINGLE_ITEM, gate.currentMode)
        assertEquals(ConsentDecision.ALLOWED, gate.consumeForAi(listOf(w1), 2_000L))
        assertEquals(AiConsentMode.LOCKED_LOCAL, gate.currentMode)
        assertEquals(ConsentDecision.DENIED_LOCKED, gate.consumeForAi(listOf(w1), 3_000L))
    }

    @Test
    fun t04_singleItemRejectsDifferentItem() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        val w2 = workItem("w2")
        gate.grantSingleItem(w1, 1_000L)
        assertEquals(ConsentDecision.DENIED_NOT_IN_SNAPSHOT, gate.consumeForAi(listOf(w2), 2_000L))
    }

    @Test
    fun t05_singleItemExpiresAfterTtl() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        gate.grantSingleItem(w1, 1_000L)
        val after = 1_000L + AiConsentGate.SINGLE_ITEM_TTL_MS + 1L
        assertEquals(ConsentDecision.DENIED_EXPIRED, gate.consumeForAi(listOf(w1), after))
        assertEquals(AiConsentMode.LOCKED_LOCAL, gate.currentMode)
    }

    @Test
    fun t06_personalSingleItemRequiresExplicitConfirm() {
        val gate = AiConsentGate()
        val p1 = personalItem("p1")
        assertEquals(
            ConsentDecision.DENIED_PERSONAL_CONFIRM_REQUIRED,
            gate.grantSingleItem(p1, 1_000L, personalExplicitConfirm = false)
        )
        assertEquals(
            ConsentDecision.ALLOWED,
            gate.grantSingleItem(p1, 1_000L, personalExplicitConfirm = true)
        )
    }

    @Test
    fun t07_sessionGroupFreezesSnapshotAndBlocksNewItem() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        val w2 = workItem("w2")
        val w3 = workItem("w3")
        assertEquals(ConsentDecision.ALLOWED, gate.grantSessionGroup(listOf(w1, w2), 15, 1_000L))
        assertEquals(ConsentDecision.ALLOWED, gate.consumeForAi(listOf(w1), 5_000L))
        assertEquals(ConsentDecision.ALLOWED, gate.consumeForAi(listOf(w1, w2), 6_000L))
        assertEquals(ConsentDecision.DENIED_NOT_IN_SNAPSHOT, gate.consumeForAi(listOf(w3), 7_000L))
    }

    @Test
    fun t08_sessionGroupCapsTtlAt60Minutes() {
        val gate = AiConsentGate()
        val now = 10_000L
        assertEquals(ConsentDecision.ALLOWED, gate.grantSessionGroup(listOf(workItem("w1")), 180, now))
        assertEquals(now + AiConsentGate.MAX_SESSION_TTL_MS, gate.activeExpiresAtMs)
    }

    @Test
    fun t09_sessionGroupBlocksPersonalZone() {
        val gate = AiConsentGate()
        assertEquals(
            ConsentDecision.DENIED_PERSONAL_CONFIRM_REQUIRED,
            gate.grantSessionGroup(listOf(personalItem("p1")), 15, 1_000L)
        )
    }

    @Test
    fun t10_mixedZoneIsAlwaysRefused() {
        val gate = AiConsentGate()
        val mixed = listOf(workItem("w1"), personalItem("p1"))
        assertEquals(ConsentDecision.REFUSE_MIXED_ZONE, gate.grantSessionGroup(mixed, 15, 1_000L))
        assertEquals(ConsentDecision.REFUSE_MIXED_ZONE, gate.consumeForAi(mixed, 1_000L))
    }

    @Test
    fun t11_revokeClearsActiveSession() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        gate.grantSessionGroup(listOf(w1), 30, 1_000L)
        gate.revoke()
        assertEquals(AiConsentMode.LOCKED_LOCAL, gate.currentMode)
        assertEquals(0L, gate.activeExpiresAtMs)
        assertEquals(ConsentDecision.DENIED_LOCKED, gate.consumeForAi(listOf(w1), 2_000L))
    }

    @Test
    fun t12_singleItemConcurrentConsumeAllowsOnlyOneThread() {
        val gate = AiConsentGate()
        val w1 = workItem("w1")
        gate.grantSingleItem(w1, 1_000L)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val allowed = AtomicInteger(0)
        repeat(8) {
            pool.execute {
                try {
                    start.await()
                    if (gate.consumeForAi(listOf(w1), 2_000L) == ConsentDecision.ALLOWED) {
                        allowed.incrementAndGet()
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        done.await()
        pool.shutdownNow()
        assertEquals(1, allowed.get())
    }

    @Test
    fun t13_videoAttachmentPolicyEnforces4MbInlineLimit() {
        val small = VideoAttachmentPolicy.evaluate(2L * 1024L * 1024L, VideoMode.INLINE_RAW)
        assertTrue(small.allowed)
        assertEquals(VideoMode.INLINE_RAW, small.effectiveMode)

        val large = VideoAttachmentPolicy.evaluate(5L * 1024L * 1024L, VideoMode.INLINE_RAW)
        assertFalse(large.allowed)
        assertEquals(VideoMode.METADATA_CARD, large.effectiveMode)
    }

    @Test
    fun t14_briefPackExcludesSupersededAndRawAndRedactsPhones() {
        val items = listOf(
            workItem("1", "مورد الصين", "رقم +8613800138000", VaultRecordStatus.CURATED),
            workItem("2", "مسودة", "محتوى خام +967 777 123 456", VaultRecordStatus.RAW),
            workItem("3", "قديم", "ملغي", VaultRecordStatus.SUPERSEDED)
        )
        val pack = BriefPackFormatter.build(items, includeRaw = false, redactPhones = true)
        assertEquals(1, pack.includedCount)
        assertEquals(2, pack.excludedCount)
        assertFalse(pack.text.contains("13800138000"))
        assertTrue(pack.text.contains("[PHONE]"))
        assertTrue(pack.text.contains(BriefPackFormatter.LRI))
        assertTrue(pack.text.contains(BriefPackFormatter.PDI))
    }

    @Test
    fun t15_vaultPrivacyGuardBlocksSelfVaultScreensOnly() {
        assertFalse(VaultPrivacyGuard.isCaptureAllowed(VaultPrivacyGuard.SELF_PACKAGE, "WORK_VAULT"))
        assertFalse(VaultPrivacyGuard.isCaptureAllowed(VaultPrivacyGuard.SELF_PACKAGE, "personal_vault"))
        assertTrue(VaultPrivacyGuard.isCaptureAllowed(VaultPrivacyGuard.SELF_PACKAGE, "HOME"))
        assertTrue(VaultPrivacyGuard.isCaptureAllowed("com.whatsapp", "WORK_VAULT"))
    }

    @Test
    fun t16_needleExporterRejectsVaultAndPersonalAndNonUserLocal() {
        assertTrue(NeedleDatasetExporter.isExportableTrajectory("USER_LOCAL", "SEND_MESSAGE"))
        assertFalse(NeedleDatasetExporter.isExportableTrajectory("AI_AUTO", "SEND_MESSAGE"))
        assertFalse(NeedleDatasetExporter.isExportableTrajectory("USER_LOCAL", "WORK_VAULT_OPEN"))
        assertFalse(NeedleDatasetExporter.isExportableTrajectory("USER_LOCAL", "personal_note"))
    }
}
