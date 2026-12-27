package com.jarvis.os.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local-only encrypted profile. AES-GCM key is non-exportable in Android Keystore.
 * Backups must never contain credential ciphertext; app already disables backup.
 */
class ChatGptSecureStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("jarvis_chatgpt_private", Context.MODE_PRIVATE)
    private val alias = "jarvis_chatgpt_aes_v1"

    data class Profile(
        val clientId: String,
        val subject: String,
        val accessToken: String,
        val refreshToken: String?,
        val idToken: String,
        val expiresAtMs: Long,
        val scopes: Set<String>
    ) {
        val canUsePlan: Boolean get() =
            "resource.invoke" in scopes && "chatgpt.tokens.use.direct" in scopes
    }

    fun hostId(): String = synchronized(this) {
        prefs.getString("host_id", null) ?: ("urn:uuid:" + UUID.randomUUID().toString()).also {
            check(prefs.edit().putString("host_id", it).commit())
        }
    }

    fun issuedClientId(): String? = prefs.getString("issued_client", null)

    /** Persist registration even if the subsequent one-time code exchange fails. */
    fun retainIssuedClientId(id: String) {
        require(id.isNotBlank() && id != ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID)
        check(prefs.edit().putString("issued_client", id).commit())
    }

    @Synchronized fun save(profile: Profile) {
        require(profile.clientId.isNotBlank() && profile.subject.isNotBlank())
        val payload = JSONObject()
            .put("client_id", profile.clientId).put("sub", profile.subject)
            .put("access_token", profile.accessToken)
            .put("refresh_token", profile.refreshToken)
            .put("id_token", profile.idToken)
            .put("expires_at", profile.expiresAtMs)
            .put("scopes", profile.scopes.joinToString(" "))
            .toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(payload), Base64.NO_WRAP)
        check(prefs.edit().putString("profile", encoded).commit())
        retainIssuedClientId(profile.clientId)
    }

    @Synchronized fun load(): Profile? {
        val raw = prefs.getString("profile", null) ?: return null
        return try {
            val encrypted = Base64.decode(raw, Base64.NO_WRAP)
            require(encrypted.size > 12 + 16)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
            val obj = JSONObject(String(cipher.doFinal(encrypted.copyOfRange(12, encrypted.size)), Charsets.UTF_8))
            Profile(
                clientId = obj.getString("client_id"),
                subject = obj.getString("sub"),
                accessToken = obj.getString("access_token"),
                refreshToken = obj.optString("refresh_token").takeIf { it.isNotBlank() },
                idToken = obj.getString("id_token"),
                expiresAtMs = obj.getLong("expires_at"),
                scopes = obj.optString("scopes").split(' ').filter { it.isNotBlank() }.toSet()
            )
        } catch (_: Exception) {
            // Keystore reset/corruption must not leave a misleading connected state.
            prefs.edit().remove("profile").commit()
            null
        }
    }

    /** Disconnect removes credentials; host registration remains for safe reauthorization. */
    @Synchronized fun clear() {
        check(prefs.edit().remove("profile").commit())
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
