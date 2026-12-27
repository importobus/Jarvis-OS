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
 * OpenAI public-client authorization-code exchange.
 * Call only after [ChatGptOAuthTransaction.consumeCallback] has returned true.
 * ID tokens MUST be cryptographically validated (iss/aud/nonce/signature/exp)
 * before any returned credentials are persisted or the account is connected.
 */
class ChatGptTokenExchange(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    data class PendingTokens(
        val idToken: String,
        val accessToken: String,
        val refreshToken: String?,
        val expiresInSeconds: Long,
        val grantedScopes: Set<String>
    ) {
        val canUsePlan: Boolean get() =
            "resource.invoke" in grantedScopes &&
            "chatgpt.tokens.use.direct" in grantedScopes
    }

    suspend fun exchange(
        code: String,
        clientId: String,
        redirectUri: String,
        verifier: String
    ): PendingTokens = withContext(Dispatchers.IO) {
        require(code.isNotBlank() && verifier.isNotBlank() && clientId.isNotBlank())
        require(redirectUri.startsWith("http://127.0.0.1:") &&
            redirectUri.endsWith("/auth/callback"))
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("client_id", clientId)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", verifier)
            .add("resource", "https://api.openai.com/v1")
            .build()
        val request = Request.Builder()
            .url("https://auth.openai.com/api/accounts/oauth/token")
            .post(form)
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                // Do not echo response bodies; they may contain credentials.
                throw IOException("ChatGPT authorization exchange failed (HTTP ${response.code})")
            }
            val payload = JSONObject(response.body?.string()
                ?: throw IOException("Empty ChatGPT authorization response"))
            val idToken = payload.optString("id_token").takeIf { it.isNotBlank() }
                ?: throw IOException("Missing identity token")
            val accessToken = payload.optString("access_token").takeIf { it.isNotBlank() }
                ?: throw IOException("Missing access token")
            PendingTokens(
                idToken = idToken,
                accessToken = accessToken,
                refreshToken = payload.optString("refresh_token").takeIf { it.isNotBlank() },
                expiresInSeconds = payload.optLong("expires_in", 0L),
                grantedScopes = payload.optString("scope")
                    .split(' ').filter { it.isNotBlank() }.toSet()
            )
        }
    }
}
