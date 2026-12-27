package com.jarvis.os.ai

import android.util.Base64
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec

/**
 * Fail-closed OpenID Connect ID token verification.
 * Caller must obtain JWKS from the issuer's trusted discovery endpoint over TLS.
 * The result is an identity claim, NOT authorization to use a ChatGPT plan.
 */
object ChatGptIdTokenVerifier {
    data class Identity(val subject: String, val issuer: String)

    fun verify(
        jwt: String,
        jwksJson: String,
        clientId: String,
        expectedNonce: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000L
    ): Identity {
        require(clientId.isNotBlank() && expectedNonce.isNotBlank())
        val parts = jwt.split('.')
        require(parts.size == 3) { "Invalid ID token" }
        fun decode(segment: String): ByteArray =
            Base64.decode(segment, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val header = JSONObject(String(decode(parts[0]), Charsets.UTF_8))
        require(header.optString("alg") == "RS256") { "Unsupported ID token algorithm" }
        val kid = header.optString("kid")
        require(kid.isNotBlank()) { "Missing signing key ID" }
        val keys = JSONObject(jwksJson).getJSONArray("keys")
        val key = (0 until keys.length()).map { keys.getJSONObject(it) }
            .singleOrNull {
                it.optString("kid") == kid &&
                it.optString("kty") == "RSA" &&
                it.optString("use", "sig") == "sig" &&
                it.optString("alg", "RS256") == "RS256"
            } ?: throw IllegalArgumentException("Unknown or ambiguous signing key")
        val modulus = BigInteger(1, decode(key.getString("n")))
        val exponent = BigInteger(1, decode(key.getString("e")))
        require(modulus.bitLength() >= 2048) { "Weak signing key" }
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(modulus, exponent))
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(publicKey)
        signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        require(signature.verify(decode(parts[2]))) { "Invalid ID token signature" }

        val claims = JSONObject(String(decode(parts[1]), Charsets.UTF_8))
        val issuer = claims.getString("iss")
        require(issuer == "https://auth.openai.com") { "Unexpected issuer" }
        val audience = claims.get("aud")
        val audienceMatches = when (audience) {
            is String -> audience == clientId
            is org.json.JSONArray -> (0 until audience.length()).any {
                audience.optString(it) == clientId
            }
            else -> false
        }
        require(audienceMatches) { "Unexpected audience" }
        if (audience is org.json.JSONArray && audience.length() > 1) {
            require(claims.optString("azp") == clientId) { "Invalid authorized party" }
        }
        require(claims.getString("nonce") == expectedNonce) { "Invalid nonce" }
        val exp = claims.getLong("exp")
        val iat = claims.getLong("iat")
        require(exp > nowEpochSeconds - 60L && iat <= nowEpochSeconds + 60L) {
            "Expired or future ID token"
        }
        val subject = claims.getString("sub")
        require(subject.isNotBlank()) { "Missing subject" }
        return Identity(subject, issuer)
    }
}
