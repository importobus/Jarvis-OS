package com.jarvis.os

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class VaultZone { WORK, PERSONAL }

enum class VaultEntityType { COMPANY, SUPPLIER, CLIENT, PROJECT, PERSONAL }

enum class VaultRecordStatus { RAW, CURATED, SUPERSEDED }

data class VaultItem(
    val id: String,
    val zone: VaultZone,
    val entityType: VaultEntityType,
    val title: String,
    val content: String,
    val status: VaultRecordStatus = VaultRecordStatus.CURATED,
    val contentNorm: String = WorkVaultNormalizer.normalize("$title $content"),
    val tags: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
)

object WorkVaultNormalizer {
    private val whitespaceRegex = Regex("\\s+")

    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> Unit // strip tashkeel & tatweel
                'أ', 'إ', 'آ' -> sb.append('ا')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return whitespaceRegex.replace(sb.toString().lowercase(Locale.ROOT), " ").trim()
    }
}

enum class AiConsentMode { LOCKED_LOCAL, SINGLE_ITEM, SESSION_GROUP }

enum class ConsentDecision {
    ALLOWED,
    DENIED_LOCKED,
    DENIED_CONSUMED,
    DENIED_EXPIRED,
    DENIED_NOT_IN_SNAPSHOT,
    DENIED_PERSONAL_CONFIRM_REQUIRED,
    REFUSE_MIXED_ZONE
}

/**
 * Pure RAM-only, thread-safe consent firewall.
 * Never persisted to disk or SharedPreferences.
 */
class AiConsentGate {
    companion object {
        const val SINGLE_ITEM_TTL_MS = 5L * 60L * 1_000L
        const val MAX_SESSION_TTL_MS = 15L * 60L * 1_000L
        val ALLOWED_TTL_MINUTES: Set<Int> = setOf(15)
    }

    private val lock = Any()
    private val singleConsumed = AtomicBoolean(true)

    @Volatile
    var currentMode: AiConsentMode = AiConsentMode.LOCKED_LOCAL
        private set

    @Volatile
    var activeExpiresAtMs: Long = 0L
        private set

    private var singleItemId: String? = null
    private var singleItemZone: VaultZone? = null
    private var frozenSnapshotIds: Set<String> = emptySet()
    private var sessionZone: VaultZone? = null

    fun grantSingleItem(
        item: VaultItem,
        nowMs: Long,
        personalExplicitConfirm: Boolean = false
    ): ConsentDecision {
        if (item.zone == VaultZone.PERSONAL && !personalExplicitConfirm) {
            return ConsentDecision.DENIED_PERSONAL_CONFIRM_REQUIRED
        }
        synchronized(lock) {
            currentMode = AiConsentMode.SINGLE_ITEM
            singleItemId = item.id
            singleItemZone = item.zone
            frozenSnapshotIds = emptySet()
            sessionZone = null
            activeExpiresAtMs = nowMs + SINGLE_ITEM_TTL_MS
            singleConsumed.set(false)
            return ConsentDecision.ALLOWED
        }
    }

    fun grantSessionGroup(
        items: List<VaultItem>,
        ttlMinutes: Int,
        nowMs: Long = MonotonicTtlClock.nowMs()
    ): ConsentDecision {
        if (items.isEmpty()) {
            return ConsentDecision.DENIED_LOCKED
        }
        val zones = items.map { it.zone }.toSet()
        if (zones.size > 1) {
            return ConsentDecision.REFUSE_MIXED_ZONE
        }
        val zone = zones.first()
        if (zone == VaultZone.PERSONAL) {
            return ConsentDecision.DENIED_PERSONAL_CONFIRM_REQUIRED
        }
        val cappedMinutes = ttlMinutes.coerceIn(1, 15)
        val ttlMs = (cappedMinutes.toLong() * 60L * 1_000L).coerceAtMost(MAX_SESSION_TTL_MS)
        synchronized(lock) {
            currentMode = AiConsentMode.SESSION_GROUP
            singleItemId = null
            singleItemZone = null
            singleConsumed.set(true)
            frozenSnapshotIds = items.map { it.id }.toSet()
            sessionZone = zone
            activeExpiresAtMs = nowMs + ttlMs
            return ConsentDecision.ALLOWED
        }
    }

    fun consumeForAi(items: List<VaultItem>, nowMs: Long): ConsentDecision {
        if (items.isEmpty()) {
            return ConsentDecision.DENIED_LOCKED
        }
        val zones = items.map { it.zone }.toSet()
        if (zones.size > 1) {
            return ConsentDecision.REFUSE_MIXED_ZONE
        }
        synchronized(lock) {
            when (currentMode) {
                AiConsentMode.LOCKED_LOCAL -> return ConsentDecision.DENIED_LOCKED
                AiConsentMode.SINGLE_ITEM -> {
                    if (nowMs > activeExpiresAtMs) {
                        revokeLocked()
                        return ConsentDecision.DENIED_EXPIRED
                    }
                    if (singleConsumed.get()) {
                        return ConsentDecision.DENIED_CONSUMED
                    }
                    if (items.size != 1 || items[0].id != singleItemId || items[0].zone != singleItemZone) {
                        return ConsentDecision.DENIED_NOT_IN_SNAPSHOT
                    }
                    if (!singleConsumed.compareAndSet(false, true)) {
                        return ConsentDecision.DENIED_CONSUMED
                    }
                    // Auto-lock after single-item consumption while keeping consumed flag true until next grant
                    currentMode = AiConsentMode.LOCKED_LOCAL
                    singleItemId = null
                    singleItemZone = null
                    activeExpiresAtMs = 0L
                    return ConsentDecision.ALLOWED
                }
                AiConsentMode.SESSION_GROUP -> {
                    if (nowMs > activeExpiresAtMs) {
                        revokeLocked()
                        return ConsentDecision.DENIED_EXPIRED
                    }
                    val reqZone = zones.first()
                    if (sessionZone != reqZone) {
                        return ConsentDecision.REFUSE_MIXED_ZONE
                    }
                    val allInSnapshot = items.all { it.id in frozenSnapshotIds }
                    if (!allInSnapshot) {
                        return ConsentDecision.DENIED_NOT_IN_SNAPSHOT
                    }
                    return ConsentDecision.ALLOWED
                }
            }
        }
    }

    fun revoke() {
        synchronized(lock) {
            revokeLocked()
        }
    }

    private fun revokeLocked() {
        currentMode = AiConsentMode.LOCKED_LOCAL
        activeExpiresAtMs = 0L
        singleItemId = null
        singleItemZone = null
        frozenSnapshotIds = emptySet()
        sessionZone = null
        singleConsumed.set(true)
    }
}

object GlobalAiConsentGate {
    val instance: AiConsentGate = AiConsentGate()
}

/**
 * Centralized AI Consent & Redaction Enforcement Guard (v2.3.4):
 * - Enforces strictly VaultZone.WORK for 15-minute session grants (never PERSONAL).
 * - Redacts phone numbers, emails, IBAN/card numbers, and API keys before chat history recording.
 * - Produces Smart Privacy Auto-Redaction Preview Chip text (e.g. "تم إخفاء: 2 رقم • 1 حساب").
 */
object ConsentEnforcementGuard {
    private val phoneRegex = Regex("""(?<!\d)(?:\+?\d{1,3}[\s-]?)?(?:7\d{8}|\d{9,14})(?!\d)""")
    private val emailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val cardOrIbanRegex = Regex("""\b(?:[A-Z]{2}\d{2}[A-Z0-9]{10,26}|\d{4}[\s-]?\d{4}[\s-]?\d{4}[\s-]?\d{4})\b""")
    private val secretTokenRegex = Regex("""\b(?:AIza[0-9A-Za-z_-]{20,}|ghp_[0-9A-Za-z]{20,}|github_pat_[0-9A-Za-z_]{20,})\b""")

    data class RedactionResult(
        val redactedText: String,
        val phoneCount: Int,
        val accountCount: Int,
        val secretCount: Int
    ) {
        val totalRedactions: Int get() = phoneCount + accountCount + secretCount
        fun previewChipArabic(): String {
            if (totalRedactions == 0) return "لا توجد بيانات حساسة للإخفاء"
            val parts = ArrayList<String>()
            if (phoneCount > 0) parts.add("$phoneCount رقم")
            if (accountCount > 0) parts.add("$accountCount حساب")
            if (secretCount > 0) parts.add("$secretCount مفتاح")
            return "تم إخفاء: " + parts.joinToString(" • ")
        }
    }

    fun canGrantWorkSession15m(zone: VaultZone): Boolean = zone == VaultZone.WORK

    fun isCloudAllowedForItems(
        items: List<VaultItem>,
        gate: AiConsentGate = GlobalAiConsentGate.instance,
        nowMs: Long = MonotonicTtlClock.nowMs()
    ): Boolean {
        return gate.consumeForAi(items, nowMs) == ConsentDecision.ALLOWED
    }

    fun redactBeforeHistory(raw: String): RedactionResult {
        if (raw.isBlank()) return RedactionResult(raw, 0, 0, 0)
        var text = raw
        var secrets = 0
        text = secretTokenRegex.replace(text) { secrets++; "[مفتاح_محمي]" }
        var accounts = 0
        text = emailRegex.replace(text) { accounts++; "[بريد_محمي]" }
        text = cardOrIbanRegex.replace(text) { accounts++; "[حساب_محمي]" }
        var phones = 0
        text = phoneRegex.replace(text) { phones++; "[رقم_محمي]" }
        return RedactionResult(text, phones, accounts, secrets)
    }

    fun isLikelyLiveEcho(inputText: String, lastModelOutput: String): Boolean {
        val inp = inputText.trim().lowercase()
        val out = lastModelOutput.trim().lowercase()
        if (inp.length < 4 || out.length < 4) return false
        return out.contains(inp) || (inp.length >= 10 && out.take(40).contains(inp.take(10)))
    }
}

enum class VideoMode { METADATA_CARD, INLINE_RAW }

data class VideoPolicyResult(
    val allowed: Boolean,
    val effectiveMode: VideoMode,
    val reason: String
)

object VideoAttachmentPolicy {
    const val MAX_INLINE_VIDEO_BYTES = 4L * 1024L * 1024L

    fun evaluate(
        sizeBytes: Long,
        requestedMode: VideoMode = VideoMode.METADATA_CARD
    ): VideoPolicyResult {
        if (sizeBytes < 0L) {
            return VideoPolicyResult(
                allowed = false,
                effectiveMode = VideoMode.METADATA_CARD,
                reason = "INVALID_SIZE"
            )
        }
        return when (requestedMode) {
            VideoMode.METADATA_CARD -> VideoPolicyResult(
                allowed = true,
                effectiveMode = VideoMode.METADATA_CARD,
                reason = "METADATA_CARD_DEFAULT"
            )
            VideoMode.INLINE_RAW -> {
                if (sizeBytes <= MAX_INLINE_VIDEO_BYTES) {
                    VideoPolicyResult(
                        allowed = true,
                        effectiveMode = VideoMode.INLINE_RAW,
                        reason = "WITHIN_INLINE_LIMIT"
                    )
                } else {
                    VideoPolicyResult(
                        allowed = false,
                        effectiveMode = VideoMode.METADATA_CARD,
                        reason = "EXCEEDS_MAX_INLINE_VIDEO_BYTES"
                    )
                }
            }
        }
    }
}

data class BriefPackResult(
    val text: String,
    val includedCount: Int,
    val excludedCount: Int,
    val estimatedTokens: Int
)

object BriefPackFormatter {
    const val LRI = '\u2066'
    const val PDI = '\u2069'

    private val phoneRegex = Regex(
        "(?<!\\d)(?:\\+|00)[1-9][0-9\\s\\-]{6,16}(?!\\d)|(?<!\\d)7[01378][0-9\\s\\-]{7,9}(?!\\d)"
    )

    fun wrapBidiIsolate(text: String): String = "$LRI$text$PDI"

    fun redactPhones(text: String): String = phoneRegex.replace(text, "[PHONE]")

    fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length + 3) / 4

    fun build(
        items: List<VaultItem>,
        includeRaw: Boolean = false,
        redactPhones: Boolean = true,
        maxTokens: Int = 2_000
    ): BriefPackResult {
        val sb = StringBuilder()
        var included = 0
        var excluded = 0

        for (item in items) {
            if (item.status == VaultRecordStatus.SUPERSEDED) {
                excluded++
                continue
            }
            if (item.status == VaultRecordStatus.RAW && !includeRaw) {
                excluded++
                continue
            }
            val rawTitle = if (redactPhones) redactPhones(item.title) else item.title
            val rawBody = if (redactPhones) redactPhones(item.content) else item.content
            val line = "- [${item.entityType.name}/${item.status.name}] ${wrapBidiIsolate(rawTitle)}: ${wrapBidiIsolate(rawBody)}\n"
            val candidateTokens = estimateTokens(sb.toString() + line)
            if (included > 0 && candidateTokens > maxTokens) {
                excluded++
                continue
            }
            sb.append(line)
            included++
        }

        val finalText = sb.toString().trimEnd()
        return BriefPackResult(
            text = finalText,
            includedCount = included,
            excludedCount = excluded,
            estimatedTokens = estimateTokens(finalText)
        )
    }
}

object VaultPrivacyGuard {
    const val SELF_PACKAGE = "com.jarvis.os"
    val PROTECTED_SCREENS: Set<String> = setOf("VAULT", "WORK_VAULT", "PERSONAL_VAULT")

    @Volatile
    var isVaultScreenActive: Boolean = false

    fun isCaptureAllowed(packageName: String?, activeScreen: String?): Boolean {
        if (packageName == SELF_PACKAGE && activeScreen != null && activeScreen.uppercase(Locale.ROOT) in PROTECTED_SCREENS) {
            return false
        }
        return true
    }
}
