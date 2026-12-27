package com.jarvis.os.ai

import java.net.URLDecoder

/**
 * Strict callback parsing. Invoke only after receiving a request on the local
 * loopback listener; never accept callbacks from external network interfaces.
 */
object ChatGptOAuthCallback {
    data class Authorization(val code: String, val issuedClientId: String)

    fun parse(
        rawQuery: String,
        transaction: ChatGptOAuthTransaction,
        requestedClientId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Authorization {
        val params = rawQuery.split('&').filter { it.isNotBlank() }.map {
            val pieces = it.split('=', limit = 2)
            URLDecoder.decode(pieces[0], "UTF-8") to
                URLDecoder.decode(pieces.getOrElse(1) { "" }, "UTF-8")
        }
        require(params.map { it.first }.distinct().size == params.size) {
            "Duplicate OAuth callback parameter"
        }
        val fields = params.toMap()
        require(transaction.consumeCallback(fields["state"].orEmpty(), nowMs)) {
            "Invalid or expired OAuth callback"
        }
        require(fields["error"].isNullOrBlank()) { "Authorization denied" }
        val code = fields["code"]?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing authorization code")
        val callbackClientId = fields["client_id"]?.takeIf { it.isNotBlank() }
        val issued = if (requestedClientId == ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID) {
            require(callbackClientId != null && callbackClientId != requestedClientId) {
                "Missing issued OAuth client ID"
            }
            callbackClientId
        } else {
            require(callbackClientId == null || callbackClientId == requestedClientId) {
                "OAuth client ID mismatch"
            }
            requestedClientId
        }
        return Authorization(code, issued)
    }
}
