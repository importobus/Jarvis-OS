package com.jarvis.os

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

class VoiceInputManager(
    private val context: Context,
    private val onResult: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onAmplitude: ((Float) -> Unit)? = null
) {
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var listening = false

    fun isListening(): Boolean = listening

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun startListening() {
        runOnMain { startListeningInternal() }
    }

    private fun startListeningInternal() {
        val preferredStt = VoiceEngineRouter.getEffectiveSttMode(context)
        val offlineSttActive = preferredStt != SttEngineMode.GEMINI_LIVE
        val onDeviceAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && runCatching {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        }.getOrDefault(false)
        val useOnDeviceApi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            offlineSttActive && onDeviceAvailable
        val offlineMode = JarvisFeatureFlags.ensureLoaded(context).offlineAssistantMode

        // An offline preference must fail clearly rather than silently creating
        // a network-backed SpeechRecognizer on devices without on-device STT.
        if (offlineMode && offlineSttActive && !useOnDeviceApi) {
            onError("التعرف الأوفلاين المثبت غير متاح على هذا الجهاز. لم يتم استخدام مزود سحابي بديلًا.")
            return
        }
        if (!useOnDeviceApi && !runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)) {
            onError("خدمة التعرف على الصوت غير متاحة على هذا الجهاز.")
            return
        }
        if (GeminiLiveClient.isActive()) {
            GeminiLiveClient.stop("تم إيقاف البث الحي لبدء الإدخال الصوتي.")
        }
        VoiceOutputManager.stop()
        stopListeningInternal()
        val sr = if (useOnDeviceApi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                listening = true
                onStatus(
                    if (useOnDeviceApi) "استمع الآن (أوفلاين)... تحدّث بالعربية"
                    else "استمع الآن... تحدّث بالعربية"
                )
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                onAmplitude?.invoke(AiVoiceOrbView.normalizeRmsDb(rmsdB))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                onStatus("جاري تحويل الصوت لنص...")
            }

            override fun onError(error: Int) {
                listening = false
                try { recognizer?.destroy() } catch (_: Throwable) {}
                recognizer = null
                onError(VoiceErrorMapper.mapSpeechRecognizerError(error))
            }

            override fun onResults(results: Bundle?) {
                listening = false
                try { recognizer?.destroy() } catch (_: Throwable) {}
                recognizer = null
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull()?.trim().orEmpty()
                if (best.isNotEmpty()) {
                    onResult(best)
                } else {
                    onError("لم يُرجع أي نص.")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!p.isNullOrBlank()) onStatus("... $p")
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            if (useOnDeviceApi) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
        try {
            sr.startListening(intent)
        } catch (t: Throwable) {
            stopListeningInternal()
            onError("فشل تشغيل الميكروفون: ${t.message}")
        }
    }

    fun stopListening() {
        runOnMain { stopListeningInternal() }
    }

    private fun stopListeningInternal() {
        listening = false
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Throwable) {
        }
        recognizer = null
    }
}
