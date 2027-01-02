package com.jarvis.os

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecureVault {
    private const val KEY_ALIAS = "jarvis_gemini_vault_key"
    private const val SECURE_PREFS = "jarvis_secure_vault"
    private const val CONFIG_PREFS = "jarvis_ai_config"

    private const val KEY_CT = "gemini_key_ct"
    private const val KEY_IV = "gemini_key_iv"

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    const val DEFAULT_DAILY_LIMIT = 100
    private val keyLock = Any()
    private val AAD_GEMINI_KEY = "gemini_api_key".toByteArray(Charsets.UTF_8)
    private val AAD_GITHUB_PAT = "github_pat".toByteArray(Charsets.UTF_8)
    private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")

    private fun regenerateKey(ks: KeyStore): SecretKey {
        try { if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS) } catch (_: Throwable) {}
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) {
            val existing = try { ks.getKey(KEY_ALIAS, null) as? SecretKey } catch (_: Throwable) { null }
            if (existing != null) return@synchronized existing
        }
        regenerateKey(ks)
    }

    private fun encryptWithAad(plain: String, aad: ByteArray): Pair<ByteArray, ByteArray> {
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher.updateAAD(aad)
            cipher.doFinal(plain.toByteArray(Charsets.UTF_8)) to cipher.iv
        } catch (e: java.security.GeneralSecurityException) {
            val isKeyInvalid = e is java.security.InvalidKeyException ||
                e is java.security.UnrecoverableKeyException ||
                (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                    e is android.security.keystore.KeyPermanentlyInvalidatedException)
            if (!isKeyInvalid) throw e
            val key = synchronized(keyLock) {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                regenerateKey(ks)
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            cipher.doFinal(plain.toByteArray(Charsets.UTF_8)) to cipher.iv
        }
    }

    private fun decryptWithAadFallback(ctB64: String, ivB64: String, aad: ByteArray): String? {
        val ct = Base64.decode(ctB64, Base64.NO_WRAP)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val key = getOrCreateKey()
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            try {
                // Transparent legacy fallback for pre-v2.2.0 entries without AAD
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun encodeApiKey(apiKey: String): Pair<String, String> {
        val clean = apiKey.trim()
        require(clean.isNotEmpty()) { "مفتاح API فارغ." }
        val (ct, iv) = encryptWithAad(clean, AAD_GEMINI_KEY)
        return Base64.encodeToString(ct, Base64.NO_WRAP) to
            Base64.encodeToString(iv, Base64.NO_WRAP)
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val (ct, iv) = encodeApiKey(apiKey)
        context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CT, ct)
            .putString(KEY_IV, iv)
            .apply()
    }

    /** Synchronous variant used when a caller must report whether the write actually committed. */
    fun saveApiKeySync(context: Context, apiKey: String): Boolean {
        val (ct, iv) = encodeApiKey(apiKey)
        return context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CT, ct)
            .putString(KEY_IV, iv)
            .commit()
    }

    fun getApiKey(context: Context): String? {
        val prefs = context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
        val ctB64 = prefs.getString(KEY_CT, null) ?: return null
        val ivB64 = prefs.getString(KEY_IV, null) ?: return null
        return decryptWithAadFallback(ctB64, ivB64, AAD_GEMINI_KEY)
    }

    fun hasApiKey(context: Context): Boolean = !getApiKey(context).isNullOrBlank()

    fun clearApiKey(context: Context) {
        context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_CT)
            .remove(KEY_IV)
            .apply()
    }

    fun clearApiKeySync(context: Context): Boolean =
        context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_CT)
            .remove(KEY_IV)
            .commit()

    fun saveConfig(context: Context, model: String, dailyLimit: Int, redactPhones: Boolean) {
        val cleanModel = model.trim().ifEmpty { DEFAULT_MODEL }
        val cleanLimit = dailyLimit.coerceIn(1, 5000)
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("model_name", cleanModel)
            .putInt("daily_limit", cleanLimit)
            .putBoolean("redact_phones", redactPhones)
            .apply()
    }

    /** Synchronous AI-only config write; unrelated system switches are deliberately not touched. */
    fun saveConfigSync(context: Context, model: String, dailyLimit: Int, redactPhones: Boolean): Boolean {
        val cleanModel = model.trim().ifEmpty { DEFAULT_MODEL }
        val cleanLimit = dailyLimit.coerceIn(1, 5000)
        return context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("model_name", cleanModel)
            .putInt("daily_limit", cleanLimit)
            .putBoolean("redact_phones", redactPhones)
            .commit()
    }

    fun setModelName(context: Context, model: String) {
        val cleanModel = model.trim().ifEmpty { DEFAULT_MODEL }
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("model_name", cleanModel)
            .apply()
    }

    fun setDailyLimit(context: Context, dailyLimit: Int) {
        val cleanLimit = dailyLimit.coerceIn(1, 5000)
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putInt("daily_limit", cleanLimit)
            .apply()
    }

    fun setRedactPhonesEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("redact_phones", enabled)
            .apply()
    }

    fun getModelName(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("model_name", DEFAULT_MODEL) ?: DEFAULT_MODEL

    fun getDailyLimit(context: Context): Int =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getInt("daily_limit", DEFAULT_DAILY_LIMIT)

    fun isRedactPhonesEnabled(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("redact_phones", true)

    fun isCursorOverlayEnabled(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("ai_cursor_enabled", true)

    fun setCursorOverlayEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("ai_cursor_enabled", enabled)
            .apply()
    }

    fun isCursorFastMode(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("ai_cursor_fast_mode", false)

    fun setCursorFastMode(context: Context, fast: Boolean) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("ai_cursor_fast_mode", fast)
            .apply()
    }

    fun setHealthOverrideEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("health_override", enabled)
            .apply()
    }

    fun isHealthOverrideEnabled(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("health_override", false)

    fun saveQuietHours(context: Context, enabled: Boolean, startHour: Int, endHour: Int) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("quiet_enabled", enabled)
            .putInt("quiet_start_hour", startHour.coerceIn(0, 23))
            .putInt("quiet_end_hour", endHour.coerceIn(0, 23))
            .apply()
    }

    fun isQuietHoursEnabled(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("quiet_enabled", true)

    fun getQuietStartHour(context: Context): Int =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getInt("quiet_start_hour", 23)

    fun getQuietEndHour(context: Context): Int =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getInt("quiet_end_hour", 7)

    fun saveDigestConfig(context: Context, enabled: Boolean, hour: Int) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("digest_enabled", enabled)
            .putInt("digest_hour", hour.coerceIn(0, 23))
            .apply()
    }

    fun isDigestEnabled(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("digest_enabled", false)

    fun getDigestHour(context: Context): Int =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getInt("digest_hour", 8)

    fun isOnboardingCompleted(context: Context): Boolean =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getBoolean("onboarding_completed", false)

    fun setOnboardingCompleted(context: Context, done: Boolean) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("onboarding_completed", done).apply()
    }

    fun getUserRegion(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("user_region", "العالم العربي") ?: "العالم العربي"

    fun setUserRegion(context: Context, region: String) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("user_region", region.trim().ifBlank { "العالم العربي" }).apply()
    }

    fun getLlmProviderMode(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("llm_provider_mode", "gemini") ?: "gemini"

    fun setLlmProviderMode(context: Context, mode: String) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("llm_provider_mode", mode).apply()
    }

    fun getOpenAiBaseUrl(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("openai_base_url", "https://openrouter.ai/api/v1") ?: "https://openrouter.ai/api/v1"

    fun setOpenAiBaseUrl(context: Context, url: String) {
        val clean = url.trim().trimEnd('/')
        if (clean.isNotEmpty() && !clean.startsWith("https://", ignoreCase = true)) return
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("openai_base_url", clean).apply()
    }

    fun getDailyStatusCap(context: Context): Int =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getInt("daily_status_cap", 120).coerceIn(10, 500)

    fun setDailyStatusCap(context: Context, cap: Int) {
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putInt("daily_status_cap", cap.coerceIn(10, 500)).apply()
    }

    fun getOrganismThemeMode(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("organism_theme_mode", "OBSIDIAN_DARK") ?: "OBSIDIAN_DARK"

    fun setOrganismThemeMode(context: Context, mode: String) {
        val clean = if (mode == "CLEAN_LIGHT") "CLEAN_LIGHT" else "OBSIDIAN_DARK"
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
            .putString("organism_theme_mode", clean).apply()
    }

    fun exportNonSecretPrefsJson(context: Context): String {
        val o = org.json.JSONObject()
        o.put("model", getModelName(context))
        o.put("daily_limit", getDailyLimit(context))
        o.put("redact_phones", isRedactPhonesEnabled(context))
        o.put("user_region", getUserRegion(context))
        o.put("llm_provider_mode", getLlmProviderMode(context))
        o.put("openai_base_url", getOpenAiBaseUrl(context))
        o.put("daily_status_cap", getDailyStatusCap(context))
        o.put("organism_theme_mode", getOrganismThemeMode(context))
        o.put("quiet_enabled", isQuietHoursEnabled(context))
        o.put("quiet_start", getQuietStartHour(context))
        o.put("quiet_end", getQuietEndHour(context))
        o.put("digest_enabled", isDigestEnabled(context))
        o.put("digest_hour", getDigestHour(context))
        o.put("github_repo_slug", getGithubRepo(context))
        o.put("ai_cursor_enabled", isCursorOverlayEnabled(context))
        o.put("ai_cursor_fast_mode", isCursorFastMode(context))
        return o.toString(2)
    }

    fun importNonSecretPrefsJson(context: Context, raw: String) {
        try {
            val o = org.json.JSONObject(raw)
            if (o.has("model")) setModelName(context, o.optString("model"))
            if (o.has("daily_limit")) setDailyLimit(context, o.optInt("daily_limit", DEFAULT_DAILY_LIMIT))
            if (o.has("redact_phones")) setRedactPhonesEnabled(context, o.optBoolean("redact_phones", true))
            if (o.has("quiet_enabled")) {
                saveQuietHours(context, o.optBoolean("quiet_enabled"), o.optInt("quiet_start", 23), o.optInt("quiet_end", 7))
            }
            if (o.has("user_region")) setUserRegion(context, o.optString("user_region"))
            if (o.has("llm_provider_mode")) setLlmProviderMode(context, o.optString("llm_provider_mode"))
            if (o.has("openai_base_url")) setOpenAiBaseUrl(context, o.optString("openai_base_url"))
            if (o.has("daily_status_cap")) setDailyStatusCap(context, o.optInt("daily_status_cap", 120))
            if (o.has("digest_enabled")) saveDigestConfig(context, o.optBoolean("digest_enabled"), o.optInt("digest_hour", 8))
            if (o.has("github_repo_slug")) saveGithubRepo(context, o.optString("github_repo_slug"))
            if (o.has("ai_cursor_enabled")) setCursorOverlayEnabled(context, o.optBoolean("ai_cursor_enabled", true))
            if (o.has("ai_cursor_fast_mode")) setCursorFastMode(context, o.optBoolean("ai_cursor_fast_mode", false))
        } catch (_: Throwable) {
        }
    }

    // ─── Encrypted GitHub Fine-Grained PAT (for One-Tap Self-Deploy) ───
    private const val GH_CT = "github_pat_ct"
    private const val GH_IV = "github_pat_iv"
    const val DEFAULT_GITHUB_REPO = "importobus/Jarvis-OS"

    fun saveGithubToken(context: Context, token: String) {
        val clean = token.trim()
        require(clean.isNotEmpty()) { "مفتاح GitHub فارغ." }
        val (ct, iv) = encryptWithAad(clean, AAD_GITHUB_PAT)
        context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .putString(GH_CT, Base64.encodeToString(ct, Base64.NO_WRAP))
            .putString(GH_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .apply()
    }

    fun getGithubToken(context: Context): String? {
        val prefs = context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE)
        val ctB64 = prefs.getString(GH_CT, null) ?: return null
        val ivB64 = prefs.getString(GH_IV, null) ?: return null
        return decryptWithAadFallback(ctB64, ivB64, AAD_GITHUB_PAT)
    }

    fun hasGithubToken(context: Context): Boolean = !getGithubToken(context).isNullOrBlank()

    fun clearGithubToken(context: Context) {
        context.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit()
            .remove(GH_CT)
            .remove(GH_IV)
            .apply()
    }

    fun isValidGithubRepoSlug(slug: String): Boolean {
        if (!REPO_SLUG_REGEX.matches(slug)) return false
        val parts = slug.split("/")
        return parts.size == 2 && parts.none { it == "." || it == ".." || it.contains("..") }
    }

    fun saveGithubRepo(context: Context, repoSlug: String) {
        val clean = repoSlug.trim().removePrefix("https://github.com/").removeSuffix(".git").trim('/')
        if (isValidGithubRepoSlug(clean)) {
            context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
                .putString("github_repo_slug", clean)
                .apply()
        }
    }

    fun getGithubRepo(context: Context): String =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString("github_repo_slug", DEFAULT_GITHUB_REPO) ?: DEFAULT_GITHUB_REPO
}
