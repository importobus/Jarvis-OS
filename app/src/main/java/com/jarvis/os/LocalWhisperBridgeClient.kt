package com.jarvis.os

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local Whisper STT client supporting:
 * 1) Optional native JNI runtime (`libwhisper_jni.so`) if bundled in the APK.
 * 2) Local HTTP whisper.cpp server bridge at `http://127.0.0.1:8081/inference`.
 *
 * Uses existing `okhttp:4.12.0` + Android `AudioRecord` (16kHz mono PCM16 -> 44-byte WAV).
 */
object LocalWhisperBridgeClient {

    const val DEFAULT_BASE_URL = "http://127.0.0.1:8081"
    const val INFERENCE_URL = "$DEFAULT_BASE_URL/inference"
    const val DEFAULT_SAMPLE_RATE = 16000

    @Volatile private var nativeChecked = false
    @Volatile private var nativeAvailable = false
    private val nativeLock = Any()

    private val recording = AtomicBoolean(false)
    private const val MAX_PCM_DURATION_MS = 30_000L
    private const val MAX_PCM_BYTES = DEFAULT_SAMPLE_RATE * 2 * 30 // 30s of 16kHz mono PCM16 (~960 KB)

    @Volatile private var activeAudioRecord: AudioRecord? = null
    @Volatile private var activePcmStream: BoundedByteSink? = null
    @Volatile private var activeRecordThread: Thread? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .proxy(java.net.Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /**
     * Checks once whether the native `whisper_jni` shared library is bundled and loadable.
     * Safely returns `false` if the `.so` is not yet packaged in the APK.
     */
    fun isNativeRuntimePresent(): Boolean {
        if (nativeChecked) return nativeAvailable
        synchronized(nativeLock) {
            if (!nativeChecked) {
                nativeAvailable = runCatching { System.loadLibrary("whisper_jni") }.isSuccess
                nativeChecked = true
            }
            return nativeAvailable
        }
    }

    /**
     * Probes the local whisper.cpp HTTP bridge via `GET http://127.0.0.1:8081/`.
     */
    fun isBridgeReachable(timeoutMs: Long = 600L): Boolean {
        val safeTimeout = timeoutMs.coerceAtLeast(100L)
        return try {
            val probeClient = httpClient.newBuilder()
                .connectTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .readTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .callTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("$DEFAULT_BASE_URL/")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isRecording(): Boolean = recording.get()

    /**
     * Starts capturing 16kHz mono PCM16 audio into memory.
     * Caller must hold `RECORD_AUDIO` permission.
     */
    @SuppressLint("MissingPermission")
    fun startRecording(sampleRate: Int = DEFAULT_SAMPLE_RATE): Pair<Boolean, String> {
        if (!recording.compareAndSet(false, true)) {
            return false to "التسجيل المحلي جارٍ بالفعل."
        }
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            recording.set(false)
            return false to "تعذّر تهيئة مسجّل الصوت (16kHz PCM16)."
        }
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (t: Throwable) {
            recording.set(false)
            return false to "فشل فتح الميكروفون: ${t.message ?: "خطأ غير معروف"}"
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (_: Throwable) {}
            recording.set(false)
            return false to "مسجّل الصوت غير مهيّأ."
        }

        val pcmOut = BoundedByteSink(maxBytes = MAX_PCM_BYTES, maxDurationMs = MAX_PCM_DURATION_MS)
        activeAudioRecord = rec
        activePcmStream = pcmOut
        try {
            rec.startRecording()
        } catch (t: Throwable) {
            try { rec.release() } catch (_: Throwable) {}
            activeAudioRecord = null
            activePcmStream = null
            recording.set(false)
            return false to "فشل بدء التسجيل: ${t.message ?: "خطأ غير معروف"}"
        }

        val thread = Thread {
            val buf = ByteArray(minBuf.coerceAtLeast(2048))
            try {
                while (recording.get()) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0) {
                        try {
                            pcmOut.write(buf, 0, read)
                        } catch (_: Throwable) {
                            recording.set(false)
                            break
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }.apply {
            name = "JarvisWhisperRec"
            start()
        }
        activeRecordThread = thread
        return true to "جارٍ التسجيل لـ Whisper المحلي... تحدّث الآن"
    }

    /**
     * Stops an active PCM16 recording and writes a 44-byte RIFF/WAVE file.
     */
    fun stopAndWriteWav(outFile: File, sampleRate: Int = DEFAULT_SAMPLE_RATE): Pair<File?, String> {
        if (!recording.compareAndSet(true, false)) {
            return null to "لا يوجد تسجيل نشط."
        }
        val rec = activeAudioRecord
        val thread = activeRecordThread
        val pcmOut = activePcmStream
        activeAudioRecord = null
        activeRecordThread = null
        activePcmStream = null

        try { rec?.stop() } catch (_: Throwable) {}
        try { thread?.join(600L) } catch (_: Throwable) {}
        try { rec?.release() } catch (_: Throwable) {}

        val pcmBytes = pcmOut?.toByteArray() ?: ByteArray(0)
        if (pcmBytes.size < 3200) {
            return null to "التسجيل قصير جداً."
        }
        return try {
            writePcm16ToWav(pcmBytes, outFile, sampleRate)
            outFile to "جارٍ تحويل الصوت عبر Whisper المحلي..."
        } catch (t: Throwable) {
            null to "فشل حفظ ملف الصوت: ${t.message ?: "خطأ غير معروف"}"
        }
    }

    fun cancelRecording() {
        if (!recording.compareAndSet(true, false)) return
        val rec = activeAudioRecord
        val thread = activeRecordThread
        activeAudioRecord = null
        activeRecordThread = null
        activePcmStream = null
        try { rec?.stop() } catch (_: Throwable) {}
        try { thread?.join(400L) } catch (_: Throwable) {}
        try { rec?.release() } catch (_: Throwable) {}
    }

    /**
     * Sends a 16kHz mono WAV file to `POST http://127.0.0.1:8081/inference`.
     * Returns `true to transcript` on success or `false to arabicError` on failure.
     */
    fun transcribeWavFile(wavFile: File): Pair<Boolean, String> {
        if (!wavFile.exists() || wavFile.length() <= 44L) {
            return false to "ملف الصوت غير صالح أو فارغ."
        }
        return try {
            val fileBody = wavFile.asRequestBody("audio/wav".toMediaType())
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", wavFile.name, fileBody)
                .addFormDataPart("language", "ar")
                .addFormDataPart("response_format", "json")
                .addFormDataPart("temperature", "0.0")
                .build()
            val req = Request.Builder()
                .url(INFERENCE_URL)
                .post(multipart)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string()?.trim().orEmpty()
                if (!resp.isSuccessful) {
                    return false to "خادم Whisper المحلي أعاد الخطأ HTTP ${resp.code}."
                }
                val transcript = parseTranscript(rawBody)
                if (transcript.isBlank()) {
                    false to "لم يتم التعرّف على كلام واضح عبر Whisper المحلي."
                } else {
                    true to transcript
                }
            }
        } catch (t: Throwable) {
            false to "تعذّر الاتصال بجسر Whisper المحلي (127.0.0.1:8081): ${t.message ?: "خطأ غير معروف"}"
        }
    }

    private fun parseTranscript(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            if (rawBody.startsWith("{")) {
                JSONObject(rawBody).optString("text", "").trim()
            } else {
                rawBody
            }
        } catch (_: Throwable) {
            rawBody
        }
    }

    /**
     * Pure-JVM helper: wraps raw mono 16-bit little-endian PCM bytes with a standard 44-byte WAV header.
     */
    fun writePcm16ToWav(pcmBytes: ByteArray, outFile: File, sampleRate: Int = DEFAULT_SAMPLE_RATE) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = pcmBytes.size
        val chunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            // RIFF header
            put('R'.code.toByte())
            put('I'.code.toByte())
            put('F'.code.toByte())
            put('F'.code.toByte())
            putInt(chunkSize)
            put('W'.code.toByte())
            put('A'.code.toByte())
            put('V'.code.toByte())
            put('E'.code.toByte())
            // fmt subchunk
            put('f'.code.toByte())
            put('m'.code.toByte())
            put('t'.code.toByte())
            put(' '.code.toByte())
            putInt(16) // PCM subchunk size
            putShort(1.toShort()) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            // data subchunk
            put('d'.code.toByte())
            put('a'.code.toByte())
            put('t'.code.toByte())
            put('a'.code.toByte())
            putInt(dataSize)
        }.array()

        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
            fos.write(header)
            fos.write(pcmBytes)
            fos.flush()
        }
    }
}
