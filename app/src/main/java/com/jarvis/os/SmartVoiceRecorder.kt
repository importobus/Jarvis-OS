package com.jarvis.os

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Lightweight Push-to-Talk AAC (.m4a) voice recorder for Gemini Audio command execution.
 * Records 16kHz mono @ 16kbps (~2 KB/sec) so Yemeni Arabic + mixed English commands
 * are understood accurately by Gemini Audio without downloading 500MB local models.
 */
class SmartVoiceRecorder(private val context: Context) {
    private val lock = Any()
    private var recorder: MediaRecorder? = null
    private var outFile: File? = null
    private var focusRequest: AudioFocusRequest? = null
    @Volatile private var recording = false
    @Volatile private var maxDurationHit = false
    private var startedAtMs = 0L

    fun getNormalizedAmplitude(): Float {
        synchronized(lock) {
            if (!recording) return 0f
            val amp = try { recorder?.maxAmplitude ?: 0 } catch (_: Throwable) { 0 }
            return (amp / 18_000f).coerceIn(0f, 1f)
        }
    }

    private fun requestFocus() {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } catch (_: Throwable) {}
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.abandonAudioFocusRequest(req)
        } catch (_: Throwable) {}
    }

    private fun pruneOldVoiceCache(dir: File) {
        val cutoff = System.currentTimeMillis() - 3_600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".m4a") && f.lastModified() < cutoff) {
                try { f.delete() } catch (_: Throwable) {}
            }
        }
    }

    fun isRecording(): Boolean = recording

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun start(onMaxDurationReached: (() -> Unit)? = null): Pair<Boolean, String> {
        if (!hasAudioPermission()) {
            return false to "امنح إذن الميكروفون (RECORD_AUDIO) أولاً."
        }
        if (recording) return true to "التسجيل نشط بالفعل..."
        if (GeminiLiveClient.isActive()) {
            GeminiLiveClient.stop("تم إيقاف البث الحي لبدء التسجيل الصوتي.")
        }
        VoiceOutputManager.stop()
        return synchronized(lock) {
        try {
            requestFocus()
            val dir = File(context.cacheDir, "voice_cmds").apply { if (!exists()) mkdirs() }
            pruneOldVoiceCache(dir)
            val file = File(dir, "cmd_${System.currentTimeMillis()}.m4a")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            mr.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(16_000)
            mr.setAudioEncodingBitRate(16_000)
            mr.setAudioChannels(1)
            maxDurationHit = false
            mr.setMaxDuration(30_000)
            mr.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    maxDurationHit = true
                    onMaxDurationReached?.invoke()
                }
            }
            mr.setOutputFile(file.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            outFile = file
            recording = true
            startedAtMs = System.currentTimeMillis()
            true to "🎙️ جاري الاستماع بصوت Gemini الذكي... اضغط مجدداً للإرسال"
        } catch (t: Throwable) {
            abandonFocus()
            cancel()
            JarvisDb.getInstance(context).logCrash("SmartVoiceRec", "${t.javaClass.simpleName}: ${t.message}")
            false to "تعذر بدء التسجيل الصوتي: ${t.message}"
        }
        }
    }

    fun stopAndGetFile(): Pair<File?, String> {
        synchronized(lock) {
        if (!recording) return null to "لم يكن التسجيل نشطاً."
        val elapsedMs = System.currentTimeMillis() - startedAtMs
        val mr = recorder
        val f = outFile
        recorder = null
        outFile = null
        recording = false
        abandonFocus()
        try {
            if (!maxDurationHit) mr?.stop()
        } catch (t: Throwable) {
            JarvisDb.getInstance(context).logCrash("SmartVoiceStop", "${t.javaClass.simpleName}: ${t.message}")
            try { f?.delete() } catch (_: Throwable) {}
            try { mr?.release() } catch (_: Throwable) {}
            return null to "التسجيل قصير جداً أو لم يُلتقط صوت — حاول مجدداً."
        }
        try { mr?.release() } catch (_: Throwable) {}

        if (elapsedMs < 350L || f == null || !f.exists() || f.length() < 400L) {
            try { f?.delete() } catch (_: Throwable) {}
            return null to "التسجيل قصير جداً — تكلّم بوضوح لمدة ثانية على الأقل."
        }
        return f to "تم التقاط الصوت (${f.length() / 1024} KB) — جاري الفهم عبر Gemini..."
        }
    }

    fun cancel() = synchronized(lock) {
        val mr = recorder
        val f = outFile
        recorder = null
        outFile = null
        val hitMax = maxDurationHit
        maxDurationHit = false
        recording = false
        abandonFocus()
        try { if (!hitMax) mr?.stop() } catch (_: Throwable) {}
        try { mr?.release() } catch (_: Throwable) {}
        try { f?.delete() } catch (_: Throwable) {}
    }
}
