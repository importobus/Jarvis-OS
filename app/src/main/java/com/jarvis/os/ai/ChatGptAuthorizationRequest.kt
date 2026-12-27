package com.jarvis.os.ai

import java.net.URLEncoder

/**
 * Sign in with ChatGPT for open-source clients.
 * First-time registration uses dynamic_agent_client, but the returned issued
 * client ID must be retained and used for the authorization-code exchange.
 */
object ChatGptAuthorizationRequest {
    private const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"
    private const val RESOURCE = "https://api.openai.com/v1"
    private const val SCOPE =
        "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"

    fun url(
        transaction: ChatGptOAuthTransaction,
        clientId: String,
        redirectUri: String,
        hostId: String,
        idTokenHint: String? = null
    ): String {
        require(clientId.isNotBlank() && !clientId.contains(' ')) { "OAuth client ID required" }
        require(hostId.startsWith("urn:uuid:")) { "Stable host ID required" }
        require(redirectUri.startsWith("http://127.0.0.1:") &&
            redirectUri.endsWith("/auth/callback")) { "Loopback redirect required" }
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
            "code_challenge" to transaction.challenge,
            "ext_agent_host_id" to hostId
        )
        if (clientId == DYNAMIC_CLIENT_ID) {
            parameters["agent_name_hint"] = "JARVIS OS"
        } else if (!idTokenHint.isNullOrBlank()) {
            parameters["id_token_hint"] = idTokenHint
        }
        return AUTHORIZE + "?" + parameters.entries.joinToString("&") {
            "${enc(it.key)}=${enc(it.value)}"
        }
    }
}
