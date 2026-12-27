package com.jarvis.os.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Complete browser-to-loopback authorization transaction.
 * Call from a coroutine, not the UI thread. Does not modify Gemini provider.
 */
class ChatGptSignInCoordinator(private val context: Context) {
    private val store = ChatGptSecureStore(context)
    private val discovery = ChatGptOidcDiscovery()
    private val exchange = ChatGptTokenExchange()

    suspend fun signIn(): ChatGptSecureStore.Profile = withContext(Dispatchers.IO) {
        val tx = ChatGptOAuthTransaction.begin()
        val metadata = discovery.metadata()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 120_000
            val redirect = "http://127.0.0.1:${server.localPort}/auth/callback"
            val requestedClient = store.issuedClientId()
                ?: ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID
            val url = ChatGptAuthorizationRequest.url(
                transaction = tx, clientId = requestedClient,
                redirectUri = redirect, hostId = store.hostId()
            )
            withContext(Dispatchers.Main) {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            val callback = server.accept().use { socket ->
                socket.soTimeout = 10_000
                val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                val firstLine = reader.readLine() ?: throw IllegalArgumentException("Empty callback")
                require(firstLine.length <= 4096) { "Callback request too long" }
                val match = Regex("^GET (/auth/callback\\?[^ ]+) HTTP/1\\.[01]$").matchEntire(firstLine)
                    ?: throw IllegalArgumentException("Unexpected callback route")
                // Consume the remaining headers; do not reflect attacker-controlled content.
                var headerCount = 0
                var hostHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    require(++headerCount <= 40 && line.length <= 4096)
                    if (line.startsWith("Host:", ignoreCase = true)) {
                        require(hostHeader == null) { "Duplicate Host header" }
                        hostHeader = line.substringAfter(':').trim()
                    }
                }
                require(hostHeader == "127.0.0.1:${server.localPort}") {
                    "Unexpected callback host"
                }
                val parsed = runCatching {
                    ChatGptOAuthCallback.parse(
                        match.groupValues[1].substringAfter('?'), tx, requestedClient
                    )
                }
                val html = if (parsed.isSuccess) {
                    "<html><body>Sign-in received. Return to JARVIS OS.</body></html>"
                } else {
                    "<html><body>Sign-in was not accepted. Return to JARVIS OS.</body></html>"
                }
                val bytes = html.toByteArray(Charsets.UTF_8)
                val response = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(response.toByteArray(Charsets.US_ASCII) + bytes)
                parsed.getOrThrow()
            }
            if (requestedClient == ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID) {
                store.retainIssuedClientId(callback.issuedClientId)
            }
            val tokens = exchange.exchange(
                callback.code, callback.issuedClientId, redirect, tx.verifier
            )
            val jwks = discovery.signingKeys(metadata)
            val identity = ChatGptIdTokenVerifier.verify(
                tokens.idToken, jwks, callback.issuedClientId, tx.nonce
            )
            require(tokens.expiresInSeconds > 0) { "Invalid token expiry" }
            val profile = ChatGptSecureStore.Profile(
                clientId = callback.issuedClientId,
                subject = identity.subject,
                accessToken = tokens.accessToken,
                refreshToken = tokens.refreshToken,
                idToken = tokens.idToken,
                expiresAtMs = System.currentTimeMillis() + tokens.expiresInSeconds * 1000L,
                scopes = tokens.grantedScopes
            )
            store.save(profile)
            profile
        }
    }

    fun connectedProfile(): ChatGptSecureStore.Profile? = store.load()

    fun disconnect() = store.clear()
}
