package com.jarvis.os

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

enum class VoiceEngineMode {
    GEMINI_LIVE,
    PIPER_SHERPA_OFFLINE,
    ANDROID_OFFLINE,
    LOCAL_WHISPER_BRIDGE
}

enum class SttEngineMode {
    GEMINI_LIVE,
    WHISPER_LOCAL,
    ANDROID_OFFLINE
}

enum class TtsEngineMode {
    SYSTEM_DEFAULT,
    PIPER_SHERPA_OFFLINE
}

/**
 * Routes voice input/output across cloud Gemini Live and offline engines
 * (Piper/Sherpa-ONNX, Android offline TTS/STT, and local Whisper bridge).
 */
object VoiceEngineRouter {
    private const val PREFS_NAME = "jarvis_voice_router_prefs"
    private const val KEY_PREFERRED_MODE = "preferred_voice_mode"
    private const val KEY_PREFERRED_STT_MODE = "preferred_stt_mode"
    private const val KEY_PREFERRED_TTS_MODE = "preferred_tts_mode"
    private const val KEY_SILENT_MODE = "silent_mode_enabled"
    private const val VOICE_MODELS_DIR = "voice_models"
    const val WHISPER_MODEL_FILENAME = "ggml-base-q5_1.bin"
    const val WHISPER_MIN_VALID_BYTES = 45_000_000L

    @Volatile
    @JvmField
    var silentMode: Boolean = false

    fun isSilentMode(): Boolean = silentMode

    fun setSilentMode(enabled: Boolean) {
        silentMode = enabled
    }

    fun isSilentMode(context: Context): Boolean {
        val persisted = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SILENT_MODE, silentMode)
        silentMode = persisted
        return persisted
    }

    fun setSilentMode(context: Context, muted: Boolean) {
        silentMode = muted
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SILENT_MODE, muted)
            .apply()
        if (muted) {
            VoiceOutputManager.stop()
        }
        JarvisDynamicIslandOverlay.showSilentModeBadge(context, muted)
    }

    fun getPreferredMode(context: Context): VoiceEngineMode {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFERRED_MODE, VoiceEngineMode.ANDROID_OFFLINE.name)
        return try {
            VoiceEngineMode.valueOf(raw ?: VoiceEngineMode.ANDROID_OFFLINE.name)
        } catch (_: Throwable) {
            VoiceEngineMode.ANDROID_OFFLINE
        }
    }

    /** Effective mode after applying the global local-first constraint. */
    fun getEffectiveMode(context: Context): VoiceEngineMode {
        val preferred = getPreferredMode(context)
        return if (JarvisFeatureFlags.ensureLoaded(context).offlineAssistantMode && preferred == VoiceEngineMode.GEMINI_LIVE) {
            VoiceEngineMode.ANDROID_OFFLINE
        } else {
            preferred
        }
    }

    fun setPreferredMode(context: Context, mode: VoiceEngineMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_MODE, mode.name)
            .apply()
    }

    fun getPreferredSttMode(context: Context): SttEngineMode {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PREFERRED_STT_MODE, null)
        if (raw != null) {
            return try {
                SttEngineMode.valueOf(raw)
            } catch (_: Throwable) {
                SttEngineMode.ANDROID_OFFLINE
            }
        }
        return when (getPreferredMode(context)) {
            VoiceEngineMode.LOCAL_WHISPER_BRIDGE -> SttEngineMode.WHISPER_LOCAL
            VoiceEngineMode.ANDROID_OFFLINE -> SttEngineMode.ANDROID_OFFLINE
            else -> SttEngineMode.GEMINI_LIVE
        }
    }

    /** Effective STT mode; offline mode never returns a cloud recognizer. */
    fun getEffectiveSttMode(context: Context): SttEngineMode {
        val preferred = getPreferredSttMode(context)
        return if (JarvisFeatureFlags.ensureLoaded(context).offlineAssistantMode && preferred == SttEngineMode.GEMINI_LIVE) {
            SttEngineMode.ANDROID_OFFLINE
        } else {
            preferred
        }
    }

    fun setPreferredSttMode(context: Context, mode: SttEngineMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_STT_MODE, mode.name)
            .apply()
    }

    fun getPreferredTtsMode(context: Context): TtsEngineMode {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PREFERRED_TTS_MODE, null)
        if (raw != null) {
            return try {
                TtsEngineMode.valueOf(raw)
            } catch (_: Throwable) {
                TtsEngineMode.SYSTEM_DEFAULT
            }
        }
        return when (getPreferredMode(context)) {
            VoiceEngineMode.PIPER_SHERPA_OFFLINE -> TtsEngineMode.PIPER_SHERPA_OFFLINE
            else -> TtsEngineMode.SYSTEM_DEFAULT
        }
    }

    fun setPreferredTtsMode(context: Context, mode: TtsEngineMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_TTS_MODE, mode.name)
            .apply()
    }

    fun detectInstalledSherpaArabicTts(context: Context): String? {
        return try {
            val pm = context.applicationContext.packageManager
            val intent = Intent("android.intent.action.TTS_SERVICE")
            val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, 0)
            }
            services.firstNotNullOfOrNull { info ->
                val pkg = info.serviceInfo?.packageName ?: return@firstNotNullOfOrNull null
                val lower = pkg.lowercase()
                if (lower.contains("sherpa") || lower.contains("piper") || lower.contains("k2fsa")) {
                    pkg
                } else {
                    null
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun getVoiceModelsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, VOICE_MODELS_DIR).apply { mkdirs() }
    }

    fun getWhisperModelFile(context: Context): File {
        return File(getVoiceModelsDir(context), WHISPER_MODEL_FILENAME)
    }

    fun isWhisperModelDownloaded(context: Context): Boolean {
        val file = getWhisperModelFile(context)
        return file.exists() && file.length() > WHISPER_MIN_VALID_BYTES
    }

    fun listLocalModelFiles(context: Context): List<File> {
        return getVoiceModelsDir(context)
            .listFiles()
            ?.filter { it.isFile && it.length() > 0L }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    /**
     * Pure-JVM testable engine fallback selector (legacy v2.3.2 API kept intact).
     */
    fun selectActiveMode(
        preferred: VoiceEngineMode,
        isOnline: Boolean,
        hasSherpaTts: Boolean,
        hasLocalWhisper: Boolean
    ): VoiceEngineMode {
        if (!isOnline && preferred == VoiceEngineMode.GEMINI_LIVE) {
            return when {
                hasLocalWhisper -> VoiceEngineMode.LOCAL_WHISPER_BRIDGE
                hasSherpaTts -> VoiceEngineMode.PIPER_SHERPA_OFFLINE
                else -> VoiceEngineMode.ANDROID_OFFLINE
            }
        }
        return when (preferred) {
            VoiceEngineMode.PIPER_SHERPA_OFFLINE ->
                if (hasSherpaTts) preferred else VoiceEngineMode.ANDROID_OFFLINE
            VoiceEngineMode.LOCAL_WHISPER_BRIDGE ->
                when {
                    hasLocalWhisper -> preferred
                    hasSherpaTts -> VoiceEngineMode.PIPER_SHERPA_OFFLINE
                    else -> VoiceEngineMode.ANDROID_OFFLINE
                }
            else -> preferred
        }
    }

    /**
     * Pure-JVM testable STT fallback chain resolver.
     */
    fun selectSttChain(
        preferred: SttEngineMode,
        isOnline: Boolean,
        hasWhisperNative: Boolean,
        hasWhisperBridge: Boolean,
        hasAndroidOnDevice: Boolean
    ): List<SttEngineMode> {
        val hasWhisper = hasWhisperNative || hasWhisperBridge
        val chain = LinkedHashSet<SttEngineMode>()
        when (preferred) {
            SttEngineMode.GEMINI_LIVE -> {
                if (isOnline) chain.add(SttEngineMode.GEMINI_LIVE)
                if (hasWhisper) chain.add(SttEngineMode.WHISPER_LOCAL)
                if (hasAndroidOnDevice || chain.isEmpty()) chain.add(SttEngineMode.ANDROID_OFFLINE)
                chain.add(SttEngineMode.ANDROID_OFFLINE)
            }
            SttEngineMode.WHISPER_LOCAL -> {
                if (hasWhisper) chain.add(SttEngineMode.WHISPER_LOCAL)
                if (hasAndroidOnDevice || !isOnline) chain.add(SttEngineMode.ANDROID_OFFLINE)
                if (isOnline) chain.add(SttEngineMode.GEMINI_LIVE)
                chain.add(SttEngineMode.ANDROID_OFFLINE)
            }
            SttEngineMode.ANDROID_OFFLINE -> {
                chain.add(SttEngineMode.ANDROID_OFFLINE)
                if (hasWhisper) chain.add(SttEngineMode.WHISPER_LOCAL)
                if (isOnline) chain.add(SttEngineMode.GEMINI_LIVE)
            }
        }
        return chain.toList()
    }
}
