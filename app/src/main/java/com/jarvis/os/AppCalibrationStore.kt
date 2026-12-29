package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/**
 * A calibrated UI target or red-circle restricted zone stored per app package.
 * Pure-JVM friendly: Android Context is only required for SharedPreferences persistence.
 */
data class CalibratedTarget(
    val id: String,
    val packageName: String,
    val intentName: String,
    val intentNorm: String,
    val labelAr: String,
    val viewId: String = "",
    val contentDesc: String = "",
    val text: String = "",
    val boundsPct: List<Int> = emptyList(),
    val preferGestureTap: Boolean = true,
    val isRestrictedZone: Boolean = false,
    val avoidViewIds: List<String> = emptyList(),
    val createdAtMs: Long = 0L
)

data class CalibrationMatchResult(
    val found: Boolean,
    val target: CalibratedTarget? = null
)

data class RestrictedCheckResult(
    val restricted: Boolean,
    val reasonAr: String = "",
    val matchedRule: CalibratedTarget? = null
)

/**
 * Configuration for the native JARVIS Dynamic Island pill.
 */
data class DynamicIslandConfig(
    val enabled: Boolean = true,
    val offsetXPx: Int = 0,
    val offsetYPx: Int = 0,
    val compactWidthDp: Int = 128,
    val expandedHeightDp: Int = 112
)

/**
 * Computed screen-space geometry for the Dynamic Island pill.
 */
data class PillGeometry(
    val xPx: Int,
    val yPx: Int,
    val widthPx: Int,
    val heightPx: Int,
    val isExpanded: Boolean
)

/**
 * Pure-JVM geometry calculator for aligning the Dynamic Island around the display cutout
 * in compact mode, and dropping it cleanly below the status bar in expanded mode so touches
 * remain 100% responsive on Android 15.
 */
object DynamicIslandGeometry {
    private const val COMPACT_HEIGHT_DP = 32
    private const val EXPANDED_GAP_BELOW_BAR_DP = 4
    private const val EXPANDED_HORIZONTAL_MARGIN_DP = 12

    fun computePillRect(
        screenWidthPx: Int,
        cutoutCenterXPx: Int,
        cutoutTopPx: Int,
        cutoutBottomPx: Int,
        statusBarHeightPx: Int,
        density: Float,
        expanded: Boolean,
        config: DynamicIslandConfig = DynamicIslandConfig()
    ): PillGeometry {
        val safeDensity = if (density > 0f) density else 1f
        val safeScreenW = screenWidthPx.coerceAtLeast(1)

        if (!expanded) {
            val widthPx = (config.compactWidthDp.coerceAtLeast(64) * safeDensity).roundToInt()
                .coerceAtMost(safeScreenW)
            val cutoutH = (cutoutBottomPx - cutoutTopPx).coerceAtLeast(0)
            val baseHeightPx = (COMPACT_HEIGHT_DP * safeDensity).roundToInt()
            val heightPx = maxOf(baseHeightPx, cutoutH)
            val centerX = cutoutCenterXPx + config.offsetXPx
            val rawX = centerX - (widthPx / 2)
            val xPx = rawX.coerceIn(0, (safeScreenW - widthPx).coerceAtLeast(0))
            val yPx = (cutoutTopPx + config.offsetYPx).coerceAtLeast(0)
            return PillGeometry(
                xPx = xPx,
                yPx = yPx,
                widthPx = widthPx,
                heightPx = heightPx,
                isExpanded = false
            )
        }

        val hMargin = (EXPANDED_HORIZONTAL_MARGIN_DP * safeDensity).roundToInt()
        val widthPx = (safeScreenW - (hMargin * 2)).coerceAtLeast(120)
        val heightPx = (config.expandedHeightDp.coerceAtLeast(72) * safeDensity).roundToInt()
        val xPx = ((safeScreenW - widthPx) / 2).coerceAtLeast(0)
        val topAnchor = maxOf(statusBarHeightPx, cutoutBottomPx)
        val yPx = topAnchor + (EXPANDED_GAP_BELOW_BAR_DP * safeDensity).roundToInt()
        return PillGeometry(
            xPx = xPx,
            yPx = yPx,
            widthPx = widthPx,
            heightPx = heightPx,
            isExpanded = true
        )
    }
}

/**
 * Pure-JVM testable store for:
 * - Projector-style tap calibrated targets (`DEFINE` mode)
 * - Red-circle restricted approval zones (`RESTRICT` mode)
 * - Conversational self-correction rules (e.g. avoid `contact_photo`, prefer row name)
 * - Dynamic Island calibration offsets (persisted in SharedPreferences `jarvis_visual_calibrations_v1`)
 */
object AppCalibrationStore {
    const val PREFS_NAME = "jarvis_visual_calibrations_v1"
    private const val KEY_TARGETS_JSON = "targets_json"
    private const val KEY_ISLAND_OFFSET_X = "island_offset_x_px"
    private const val KEY_ISLAND_OFFSET_Y = "island_offset_y_px"

    private const val WHATSAPP_PKG = "com.whatsapp"
    private const val WHATSAPP_BUSINESS_PKG = "com.whatsapp.w4b"

    private val targets = CopyOnWriteArrayList<CalibratedTarget>()
    @Volatile private var initialized = false

    private val PHOTO_INTENT_KEYWORDS = listOf("صورة", "صوره", "افاتار", "بروفايل", "photo", "avatar", "picture", "image")

    // --- Pure-JVM in-memory API ---

    fun putInMemory(target: CalibratedTarget) {
        val normalized = if (target.intentNorm.isBlank()) {
            normalizeText(target.intentName.ifBlank { target.labelAr })
        } else {
            normalizeText(target.intentNorm)
        }
        val stored = target.copy(intentNorm = normalized)
        targets.removeAll { it.id == stored.id }
        targets.add(stored)
    }

    fun clearInMemory() {
        targets.clear()
        initialized = false
    }

    fun listForPackage(pkg: String): List<CalibratedTarget> {
        val cleanPkg = pkg.trim()
        if (cleanPkg.isEmpty()) return emptyList()
        return targets.filter { it.packageName.equals(cleanPkg, ignoreCase = true) }
    }

    fun listAll(): List<CalibratedTarget> = targets.toList()

    // --- Android SharedPreferences persistence ---

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_TARGETS_JSON, null)
            targets.clear()
            if (!raw.isNullOrBlank()) {
                targets.addAll(parseTargetsJson(raw))
            }
            initialized = true
        }
    }

    fun save(context: Context, target: CalibratedTarget) {
        init(context)
        putInMemory(target)
        persist(context)
    }

    fun delete(context: Context, id: String) {
        init(context)
        targets.removeAll { it.id == id }
        persist(context)
    }

    fun saveIslandOffsets(context: Context, offsetXPx: Int, offsetYPx: Int) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(KEY_ISLAND_OFFSET_X, offsetXPx)
            .putInt(KEY_ISLAND_OFFSET_Y, offsetYPx)
            .apply()
    }

    fun loadIslandOffsets(context: Context): Pair<Int, Int> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_ISLAND_OFFSET_X, 0) to prefs.getInt(KEY_ISLAND_OFFSET_Y, 0)
    }

    private fun persist(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_TARGETS_JSON, serializeTargetsJson(targets)).apply()
    }

    // --- Matching & Safety Logic ---

    fun findCalibratedTarget(packageName: String, rawIntent: String): CalibrationMatchResult {
        val normQuery = normalizeText(rawIntent)
        if (packageName.isBlank() || normQuery.isEmpty()) {
            return CalibrationMatchResult(found = false, target = null)
        }
        val candidates = targets
            .filter { !it.isRestrictedZone && it.packageName.equals(packageName.trim(), ignoreCase = true) }
            .sortedByDescending { it.createdAtMs }

        // Exact match on intentNorm or normalized labelAr/intentName
        val exact = candidates.firstOrNull { t ->
            t.intentNorm == normQuery ||
                normalizeText(t.intentName) == normQuery ||
                normalizeText(t.labelAr) == normQuery
        }
        if (exact != null) return CalibrationMatchResult(found = true, target = exact)

        // Substring / token overlap match
        val partial = candidates.firstOrNull { t ->
            val fields = listOf(t.intentNorm, normalizeText(t.intentName), normalizeText(t.labelAr))
                .filter { it.isNotEmpty() }
            fields.any { f -> normQuery.contains(f) || f.contains(normQuery) }
        }
        return if (partial != null) {
            CalibrationMatchResult(found = true, target = partial)
        } else {
            CalibrationMatchResult(found = false, target = null)
        }
    }

    fun isRestrictedElement(
        packageName: String,
        viewId: String,
        contentDesc: String,
        text: String,
        cxPct: Int = -1,
        cyPct: Int = -1
    ): RestrictedCheckResult {
        if (packageName.isBlank()) return RestrictedCheckResult(restricted = false)
        val rules = targets.filter {
            it.isRestrictedZone && it.packageName.equals(packageName.trim(), ignoreCase = true)
        }
        if (rules.isEmpty()) return RestrictedCheckResult(restricted = false)

        val normViewId = viewId.trim().lowercase(Locale.ROOT)
        val viewIdSuffix = viewIdSuffixOf(normViewId)
        val normDesc = normalizeText(contentDesc)
        val normText = normalizeText(text)

        for (rule in rules) {
            val label = rule.labelAr.ifBlank { rule.intentName }.ifBlank { "منطقة محظورة" }

            // 1. Match by viewId (full or resource-id suffix)
            val ruleVid = rule.viewId.trim().lowercase(Locale.ROOT)
            if (ruleVid.isNotEmpty() && normViewId.isNotEmpty()) {
                val ruleSuffix = viewIdSuffixOf(ruleVid)
                if (normViewId == ruleVid ||
                    (ruleSuffix.isNotEmpty() && (viewIdSuffix == ruleSuffix || normViewId.endsWith(":id/$ruleSuffix") || normViewId.contains(ruleSuffix)))
                ) {
                    return RestrictedCheckResult(
                        restricted = true,
                        reasonAr = "العنصر محظور بناءً على معرّف الواجهة ($label).",
                        matchedRule = rule
                    )
                }
            }

            // 2. Match by normalized contentDesc or text
            val ruleDesc = normalizeText(rule.contentDesc)
            val ruleText = normalizeText(rule.text)
            if (ruleDesc.isNotEmpty() && (normDesc == ruleDesc || normText == ruleDesc || (normDesc.isNotEmpty() && normDesc.contains(ruleDesc)))) {
                return RestrictedCheckResult(
                    restricted = true,
                    reasonAr = "العنصر محظور بناءً على الوصف ($label).",
                    matchedRule = rule
                )
            }
            if (ruleText.isNotEmpty() && (normText == ruleText || normDesc == ruleText || (normText.isNotEmpty() && normText.contains(ruleText)))) {
                return RestrictedCheckResult(
                    restricted = true,
                    reasonAr = "العنصر محظور بناءً على النص ($label).",
                    matchedRule = rule
                )
            }

            // 3. Match by falling inside boundsPct [left, top, right, bottom]
            if (cxPct in 0..100 && cyPct in 0..100 && rule.boundsPct.size == 4) {
                val l = rule.boundsPct[0]
                val t = rule.boundsPct[1]
                val r = rule.boundsPct[2]
                val b = rule.boundsPct[3]
                if (cxPct in l..r && cyPct in t..b) {
                    return RestrictedCheckResult(
                        restricted = true,
                        reasonAr = "النقطة تقع داخل منطقة محظورة ($label).",
                        matchedRule = rule
                    )
                }
            }
        }

        return RestrictedCheckResult(restricted = false)
    }

    fun recordCorrectionRule(
        context: Context?,
        packageName: String,
        intentName: String,
        wrongTarget: String,
        correctTarget: String,
        ruleNote: String
    ): CalibratedTarget {
        if (context != null) init(context)
        val cleanWrong = wrongTarget.trim()
        val cleanCorrect = correctTarget.trim()
        val existingMatch = targets.firstOrNull {
            !it.isRestrictedZone &&
                it.packageName.equals(packageName.trim(), ignoreCase = true) &&
                it.intentNorm == normalizeText(intentName)
        }
        val mergedAvoid = buildList<String> {
            if (existingMatch != null) addAll(existingMatch.avoidViewIds)
            if (cleanWrong.isNotEmpty() && none { it.equals(cleanWrong, ignoreCase = true) }) {
                add(cleanWrong)
            }
        }
        val rule = CalibratedTarget(
            id = existingMatch?.id ?: "corr_${UUID.randomUUID().toString().take(8)}",
            packageName = packageName.trim(),
            intentName = intentName.trim(),
            intentNorm = normalizeText(intentName),
            labelAr = ruleNote.trim().ifBlank { intentName.trim() },
            viewId = cleanCorrect.ifBlank { existingMatch?.viewId ?: "" },
            contentDesc = existingMatch?.contentDesc ?: "",
            text = existingMatch?.text ?: "",
            boundsPct = existingMatch?.boundsPct ?: emptyList(),
            preferGestureTap = true,
            isRestrictedZone = false,
            avoidViewIds = mergedAvoid,
            createdAtMs = System.currentTimeMillis()
        )
        if (context != null) {
            save(context, rule)
        } else {
            putInMemory(rule)
        }
        return rule
    }

    fun shouldAvoidViewId(packageName: String, rawIntent: String, viewId: String): Boolean {
        val normPkg = packageName.trim().lowercase(Locale.ROOT)
        val normVid = viewId.trim().lowercase(Locale.ROOT)
        val normIntent = normalizeText(rawIntent)
        if (normVid.isEmpty()) return false

        val vidSuffix = viewIdSuffixOf(normVid)

        // Built-in WhatsApp rule:
        // Avoid contact_photo when intent does NOT ask for photo/avatar; allow/prefer when it DOES.
        if (normPkg == WHATSAPP_PKG || normPkg == WHATSAPP_BUSINESS_PKG) {
            val isContactPhoto = vidSuffix.contains("contact_photo") || normVid.contains("contact_photo")
            if (isContactPhoto) {
                val wantsPhoto = PHOTO_INTENT_KEYWORDS.any { normIntent.contains(normalizeText(it)) }
                return !wantsPhoto
            }
        }

        // Learned correction rules for this package + intent
        val matchingRules = targets.filter { t ->
            !t.isRestrictedZone &&
                t.packageName.equals(packageName.trim(), ignoreCase = true) &&
                t.avoidViewIds.isNotEmpty() &&
                (t.intentNorm == normIntent ||
                    (t.intentNorm.isNotEmpty() && (normIntent.contains(t.intentNorm) || t.intentNorm.contains(normIntent))))
        }
        for (rule in matchingRules) {
            val shouldAvoid = rule.avoidViewIds.any { avoid ->
                val normAvoid = avoid.trim().lowercase(Locale.ROOT)
                val avoidSuffix = viewIdSuffixOf(normAvoid)
                normAvoid.isNotEmpty() && (
                    normVid == normAvoid ||
                        normVid.contains(avoidSuffix) ||
                        vidSuffix == avoidSuffix
                    )
            }
            if (shouldAvoid) return true
        }
        return false
    }

    // --- Normalization & JSON helpers ---

    fun normalizeText(input: String): String {
        if (input.isBlank()) return ""
        return input.trim()
            .lowercase(Locale.ROOT)
            // Strip Arabic diacritics (tashkeel) and tatweel
            .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
            // Normalize Arabic Alef variants
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ٱ', 'ا')
            // Normalize Ya / Alef Maqsura and Ta Marbuta
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            // Collapse punctuation/whitespace
            .replace(Regex("[\\s_\\-]+"), " ")
            .trim()
    }

    private fun viewIdSuffixOf(viewId: String): String {
        val idx = viewId.lastIndexOf(":id/")
        return if (idx >= 0) viewId.substring(idx + 4) else viewId
    }

    internal fun serializeTargetsJson(list: List<CalibratedTarget>): String {
        val arr = JSONArray()
        for (t in list) {
            val obj = JSONObject().apply {
                put("id", t.id)
                put("packageName", t.packageName)
                put("intentName", t.intentName)
                put("intentNorm", t.intentNorm)
                put("labelAr", t.labelAr)
                put("viewId", t.viewId)
                put("contentDesc", t.contentDesc)
                put("text", t.text)
                put("boundsPct", JSONArray(t.boundsPct))
                put("preferGestureTap", t.preferGestureTap)
                put("isRestrictedZone", t.isRestrictedZone)
                put("avoidViewIds", JSONArray(t.avoidViewIds))
                put("createdAtMs", t.createdAtMs)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    internal fun parseTargetsJson(raw: String): List<CalibratedTarget> {
        val result = mutableListOf<CalibratedTarget>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val boundsArr = obj.optJSONArray("boundsPct")
                val bounds = if (boundsArr != null) {
                    (0 until boundsArr.length()).map { boundsArr.optInt(it, 0) }
                } else emptyList()

                val avoidArr = obj.optJSONArray("avoidViewIds")
                val avoids = if (avoidArr != null) {
                    (0 until avoidArr.length()).mapNotNull { avoidArr.optString(it).takeIf { s -> s.isNotBlank() } }
                } else emptyList()

                val pkg = obj.optString("packageName").trim()
                if (pkg.isEmpty()) continue
                val intentName = obj.optString("intentName")
                result.add(
                    CalibratedTarget(
                        id = obj.optString("id").ifBlank { "cal_${UUID.randomUUID().toString().take(8)}" },
                        packageName = pkg,
                        intentName = intentName,
                        intentNorm = obj.optString("intentNorm").ifBlank { normalizeText(intentName) },
                        labelAr = obj.optString("labelAr"),
                        viewId = obj.optString("viewId"),
                        contentDesc = obj.optString("contentDesc"),
                        text = obj.optString("text"),
                        boundsPct = bounds,
                        preferGestureTap = obj.optBoolean("preferGestureTap", true),
                        isRestrictedZone = obj.optBoolean("isRestrictedZone", false),
                        avoidViewIds = avoids,
                        createdAtMs = obj.optLong("createdAtMs", 0L)
                    )
                )
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return result
    }
}
