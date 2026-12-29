package com.jarvis.os

import java.util.Locale

// ─────────────────────────────────────────────────────────────────────────────
// 1. HEALTH SEVERITY POLICY (Fixes false-green UI at 5% / 3.33V / 43.5°C)
// ─────────────────────────────────────────────────────────────────────────────

enum class HealthSeverity {
    HEALTHY,
    WARNING,
    CRITICAL
}

data class HealthEvaluation(
    val severity: HealthSeverity,
    val dotEmoji: String,
    val accentColorHex: String,
    val headlineAr: String,
    val reasonTag: String
)

object HealthSeverityPolicy {
    const val HEX_HEALTHY = "#22C55E"
    const val HEX_WARNING = "#F59E0B"
    const val HEX_CRITICAL = "#EF4444"

    const val TEMP_WARN_C = 42.0f
    const val TEMP_CRITICAL_C = 46.0f
    const val BATTERY_CRITICAL_PCT = 15
    const val VOLT_VALID_MIN_MV = 2500
    const val VOLT_VALID_MAX_MV = 4600
    const val VOLT_CRITICAL_MAX_MV = 3550

    fun evaluate(
        tempC: Float,
        batteryPct: Int,
        voltageMv: Int,
        charging: Boolean,
        hardStop: Boolean = false,
        batteryOptExempt: Boolean = true,
        healthOk: Boolean = true
    ): HealthEvaluation {
        val validVolt = voltageMv in VOLT_VALID_MIN_MV..VOLT_VALID_MAX_MV
        val isVoltCritical = validVolt && voltageMv <= VOLT_CRITICAL_MAX_MV && !charging
        val isBatCritical = !charging && batteryPct in 1..BATTERY_CRITICAL_PCT
        val isThermalCritical = hardStop || tempC >= TEMP_CRITICAL_C
        val isThermalWarn = tempC >= TEMP_WARN_C

        val tempStr = String.format(Locale.US, "%.1f°C", tempC)
        val voltStr = if (validVolt) String.format(Locale.US, "%.2fV", voltageMv / 1000f) else ""

        return when {
            isThermalCritical -> HealthEvaluation(
                severity = HealthSeverity.CRITICAL,
                dotEmoji = "🔴",
                accentColorHex = HEX_CRITICAL,
                headlineAr = "🔥 خطر حراري مرتفع ($tempStr) — تم تفعيل الحماية",
                reasonTag = "THERMAL_CRITICAL"
            )
            isVoltCritical && isBatCritical -> HealthEvaluation(
                severity = HealthSeverity.CRITICAL,
                dotEmoji = "🔴",
                accentColorHex = HEX_CRITICAL,
                headlineAr = "🪫 بطارية حرجة ($batteryPct% • $voltStr • $tempStr)",
                reasonTag = "BATTERY_AND_VOLTAGE_CRITICAL"
            )
            isVoltCritical -> HealthEvaluation(
                severity = HealthSeverity.CRITICAL,
                dotEmoji = "🔴",
                accentColorHex = HEX_CRITICAL,
                headlineAr = "⚡ هبوط جهد حرج ($voltStr) — أوصل الشاحن فوراً",
                reasonTag = "VOLTAGE_CRITICAL"
            )
            isBatCritical -> HealthEvaluation(
                severity = HealthSeverity.CRITICAL,
                dotEmoji = "🔴",
                accentColorHex = HEX_CRITICAL,
                headlineAr = "🪫 البطارية حرجة ($batteryPct%) — وضع التوفير النشط",
                reasonTag = "BATTERY_CRITICAL"
            )
            isThermalWarn -> HealthEvaluation(
                severity = HealthSeverity.WARNING,
                dotEmoji = "🟠",
                accentColorHex = HEX_WARNING,
                headlineAr = "🌡️ حرارة مرتفعة ($tempStr) — تقليل العبء نشط",
                reasonTag = "THERMAL_WARNING"
            )
            !healthOk -> HealthEvaluation(
                severity = HealthSeverity.WARNING,
                dotEmoji = "🟠",
                accentColorHex = HEX_WARNING,
                headlineAr = "⚠️ حماية العتاد نشطة — فحص الجهاز",
                reasonTag = "HEALTH_GUARD_WARNING"
            )
            !batteryOptExempt -> HealthEvaluation(
                severity = HealthSeverity.WARNING,
                dotEmoji = "🟠",
                accentColorHex = HEX_WARNING,
                headlineAr = "⚡ استثناء البطارية غير مفعّل — اضغط لتفعيله",
                reasonTag = "BATTERY_OPT_NOT_EXEMPT"
            )
            else -> HealthEvaluation(
                severity = HealthSeverity.HEALTHY,
                dotEmoji = "🟢",
                accentColorHex = HEX_HEALTHY,
                headlineAr = "✅ كل الأنظمة مستقرة (0% عبء غير لازم)",
                reasonTag = "HEALTHY"
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 2. CHAT BUBBLE DEDUPLICATION POLICY (Prevents duplicate assistant replies)
// ─────────────────────────────────────────────────────────────────────────────

data class ChatBubbleEntry(
    val text: String,
    val isUser: Boolean,
    val timestampMs: Long
)

class ChatBubbleDedupPolicy(
    private val windowMs: Long = 3_000L,
    private val maxVisible: Int = 4
) {
    private val entries = ArrayDeque<ChatBubbleEntry>()
    private var lastNormText: String? = null
    private var lastIsUser: Boolean? = null
    private var lastTimestampMs: Long = Long.MIN_VALUE

    private fun normalize(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")

    fun shouldAccept(rawText: String, isUser: Boolean, nowMs: Long): Boolean {
        val norm = normalize(rawText)
        if (norm.isEmpty()) return false
        val sameRole = lastIsUser == isUser
        val sameText = lastNormText == norm
        val withinWindow = lastTimestampMs != Long.MIN_VALUE && (nowMs - lastTimestampMs) in 0L..windowMs
        if (sameRole && sameText && withinWindow) {
            return false
        }
        return true
    }

    fun acceptAndRecord(rawText: String, isUser: Boolean, nowMs: Long): Boolean {
        if (!shouldAccept(rawText, isUser, nowMs)) return false
        val norm = normalize(rawText)
        lastNormText = norm
        lastIsUser = isUser
        lastTimestampMs = nowMs
        while (entries.size >= maxVisible) {
            entries.removeFirst()
        }
        entries.addLast(ChatBubbleEntry(norm, isUser, nowMs))
        return true
    }

    fun snapshot(): List<ChatBubbleEntry> = entries.toList()

    fun clear() {
        entries.clear()
        lastNormText = null
        lastIsUser = null
        lastTimestampMs = Long.MIN_VALUE
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 3. BACK NAVIGATION STATE MACHINE (Android 15 Predictive Back + CP07)
// ─────────────────────────────────────────────────────────────────────────────

enum class BackNavAction {
    CLOSE_CP07,
    GO_HOME,
    EXIT
}

object BackNavStateMachine {
    fun resolve(
        cp07Open: Boolean,
        currentTabIndex: Int,
        homeTabIndex: Int = 0
    ): BackNavAction {
        if (cp07Open) return BackNavAction.CLOSE_CP07
        val safeTab = currentTabIndex.coerceIn(0, 3)
        return if (safeTab != homeTabIndex) BackNavAction.GO_HOME else BackNavAction.EXIT
    }
}
