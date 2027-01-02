package com.jarvis.os

import jarvis.core.TextNorm

/**
 * Pure-JVM policy engine for WhatsApp Auto-Reply.
 * ZERO android.* imports so Agent 4 can unit-test directly on JVM.
 */
object WaAutoReplyPolicy {

    const val TRIGGER_CONTACT = "CONTACT"
    const val TRIGGER_CALL = "CALL"
    const val TRIGGER_KEYWORD_EXACT = "KEYWORD_EXACT"
    const val TRIGGER_KEYWORD_TOKEN = "KEYWORD_TOKEN"
    const val TRIGGER_KEYWORD_CONTAINS = "KEYWORD_CONTAINS"

    const val EVENT_MESSAGE = "MESSAGE"
    const val EVENT_WA_CALL = "WA_CALL"
    const val EVENT_CARRIER_MISSED_CALL = "CARRIER_MISSED_CALL"

    const val DEFAULT_RULE_COOLDOWN_SEC = 60
    const val GLOBAL_SENDER_FLOOR_SEC = 15
    const val LOOP_BREAKER_COUNT = 3
    const val LOOP_BREAKER_WINDOW_MS = 10L * 60L * 1000L
    const val LOOP_BREAKER_PAUSE_MS = 60L * 60L * 1000L
    const val DEFAULT_SENDER_DAILY_CAP = 5
    const val DEFAULT_GLOBAL_DAILY_CAP = 50
    const val ROLLING_24H_MS = 24L * 60L * 60L * 1000L

    data class AutoReplyRule(
        val id: Long = 0L,
        val name: String = "",
        val enabled: Boolean = true,
        val accountProfile: String = "ALL", // ALL, PRIMARY, TWIN
        val packageFilter: String = "ALL",  // ALL, com.whatsapp, com.whatsapp.w4b
        val triggerType: String = TRIGGER_KEYWORD_TOKEN,
        val patternRaw: String = "",
        val patternNorm: String = TextNorm.key(patternRaw),
        val replyText: String = "",
        val fallbackMode: String = "REMOTE_INPUT_ONLY",
        val priority: Int = 100,
        val cooldownSec: Int = DEFAULT_RULE_COOLDOWN_SEC,
        val dailyCap: Int = 20,
        val respectQuietHours: Boolean = true,
        val createdAtMs: Long = 0L,
        val updatedAtMs: Long = 0L
    )

    data class AutoReplyRateSnapshot(
        val lastReplyToSenderMs: Long = 0L,
        val lastReplyByRuleAndSenderMs: Long = 0L,
        val repliesToSenderIn10m: Int = 0,
        val repliesToSenderIn24h: Int = 0,
        val repliesForRuleIn24h: Int = 0,
        val globalRepliesIn24h: Int = 0,
        val senderPausedUntilMs: Long = 0L
    )

    data class AutoReplyEvaluationInput(
        val nowMs: Long,
        val masterEnabled: Boolean,
        val accountProfile: String,
        val packageName: String,
        val senderRaw: String,
        val senderPhone: String = "",
        val messageText: String,
        val eventKind: String = EVENT_MESSAGE,
        val isGroup: Boolean = false,
        val isKnownGroupFromCache: Boolean = false,
        val isSelfOrEcho: Boolean = false,
        val isQuietHoursNow: Boolean = false,
        val senderDailyCap: Int = DEFAULT_SENDER_DAILY_CAP,
        val globalDailyCap: Int = DEFAULT_GLOBAL_DAILY_CAP
    )

    enum class DecisionStatus {
        ALLOW,
        SKIP_MASTER_OFF,
        SKIP_GROUP,
        SKIP_SELF_ECHO,
        SKIP_REDACTED,
        SKIP_OTP_BANK,
        SKIP_NO_MATCH,
        SKIP_QUIET_HOURS,
        SKIP_LOOP_BREAKER,
        SKIP_SENDER_FLOOR,
        SKIP_RULE_COOLDOWN,
        SKIP_SENDER_DAILY_CAP,
        SKIP_RULE_DAILY_CAP,
        SKIP_GLOBAL_DAILY_CAP
    }

    data class AutoReplyDecision(
        val status: DecisionStatus,
        val matchedRule: AutoReplyRule? = null,
        val replyText: String = "",
        val reason: String = "",
        val triggerLoopBreakerPauseUntilMs: Long = 0L
    ) {
        val shouldSend: Boolean get() = status == DecisionStatus.ALLOW && matchedRule != null && replyText.isNotBlank()
    }

    fun normalizeDigits(raw: String): String {
        if (raw.isEmpty()) return raw
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            sb.append(
                when (ch) {
                    in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                    in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    fun normalizeText(raw: String): String = TextNorm.key(normalizeDigits(raw))

    /**
     * Extracts trailing 9 digits for Yemen/international phone comparison
     * (e.g., "+967 777 123 456", "00967777123456", "777123456" -> "777123456").
     */
    fun phoneSuffix9(raw: String): String {
        val digits = normalizeDigits(raw).filter { it in '0'..'9' }
        if (digits.isEmpty()) return ""
        val trimmed = digits.trimStart('0')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.length >= 9) trimmed.takeLast(9) else trimmed
    }

    fun phoneMatches(first: String, second: String): Boolean {
        val a = phoneSuffix9(first)
        val b = phoneSuffix9(second)
        if (a.length < 7 || b.length < 7) return false
        return a == b
    }

    /**
     * Unified OTP / bank / secret-code filter shared between NotificationListener & Auto-Reply.
     * Regex-free fast scan over normalized digits & keywords.
     */
    fun isOtpOrBankMessage(text: String): Boolean {
        val norm = normalizeDigits(text).lowercase()
        if (norm.isBlank()) return false

        val hasOtpKeyword = norm.contains("otp") ||
            norm.contains("verification code") ||
            norm.contains("security code") ||
            norm.contains("passcode") ||
            norm.contains("pin code") ||
            norm.contains("one-time") ||
            norm.contains("one time password") ||
            norm.contains("رمز التحقق") ||
            norm.contains("كود التحقق") ||
            norm.contains("رمز التفعيل") ||
            norm.contains("الرمز السري") ||
            norm.contains("كلمة المرور لمرة واحدة") ||
            norm.contains("لا تشارك الرمز") ||
            norm.contains("لا تشارك الكود")

        val hasBankKeyword = norm.contains("كريمي") ||
            norm.contains("kuraimi") ||
            norm.contains("ون كاش") ||
            norm.contains("onecash") ||
            norm.contains("فلوسك") ||
            norm.contains("floosak") ||
            norm.contains("جوالي") ||
            norm.contains("jawali") ||
            norm.contains("جيب") ||
            norm.contains("jeeb") ||
            norm.contains("كاش") ||
            norm.contains("تحويل بنكي") ||
            norm.contains("ايداع") ||
            norm.contains("إيداع") ||
            norm.contains("سحب نقدي") ||
            norm.contains("رصيدك") ||
            norm.contains("حوالة") ||
            norm.contains("iban") ||
            norm.contains("swift")

        if (hasOtpKeyword && hasDigitRun(norm, 4, 8)) return true
        if (hasBankKeyword && (hasOtpKeyword || norm.contains("رقم الحساب") || norm.contains("رقم الحوالة") || norm.contains("حسابك"))) {
            return true
        }
        return false
    }

    private fun hasDigitRun(text: String, minLen: Int, maxLen: Int): Boolean {
        var run = 0
        var prevDigit = false
        for (i in text.indices) {
            val ch = text[i]
            val isDigit = ch in '0'..'9'
            if (isDigit) {
                run = if (prevDigit) run + 1 else 1
                prevDigit = true
            } else {
                // Allow single separator in 3-3 OTP format like "123-456" or "123 456"
                if (run == 3 && (ch == '-' || ch == ' ') && i + 1 < text.length && text[i + 1] in '0'..'9') {
                    // keep counting as a single 6-digit token
                    continue
                }
                if (run in minLen..maxLen) return true
                run = 0
                prevDigit = false
            }
        }
        return run in minLen..maxLen
    }

    fun isRedactedStub(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return true
        return t == "sensitive notification content hidden" ||
            t == "content hidden" ||
            t == "new message" ||
            t == "new messages" ||
            t == "رسالة جديدة" ||
            t == "رسائل جديدة" ||
            t == "محتوى الإشعار مخفي" ||
            t == "محتوى حساس مخفي"
    }

    /**
     * Regex-free keyword matcher built strictly on TextNorm.key.
     * Supports multiple comma/Arabic-comma/newline separated patterns per rule.
     */
    fun matchKeyword(
        triggerType: String,
        patternRaw: String,
        patternNorm: String,
        messageText: String
    ): Boolean {
        val msgNorm = normalizeText(messageText)
        if (msgNorm.isEmpty()) return false
        val msgTokens = msgNorm.split(' ').filter { it.isNotEmpty() }

        val source = if (patternRaw.isNotBlank()) patternRaw else patternNorm
        val patterns = source.split(',', '،', '\n', ';', '|')
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }
        if (patterns.isEmpty()) return false

        return when (triggerType.uppercase()) {
            TRIGGER_KEYWORD_EXACT -> patterns.any { it == msgNorm }
            TRIGGER_KEYWORD_TOKEN -> patterns.any { pat ->
                if (pat.contains(' ')) {
                    containsPhraseByTokens(msgTokens, pat.split(' ').filter { it.isNotEmpty() })
                } else {
                    msgTokens.any { it == pat }
                }
            }
            TRIGGER_KEYWORD_CONTAINS -> patterns.any { pat -> msgNorm.contains(pat) }
            else -> false
        }
    }

    private fun containsPhraseByTokens(haystack: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..(haystack.size - needle.size)) {
            var matched = true
            for (j in needle.indices) {
                if (haystack[start + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    /**
     * Deterministic trigger precedence:
     * CONTACT (5) > CALL (4) > KEYWORD_EXACT (3) > KEYWORD_TOKEN (2) > KEYWORD_CONTAINS (1)
     */
    fun priorityRank(triggerType: String): Int = when (triggerType.uppercase()) {
        TRIGGER_CONTACT -> 5
        TRIGGER_CALL -> 4
        TRIGGER_KEYWORD_EXACT -> 3
        TRIGGER_KEYWORD_TOKEN -> 2
        TRIGGER_KEYWORD_CONTAINS -> 1
        else -> 0
    }

    private fun matchesProfileAndPackage(rule: AutoReplyRule, profile: String, pkg: String): Boolean {
        val profOk = rule.accountProfile.isBlank() ||
            rule.accountProfile.equals("ALL", ignoreCase = true) ||
            rule.accountProfile.equals(profile, ignoreCase = true)
        val pkgOk = rule.packageFilter.isBlank() ||
            rule.packageFilter.equals("ALL", ignoreCase = true) ||
            rule.packageFilter.equals(pkg, ignoreCase = true)
        return profOk && pkgOk
    }

    private fun matchesRule(rule: AutoReplyRule, input: AutoReplyEvaluationInput): Boolean {
        if (!rule.enabled || rule.replyText.isBlank()) return false
        if (!matchesProfileAndPackage(rule, input.accountProfile, input.packageName)) return false

        val senderNorm = normalizeText(input.senderRaw)
        return when (rule.triggerType.uppercase()) {
            TRIGGER_CONTACT -> {
                if (input.eventKind != EVENT_MESSAGE) return false
                val pats = (rule.patternRaw.ifBlank { rule.patternNorm })
                    .split(',', '،', '\n', ';', '|')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                pats.any { pat ->
                    val patPhone = phoneSuffix9(pat)
                    if (patPhone.length >= 7 && (phoneMatches(pat, input.senderPhone) || phoneMatches(pat, input.senderRaw))) {
                        true
                    } else {
                        val patNorm = normalizeText(pat)
                        patNorm.isNotEmpty() && (senderNorm == patNorm || senderNorm.contains(patNorm))
                    }
                }
            }
            TRIGGER_CALL -> input.eventKind == EVENT_WA_CALL || input.eventKind == EVENT_CARRIER_MISSED_CALL
            TRIGGER_KEYWORD_EXACT, TRIGGER_KEYWORD_TOKEN, TRIGGER_KEYWORD_CONTAINS -> {
                if (input.eventKind != EVENT_MESSAGE) return false
                matchKeyword(rule.triggerType, rule.patternRaw, rule.patternNorm, input.messageText)
            }
            else -> false
        }
    }

    fun selectBestRule(rules: List<AutoReplyRule>, input: AutoReplyEvaluationInput): AutoReplyRule? {
        return rules
            .filter { matchesRule(it, input) }
            .sortedWith(
                compareByDescending<AutoReplyRule> { priorityRank(it.triggerType) }
                    .thenByDescending { it.priority }
                    .thenBy { it.id }
            )
            .firstOrNull()
    }

    /**
     * Evaluates an incoming event against safety guards, deterministic rule precedence,
     * and rate limits. Does NOT mutate state — caller must invoke commitSuccess()
     * only after confirmed delivery.
     */
    fun evaluate(
        input: AutoReplyEvaluationInput,
        rules: List<AutoReplyRule>,
        rate: AutoReplyRateSnapshot
    ): AutoReplyDecision {
        if (!input.masterEnabled) {
            return AutoReplyDecision(DecisionStatus.SKIP_MASTER_OFF, reason = "master_off")
        }
        if (input.isGroup || input.isKnownGroupFromCache) {
            return AutoReplyDecision(DecisionStatus.SKIP_GROUP, reason = "group_chat")
        }
        if (input.isSelfOrEcho) {
            return AutoReplyDecision(DecisionStatus.SKIP_SELF_ECHO, reason = "self_echo")
        }
        if (input.eventKind == EVENT_MESSAGE && isRedactedStub(input.messageText)) {
            return AutoReplyDecision(DecisionStatus.SKIP_REDACTED, reason = "redacted_stub")
        }
        if (input.eventKind == EVENT_MESSAGE && isOtpOrBankMessage(input.messageText)) {
            return AutoReplyDecision(DecisionStatus.SKIP_OTP_BANK, reason = "otp_or_bank")
        }

        val rule = selectBestRule(rules, input)
            ?: return AutoReplyDecision(DecisionStatus.SKIP_NO_MATCH, reason = "no_matching_rule")

        if (rule.respectQuietHours && input.isQuietHoursNow) {
            return AutoReplyDecision(DecisionStatus.SKIP_QUIET_HOURS, matchedRule = rule, reason = "quiet_hours")
        }

        // Loop breaker: active pause window
        if (rate.senderPausedUntilMs > input.nowMs) {
            return AutoReplyDecision(
                status = DecisionStatus.SKIP_LOOP_BREAKER,
                matchedRule = rule,
                reason = "loop_breaker_active",
                triggerLoopBreakerPauseUntilMs = rate.senderPausedUntilMs
            )
        }
        // Loop breaker: >= 3 replies to same sender within 10 minutes -> pause 60 minutes
        if (rate.repliesToSenderIn10m >= LOOP_BREAKER_COUNT) {
            return AutoReplyDecision(
                status = DecisionStatus.SKIP_LOOP_BREAKER,
                matchedRule = rule,
                reason = "loop_breaker_triggered",
                triggerLoopBreakerPauseUntilMs = input.nowMs + LOOP_BREAKER_PAUSE_MS
            )
        }

        // 15s global per-sender floor
        if (rate.lastReplyToSenderMs > 0L && (input.nowMs - rate.lastReplyToSenderMs) < GLOBAL_SENDER_FLOOR_SEC * 1000L) {
            return AutoReplyDecision(DecisionStatus.SKIP_SENDER_FLOOR, matchedRule = rule, reason = "sender_floor_15s")
        }

        // Per-rule cooldown (default 60s)
        val cooldownMs = rule.cooldownSec.coerceAtLeast(15).toLong() * 1000L
        if (rate.lastReplyByRuleAndSenderMs > 0L && (input.nowMs - rate.lastReplyByRuleAndSenderMs) < cooldownMs) {
            return AutoReplyDecision(DecisionStatus.SKIP_RULE_COOLDOWN, matchedRule = rule, reason = "rule_cooldown")
        }

        // Rolling 24h caps
        if (rate.repliesToSenderIn24h >= input.senderDailyCap.coerceAtLeast(1)) {
            return AutoReplyDecision(DecisionStatus.SKIP_SENDER_DAILY_CAP, matchedRule = rule, reason = "sender_daily_cap")
        }
        if (rule.dailyCap > 0 && rate.repliesForRuleIn24h >= rule.dailyCap) {
            return AutoReplyDecision(DecisionStatus.SKIP_RULE_DAILY_CAP, matchedRule = rule, reason = "rule_daily_cap")
        }
        if (rate.globalRepliesIn24h >= input.globalDailyCap.coerceAtLeast(1)) {
            return AutoReplyDecision(DecisionStatus.SKIP_GLOBAL_DAILY_CAP, matchedRule = rule, reason = "global_daily_cap")
        }

        return AutoReplyDecision(
            status = DecisionStatus.ALLOW,
            matchedRule = rule,
            replyText = rule.replyText.trim(),
            reason = "allowed"
        )
    }

    /**
     * Pure helper for advancing a rate snapshot strictly AFTER confirmed send delivery.
     */
    fun commitSuccess(previous: AutoReplyRateSnapshot, nowMs: Long): AutoReplyRateSnapshot {
        return previous.copy(
            lastReplyToSenderMs = nowMs,
            lastReplyByRuleAndSenderMs = nowMs,
            repliesToSenderIn10m = previous.repliesToSenderIn10m + 1,
            repliesToSenderIn24h = previous.repliesToSenderIn24h + 1,
            repliesForRuleIn24h = previous.repliesForRuleIn24h + 1,
            globalRepliesIn24h = previous.globalRepliesIn24h + 1
        )
    }
}
