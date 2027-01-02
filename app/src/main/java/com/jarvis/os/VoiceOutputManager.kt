package com.jarvis.os

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object VoiceOutputManager {
    private val stateLock = Any()
    private val initInProgress = AtomicBoolean(false)
    private val initGeneration = AtomicInteger(0)
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var pendingHeadsetChunks: List<String>? = null
    @Volatile private var pendingAlwaysChunks: List<String>? = null
    @Volatile private var appContextRef: Context? = null
    @Volatile private var focusRequest: AudioFocusRequest? = null
    @Volatile private var activeUtteranceId: String? = null
    @Volatile private var activeEnginePkg: String? = null
    @Volatile var isSpeakingNow: Boolean = false
        private set
    @Volatile var lastSpeakEndedMs: Long = 0L
        private set
    /** Whether this manager currently owns the shared SPEAKING presentation event. */
    @Volatile private var ttsPresentationPublished: Boolean = false

    private fun publishTtsSpeaking(speaking: Boolean) {
        if (speaking) {
            // Live owns its own microphone/playback expression while a session is active.
            if (GeminiLiveClient.isActive()) return
            ttsPresentationPublished = true
            CoreC7PresentationCommands.setVoiceState(CoreC7VoiceState.SPEAKING)
            return
        }
        if (!ttsPresentationPublished) return
        ttsPresentationPublished = false
        val current = OrganismStateBus.current().presentation
        // Do not overwrite a newer command/listening/thinking event from another trigger source.
        if (current.voiceState != CoreC7VoiceState.SPEAKING || current.voiceStateFromCommand) return
        val liveState = when (GeminiLiveClient.getState()) {
            GeminiLiveClient.LiveState.CONNECTING -> CoreC7VoiceState.THINKING
            GeminiLiveClient.LiveState.ACTIVE -> CoreC7VoiceState.LISTENING
            else -> CoreC7VoiceState.NONE
        }
        CoreC7PresentationCommands.setVoiceState(liveState)
    }

    fun isHeadsetConnected(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET -> true
                else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    d.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                } else false
            }
        }
    }

    private fun requestDuckFocus(context: Context?) {
        val ctx = context ?: appContextRef ?: return
        synchronized(stateLock) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
                focusRequest?.let { old ->
                    try { am.abandonAudioFocusRequest(old) } catch (_: Throwable) {}
                }
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS ||
                            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                        ) {
                            stop()
                        }
                    }
                    .build()
                focusRequest = req
                am.requestAudioFocus(req)
            } catch (_: Throwable) {
            }
        }
    }

    private fun abandonDuckFocus(utteranceId: String? = null) {
        synchronized(stateLock) {
            if (utteranceId != null && activeUtteranceId != null && utteranceId != activeUtteranceId) {
                return
            }
            val ctx = appContextRef ?: return
            val req = focusRequest ?: return
            focusRequest = null
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
                am.abandonAudioFocusRequest(req)
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        val engine: TextToSpeech?
        val publishStopped = ttsPresentationPublished
        synchronized(stateLock) {
            pendingHeadsetChunks = null
            pendingAlwaysChunks = null
            activeUtteranceId = null
            isSpeakingNow = false
            lastSpeakEndedMs = System.currentTimeMillis()
            engine = tts
        }
        abandonDuckFocus()
        try {
            engine?.stop()
        } catch (_: Throwable) {
        }
        if (publishStopped) publishTtsSpeaking(false)
    }

    /**
     * Cleanly shuts down the active TextToSpeech instance and immediately re-initializes
     * using the currently persisted `VoiceEngineRouter.getPreferredTtsMode(context)`.
     */
    fun rebind(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val oldEngine: TextToSpeech?
        synchronized(stateLock) {
            initGeneration.incrementAndGet()
            pendingHeadsetChunks = null
            pendingAlwaysChunks = null
            activeUtteranceId = null
            activeEnginePkg = null
            ready = false
            initInProgress.set(false)
            isSpeakingNow = false
            lastSpeakEndedMs = System.currentTimeMillis()
            oldEngine = tts
            tts = null
        }
        abandonDuckFocus()
        try {
            oldEngine?.stop()
            oldEngine?.shutdown()
        } catch (_: Throwable) {
        }
        publishTtsSpeaking(false)
        initTts(appCtx)
    }

    fun speakIfHeadset(
        context: Context,
        text: String,
        isSentinelAlert: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        if (VoiceEngineRouter.isSilentMode(appCtx)) return false
        if (CallStateObserver.isInCall()) return false
        if (GeminiLiveClient.isActive()) return false
        val chunks = ArabicTtsNormalizer.splitForTts(text, 220)
        if (chunks.isEmpty()) return false
        if (isSentinelAlert && QuietHours.isQuietNow(context)) return false
        if (!isHeadsetConnected(context)) return false

        appContextRef = appCtx
        val desiredEngine = resolveDesiredEnginePkg(appCtx)
        val needReinit: Boolean
        val notReady: Boolean
        val oldEngine: TextToSpeech?
        synchronized(stateLock) {
            if (tts == null || activeEnginePkg != desiredEngine) {
                pendingHeadsetChunks = chunks
                oldEngine = tts
                tts = null
                ready = false
                initInProgress.set(false)
                initGeneration.incrementAndGet()
                needReinit = true
                notReady = false
            } else if (!ready) {
                pendingHeadsetChunks = chunks
                oldEngine = null
                needReinit = false
                notReady = true
            } else {
                oldEngine = null
                needReinit = false
                notReady = false
            }
        }
        if (needReinit) {
            try { oldEngine?.shutdown() } catch (_: Throwable) {}
            initTts(appCtx)
            return true
        }
        if (notReady) return true
        enqueueChunks(appCtx, chunks, "jarvis_utt")
        return true
    }

    fun speakAlways(context: Context, text: String): Boolean {
        val appCtx = context.applicationContext
        if (VoiceEngineRouter.isSilentMode(appCtx)) return false
        if (CallStateObserver.isInCall()) return false
        if (GeminiLiveClient.isActive()) return false
        val chunks = ArabicTtsNormalizer.splitForTts(text, 220)
        if (chunks.isEmpty()) return false

        appContextRef = appCtx
        val desiredEngine = resolveDesiredEnginePkg(appCtx)
        val needReinit: Boolean
        val notReady: Boolean
        val oldEngine: TextToSpeech?
        synchronized(stateLock) {
            if (tts == null || activeEnginePkg != desiredEngine) {
                pendingAlwaysChunks = chunks
                oldEngine = tts
                tts = null
                ready = false
                initInProgress.set(false)
                initGeneration.incrementAndGet()
                needReinit = true
                notReady = false
            } else if (!ready) {
                pendingAlwaysChunks = chunks
                oldEngine = null
                needReinit = false
                notReady = true
            } else {
                oldEngine = null
                needReinit = false
                notReady = false
            }
        }
        if (needReinit) {
            try { oldEngine?.shutdown() } catch (_: Throwable) {}
            initTts(appCtx)
            return true
        }
        if (notReady) return true
        enqueueChunks(appCtx, chunks, "jarvis_sky")
        return true
    }

    private fun enqueueChunks(appCtx: Context, chunks: List<String>, prefix: String) {
        if (chunks.isEmpty()) return
        val engine: TextToSpeech?
        val baseId = "${prefix}_${System.currentTimeMillis()}"
        val lastId = "${baseId}_${chunks.lastIndex}"
        synchronized(stateLock) {
            engine = tts
            if (engine == null || !ready) return
            activeUtteranceId = lastId
        }
        requestDuckFocus(appCtx)
        publishTtsSpeaking(true)
        var accepted = false
        chunks.forEachIndexed { idx, chunk ->
            val queueMode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val uid = "${baseId}_$idx"
            try {
                val result = engine?.speak(chunk, queueMode, null, uid) ?: TextToSpeech.ERROR
                if (result != TextToSpeech.ERROR) accepted = true
            } catch (_: Throwable) {
            }
        }
        if (!accepted) publishTtsSpeaking(false)
    }

    private fun resolveDesiredEnginePkg(appCtx: Context): String? {
        return if (VoiceEngineRouter.getPreferredTtsMode(appCtx) == TtsEngineMode.PIPER_SHERPA_OFFLINE) {
            VoiceEngineRouter.detectInstalledSherpaArabicTts(appCtx)
        } else {
            null
        }
    }

    private fun initTts(appCtx: Context) {
        val gen: Int
        val sherpaPkg: String?
        synchronized(stateLock) {
            if (!initInProgress.compareAndSet(false, true)) return
            gen = initGeneration.incrementAndGet()
            sherpaPkg = resolveDesiredEnginePkg(appCtx)
            activeEnginePkg = sherpaPkg
        }
        val listener = TextToSpeech.OnInitListener { status ->
            val createdEngine: TextToSpeech?
            val alwaysChunks: List<String>?
            val headsetChunks: List<String>?
            synchronized(stateLock) {
                if (gen != initGeneration.get()) {
                    return@OnInitListener
                }
                initInProgress.set(false)
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    createdEngine = tts
                    alwaysChunks = pendingAlwaysChunks
                    headsetChunks = pendingHeadsetChunks
                    pendingAlwaysChunks = null
                    pendingHeadsetChunks = null
                    ready = true
                } else {
                    ready = false
                    pendingAlwaysChunks = null
                    pendingHeadsetChunks = null
                    return@OnInitListener
                }
            }
            configureOfflineArabicVoice(createdEngine)
            if (!VoiceEngineRouter.isSilentMode(appCtx) && !GeminiLiveClient.isActive()) {
                if (!alwaysChunks.isNullOrEmpty()) {
                    enqueueChunks(appCtx, alwaysChunks, "jarvis_sky")
                } else if (!headsetChunks.isNullOrEmpty() && isHeadsetConnected(appCtx)) {
                    enqueueChunks(appCtx, headsetChunks, "jarvis_utt")
                }
            }
        }
        val newEngine = try {
            if (sherpaPkg != null) {
                TextToSpeech(appCtx, listener, sherpaPkg)
            } else {
                TextToSpeech(appCtx, listener)
            }
        } catch (_: Throwable) {
            synchronized(stateLock) {
                if (gen == initGeneration.get()) {
                    initInProgress.set(false)
                    ready = false
                    tts = null
                }
            }
            return
        }
        synchronized(stateLock) {
            if (gen == initGeneration.get()) {
                tts = newEngine
            } else {
                try { newEngine.shutdown() } catch (_: Throwable) {}
            }
        }
    }

    private fun configureOfflineArabicVoice(engine: TextToSpeech?) {
        engine ?: return
        try {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    // A callback from an engine stopped during rebind must not resurrect SPEAKING.
                    if (activeUtteranceId == null) return
                    isSpeakingNow = true
                    publishTtsSpeaking(true)
                }
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == null || activeUtteranceId == null || utteranceId == activeUtteranceId) {
                        isSpeakingNow = false
                        lastSpeakEndedMs = System.currentTimeMillis()
                        abandonDuckFocus(utteranceId)
                        publishTtsSpeaking(false)
                    }
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == null || activeUtteranceId == null || utteranceId == activeUtteranceId) {
                        isSpeakingNow = false
                        lastSpeakEndedMs = System.currentTimeMillis()
                        abandonDuckFocus(utteranceId)
                        publishTtsSpeaking(false)
                    }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == null || activeUtteranceId == null || utteranceId == activeUtteranceId) {
                        isSpeakingNow = false
                        lastSpeakEndedMs = System.currentTimeMillis()
                        abandonDuckFocus(utteranceId)
                        publishTtsSpeaking(false)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == null || activeUtteranceId == null || utteranceId == activeUtteranceId) {
                        isSpeakingNow = false
                        lastSpeakEndedMs = System.currentTimeMillis()
                        abandonDuckFocus(utteranceId)
                        publishTtsSpeaking(false)
                    }
                }
            })
            val voices = engine.voices ?: emptySet()
            val offlineArabic = voices.firstOrNull {
                it.locale.language == "ar" && !it.isNetworkConnectionRequired
            }
            if (offlineArabic != null) {
                engine.voice = offlineArabic
            } else {
                engine.language = Locale("ar")
            }
            engine.setSpeechRate(1.02f)
        } catch (_: Throwable) {
        }
    }

    fun shutdown() {
        val oldEngine: TextToSpeech?
        synchronized(stateLock) {
            initGeneration.incrementAndGet()
            pendingHeadsetChunks = null
            pendingAlwaysChunks = null
            activeUtteranceId = null
            activeEnginePkg = null
            ready = false
            initInProgress.set(false)
            isSpeakingNow = false
            lastSpeakEndedMs = System.currentTimeMillis()
            oldEngine = tts
            tts = null
        }
        abandonDuckFocus()
        try {
            oldEngine?.stop()
            oldEngine?.shutdown()
        } catch (_: Throwable) {
        }
        publishTtsSpeaking(false)
    }
}
