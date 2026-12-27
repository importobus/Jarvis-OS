package com.jarvis.os.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Retrieves trusted OpenID Connect metadata and signing keys.
 * Fixed HTTPS origin prevents untrusted discovery/JWKS endpoint substitution.
 */
class ChatGptOidcDiscovery(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    data class Metadata(
        val issuer: String,
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val jwksUri: String
    )

    suspend fun metadata(): Metadata = withContext(Dispatchers.IO) {
        val json = fetch("https://auth.openai.com/.well-known/openid-configuration")
        val issuer = json.getString("issuer")
        val auth = json.getString("authorization_endpoint")
        val token = json.getString("token_endpoint")
        val jwks = json.getString("jwks_uri")
        require(issuer == "https://auth.openai.com") { "Unexpected OIDC issuer" }
        require(auth == "https://auth.openai.com/api/accounts/authorize")
        require(token == "https://auth.openai.com/api/accounts/oauth/token")
        require(jwks == "https://auth.openai.com/.well-known/jwks.json")
        Metadata(issuer, auth, token, jwks)
    }

    suspend fun signingKeys(metadata: Metadata): String = withContext(Dispatchers.IO) {
        require(metadata.jwksUri == "https://auth.openai.com/.well-known/jwks.json")
        fetchRaw(metadata.jwksUri)
    }

    private fun fetch(url: String): JSONObject = JSONObject(fetchRaw(url))

    private fun fetchRaw(url: String): String {
        val request = Request.Builder().url(url).get().build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("OIDC discovery HTTP ${response.code}")
            response.body?.string() ?: throw IOException("Empty OIDC response")
        }
    }
}
