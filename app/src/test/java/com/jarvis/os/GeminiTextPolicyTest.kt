package com.jarvis.os

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JUnit 4 contract tests for the pure text-Gemini policy helpers. */
class GeminiTextPolicyTest {
    @Test
    fun phoneRedactionHappensBeforeRequestBodyConstruction() {
        val rawPhone = "00967771234567"
        val redacted = GeminiTextPolicy.redactPhoneNumbers("اتصل على $rawPhone", enabled = true)
        val body = GeminiTextPolicy.buildTextRequestBody(
            prompt = redacted,
            systemInstruction = JSONObject().put("parts", JSONArray())
        )

        assertFalse(body.toString().contains(rawPhone))
        assertTrue(body.toString().contains("[PHONE]"))
        assertEquals("user", body.getJSONArray("contents").getJSONObject(0).getString("role"))
    }

    @Test
    fun dailyQuotaBlocksAtTheExactLimit() {
        assertFalse(GeminiTextPolicy.isDailyQuotaExhausted(used = 99, limit = 100))
        assertTrue(GeminiTextPolicy.isDailyQuotaExhausted(used = 100, limit = 100))
        assertTrue(GeminiTextPolicy.isDailyQuotaExhausted(used = 101, limit = 100))
    }

    @Test
    fun responseParserExtractsTextFunctionCallsAndUsage() {
        val raw = JSONObject()
            .put(
                "candidates",
                JSONArray().put(
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", "مرحبًا"))
                                .put(JSONObject().put("thought", true).put("text", "محذوف"))
                                .put(JSONObject().put("functionCall", JSONObject().put("name", "device_status")))
                        )
                    )
                )
            )
            .put("usageMetadata", JSONObject().put("totalTokenCount", 42))
            .toString()

        val parsed = GeminiTextPolicy.parseResponse(raw)
        assertEquals("مرحبًا", parsed.text)
        assertEquals(1, parsed.functionCalls.size)
        assertEquals("device_status", parsed.functionCalls[0].getString("name"))
        assertEquals(42, parsed.usageTokens)
    }

    @Test
    fun knownLocalCommandResolvesBeforeModelCall() {
        var cloudCalls = 0
        val result = CommandDispatch.localFirst(
            local = { "CommandGrammar response" },
            cloud = {
                cloudCalls++
                "model response"
            }
        )

        assertEquals("CommandGrammar response", result)
        assertEquals(0, cloudCalls)
    }

    @Test
    fun historyBudgetRetainsOnlyCompleteRecentTurnsAndHonorsTtl() {
        val history = (1..6).map { index ->
            "مستخدم-$index-" + "u".repeat(300) to "مساعد-$index-" + "a".repeat(300)
        }
        val budgeted = GeminiTextPolicy.budgetHistory(history)

        assertTrue(budgeted.size <= GeminiTextPolicy.MAX_HISTORY_TURNS)
        assertEquals(history.last(), budgeted.last())
        assertTrue(budgeted.sumOf { it.first.length + it.second.length } <= GeminiTextPolicy.MAX_HISTORY_CHARS)
        assertFalse(GeminiTextPolicy.historyExpired(lastUpdateMs = 1_000L, nowMs = 1_000L + GeminiTextPolicy.HISTORY_TTL_MS))
        assertTrue(GeminiTextPolicy.historyExpired(lastUpdateMs = 1_000L, nowMs = 1_001L + GeminiTextPolicy.HISTORY_TTL_MS))
    }
}
