package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-JVM JUnit 4 test suite for JARVIS OS v2.8.0:
 * - WaAutoReplyPolicy (20 tests)
 * - SupplierStockClassifier (16 tests)
 * - v2.8.0 Architecture & UI Invariants (8 tests)
 */
class V280AutoReplySupplierAndUiTest {

    private fun baseInput(
        nowMs: Long = 1_700_000_000_000L,
        masterEnabled: Boolean = true,
        accountProfile: String = "PRIMARY",
        packageName: String = "com.whatsapp",
        senderRaw: String = "أحمد علي",
        senderPhone: String = "+967777123456",
        messageText: String = "السلام عليكم",
        eventKind: String = WaAutoReplyPolicy.EVENT_MESSAGE,
        isGroup: Boolean = false,
        isKnownGroupFromCache: Boolean = false,
        isSelfOrEcho: Boolean = false,
        isQuietHoursNow: Boolean = false,
        senderDailyCap: Int = WaAutoReplyPolicy.DEFAULT_SENDER_DAILY_CAP,
        globalDailyCap: Int = WaAutoReplyPolicy.DEFAULT_GLOBAL_DAILY_CAP
    ) = WaAutoReplyPolicy.AutoReplyEvaluationInput(
        nowMs = nowMs,
        masterEnabled = masterEnabled,
        accountProfile = accountProfile,
        packageName = packageName,
        senderRaw = senderRaw,
        senderPhone = senderPhone,
        messageText = messageText,
        eventKind = eventKind,
        isGroup = isGroup,
        isKnownGroupFromCache = isKnownGroupFromCache,
        isSelfOrEcho = isSelfOrEcho,
        isQuietHoursNow = isQuietHoursNow,
        senderDailyCap = senderDailyCap,
        globalDailyCap = globalDailyCap
    )

    private fun rule(
        id: Long = 1L,
        triggerType: String = WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
        pattern: String = "السلام",
        reply: String = "وعليكم السلام، كيف نخدمك؟",
        profile: String = "ALL",
        pkg: String = "ALL",
        priority: Int = 100,
        cooldownSec: Int = 60,
        dailyCap: Int = 20,
        respectQuietHours: Boolean = true,
        enabled: Boolean = true
    ) = WaAutoReplyPolicy.AutoReplyRule(
        id = id,
        name = "rule_$id",
        enabled = enabled,
        accountProfile = profile,
        packageFilter = pkg,
        triggerType = triggerType,
        patternRaw = pattern,
        patternNorm = WaAutoReplyPolicy.normalizeText(pattern),
        replyText = reply,
        priority = priority,
        cooldownSec = cooldownSec,
        dailyCap = dailyCap,
        respectQuietHours = respectQuietHours
    )

    // ── A. WaAutoReplyPolicy (20 tests) ─────────────────────────────────────

    @Test
    fun waPolicy_01_normalizedArabicExactMatch() {
        assertTrue(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT,
                "إسأل عن السعر",
                "",
                "اسال عن السعر"
            )
        )
        assertFalse(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT,
                "السعر",
                "",
                "كم السعر لو سمحت"
            )
        )
    }

    @Test
    fun waPolicy_02_normalizedArabicTokenMatch() {
        assertTrue(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
                "العنوان، الموقع",
                "",
                "وين العنوان يا طيب؟"
            )
        )
        assertFalse(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
                "سعر",
                "",
                "الاسعار ممتازة"
            )
        )
    }

    @Test
    fun waPolicy_03_normalizedArabicContainsMatch() {
        assertTrue(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS,
                "سعر",
                "",
                "كم سعركم اليوم؟"
            )
        )
    }

    @Test
    fun waPolicy_04_tokenSubstringCollisionRejected() {
        assertFalse(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
                "كم",
                "",
                "شكرا لكم جميعا"
            )
        )
        assertFalse(
            WaAutoReplyPolicy.matchKeyword(
                WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN,
                "بر",
                "",
                "أكبر متجر في صنعاء"
            )
        )
    }

    @Test
    fun waPolicy_05_yemen9DigitPhoneSuffixMatch() {
        assertEquals("777123456", WaAutoReplyPolicy.phoneSuffix9("+967 777 123 456"))
        assertEquals("777123456", WaAutoReplyPolicy.phoneSuffix9("00967777123456"))
        assertEquals("777123456", WaAutoReplyPolicy.phoneSuffix9("777-123-456"))
        assertTrue(WaAutoReplyPolicy.phoneMatches("+967 777 123 456", "777123456"))
        assertTrue(WaAutoReplyPolicy.phoneMatches("00967-٧٧٧١٢٣٤٥٦", "+967777123456"))
        assertFalse(WaAutoReplyPolicy.phoneMatches("777123456", "777123457"))
    }

    @Test
    fun waPolicy_06_priorityOrder_contactOverCallOverExactOverTokenOverContains() {
        val rules = listOf(
            rule(id = 1, triggerType = WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS, pattern = "سعر", reply = "contains"),
            rule(id = 2, triggerType = WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN, pattern = "سعر", reply = "token"),
            rule(id = 3, triggerType = WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT, pattern = "سعر", reply = "exact"),
            rule(id = 4, triggerType = WaAutoReplyPolicy.TRIGGER_CONTACT, pattern = "777123456", reply = "contact")
        )
        val decision = WaAutoReplyPolicy.evaluate(
            baseInput(messageText = "سعر", senderPhone = "+967777123456"),
            rules,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertTrue(decision.shouldSend)
        assertEquals("contact", decision.replyText)
        assertTrue(WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_CALL) > WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT))
        assertTrue(WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_KEYWORD_EXACT) > WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN))
        assertTrue(WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN) > WaAutoReplyPolicy.priorityRank(WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS))
    }

    @Test
    fun waPolicy_07_groupFlagAndCachedGroupBlocked() {
        val r = listOf(rule(pattern = "السلام"))
        val d1 = WaAutoReplyPolicy.evaluate(baseInput(isGroup = true), r, WaAutoReplyPolicy.AutoReplyRateSnapshot())
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_GROUP, d1.status)
        assertFalse(d1.shouldSend)

        val d2 = WaAutoReplyPolicy.evaluate(baseInput(isKnownGroupFromCache = true), r, WaAutoReplyPolicy.AutoReplyRateSnapshot())
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_GROUP, d2.status)
        assertFalse(d2.shouldSend)
    }

    @Test
    fun waPolicy_08_broadcastAndMultiSenderBlockedWhenFlaggedAsGroup() {
        val r = listOf(rule(pattern = "السلام"))
        val d = WaAutoReplyPolicy.evaluate(
            baseInput(senderRaw = "مجموعة التجار (3 رسائل)", isGroup = true),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_GROUP, d.status)
    }

    @Test
    fun waPolicy_09_oneToOneContactWithColonAllowed() {
        val r = listOf(rule(pattern = "السلام", reply = "أهلاً بك"))
        val d = WaAutoReplyPolicy.evaluate(
            baseInput(senderRaw = "متجر النخبة: المبيعات", isGroup = false, isKnownGroupFromCache = false),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.ALLOW, d.status)
        assertTrue(d.shouldSend)
    }

    @Test
    fun waPolicy_10_selfOrEchoBlocked() {
        val d = WaAutoReplyPolicy.evaluate(
            baseInput(isSelfOrEcho = true),
            listOf(rule(pattern = "السلام")),
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_SELF_ECHO, d.status)
        assertFalse(d.shouldSend)
    }

    @Test
    fun waPolicy_11_otpAndBankAlertWithArabicIndicDigitsBlocked() {
        assertTrue(WaAutoReplyPolicy.isOtpOrBankMessage("رمز التحقق الخاص بك هو ٤٨٢٩١٠"))
        assertTrue(WaAutoReplyPolicy.isOtpOrBankMessage("Your OTP code is 123-456"))
        assertTrue(WaAutoReplyPolicy.isOtpOrBankMessage("تم ايداع مبلغ في حسابك الكريمي رقم الحساب ١٢٣٤٥"))
        assertFalse(WaAutoReplyPolicy.isOtpOrBankMessage("السلام عليكم كم سعر الشاحن؟"))

        val d = WaAutoReplyPolicy.evaluate(
            baseInput(messageText = "كود التحقق ٩٣٨٤٧٢"),
            listOf(rule(triggerType = WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS, pattern = "التحقق")),
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_OTP_BANK, d.status)
    }

    @Test
    fun waPolicy_12_redactedStubBlocked() {
        assertTrue(WaAutoReplyPolicy.isRedactedStub("Sensitive notification content hidden"))
        assertTrue(WaAutoReplyPolicy.isRedactedStub("محتوى حساس مخفي"))
        assertTrue(WaAutoReplyPolicy.isRedactedStub("   "))
        assertTrue(WaAutoReplyPolicy.isRedactedStub("رسالة جديدة"))

        val d = WaAutoReplyPolicy.evaluate(
            baseInput(messageText = "Sensitive notification content hidden"),
            listOf(rule(pattern = "Sensitive")),
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_REDACTED, d.status)
    }

    @Test
    fun waPolicy_13_quietHoursOvernightWrapAndPerRuleFlag() {
        assertTrue(QuietHours.isHourInRange(hour = 23, start = 22, end = 7))
        assertTrue(QuietHours.isHourInRange(hour = 3, start = 22, end = 7))
        assertFalse(QuietHours.isHourInRange(hour = 12, start = 22, end = 7))
        assertFalse(QuietHours.isHourInRange(hour = 7, start = 22, end = 7))

        val rRespect = listOf(rule(respectQuietHours = true))
        val dSkip = WaAutoReplyPolicy.evaluate(
            baseInput(isQuietHoursNow = true),
            rRespect,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_QUIET_HOURS, dSkip.status)

        val rIgnore = listOf(rule(respectQuietHours = false))
        val dAllow = WaAutoReplyPolicy.evaluate(
            baseInput(isQuietHoursNow = true),
            rIgnore,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.ALLOW, dAllow.status)
    }

    @Test
    fun waPolicy_14_masterPauseBlocksAll() {
        val d = WaAutoReplyPolicy.evaluate(
            baseInput(masterEnabled = false),
            listOf(rule()),
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_MASTER_OFF, d.status)
    }

    @Test
    fun waPolicy_15_perRuleCooldown60s() {
        val now = 1_700_000_100_000L
        val r = listOf(rule(cooldownSec = 60))
        val blocked = WaAutoReplyPolicy.evaluate(
            baseInput(nowMs = now),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot(
                lastReplyToSenderMs = now - 30_000L,
                lastReplyByRuleAndSenderMs = now - 30_000L
            )
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_RULE_COOLDOWN, blocked.status)

        val allowed = WaAutoReplyPolicy.evaluate(
            baseInput(nowMs = now),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot(
                lastReplyToSenderMs = now - 61_000L,
                lastReplyByRuleAndSenderMs = now - 61_000L
            )
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.ALLOW, allowed.status)
    }

    @Test
    fun waPolicy_16_commitSuccessSeparationOnFailedSend() {
        val initial = WaAutoReplyPolicy.AutoReplyRateSnapshot()
        val now = 1_700_000_000_000L
        val decision = WaAutoReplyPolicy.evaluate(baseInput(nowMs = now), listOf(rule()), initial)
        assertTrue(decision.shouldSend)
        // Evaluate must NOT mutate initial snapshot when send fails
        assertEquals(0, initial.repliesToSenderIn10m)
        assertEquals(0, initial.repliesToSenderIn24h)
        assertEquals(0L, initial.lastReplyToSenderMs)

        // Advance only on confirmed delivery
        val committed = WaAutoReplyPolicy.commitSuccess(initial, now)
        assertEquals(1, committed.repliesToSenderIn10m)
        assertEquals(1, committed.repliesToSenderIn24h)
        assertEquals(1, committed.repliesForRuleIn24h)
        assertEquals(1, committed.globalRepliesIn24h)
        assertEquals(now, committed.lastReplyToSenderMs)
    }

    @Test
    fun waPolicy_17_globalSenderFloor15s() {
        val now = 1_700_000_100_000L
        val blocked = WaAutoReplyPolicy.evaluate(
            baseInput(nowMs = now),
            listOf(rule(cooldownSec = 60)),
            WaAutoReplyPolicy.AutoReplyRateSnapshot(
                lastReplyToSenderMs = now - 10_000L,
                lastReplyByRuleAndSenderMs = 0L
            )
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_SENDER_FLOOR, blocked.status)
    }

    @Test
    fun waPolicy_18_loopBreaker3In10mTriggers60MinPause() {
        val now = 1_700_000_100_000L
        val triggered = WaAutoReplyPolicy.evaluate(
            baseInput(nowMs = now),
            listOf(rule()),
            WaAutoReplyPolicy.AutoReplyRateSnapshot(repliesToSenderIn10m = 3)
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_LOOP_BREAKER, triggered.status)
        assertEquals(now + WaAutoReplyPolicy.LOOP_BREAKER_PAUSE_MS, triggered.triggerLoopBreakerPauseUntilMs)

        val stillPaused = WaAutoReplyPolicy.evaluate(
            baseInput(nowMs = now + 30L * 60L * 1000L),
            listOf(rule()),
            WaAutoReplyPolicy.AutoReplyRateSnapshot(
                senderPausedUntilMs = now + WaAutoReplyPolicy.LOOP_BREAKER_PAUSE_MS
            )
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_LOOP_BREAKER, stillPaused.status)
    }

    @Test
    fun waPolicy_19_rolling24hCaps_senderRuleGlobal() {
        val r = listOf(rule(dailyCap = 3))
        val dSender = WaAutoReplyPolicy.evaluate(
            baseInput(senderDailyCap = 5),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot(repliesToSenderIn24h = 5)
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_SENDER_DAILY_CAP, dSender.status)

        val dRule = WaAutoReplyPolicy.evaluate(
            baseInput(senderDailyCap = 10),
            r,
            WaAutoReplyPolicy.AutoReplyRateSnapshot(repliesForRuleIn24h = 3)
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_RULE_DAILY_CAP, dRule.status)

        val dGlobal = WaAutoReplyPolicy.evaluate(
            baseInput(senderDailyCap = 10, globalDailyCap = 50),
            listOf(rule(dailyCap = 100)),
            WaAutoReplyPolicy.AutoReplyRateSnapshot(globalRepliesIn24h = 50)
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_GLOBAL_DAILY_CAP, dGlobal.status)
    }

    @Test
    fun waPolicy_20_dualWaProfileIsolation() {
        val rules = listOf(
            rule(id = 10, profile = "PRIMARY", pkg = "com.whatsapp", reply = "primary_reply"),
            rule(id = 20, profile = "TWIN", pkg = "com.whatsapp.w4b", reply = "twin_reply")
        )
        val dPrimary = WaAutoReplyPolicy.evaluate(
            baseInput(accountProfile = "PRIMARY", packageName = "com.whatsapp"),
            rules,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals("primary_reply", dPrimary.replyText)

        val dTwin = WaAutoReplyPolicy.evaluate(
            baseInput(accountProfile = "TWIN", packageName = "com.whatsapp.w4b"),
            rules,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals("twin_reply", dTwin.replyText)

        val dMismatch = WaAutoReplyPolicy.evaluate(
            baseInput(accountProfile = "PRIMARY", packageName = "com.whatsapp.w4b"),
            rules,
            WaAutoReplyPolicy.AutoReplyRateSnapshot()
        )
        assertEquals(WaAutoReplyPolicy.DecisionStatus.SKIP_NO_MATCH, dMismatch.status)
    }

    // ── B. SupplierStockClassifier (16 tests) ───────────────────────────────

    @Test
    fun supplier_01_negationFirst_ghayrMutawafir() {
        val res = SupplierStockClassifier.classifySupplierReply("غير متوفر حالياً")
        assertEquals(SupplierStockClassifier.StockVerdict.OUT_OF_STOCK, res.verdict)
        assertEquals(0, res.extractedQty)
    }

    @Test
    fun supplier_02_negationFirst_khalasMafiMukhallis() {
        assertEquals(
            SupplierStockClassifier.StockVerdict.OUT_OF_STOCK,
            SupplierStockClassifier.classifySupplierReply("خلص والله يا أخي").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.OUT_OF_STOCK,
            SupplierStockClassifier.classifySupplierReply("مافي منه الآن").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.OUT_OF_STOCK,
            SupplierStockClassifier.classifySupplierReply("مخلص منذ أمس").verdict
        )
    }

    @Test
    fun supplier_03_affirmative_mutawafirAndMawjood() {
        assertEquals(
            SupplierStockClassifier.StockVerdict.AVAILABLE,
            SupplierStockClassifier.classifySupplierReply("نعم متوفر في المخزن").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.AVAILABLE,
            SupplierStockClassifier.classifySupplierReply("موجود جاهز للتسليم").verdict
        )
    }

    @Test
    fun supplier_04_affirmative_aywaBaqiHadir() {
        assertEquals(
            SupplierStockClassifier.StockVerdict.AVAILABLE,
            SupplierStockClassifier.classifySupplierReply("ايوة باقي كمية").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.AVAILABLE,
            SupplierStockClassifier.classifySupplierReply("حاضر موجود").verdict
        )
    }

    @Test
    fun supplier_05_conditional_ambiguousReplies() {
        assertEquals(
            SupplierStockClassifier.StockVerdict.AMBIGUOUS,
            SupplierStockClassifier.classifySupplierReply("بشوف المخزن وأرد لك").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.AMBIGUOUS,
            SupplierStockClassifier.classifySupplierReply("بكرا يوصل إن شاء الله").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.AMBIGUOUS,
            SupplierStockClassifier.classifySupplierReply("يمكن متوفر").verdict
        )
        assertEquals(
            SupplierStockClassifier.StockVerdict.AMBIGUOUS,
            SupplierStockClassifier.classifySupplierReply("أي موديل تقصد؟").verdict
        )
    }

    @Test
    fun supplier_06_qtyAndWholesaleCostExtraction() {
        val res = SupplierStockClassifier.classifySupplierReply("متوفر 12 حبة سعر الجملة 4500 ريال")
        assertEquals(SupplierStockClassifier.StockVerdict.AVAILABLE, res.verdict)
        assertEquals(12, res.extractedQty)
        assertEquals(4500.0, res.extractedWholesaleCost ?: -1.0, 0.001)
    }

    @Test
    fun supplier_07_zeroWholesaleLeakInRenderCustomerSafeReply() {
        val rendered = SupplierStockClassifier.renderCustomerSafeReply(
            template = "متوفر {product} بسعر {price} {wholesale_cost} {wholesale}",
            campaignName = "ساعة ذكية",
            priceYer = 12000.0,
            currency = "YER",
            verdict = SupplierStockClassifier.StockVerdict.AVAILABLE
        )
        assertTrue(rendered.contains("ساعة ذكية"))
        assertTrue(rendered.contains("12000 ريال"))
        assertFalse("Wholesale placeholder leaked: $rendered", rendered.contains("wholesale", ignoreCase = true))
        assertFalse("Wholesale placeholder leaked: $rendered", rendered.contains("{"))
    }

    @Test
    fun supplier_08_coalescedWaitWhenInFlight() {
        val now = 1_700_000_000_000L
        val d = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                hasInFlightForBinding = true,
                lastHoldSentToCustomerAtMs = 0L
            )
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.COALESCED_WAIT, d.action)
        assertTrue(d.sendHoldReplyToCustomer)
    }

    @Test
    fun supplier_09_cacheHitWithin10Minutes() {
        val now = 1_700_000_600_000L
        val d = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                lastConfirmedVerdict = SupplierStockClassifier.StockVerdict.AVAILABLE,
                lastConfirmedAtMs = now - 5L * 60L * 1000L
            )
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.CACHE_HIT, d.action)
        assertEquals(SupplierStockClassifier.StockVerdict.AVAILABLE, d.cachedVerdict)
        assertFalse(d.sendHoldReplyToCustomer)
    }

    @Test
    fun supplier_10_cacheExpiredAfter10MinutesAsksSupplier() {
        val now = 1_700_000_900_000L
        val d = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                lastConfirmedVerdict = SupplierStockClassifier.StockVerdict.AVAILABLE,
                lastConfirmedAtMs = now - 11L * 60L * 1000L
            )
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.ASK_SUPPLIER, d.action)
    }

    @Test
    fun supplier_11_supplierCooldown60Seconds() {
        val now = 1_700_000_100_000L
        val d = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                lastSupplierAskedAtMs = now - 25_000L
            )
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.HOLD_ONLY, d.action)
    }

    @Test
    fun supplier_12_supplierHourlyAndDailyCaps() {
        val now = 1_700_000_100_000L
        val dHour = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(nowMs = now, supplierAsksLastHour = 20)
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.SKIP_RATE_LIMIT, dHour.action)

        val dDay = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(nowMs = now, supplierAsksLastDay = 80)
        )
        assertEquals(SupplierStockClassifier.RelayDecisionAction.SKIP_RATE_LIMIT, dDay.action)
    }

    @Test
    fun supplier_13_oneHoldReplyPerCustomerPer30Minutes() {
        val now = 1_700_000_900_000L
        val suppressed = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                lastHoldSentToCustomerAtMs = now - 10L * 60L * 1000L
            )
        )
        assertFalse(suppressed.sendHoldReplyToCustomer)

        val allowed = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                lastHoldSentToCustomerAtMs = now - 31L * 60L * 1000L
            )
        )
        assertTrue(allowed.sendHoldReplyToCustomer)
    }

    @Test
    fun supplier_14_multiPendingAmbiguityGuard() {
        val res = SupplierStockClassifier.resolvePendingSupplierReply(
            pendingCountForSupplier = 2,
            oldestPendingAgeMs = 60_000L
        )
        assertEquals(SupplierStockClassifier.PendingReplyResolution.AMBIGUOUS_MULTI_PENDING, res)

        val single = SupplierStockClassifier.resolvePendingSupplierReply(
            pendingCountForSupplier = 1,
            oldestPendingAgeMs = 60_000L
        )
        assertEquals(SupplierStockClassifier.PendingReplyResolution.MATCH_SINGLE, single)
    }

    @Test
    fun supplier_15_staleCutoff30Minutes() {
        val stale = SupplierStockClassifier.resolvePendingSupplierReply(
            pendingCountForSupplier = 1,
            oldestPendingAgeMs = 31L * 60L * 1000L
        )
        assertEquals(SupplierStockClassifier.PendingReplyResolution.STALE_EXPIRED, stale)

        val none = SupplierStockClassifier.resolvePendingSupplierReply(
            pendingCountForSupplier = 0,
            oldestPendingAgeMs = 0L
        )
        assertEquals(SupplierStockClassifier.PendingReplyResolution.NO_PENDING, none)
    }

    @Test
    fun supplier_16_canAutoReplyCustomerModeAVsModeB() {
        // Mode A (CONFIRM) never auto-replies
        assertFalse(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_CONFIRM, SupplierStockClassifier.StockVerdict.AVAILABLE))
        assertFalse(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_CONFIRM, SupplierStockClassifier.StockVerdict.OUT_OF_STOCK))
        assertFalse(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_CONFIRM, SupplierStockClassifier.StockVerdict.AMBIGUOUS))

        // Mode B (AUTO_AVAILABLE) auto-replies ONLY on AVAILABLE
        assertTrue(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_AUTO_AVAILABLE, SupplierStockClassifier.StockVerdict.AVAILABLE))
        assertFalse(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_AUTO_AVAILABLE, SupplierStockClassifier.StockVerdict.OUT_OF_STOCK))
        assertFalse(SupplierStockClassifier.canAutoReplyCustomer(SupplierStockClassifier.MODE_AUTO_AVAILABLE, SupplierStockClassifier.StockVerdict.AMBIGUOUS))
    }

    // ── C. v2.8.0 Architecture & UI Invariants (8 tests) ────────────────────

    private fun resolveAppMainDir(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() && it.isDirectory }
    }

    @Test
    fun v280Invariant_01_dbVersionIs11() {
        assertEquals(11, JarvisDb.DB_VERSION)
    }

    @Test
    fun v280Invariant_02_zeroMutedSlate64748BInAppMain() {
        val mainDir = resolveAppMainDir()
        val hits = mutableListOf<String>()
        mainDir.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .forEach { f ->
                f.readLines().forEachIndexed { idx, line ->
                    if (line.contains("#64748B", ignoreCase = true)) {
                        hits.add("${f.name}:${idx + 1}")
                    }
                }
            }
        assertTrue("Forbidden #64748B found in app/src/main: $hits", hits.isEmpty())
    }

    @Test
    fun v280Invariant_03_zeroRenderEffectOrBlurMaskFilterInCode() {
        val javaDir = File(resolveAppMainDir(), "java")
        val rx = Regex("""\b(RenderEffect|setRenderEffect|createBlurEffect|BlurMaskFilter)\b""")
        val hits = mutableListOf<String>()
        javaDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { f ->
                f.readLines().forEachIndexed { idx, line ->
                    val t = line.trim()
                    if (!t.startsWith("//") && !t.startsWith("*") && rx.containsMatchIn(line)) {
                        hits.add("${f.name}:${idx + 1}")
                    }
                }
            }
        assertTrue("Forbidden RenderEffect/BlurMaskFilter found: $hits", hits.isEmpty())
    }

    @Test
    fun v280Invariant_04_zeroSqlUsingFts5InCode() {
        val javaDir = File(resolveAppMainDir(), "java")
        val rx = Regex("""(?i)\busing\s+fts[345]?\b""")
        val hits = mutableListOf<String>()
        javaDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { f ->
                f.readLines().forEachIndexed { idx, line ->
                    val t = line.trim()
                    if (!t.startsWith("//") && !t.startsWith("*") && rx.containsMatchIn(line)) {
                        hits.add("${f.name}:${idx + 1}")
                    }
                }
            }
        assertTrue("Forbidden SQL USING fts5 found: $hits", hits.isEmpty())
    }

    @Test
    fun v280Invariant_05_zero0EA5E9InLayouts() {
        val layoutDir = File(resolveAppMainDir(), "res/layout")
        val hits = mutableListOf<String>()
        layoutDir.listFiles { f -> f.extension == "xml" }?.forEach { f ->
            f.readLines().forEachIndexed { idx, line ->
                if (line.contains("#0EA5E9", ignoreCase = true)) {
                    hits.add("${f.name}:${idx + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue("Forbidden #0EA5E9 contrast color found in layouts: $hits", hits.isEmpty())
    }

    @Test
    fun v280Invariant_06_mainActivityUnder600Lines() {
        val mainActivity = File(resolveAppMainDir(), "java/com/jarvis/os/MainActivity.kt")
        assertTrue("MainActivity.kt must exist", mainActivity.exists())
        val lineCount = mainActivity.readLines().size
        assertTrue("Expected MainActivity.kt < 600 lines, got $lineCount", lineCount < 600)
    }

    @Test
    fun v280Invariant_07_manifestZeroReadCallLogAndSendSms() {
        val manifest = File(resolveAppMainDir(), "AndroidManifest.xml").readText()
        assertFalse("Manifest must not request READ_CALL_LOG", manifest.contains("READ_CALL_LOG"))
        assertFalse("Manifest must not request SEND_SMS", manifest.contains("SEND_SMS"))
    }

    @Test
    fun v280Invariant_08_all6LayoutsHaveZeroDuplicateIds() {
        val layoutDir = File(resolveAppMainDir(), "res/layout")
        val files = layoutDir.listFiles { f -> f.extension == "xml" }?.sortedBy { it.name }.orEmpty()
        assertNotNull(files)
        assertEquals("Expected 6 core XML layouts", 6, files.size)
        val idRegex = Regex("""android:id="@\+id/([A-Za-z0-9_]+)"""")
        val seen = mutableMapOf<String, String>()
        val dupes = mutableListOf<String>()
        files.forEach { file ->
            idRegex.findAll(file.readText()).forEach { m ->
                val id = m.groupValues[1]
                val prev = seen.put(id, file.name)
                if (prev != null) dupes.add("$id ($prev & ${file.name})")
            }
        }
        assertTrue("Duplicate layout IDs found: $dupes", dupes.isEmpty())
        assertTrue("Expected v2.8.0 hub buttons in layouts", seen.containsKey("btnOpenAutoReplyRules") && seen.containsKey("btnOpenSupplierRelay"))
        assertNull(dupes.firstOrNull())
    }
}
