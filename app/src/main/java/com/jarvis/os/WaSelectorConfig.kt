package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * GKD-inspired JSON-backed Accessibility Selector Engine for WhatsApp Business & OEM Share sheets.
 * Supports bilingual (Arabic + English) fallback labels and runtime JSON rule updates
 * without requiring an APK rebuild when WhatsApp updates its UI.
 */
object WaSelectorConfig {
    private const val PREFS = "jarvis_wa_selectors"
    private const val KEY_JSON = "rules_json"

    data class Rules(
        val waPackage: String = "com.whatsapp.w4b",
        val statusMentionsIds: List<String> = listOf("status_mentions"),
        val captionInputIds: List<String> = listOf("caption_input", "caption"),
        val sendBtnIds: List<String> = listOf("send", "fab", "next_btn"),
        val searchMenuIds: List<String> = listOf("menuitem_search", "search_button"),
        val searchInputIds: List<String> = listOf("search_src_text"),
        val searchCloseBtnIds: List<String> = listOf("search_close_btn", "search_clear_btn"),
        val doneBtnIds: List<String> = listOf("send", "save", "confirm", "done_btn", "fab", "next_btn", "ok", "done", "confirm_btn"),
        val doneLabels: List<String> = listOf("حفظ", "إرسال", "ارسال", "تأكيد", "تاكيد", "تم", "موافق", "التالي", "Done", "OK", "Save", "Send", "Confirm", "Next"),
        val listIds: List<String> = listOf("list"),
        val rowContainerIds: List<String> = listOf("contactpicker_row_container"),
        val rowNameIds: List<String> = listOf("contactpicker_row_name"),
        val rowPhoneTypeIds: List<String> = listOf("contactpicker_row_phone_type"),
        val rowStatusIds: List<String> = listOf("contactpicker_row_status"),
        val waTilePrefixes: List<String> = listOf("WhatsApp Bus", "واتساب للأعمال", "واتساب أعمال", "WA Business"),
        val justOnceLabels: List<String> = listOf("Just Once", "Just once", "مرة واحدة فقط", "مرة واحدة", "هذه المرة فقط"),
        val myStatusLabels: List<String> = listOf("My status", "حالتي", "الحالة", "My Status"),
        val sendLabels: List<String> = listOf("Send", "إرسال", "ارسال", "Next", "التالي"),
        val rateLimitKeywords: List<String> = listOf(
            "try again later", "too many", "spam", "temporarily banned", "rate limit",
            "حاول لاحقاً", "حاول مجدداً", "مؤقتاً", "حظر", "عدد كبير"
        )
    )

    @Volatile private var cached: Rules? = null

    fun get(context: Context): Rules {
        cached?.let { return it }
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_JSON, null)
        val parsed = if (raw.isNullOrBlank()) Rules() else parseJson(raw)
        cached = parsed
        return parsed
    }

    fun updateRulesJson(context: Context, jsonStr: String): Boolean {
        return try {
            val parsed = parseJson(jsonStr)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_JSON, jsonStr).apply()
            cached = parsed
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun resetToDefault(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_JSON).apply()
        cached = Rules()
    }

    private fun parseJson(raw: String): Rules {
        val d = Rules()
        val o = JSONObject(raw)
        fun arr(key: String, def: List<String>): List<String> {
            val a: JSONArray = o.optJSONArray(key) ?: return def
            val list = ArrayList<String>()
            for (i in 0 until a.length()) {
                val s = a.optString(i).trim()
                if (s.isNotEmpty()) list.add(s)
            }
            return if (list.isEmpty()) def else list
        }
        return Rules(
            waPackage = o.optString("waPackage", d.waPackage).ifBlank { d.waPackage },
            statusMentionsIds = arr("statusMentionsIds", d.statusMentionsIds),
            captionInputIds = arr("captionInputIds", d.captionInputIds),
            sendBtnIds = arr("sendBtnIds", d.sendBtnIds),
            searchMenuIds = arr("searchMenuIds", d.searchMenuIds),
            searchInputIds = arr("searchInputIds", d.searchInputIds),
            searchCloseBtnIds = arr("searchCloseBtnIds", d.searchCloseBtnIds),
            doneBtnIds = arr("doneBtnIds", d.doneBtnIds),
            doneLabels = arr("doneLabels", d.doneLabels),
            listIds = arr("listIds", d.listIds),
            rowContainerIds = arr("rowContainerIds", d.rowContainerIds),
            rowNameIds = arr("rowNameIds", d.rowNameIds),
            rowPhoneTypeIds = arr("rowPhoneTypeIds", d.rowPhoneTypeIds),
            rowStatusIds = arr("rowStatusIds", d.rowStatusIds),
            waTilePrefixes = arr("waTilePrefixes", d.waTilePrefixes),
            justOnceLabels = arr("justOnceLabels", d.justOnceLabels),
            myStatusLabels = arr("myStatusLabels", d.myStatusLabels),
            sendLabels = arr("sendLabels", d.sendLabels),
            rateLimitKeywords = arr("rateLimitKeywords", d.rateLimitKeywords)
        )
    }

    data class LearnedStep(
        val viewId: String,
        val text: String,
        val desc: String,
        val pkg: String
    )

    private const val LEARNED_PREFS = "jarvis_wa_learned_steps"

    val BLOCKED_SAFETY_TERMS: List<String> = listOf(
        "broadcast", "بث", "estimated", "mastercard", "ad account",
        "message pricing", "pay", "payment", "payments", "دفع", "إعلان", "اعلان", "schedule",
        "suggested audiences", "meta terms", "audience", "boost", "ترويج",
        "delete", "حذف", "block", "حظر", "report", "إبلاغ", "ابلاغ",
        "status privacy", "خصوصية الحالة", "meta ai", "always", "دائماً", "دائما"
    )

    private val BLOCKED_SAFETY_REGEXES: List<Regex> = BLOCKED_SAFETY_TERMS.map { term ->
        Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(term) + "(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
    }

    fun isBlockedSafetyText(raw: String): Boolean {
        if (raw.isBlank()) return false
        return BLOCKED_SAFETY_REGEXES.any { it.containsMatchIn(raw) } ||
            ArabicSafetyNormalizer.matchesBlockedTerms(raw, BLOCKED_SAFETY_TERMS)
    }

    fun applyVerifiedSkillJson(context: Context, profile: String, skillJson: String): Int {
        return try {
            val obj = JSONObject(skillJson)
            val pkg = obj.optString("packageName", "com.whatsapp.w4b")
            val steps = obj.optJSONArray("steps") ?: return 0
            var applied = 0
            for (i in 0 until steps.length()) {
                val st = steps.optJSONObject(i) ?: continue
                val viewId = st.optString("viewId", "").trim()
                val text = st.optString("text", "").trim()
                val desc = st.optString("contentDesc", "").trim()
                val combined = "$text $desc $viewId"
                if (isBlockedSafetyText(combined)) continue
                val key = when {
                    combined.contains("status_mentions", true) || combined.contains("@") -> "STATUS_MENTIONS"
                    combined.contains("my status", true) || combined.contains("حالتي") -> "MY_STATUS"
                    combined.contains("search", true) || combined.contains("بحث") -> "SEARCH_BAR"
                    else -> "VERIFIED_STEP_$i"
                }
                saveLearnedStep(context, profile, key, LearnedStep(viewId, text, desc, pkg))
                applied++
            }
            applied
        } catch (_: Throwable) {
            0
        }
    }

    fun saveLearnedStep(context: Context, profile: String, stepKey: String, step: LearnedStep) {
        try {
            val combined = (step.text + " " + step.desc + " " + step.viewId).lowercase()
            if (isBlockedSafetyText(combined)) return
            val obj = JSONObject()
                .put("viewId", step.viewId)
                .put("text", step.text)
                .put("desc", step.desc)
                .put("pkg", step.pkg)
                .put("savedAtMs", System.currentTimeMillis())
            context.applicationContext.getSharedPreferences(LEARNED_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("${profile.uppercase()}_$stepKey", obj.toString())
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun clearPollutedStatusStepsOnce(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(LEARNED_PREFS, Context.MODE_PRIVATE)
        if (sp.getBoolean("v141_purged_polluted_steps", false)) return
        sp.edit()
            .remove("PRIMARY_MY_STATUS")
            .remove("TWIN_MY_STATUS")
            .remove("PRIMARY_SEND_TO_NEXT")
            .remove("TWIN_SEND_TO_NEXT")
            .putBoolean("v141_purged_polluted_steps", true)
            .apply()
    }

    fun getLearnedStep(context: Context, profile: String, stepKey: String): LearnedStep? {
        return try {
            val raw = context.applicationContext.getSharedPreferences(LEARNED_PREFS, Context.MODE_PRIVATE)
                .getString("${profile.uppercase()}_$stepKey", null) ?: return null
            val obj = JSONObject(raw)
            val savedAt = obj.optLong("savedAtMs", 0L)
            if (savedAt > 0L && System.currentTimeMillis() - savedAt > 45L * 86_400_000L) {
                return null
            }
            LearnedStep(
                viewId = obj.optString("viewId", ""),
                text = obj.optString("text", ""),
                desc = obj.optString("desc", ""),
                pkg = obj.optString("pkg", "")
            )
        } catch (_: Throwable) {
            null
        }
    }
}
