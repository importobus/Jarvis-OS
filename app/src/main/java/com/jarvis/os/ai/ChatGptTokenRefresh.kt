package com.jarvis.os.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Refresh tokens are read only from Keystore-protected storage and never logged.
 * A failed refresh leaves the session disconnected rather than using an expired token.
 */
class ChatGptTokenRefresh(
    private val store: ChatGptSecureStore,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
) {
    private val lock = Any()

    suspend fun validProfile(): ChatGptSecureStore.Profile? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val existing = store.load() ?: return@synchronized null
            if (existing.expiresAtMs > System.currentTimeMillis() + 60_000L) {
                return@synchronized existing
            }
            val refresh = existing.refreshToken ?: run {
                store.clear()
                return@synchronized null
            }
            val body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refresh)
                .add("client_id", existing.clientId)
                .add("resource", "https://api.openai.com/v1")
                .build()
            val request = Request.Builder()
                .url("https://auth.openai.com/api/accounts/oauth/token")
                .post(body).build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Token refresh failed: HTTP ${response.code}")
                    val obj = JSONObject(response.body?.string() ?: throw IOException("Empty refresh response"))
                    val access = obj.optString("access_token").takeIf { it.isNotBlank() }
                        ?: throw IOException("Missing refreshed access token")
                    // Never silently restore old permissions when the server omits
                    // the refreshed scope claim: fail closed for plan inference.
                    val scopes = obj.optString("scope").takeIf { it.isNotBlank() }
                        ?.split(' ')?.filter { it.isNotBlank() }?.toSet()
                        ?: emptySet()
                    val renewed = existing.copy(
                        accessToken = access,
                        refreshToken = obj.optString("refresh_token").takeIf { it.isNotBlank() } ?: refresh,
                        expiresAtMs = System.currentTimeMillis() +
                            obj.optLong("expires_in", 0).coerceAtLeast(0L) * 1000L,
                        scopes = scopes
                    )
                    if (renewed.expiresAtMs <= System.currentTimeMillis()) {
                        throw IOException("Invalid refreshed expiry")
                    }
                    store.save(renewed)
                    renewed
                }
            } catch (_: Exception) {
                store.clear()
                null
            }
        }
    }
}
