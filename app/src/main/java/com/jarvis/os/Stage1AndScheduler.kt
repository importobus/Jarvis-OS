package com.jarvis.os

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.ceil

// ---- Contact Sheet Planner (Token Optimization) ----

data class ContactSheetCell(
    val imageIndex: Int,
    val row: Int,
    val col: Int,
    val xPx: Int,
    val yPx: Int,
    val sizePx: Int
)

data class ContactSheetSpec(
    val sheetIndex: Int,
    val cols: Int,
    val rows: Int,
    val widthPx: Int,
    val heightPx: Int,
    val cells: List<ContactSheetCell>
)

data class ContactSheetSavings(
    val imageCount: Int,
    val sheetCount: Int,
    val rawTokens: Int,
    val contactSheetTokens: Int,
    val savedTokens: Int,
    val savingsPercent: Double
)

object ContactSheetPlanner {
    const val GRID_COLS = 3
    const val GRID_ROWS = 3
    const val CELLS_PER_SHEET = GRID_COLS * GRID_ROWS
    const val CELL_SIZE_PX = 768
    const val DEFAULT_TOKENS_PER_IMAGE = 258

    fun planSheets(imageCount: Int): List<ContactSheetSpec> {
        if (imageCount <= 0) return emptyList()
        val sheetCount = ceil(imageCount.toDouble() / CELLS_PER_SHEET).toInt()
        val specs = ArrayList<ContactSheetSpec>(sheetCount)
        for (s in 0 until sheetCount) {
            val start = s * CELLS_PER_SHEET
            val end = minOf(start + CELLS_PER_SHEET, imageCount)
            val cells = ArrayList<ContactSheetCell>(end - start)
            for (idx in start until end) {
                val local = idx - start
                val row = local / GRID_COLS
                val col = local % GRID_COLS
                cells.add(
                    ContactSheetCell(
                        imageIndex = idx,
                        row = row,
                        col = col,
                        xPx = col * CELL_SIZE_PX,
                        yPx = row * CELL_SIZE_PX,
                        sizePx = CELL_SIZE_PX
                    )
                )
            }
            specs.add(
                ContactSheetSpec(
                    sheetIndex = s,
                    cols = GRID_COLS,
                    rows = GRID_ROWS,
                    widthPx = GRID_COLS * CELL_SIZE_PX,
                    heightPx = GRID_ROWS * CELL_SIZE_PX,
                    cells = cells
                )
            )
        }
        return specs
    }

    fun estimateSavings(
        imageCount: Int,
        tokensPerImage: Int = DEFAULT_TOKENS_PER_IMAGE
    ): ContactSheetSavings {
        if (imageCount <= 0 || tokensPerImage <= 0) {
            return ContactSheetSavings(0, 0, 0, 0, 0, 0.0)
        }
        val sheetCount = ceil(imageCount.toDouble() / CELLS_PER_SHEET).toInt()
        val rawTokens = imageCount * tokensPerImage
        val sheetTokens = sheetCount * tokensPerImage
        val saved = (rawTokens - sheetTokens).coerceAtLeast(0)
        val pct = if (rawTokens > 0) (saved * 100.0) / rawTokens else 0.0
        return ContactSheetSavings(
            imageCount = imageCount,
            sheetCount = sheetCount,
            rawTokens = rawTokens,
            contactSheetTokens = sheetTokens,
            savedTokens = saved,
            savingsPercent = pct
        )
    }
}

// ---- Stage 1 Zero-Token Template Matcher ----

data class Stage1Template(
    val id: String,
    val intent: String,
    val patterns: List<String>
)

data class Stage1MatchResult(
    val matched: Boolean,
    val templateId: String? = null,
    val intent: String? = null,
    val confidence: Double = 0.0,
    val escalatedToCloud: Boolean = true
)

data class RoutingStatsSnapshot(
    val totalQueries: Int,
    val stage1Hits: Int,
    val cloudEscalations: Int,
    val stage1HitRatePercent: Double
)

class Stage1TemplateMatcher(
    private val templates: List<Stage1Template>,
    private val confidenceThreshold: Double = 0.85
) {
    private var totalQueries = 0
    private var stage1Hits = 0
    private var cloudEscalations = 0

    @Synchronized
    fun match(rawInput: String): Stage1MatchResult {
        totalQueries++
        val normInput = WorkVaultNormalizer.normalize(rawInput)
        if (normInput.isEmpty()) {
            cloudEscalations++
            return Stage1MatchResult(matched = false, confidence = 0.0, escalatedToCloud = true)
        }

        var bestTemplate: Stage1Template? = null
        var bestScore = 0.0
        val inputTokens = normInput.split(" ").filter { it.isNotEmpty() }.toSet()

        for (tpl in templates) {
            for (pat in tpl.patterns) {
                val normPat = WorkVaultNormalizer.normalize(pat)
                if (normPat.isEmpty()) continue
                val score = when {
                    normInput == normPat -> 1.0
                    normInput.startsWith(normPat) || normInput.contains(normPat) -> 0.90
                    else -> {
                        val patTokens = normPat.split(" ").filter { it.isNotEmpty() }.toSet()
                        if (patTokens.isEmpty()) 0.0 else {
                            val overlap = inputTokens.intersect(patTokens).size.toDouble()
                            overlap / patTokens.size.toDouble()
                        }
                    }
                }
                if (score > bestScore) {
                    bestScore = score
                    bestTemplate = tpl
                }
            }
        }

        return if (bestTemplate != null && bestScore >= confidenceThreshold) {
            stage1Hits++
            Stage1MatchResult(
                matched = true,
                templateId = bestTemplate.id,
                intent = bestTemplate.intent,
                confidence = bestScore,
                escalatedToCloud = false
            )
        } else {
            cloudEscalations++
            Stage1MatchResult(
                matched = false,
                templateId = bestTemplate?.id,
                intent = bestTemplate?.intent,
                confidence = bestScore,
                escalatedToCloud = true
            )
        }
    }

    @Synchronized
    fun stats(): RoutingStatsSnapshot {
        val rate = if (totalQueries == 0) 0.0 else (stage1Hits * 100.0) / totalQueries
        return RoutingStatsSnapshot(
            totalQueries = totalQueries,
            stage1Hits = stage1Hits,
            cloudEscalations = cloudEscalations,
            stage1HitRatePercent = rate
        )
    }
}

// ---- Campaign Scheduler Logic ----

enum class DeferralAction { DEFER, DROP_MAX_RETRIES }

data class DeferralDecision(
    val action: DeferralAction,
    val nextRetryCount: Int,
    val nextTriggerMs: Long?
)

object CampaignSchedulerLogic {
    const val CAMPAIGN_REQ_CODE_BASE = 200_000
    const val CAMPAIGN_REQ_CODE_MOD = 50_000L
    const val DEFERRAL_DELAY_MS = 5L * 60L * 1_000L
    const val MAX_DEFERRAL_RETRIES = 3
    const val BOOT_FIRST_OVERDUE_DELAY_MS = 30_000L
    const val BOOT_OVERDUE_STEP_MS = 90_000L

    private val timeRegex = Regex("(?:الساعة\\s*)?(\\d{1,2})(?::(\\d{2}))?")

    fun campaignRequestCode(taskId: Long): Int {
        val offset = ((taskId % CAMPAIGN_REQ_CODE_MOD) + CAMPAIGN_REQ_CODE_MOD) % CAMPAIGN_REQ_CODE_MOD
        return CAMPAIGN_REQ_CODE_BASE + offset.toInt()
    }

    fun parseArabicAbsoluteTime(
        raw: String,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        val norm = WorkVaultNormalizer.normalize(raw)
        val m = timeRegex.find(norm) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null

        val isPm = norm.contains("مساء") || norm.contains("م") && norm.contains("العصر") ||
            norm.contains("بالليل") || norm.contains("ليلا") || norm.contains("ظهر") ||
            norm.contains("عصر") || norm.contains("pm")
        val isAm = norm.contains("صباح") || norm.contains("فجر") || norm.contains("am")

        if (isPm && hour in 1..11) hour += 12
        if (isAm && hour == 12) hour = 0

        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }

        if (norm.contains("غدا") || norm.contains("بكره") || norm.contains("بكرا")) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
        } else if (cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_MONTH, 1)
        }
        return cal.timeInMillis
    }

    fun evaluateDeferral(currentRetryCount: Int, nowMs: Long): DeferralDecision {
        return if (currentRetryCount >= MAX_DEFERRAL_RETRIES) {
            DeferralDecision(
                action = DeferralAction.DROP_MAX_RETRIES,
                nextRetryCount = currentRetryCount,
                nextTriggerMs = null
            )
        } else {
            DeferralDecision(
                action = DeferralAction.DEFER,
                nextRetryCount = currentRetryCount + 1,
                nextTriggerMs = nowMs + DEFERRAL_DELAY_MS
            )
        }
    }

    fun staggerOverdueTasks(taskIds: List<Long>, bootNowMs: Long): List<Pair<Long, Long>> {
        return taskIds.mapIndexed { idx, id ->
            id to (bootNowMs + BOOT_FIRST_OVERDUE_DELAY_MS + idx.toLong() * BOOT_OVERDUE_STEP_MS)
        }
    }
}
