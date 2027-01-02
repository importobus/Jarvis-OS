package com.jarvis.os

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Opt-in wake-word monitor ("يا جارفيس" / "جارفيس" / "Jarvis")
 * Hardened in v2.1.0:
 * - Lazy mainHandler for JVM test safety.
 * - Stops after 3 consecutive hard errors instead of infinite beep loops.
 * - Pauses automatically during Gemini Live, active phone calls, and TTS playback (+600ms echo guard).
 */
class WakeWordMonitor(
    private val context: Context,
    private val onWakeCommand: (String) -> Unit,
    private val onState: (String) -> Unit
) {
    private val handler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var active = false
    private var voiceInput: VoiceInputManager? = null
    private var consecutiveErrors = 0

    private val wakePrefixes = listOf("يا جارفيس", "يا جارفس", "ياجرفيس", "يا جرفيس", "جارفيس", "جارفس", "جرفيس", "hey jarvis", "jarvis")

    fun isActive(): Boolean = active

    fun start() {
        if (active) return
        active = true
        consecutiveErrors = 0
        onState("🎙️ وضع «يا جارفيس» نشط — قل: يا جارفيس + أمرك")
        scheduleNextListen(200L)
    }

    fun stop() {
        active = false
        consecutiveErrors = 0
        handler.removeCallbacksAndMessages(null)
        voiceInput?.stopListening()
        voiceInput = null
        onState("تم إيقاف وضع «يا جارفيس».")
    }

    private fun isAudioBusy(): Boolean {
        if (GeminiLiveClient.isActive()) return true
        if (VoiceOutputManager.isSpeakingNow) return true
        val echoGuardMs = if (VoiceOutputManager.isHeadsetConnected(context)) 900L else 1_100L
        if (System.currentTimeMillis() - VoiceOutputManager.lastSpeakEndedMs < echoGuardMs) return true
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
        } catch (_: Throwable) {
            false
        }
    }

    private fun scheduleNextListen(delayMs: Long) {
        if (!active) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (!active) return@postDelayed
            if (isAudioBusy()) {
                scheduleNextListen(1_000L)
                return@postDelayed
            }
            voiceInput?.stopListening()
            val mgr = VoiceInputManager(
                context = context,
                onResult = result@{ heard ->
                    if (!active) return@result
                    consecutiveErrors = 0
                    val norm = PhoneContactsHelper.normalizeForCmd(heard)
                    val matched = wakePrefixes.firstOrNull { norm.contains(it) }
                    if (matched != null) {
                        val idx = norm.indexOf(matched)
                        val cmd = norm.substring((idx + matched.length).coerceAtMost(norm.length)).trim()
                        if (cmd.isNotEmpty()) {
                            onWakeCommand(cmd)
                        } else {
                            onState("🎙️ سمعتك — قل أمرك مباشرة بعد «يا جارفيس»")
                        }
                    }
                    scheduleNextListen(1_200L)
                },
                onStatus = { /* quiet while listening */ },
                onError = error@{ errMsg ->
                    if (!active) return@error
                    val isSilence = errMsg.contains("بدون كلام") || errMsg.contains("كلاماً واضحاً") || errMsg.contains("لم أسمع")
                    if (isSilence) {
                        consecutiveErrors = 0
                        scheduleNextListen(2_200L)
                    } else {
                        consecutiveErrors++
                        if (consecutiveErrors >= 3) {
                            active = false
                            voiceInput?.stopListening()
                            voiceInput = null
                            onState("تم إيقاف «يا جارفيس» تلقائياً لمنع التكرار: $errMsg\n(جرّب زر الميكروفون مباشرة أو تأكد من تفعيل خدمة Google الصوتية).")
                        } else {
                            val backoffMs = (2_000L shl (consecutiveErrors - 1)).coerceAtMost(8_000L)
                            scheduleNextListen(backoffMs)
                        }
                    }
                }
            )
            voiceInput = mgr
            mgr.startListening()
        }, delayMs)
    }
}
