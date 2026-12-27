package com.jarvis.os.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Best-effort server revocation; local credentials are cleared even if offline. */
class ChatGptRevocation(
    private val store: ChatGptSecureStore,
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
) {
    suspend fun disconnect(): Boolean = withContext(Dispatchers.IO) {
        val profile = store.load()
        try {
            if (profile == null) return@withContext true
            val token = profile.refreshToken ?: profile.accessToken
            val body = FormBody.Builder()
                .add("token", token)
                .add("token_type_hint", if (profile.refreshToken != null) "refresh_token" else "access_token")
                .add("client_id", profile.clientId)
                .build()
            val request = Request.Builder()
                .url("https://auth.openai.com/api/accounts/oauth/revoke")
                .post(body).build()
            http.newCall(request).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        } finally {
            store.clear()
        }
    }
}
