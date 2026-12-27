package com.jarvis.os.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Minimal plan-scoped Responses API adapter. Only invoke with an access token
 * from a verified ChatGPT connection that granted both required scopes.
 * Never log the bearer token or request/response content.
 */
class ChatGptResponsesClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(60, TimeUnit.SECONDS).build()
) {
    suspend fun respond(
        accessToken: String,
        grantedScopes: Set<String>,
        model: String,
        prompt: String
    ): String = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank())
        require("chatgpt.tokens.use.direct" in grantedScopes &&
            "resource.invoke" in grantedScopes) { "ChatGPT plan permission missing" }
        require(model.isNotBlank() && prompt.isNotBlank())
        val body = JSONObject()
            .put("model", model)
            .put("input", prompt)
            .put("store", false)
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("https://api.openai.com/v1/responses")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("ChatGPT inference failed (HTTP ${response.code})")
            }
            val json = JSONObject(response.body?.string()
                ?: throw IOException("Empty ChatGPT inference response"))
            val output = json.optJSONArray("output") ?: JSONArray()
            val text = StringBuilder()
            for (i in 0 until output.length()) {
                val item = output.optJSONObject(i) ?: continue
                val contents = item.optJSONArray("content") ?: continue
                for (j in 0 until contents.length()) {
                    val part = contents.optJSONObject(j) ?: continue
                    if (part.optString("type") == "output_text") {
                        if (text.isNotEmpty()) text.append("\n")
                        text.append(part.optString("text"))
                    }
                }
            }
            if (text.isEmpty()) throw IOException("No text output from ChatGPT")
            text.toString()
        }
    }
}
