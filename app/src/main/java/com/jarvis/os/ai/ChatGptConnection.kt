package com.jarvis.os.ai

/**
 * ChatGPT is an optional provider; existing Gemini Live remains the default.
 *
 * This contract deliberately does not accept copied ChatGPT cookies, API keys
 * masquerading as plan credentials, or tokens obtained for another OAuth client.
 * A future implementation must use OpenAI's documented Sign in with ChatGPT
 * public-client authorization with PKCE, consent, and verified token audience.
 */
interface ChatGptConnection {
    val state: ConnectionState

    /** Starts an explicit user-initiated sign-in using the system browser. */
    suspend fun connect(): ConnectionResult

    /** Revokes the renewable session where possible, then clears local credentials. */
    suspend fun disconnect(): ConnectionResult

    /** Returns an authenticated inference session only when consent and scopes permit. */
    suspend fun openSession(): ChatGptSession?
}

enum class ConnectionState {
    DISCONNECTED,
    AUTHORIZING,
    CONNECTED,
    REAUTH_REQUIRED
}

sealed interface ConnectionResult {
    data object Connected : ConnectionResult
    data object Disconnected : ConnectionResult
    data class Failed(val reason: String) : ConnectionResult
}

interface ChatGptSession {
    /** Does not expose access/refresh tokens to UI or other providers. */
    suspend fun respond(input: String): ChatGptResponse
}

sealed interface ChatGptResponse {
    data class Text(val value: String) : ChatGptResponse
    data class Failure(val reason: String) : ChatGptResponse
}
