package com.jarvis.os.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Discover plan-eligible model IDs rather than assuming an arbitrary model exists. */
class ChatGptModelCatalog(
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
) {
    data class Model(val id: String, val name: String)

    suspend fun list(accessToken: String, grantedScopes: Set<String>): List<Model> =
        withContext(Dispatchers.IO) {
            require(accessToken.isNotBlank())
            require("resource.invoke" in grantedScopes &&
                "chatgpt.tokens.use.direct" in grantedScopes) { "Plan usage not authorized" }
            val request = Request.Builder()
                .url("https://api.openai.com/v1/models")
                .header("Authorization", "Bearer $accessToken")
                .get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Model discovery failed (HTTP ${response.code})")
                val obj = JSONObject(response.body?.string() ?: throw IOException("Empty model catalog"))
                val data = obj.optJSONArray("data") ?: return@use emptyList()
                (0 until data.length()).mapNotNull { index ->
                    val item = data.optJSONObject(index) ?: return@mapNotNull null
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    Model(id, item.optString("name").ifBlank { id })
                }
            }
        }
}
