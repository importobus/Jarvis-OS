package com.jarvis.os

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Immutable result of parsing one text-only Gemini response. */
data class GeminiTextResponse(
    val text: String,
    val functionCalls: List<JSONObject>,
    val usageTokens: Int
)

/**
 * Pure JVM policies shared by the Android client and its JUnit 4 tests.
 * No Android, coroutine, or serialization-framework types are used here.
 */
object GeminiTextPolicy {
    const val MAX_HISTORY_TURNS = 4
    const val MAX_HISTORY_CHARS = 2_400
    const val HISTORY_TTL_MS = 30L * 60_000L

    // International (+/00) numbers and common Yemen mobile numbers. Dates and short
    // invoice/model identifiers deliberately do not match this expression.
    private val phoneRegex = Regex(
        "(?<!\\d)(?:\\+|00)[1-9][0-9\\s\\-]{7,16}(?!\\d)|(?<!\\d)7[01378][0-9\\s\\-]{7,9}(?!\\d)"
    )

    /** Builds a GenerateContent body without performing any network or Android work. */
    fun buildRequestBody(
        contents: JSONArray,
        systemInstruction: JSONObject? = null,
        tools: JSONArray? = null,
        generationConfig: JSONObject? = null
    ): JSONObject {
        val body = JSONObject().put("contents", contents)
        if (systemInstruction != null) body.put("system_instruction", systemInstruction)
        if (tools != null) body.put("tools", tools)
        if (generationConfig != null) body.put("generationConfig", generationConfig)
        return body
    }

    /** Builds a text-only request, including budgeted complete history turns. */
    fun buildTextRequestBody(
        prompt: String,
        history: List<Pair<String, String>> = emptyList(),
        systemInstruction: JSONObject? = null,
        maxOutputTokens: Int = 320,
        jsonMode: Boolean = false
    ): JSONObject {
        val generationConfig = JSONObject()
            .put("temperature", 0.1)
            .put("maxOutputTokens", maxOutputTokens)
        if (jsonMode) generationConfig.put("responseMimeType", "application/json")
        return buildRequestBody(
            contents = buildContents(history, prompt),
            systemInstruction = systemInstruction,
            generationConfig = generationConfig
        )
    }

    /** Adds only complete user/model turns, then the current user role. */
    fun buildContents(history: List<Pair<String, String>>, prompt: String): JSONArray {
        val contents = JSONArray()
        for ((userText, assistantText) in budgetHistory(history)) {
            contents.put(roleContent("user", userText))
            contents.put(roleContent("model", assistantText))
        }
        contents.put(roleContent("user", prompt))
        return contents
    }

    private fun roleContent(role: String, text: String): JSONObject = JSONObject()
        .put("role", role)
        .put("parts", JSONArray().put(JSONObject().put("text", text)))

    /** Extracts visible text parts, excluding thoughts and function-call payloads. */
    fun parseText(parts: JSONArray): String = parseParts(parts).text

    /** Parses all visible parts and function calls from an already decoded response. */
    fun parseParts(parts: JSONArray): GeminiTextResponse {
        val calls = ArrayList<JSONObject>()
        val visible = StringBuilder()
        for (index in 0 until parts.length()) {
            val part = parts.optJSONObject(index) ?: continue
            if (part.optBoolean("thought", false)) continue
            val functionCall = part.optJSONObject("functionCall")
            if (functionCall != null) calls.add(functionCall)
            val value = part.optString("text", "")
            if (value.isNotEmpty() && value != "null") visible.append(value)
        }
        return GeminiTextResponse(visible.toString().trim(), calls, usageTokens = 0)
    }

    /** Parses candidates, all function calls, and token usage from one response. */
    fun parseResponse(rawJson: String): GeminiTextResponse {
        val root = JSONObject(rawJson)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
        val parsed = if (parts == null) GeminiTextResponse("", emptyList(), 0) else parseParts(parts)
        val usage = root.optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
        return parsed.copy(usageTokens = usage)
    }

    fun usageTokens(rawJson: String, fallbackEstimate: Int): Int = try {
        val total = JSONObject(rawJson).optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
        if (total > 0) total else fallbackEstimate
    } catch (_: Throwable) {
        fallbackEstimate
    }

    /** HTTP statuses for which trying the next configured model is safe. */
    fun isFallbackStatus(code: Int): Boolean = code == 404 || code == 429 || code == 503

    /**
     * Ordered, de-duplicated model chain. The primary model remains first so callers can
     * skip it when they only want the fallback models.
     */
    fun fallbackModels(primary: String, candidates: List<String>): List<String> =
        (listOf(primary) + candidates)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /** The limit is inclusive: usage == limit must not start another request. */
    fun isDailyQuotaExhausted(used: Long, limit: Long): Boolean = used >= limit

    fun isDailyQuotaExhausted(used: Int, limit: Int): Boolean = used >= limit

    fun normalizeArabicDigits(text: String): String {
        val result = StringBuilder(text.length)
        for (character in text) {
            result.append(
                when (character) {
                    in '٠'..'٩' -> ('0'.code + (character.code - '٠'.code)).toChar()
                    in '۰'..'۹' -> ('0'.code + (character.code - '۰'.code)).toChar()
                    else -> character
                }
            )
        }
        return result.toString()
    }

    /** Redacts phone numbers before a value can be placed in a cloud request. */
    fun redactPhoneNumbers(text: String, enabled: Boolean = true): String {
        if (!enabled) return text
        return phoneRegex.replace(normalizeArabicDigits(text), "[PHONE]")
    }

    /** Scoped variant used when the model later needs the original value restored locally. */
    fun redactPhoneNumbersScoped(
        text: String,
        enabled: Boolean,
        tokenMap: MutableMap<String, String>
    ): String {
        if (!enabled) return text
        val normalized = normalizeArabicDigits(text)
        return phoneRegex.replace(normalized) { match ->
            val raw = match.value
            val existing = tokenMap.entries.firstOrNull { it.value == raw }?.key
            if (existing != null) existing else {
                val token = "[PHONE_${tokenMap.size + 1}]"
                tokenMap[token] = raw
                token
            }
        }
    }

    fun restorePhoneNumbers(text: String, tokenMap: Map<String, String>): String {
        var restored = text
        for ((token, raw) in tokenMap) restored = restored.replace(token, raw)
        return restored
    }

    /**
     * Keeps at most four complete user/model turns and approximately 2400 characters.
     * A turn is never split: if the next complete turn does not fit, older turns are dropped.
     */
    fun budgetHistory(
        history: List<Pair<String, String>>,
        maxTurns: Int = MAX_HISTORY_TURNS,
        maxChars: Int = MAX_HISTORY_CHARS
    ): List<Pair<String, String>> {
        if (maxTurns <= 0 || maxChars <= 0 || history.isEmpty()) return emptyList()
        val selected = ArrayList<Pair<String, String>>(maxTurns)
        var characters = 0
        for (index in history.lastIndex downTo 0) {
            if (selected.size >= maxTurns) break
            val turn = history[index]
            val turnCharacters = turn.first.length + turn.second.length
            if (turnCharacters > maxChars || characters + turnCharacters > maxChars) break
            selected.add(0, turn)
            characters += turnCharacters
        }
        return selected
    }

    fun historyExpired(lastUpdateMs: Long, nowMs: Long, ttlMs: Long = HISTORY_TTL_MS): Boolean =
        lastUpdateMs > 0L && nowMs > lastUpdateMs && nowMs - lastUpdateMs > ttlMs

    /** Recognizes hard daily-quota responses without treating every 429 as daily exhaustion. */
    fun isHardDailyQuota429(rawJson: String): Boolean {
        val low = rawJson.lowercase(Locale.US)
        return low.contains("per_day") || low.contains("limit: 0") ||
            (low.contains("quota") && (low.contains("daily") || low.contains("exhausted")))
    }
}
