package com.jarvis.os.ai

import java.net.URLEncoder

/**
 * Builds the browser authorization request for an OpenAI-provisioned public client.
 * A valid client ID and the exact registered loopback redirect URI are prerequisites.
 * Does not exchange tokens, claim an identity, or activate a provider.
 */
object ChatGptAuthorizationRequest {
    private const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
    private const val RESOURCE = "https://api.openai.com/v1"
    private const val SCOPE =
        "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"

    fun url(
        transaction: ChatGptOAuthTransaction,
        clientId: String,
        redirectUri: String
    ): String {
        require(clientId.isNotBlank() && !clientId.contains(' ')) { "OAuth client ID required" }
        require(redirectUri.startsWith("http://127.0.0.1:") &&
            redirectUri.endsWith("/auth/callback")) { "Registered loopback redirect required" }
        fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
        val parameters = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "scope" to SCOPE,
            "resource" to RESOURCE,
            "state" to transaction.state,
            "nonce" to transaction.nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to transaction.challenge
        )
        return AUTHORIZE + "?" + parameters.entries.joinToString("&") {
            "${enc(it.key)}=${enc(it.value)}"
        }
    }
}
