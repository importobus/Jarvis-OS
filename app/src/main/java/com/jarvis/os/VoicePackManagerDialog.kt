package com.jarvis.os

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Obsidian Dark RTL dialog for switching STT/TTS voice engines independently,
 * downloading/installing offline Arabic voice packs (Piper Miro High / Kareem APK &
 * Whisper Base GGML model), and running live model connectivity diagnostics.
 */
object VoicePackManagerDialog {

    private const val PIPER_APK_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-apk/resolve/main/tts-engine-new/1.12.20/sherpa-onnx-1.12.20-arm64-v8a-ar-tts-engine-vits-piper-ar_JO-SA_miro-high.apk"
    private const val PIPER_KAREEM_APK_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-apk/resolve/main/tts-engine-new/1.12.20/sherpa-onnx-1.12.20-arm64-v8a-ar-tts-engine-vits-piper-ar_JO-kareem-medium.apk"
    private const val PIPER_RELEASES_URL =
        "https://k2-fsa.github.io/sherpa/onnx/tts/apk-engine.html"
    private const val PIPER_APK_FILENAME = "sherpa-onnx-1.12.20-ara-miro-high.apk"
    private const val PIPER_KAREEM_APK_FILENAME = "sherpa-onnx-1.12.20-ara-kareem-medium.apk"

    private const val WHISPER_MODEL_URL =
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
    private const val WHISPER_MODEL_FILENAME = VoiceEngineRouter.WHISPER_MODEL_FILENAME

    private const val BG_DARK = "#0B0F17"
    private const val CARD_BG = "#161E2E"
    private const val CARD_STROKE = "#243047"
    private const val ACCENT_CYAN = "#38BDF8"
    private const val INSTALLED_GREEN = "#22C55E"
    private const val INSTALLED_BG = "#122B22"
    private const val NEUTRAL_BG = "#1E293B"
    private const val WARN_AMBER = "#F59E0B"
    private const val TEXT_PRIMARY = "#F8FAFC"
    private const val TEXT_SECONDARY = "#94A3B8"
    private const val BTN_SECONDARY_BG = "#1E293B"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val piperDownloading = AtomicBoolean(false)
    private val whisperDownloading = AtomicBoolean(false)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun show(context: Context) {
        if (context is Activity && (context.isFinishing || context.isDestroyed)) return
        if (context !is Activity && !Settings.canDrawOverlays(context)) return

        val appCtx = context.applicationContext
        val cancelFlag = AtomicBoolean(false)
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        if (context !is Activity) {
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
        dialog.setOnDismissListener {
            // Detached download: keep active cellular download & .part intact when dialog closes
            cancelFlag.set(false)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(context, 16), dp(context, 18), dp(context, 16), dp(context, 16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(BG_DARK))
                cornerRadius = dp(context, 20).toFloat()
                setStroke(dp(context, 1).coerceAtLeast(1), Color.parseColor(CARD_STROKE))
            }
        }

        // Header
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            text = "إدارة محركات الصوت والحزم أوفلاين"
            setTextColor(Color.parseColor(TEXT_PRIMARY))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val closeBtn = TextView(context).apply {
            text = "إغلاق"
            gravity = Gravity.CENTER
            minHeight = dp(context, 48)
            setPadding(dp(context, 12), 0, dp(context, 12), 0)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { dialog.dismiss() }
        }
        headerRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(closeBtn)
        root.addView(headerRow)

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // Section 1A — STT Selector (محرك الاستماع)
        content.addView(sectionTitle(context, "1. محرك الاستماع (STT)"))
        val sttCard = createCard(context)
        val sttGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val sttOptions = listOf(
            SttEngineMode.GEMINI_LIVE to "Gemini Live السحابي (أعلى دقة عند الاتصال)",
            SttEngineMode.WHISPER_LOCAL to "Whisper المحلي (JNI / جسر 127.0.0.1:8081)",
            SttEngineMode.ANDROID_OFFLINE to "تعرّف أندرويد أوفلاين (سريع ومدمج)"
        )
        val currentStt = VoiceEngineRouter.getPreferredSttMode(appCtx)
        sttOptions.forEach { (mode, label) ->
            val rb = RadioButton(context).apply {
                id = View.generateViewId()
                text = label
                minHeight = dp(context, 48)
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                buttonTintList = ColorStateList.valueOf(Color.parseColor(ACCENT_CYAN))
                tag = mode
                isChecked = (mode == currentStt)
            }
            sttGroup.addView(rb)
        }
        sttGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            val selected = rb.tag as? SttEngineMode ?: return@setOnCheckedChangeListener
            VoiceEngineRouter.setPreferredSttMode(appCtx, selected)
            Toast.makeText(appCtx, "محرك الاستماع: ${rb.text}", Toast.LENGTH_SHORT).show()
        }
        sttCard.addView(sttGroup)
        content.addView(sttCard, marginBottom(context, 12))

        // Section 1B — TTS Selector (محرك النطق)
        content.addView(sectionTitle(context, "2. محرك النطق (TTS)"))
        val ttsCard = createCard(context)
        val ttsGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val ttsOptions = listOf(
            TtsEngineMode.SYSTEM_DEFAULT to "نطق النظام الافتراضي (Google / Samsung)",
            TtsEngineMode.PIPER_SHERPA_OFFLINE to "Piper / Sherpa عربي أوفلاين احترافي"
        )
        val currentTts = VoiceEngineRouter.getPreferredTtsMode(appCtx)
        ttsOptions.forEach { (mode, label) ->
            val rb = RadioButton(context).apply {
                id = View.generateViewId()
                text = label
                minHeight = dp(context, 48)
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                buttonTintList = ColorStateList.valueOf(Color.parseColor(ACCENT_CYAN))
                tag = mode
                isChecked = (mode == currentTts)
            }
            ttsGroup.addView(rb)
        }
        ttsGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            val selected = rb.tag as? TtsEngineMode ?: return@setOnCheckedChangeListener
            VoiceEngineRouter.setPreferredTtsMode(appCtx, selected)
            VoiceOutputManager.rebind(appCtx)
            Toast.makeText(appCtx, "تم ربط محرك النطق: ${rb.text}", Toast.LENGTH_SHORT).show()
        }
        ttsCard.addView(ttsGroup)
        content.addView(ttsCard, marginBottom(context, 12))

        // Section 3 — Diagnostic Card (فحص اتصال النماذج)
        content.addView(sectionTitle(context, "3. فحص اتصال النماذج"))
        val diagCard = createCard(context)
        val diagTextTv = TextView(context).apply {
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(context, 4).toFloat(), 1f)
            text = "جارٍ فحص حالة المحركات المحلية..."
        }
        val diagRefreshBtn = actionButton(context, "إعادة فحص الاتصال", primary = false)
        diagCard.addView(diagTextTv)
        diagCard.addView(diagRefreshBtn, marginTop(context, 10))
        content.addView(diagCard, marginBottom(context, 12))

        val diagTextRef = WeakReference(diagTextTv)
        val diagBtnRef = WeakReference(diagRefreshBtn)
        val runDiagnostics: () -> Unit = {
            diagBtnRef.get()?.isEnabled = false
            diagTextRef.get()?.text = "جارٍ فحص حالة المحركات المحلية..."
            Thread {
                val sherpaPkg = VoiceEngineRouter.detectInstalledSherpaArabicTts(appCtx)
                val ttsPref = VoiceEngineRouter.getPreferredTtsMode(appCtx)
                val whisperFile = VoiceEngineRouter.getWhisperModelFile(appCtx)
                val whisperExists = whisperFile.exists() && whisperFile.length() > 0L
                val whisperMb = whisperFile.length() / (1024.0 * 1024.0)
                val hasNative = LocalWhisperBridgeClient.isNativeRuntimePresent()
                val hasBridge = LocalWhisperBridgeClient.isBridgeReachable(600L)
                val hasOnDeviceStt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(appCtx)

                val piperLine = if (sherpaPkg != null) {
                    val boundNote = if (ttsPref == TtsEngineMode.PIPER_SHERPA_OFFLINE) "مرتبط ومفعّل" else "مثبّت (غير مختار كمحرك نطق)"
                    "• Piper TTS: مثبّت ✓ ($sherpaPkg — $boundNote)"
                } else {
                    "• Piper TTS: غير مثبّت"
                }

                val whisperSizeLine = if (whisperExists) {
                    val mbStr = String.format(Locale.US, "%.1f MB", whisperMb)
                    val validNote = if (whisperMb in 55.0..63.0) "سليم ✓" else "تحقق من اكتمال الملف"
                    "• ملف Whisper ($WHISPER_MODEL_FILENAME): موجود ($mbStr — $validNote)"
                } else {
                    "• ملف Whisper ($WHISPER_MODEL_FILENAME): غير محمّل"
                }

                val runtimeLine = when {
                    hasNative -> "• تشغيل Whisper: Native JNI مدمج وجاهز ✓"
                    hasBridge -> "• تشغيل Whisper: جسر محلي نشط (127.0.0.1:8081) ✓"
                    whisperExists -> "• تشغيل Whisper: الملف محمّل لكن لا يوجد جسر نشط (127.0.0.1:8081) ولا مكتبة whisper_jni بعد — سيتم التحويل تلقائياً إلى أندرويد أوفلاين."
                    else -> "• تشغيل Whisper: لا يوجد جسر محلي نشط على 127.0.0.1:8081"
                }

                val onDeviceLine = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (hasOnDeviceStt) "• Android On-Device STT: متاح ✓ (API ${Build.VERSION.SDK_INT})"
                    else "• Android On-Device STT: غير متاح على الجهاز (سيُستخدم EXTRA_PREFER_OFFLINE)"
                } else {
                    "• Android On-Device STT: يتطلب Android 12+ (سيُستخدم EXTRA_PREFER_OFFLINE)"
                }

                val report = listOf(piperLine, whisperSizeLine, runtimeLine, onDeviceLine).joinToString("\n")
                mainHandler.post {
                    if (cancelFlag.get()) return@post
                    diagTextRef.get()?.apply {
                        text = report
                        setTextColor(
                            Color.parseColor(
                                if (sherpaPkg != null && (hasNative || hasBridge || hasOnDeviceStt)) TEXT_PRIMARY
                                else WARN_AMBER
                            )
                        )
                    }
                    diagBtnRef.get()?.isEnabled = true
                }
            }.start()
        }
        diagRefreshBtn.setOnClickListener { runDiagnostics() }
        runDiagnostics()

        // Section 4 — 1-Tap Voice Pack Cards
        content.addView(sectionTitle(context, "4. حزم الصوت أوفلاين (تحميل بلمسة واحدة)"))

        // Card 1: Piper Miro High / Kareem APK
        val sherpaPkg = VoiceEngineRouter.detectInstalledSherpaArabicTts(appCtx)
        val piperCard = createCard(context)
        piperCard.addView(cardTitle(context, "صوت عربي احترافي أوفلاين (Piper Miro High / Kareem)"))
        piperCard.addView(
            cardSubtitle(
                context,
                "حزمة محرك Sherpa-ONNX 1.12.20 APK — الحجم ~79 MB\nملاحظة: تثبيت صوت Kareem يستبدل صوت Miro لأن كليهما يستخدم نفس المعرّف (com.k2fsa.sherpa.onnx.tts.engine)."
            )
        )
        val piperBadge = statusBadge(
            context,
            if (sherpaPkg != null) "مثبّت وجاهز ✓" else "غير مثبّت",
            sherpaPkg != null
        )
        piperCard.addView(piperBadge, marginTop(context, 8))

        val piperProgress = createProgressBar(context)
        val piperStatusTv = progressLabel(context)
        piperCard.addView(piperProgress, marginTop(context, 10))
        piperCard.addView(piperStatusTv)

        val piperDownloadBtn = actionButton(
            context,
            if (sherpaPkg != null) "إعادة تحميل Miro High (~79 MB)" else "تحميل وتثبيت Miro High (~79 MB)",
            primary = true
        )
        val piperKareemBtn = actionButton(
            context,
            "تحميل Kareem Medium (بديل يستبدل Miro)",
            primary = false
        )
        val piperFallbackBtn = actionButton(
            context,
            "فتح صفحة الإصدارات الرسمية (بديل)",
            primary = false
        )

        val piperProgressRef = WeakReference(piperProgress)
        val piperStatusRef = WeakReference(piperStatusTv)
        val piperBtnRef = WeakReference(piperDownloadBtn)
        val piperKareemBtnRef = WeakReference(piperKareemBtn)
        val piperBadgeRef = WeakReference(piperBadge)

        fun startPiperDownload(url: String, filename: String, label: String) {
            if (!piperDownloading.compareAndSet(false, true)) {
                Toast.makeText(appCtx, "التحميل جارٍ بالفعل...", Toast.LENGTH_SHORT).show()
                return
            }
            val destDir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(destDir, filename)
            piperBtnRef.get()?.isEnabled = false
            piperKareemBtnRef.get()?.isEnabled = false
            piperProgressRef.get()?.apply {
                visibility = View.VISIBLE
                progress = 0
            }
            piperStatusRef.get()?.apply {
                visibility = View.VISIBLE
                text = "جارٍ التحميل ($label)... 0%"
            }

            downloadFileAsync(
                appCtx = appCtx,
                url = url,
                destFile = apkFile,
                bannerTitle = "تحميل صوت $label",
                cancelFlag = cancelFlag,
                onProgress = { pct ->
                    piperProgressRef.get()?.progress = pct
                    piperStatusRef.get()?.text = "جارٍ التحميل ($label)... $pct%"
                },
                onComplete = { file ->
                    piperDownloading.set(false)
                    piperBtnRef.get()?.isEnabled = true
                    piperKareemBtnRef.get()?.isEnabled = true
                    piperProgressRef.get()?.progress = 100
                    piperStatusRef.get()?.text = "اكتمل التحميل — جارٍ فتح مثبت النظام..."
                    piperBadgeRef.get()?.let { updateBadgeState(it, "تم التحميل ✓", true) }
                    launchApkInstaller(appCtx, file)
                },
                onError = { err ->
                    piperDownloading.set(false)
                    piperBtnRef.get()?.isEnabled = true
                    piperKareemBtnRef.get()?.isEnabled = true
                    piperStatusRef.get()?.text = "تعذّر التحميل: $err"
                    Toast.makeText(appCtx, "تعذّر تحميل حزمة Piper: $err", Toast.LENGTH_LONG).show()
                }
            )
        }

        piperDownloadBtn.setOnClickListener {
            startPiperDownload(PIPER_APK_URL, PIPER_APK_FILENAME, "Piper Miro High")
        }
        piperKareemBtn.setOnClickListener {
            startPiperDownload(PIPER_KAREEM_APK_URL, PIPER_KAREEM_APK_FILENAME, "Piper Kareem")
        }
        piperFallbackBtn.setOnClickListener {
            openExternalUrl(appCtx, PIPER_RELEASES_URL)
        }
        piperCard.addView(piperDownloadBtn, marginTop(context, 10))
        piperCard.addView(piperKareemBtn, marginTop(context, 8))
        piperCard.addView(piperFallbackBtn, marginTop(context, 8))
        content.addView(piperCard, marginBottom(context, 12))

        // Card 2: Whisper Base GGML Model
        val whisperFile = VoiceEngineRouter.getWhisperModelFile(appCtx)
        val whisperInstalled = VoiceEngineRouter.isWhisperModelDownloaded(appCtx)
        val whisperCard = createCard(context)
        whisperCard.addView(cardTitle(context, "نموذج Whisper Base العربي أوفلاين"))
        whisperCard.addView(cardSubtitle(context, "$WHISPER_MODEL_FILENAME — الحجم ~57–60 MB"))
        val whisperBadge = statusBadge(
            context,
            if (whisperInstalled) "مثبّت محلياً ✓" else "غير محمّل",
            whisperInstalled
        )
        whisperCard.addView(whisperBadge, marginTop(context, 8))

        val whisperProgress = createProgressBar(context)
        val whisperStatusTv = progressLabel(context)
        whisperCard.addView(whisperProgress, marginTop(context, 10))
        whisperCard.addView(whisperStatusTv)

        val whisperDownloadBtn = actionButton(
            context,
            if (whisperInstalled) "إعادة تحميل النموذج" else "تحميل النموذج",
            primary = true
        )

        val whisperProgressRef = WeakReference(whisperProgress)
        val whisperStatusRef = WeakReference(whisperStatusTv)
        val whisperBtnRef = WeakReference(whisperDownloadBtn)
        val whisperBadgeRef = WeakReference(whisperBadge)

        whisperDownloadBtn.setOnClickListener {
            if (!whisperDownloading.compareAndSet(false, true)) {
                Toast.makeText(appCtx, "التحميل جارٍ بالفعل...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            whisperBtnRef.get()?.isEnabled = false
            whisperProgressRef.get()?.apply {
                visibility = View.VISIBLE
                progress = 0
            }
            whisperStatusRef.get()?.apply {
                visibility = View.VISIBLE
                text = "جارٍ التحميل... 0%"
            }

            downloadFileAsync(
                appCtx = appCtx,
                url = WHISPER_MODEL_URL,
                destFile = whisperFile,
                bannerTitle = "تحميل نموذج Whisper العربي",
                cancelFlag = cancelFlag,
                onProgress = { pct ->
                    whisperProgressRef.get()?.progress = pct
                    whisperStatusRef.get()?.text = "جارٍ التحميل... $pct%"
                },
                onComplete = { _ ->
                    whisperDownloading.set(false)
                    whisperBtnRef.get()?.isEnabled = true
                    whisperProgressRef.get()?.progress = 100
                    whisperStatusRef.get()?.text = "تم الحفظ محلياً ✓ (تحقق من حالة الجسر في بطاقة الفحص)"
                    whisperBadgeRef.get()?.let { updateBadgeState(it, "مثبّت محلياً ✓", true) }
                    Toast.makeText(appCtx, "تم تحميل نموذج Whisper بنجاح ✓", Toast.LENGTH_SHORT).show()
                    runDiagnostics()
                },
                onError = { err ->
                    whisperDownloading.set(false)
                    whisperBtnRef.get()?.isEnabled = true
                    whisperStatusRef.get()?.text = "تعذّر التحميل: $err"
                    Toast.makeText(appCtx, "تعذّر تحميل نموذج Whisper: $err", Toast.LENGTH_LONG).show()
                }
            )
        }
        whisperCard.addView(whisperDownloadBtn, marginTop(context, 10))
        content.addView(whisperCard, marginBottom(context, 12))

        // Quick Test & System TTS Settings
        val testBtn = actionButton(context, "اختبار النطق العربي الآن", primary = true)
        testBtn.setOnClickListener {
            VoiceOutputManager.speakAlways(
                appCtx,
                "مرحباً، هذا اختبار للنطق العربي الاحترافي في نظام جارفيس. الساعة الآن 12:30 والسعر 150 دولاراً."
            )
        }
        val settingsBtn = actionButton(context, "فتح إعدادات نطق النظام", primary = false)
        settingsBtn.setOnClickListener {
            try {
                val intent = Intent("com.android.settings.TTS_SETTINGS").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(intent)
            } catch (_: Throwable) {
                Toast.makeText(appCtx, "تعذّر فتح إعدادات النطق على هذا الجهاز.", Toast.LENGTH_SHORT).show()
            }
        }
        content.addView(testBtn, marginTop(context, 4))
        content.addView(settingsBtn, marginTop(context, 8))

        dialog.setContentView(root)
        val dm = context.resources.displayMetrics
        val widthPx = (dm.widthPixels * 0.94f).toInt()
        val maxHeightPx = (dm.heightPixels * 0.86f).toInt()
        dialog.window?.setLayout(widthPx, maxHeightPx)
        dialog.show()
    }

    private fun downloadFileAsync(
        appCtx: Context,
        url: String,
        destFile: File,
        bannerTitle: String,
        cancelFlag: AtomicBoolean,
        onProgress: (Int) -> Unit,
        onComplete: (File) -> Unit,
        onError: (String) -> Unit
    ) {
        Thread {
            val partFile = File(destFile.parentFile, "${destFile.name}.part")
            try {
                destFile.parentFile?.mkdirs()
                val existingBytes = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
                val reqBuilder = Request.Builder().url(url)
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 206) {
                        throw IllegalStateException("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IllegalStateException("استجابة فارغة")
                    val isPartialAppend = response.code == 206 && existingBytes > 0L
                    val contentLen = body.contentLength()
                    val totalBytes = if (contentLen > 0L) {
                        if (isPartialAppend) existingBytes + contentLen else contentLen
                    } else -1L
                    var downloaded = if (isPartialAppend) existingBytes else 0L
                    var lastPct = -1
                    var lastBannerPct = -5
                    var lastBannerTimeMs = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, isPartialAppend).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (cancelFlag.get()) {
                                    throw IllegalStateException("تم الإلغاء")
                                }
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (totalBytes > 0) {
                                    val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        val now = System.currentTimeMillis()
                                        val shouldUpdateBanner = (pct - lastBannerPct >= 5) ||
                                            (now - lastBannerTimeMs >= 250L) ||
                                            pct == 100
                                        if (shouldUpdateBanner) {
                                            lastBannerPct = pct
                                            lastBannerTimeMs = now
                                        }
                                        mainHandler.post {
                                            if (!cancelFlag.get()) {
                                                try { onProgress(pct) } catch (_: Throwable) {}
                                            }
                                            if (shouldUpdateBanner) {
                                                JarvisDynamicIslandOverlay.showProgressBanner(appCtx, bannerTitle, pct)
                                            }
                                        }
                                    }
                                }
                            }
                            output.flush()
                        }
                    }
                }
                if (cancelFlag.get()) {
                    try { partFile.delete() } catch (_: Throwable) {}
                    mainHandler.post {
                        try { onError("تم الإلغاء") } catch (_: Throwable) {}
                    }
                    return@Thread
                }
                if (destFile.exists()) destFile.delete()
                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
                mainHandler.post {
                    JarvisDynamicIslandOverlay.showProgressBanner(appCtx, bannerTitle, 100)
                    try { onComplete(destFile) } catch (_: Throwable) {}
                }
            } catch (t: Throwable) {
                // Keep .part file for HTTP Range resume on Yemen cellular drop
                val msg = t.message?.take(80) ?: "خطأ غير معروف"
                mainHandler.post {
                    try { onError(msg) } catch (_: Throwable) {}
                }
            }
        }.start()
    }

    private fun updateBadgeState(badge: TextView, text: String, installed: Boolean) {
        badge.text = text
        badge.setTextColor(Color.parseColor(if (installed) INSTALLED_GREEN else TEXT_SECONDARY))
        val bg = badge.background as? GradientDrawable
        if (bg != null) {
            bg.setColor(Color.parseColor(if (installed) INSTALLED_BG else NEUTRAL_BG))
        } else {
            badge.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (installed) INSTALLED_BG else NEUTRAL_BG))
                cornerRadius = dp(badge.context, 99).toFloat()
            }
        }
    }

    private fun launchApkInstaller(context: Context, apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Toast.makeText(context, "اسمح بتثبيت التطبيقات من JARVIS أولاً ثم أعد التثبيت.", Toast.LENGTH_LONG).show()
                context.startActivity(permIntent)
                return
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (t: Throwable) {
            Toast.makeText(
                context,
                "تعذّر تشغيل المثبّت: ${t.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openExternalUrl(context: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(context, "تعذّر فتح الرابط.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sectionTitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor(ACCENT_CYAN))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(context, 10), 0, dp(context, 6))
    }

    private fun createCard(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 14))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(CARD_BG))
            cornerRadius = dp(context, 14).toFloat()
            setStroke(dp(context, 1).coerceAtLeast(1), Color.parseColor(CARD_STROKE))
        }
    }

    private fun cardTitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor(TEXT_PRIMARY))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun cardSubtitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.parseColor(TEXT_SECONDARY))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setPadding(0, dp(context, 4), 0, 0)
    }

    private fun statusBadge(context: Context, text: String, installed: Boolean): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(Color.parseColor(if (installed) INSTALLED_GREEN else TEXT_SECONDARY))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (installed) INSTALLED_BG else NEUTRAL_BG))
                cornerRadius = dp(context, 99).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

    private fun createProgressBar(context: Context): ProgressBar =
        ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(Color.parseColor(ACCENT_CYAN))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#243047"))
        }

    private fun progressLabel(context: Context): TextView = TextView(context).apply {
        setTextColor(Color.parseColor(TEXT_SECONDARY))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        visibility = View.GONE
        setPadding(0, dp(context, 4), 0, 0)
    }

    private fun actionButton(context: Context, label: String, primary: Boolean): TextView =
        TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            minHeight = dp(context, 48)
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            setTextColor(Color.parseColor(if (primary) BG_DARK else TEXT_PRIMARY))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (primary) ACCENT_CYAN else BTN_SECONDARY_BG))
                cornerRadius = dp(context, 12).toFloat()
                if (!primary) {
                    setStroke(dp(context, 1).coerceAtLeast(1), Color.parseColor(CARD_STROKE))
                }
            }
        }

    private fun marginTop(context: Context, dpVal: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, dpVal) }

    private fun marginBottom(context: Context, dpVal: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(context, dpVal) }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
