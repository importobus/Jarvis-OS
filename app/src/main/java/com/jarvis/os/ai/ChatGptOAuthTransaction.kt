package com.jarvis.os.ai

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * One-use OAuth PKCE transaction. No credentials are persisted in this object.
 * Never log verifier, authorization code, ID token or access token.
 */
class ChatGptOAuthTransaction private constructor(
    val state: String,
    val nonce: String,
    val verifier: String,
    val challenge: String,
    val startedAtMs: Long
) {
    private var consumed = false

    @Synchronized
    fun consumeCallback(returnedState: String, nowMs: Long): Boolean {
        if (consumed) return false
        consumed = true // Reject replay even after an invalid callback.
        if (nowMs < startedAtMs || nowMs - startedAtMs > EXPIRY_MS) return false
        val expected = state.toByteArray(Charsets.UTF_8)
        val actual = returnedState.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expected, actual)
    }

    companion object {
        const val EXPIRY_MS = 10 * 60 * 1000L
        private val random = SecureRandom()
        private fun randomUrlToken(): String = ByteArray(32).also(random::nextBytes)
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

        fun begin(nowMs: Long = System.currentTimeMillis()): ChatGptOAuthTransaction {
            val verifier = randomUrlToken()
            val challenge = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(Charsets.US_ASCII))
                .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            return ChatGptOAuthTransaction(
                state = randomUrlToken(),
                nonce = randomUrlToken(),
                verifier = verifier,
                challenge = challenge,
                startedAtMs = nowMs
            )
        }
    }
}
