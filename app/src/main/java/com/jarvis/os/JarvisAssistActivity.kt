package com.jarvis.os

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.speech.SpeechRecognizer
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jarvis.os.ui.cp07.Cp07ContextMode
import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07LiquidCoreView
import com.jarvis.os.ui.cp07.Cp07SystemState
import java.io.File
import java.util.concurrent.Executors

/**
 * Full-Screen Reference 1 Middle Voice HUD (v2.9.0 Obsidian Dark / Core C7).
 * - 3-part RTL top bar (btnVoiceBack, tvVoiceTitle + tvAssistHealth, btnVoiceMore)
 * - Centered 240dp voiceOrbSlot with GPU Cp07LiquidCoreView + zero-GPU AiVoiceOrbView fallback
 * - Open-canvas two-tone transcript (#FFFFFF confirmed + #6E7385 interim tail)
 * - 3-button bottom Voice Dock (48dp Read Screen, concentric 96/72/50dp white Mic, 48dp Close)
 * - Collapsible assistInputBarHost (hidden by default; toggled via btnVoiceMore or ReadScreen long-press)
 */
class JarvisAssistActivity : AppCompatActivity() {

    private lateinit var tvAssistHealth: TextView
    private lateinit var assistSupervisorBanner: LinearLayout
    private lateinit var tvAssistSupervisorInfo: TextView
    private lateinit var btnAssistMute: Button
    private lateinit var tvAssistMuteLabel: TextView
    private lateinit var btnAssistReadScreen: Button
    private lateinit var etAssistInput: EditText
    private lateinit var tvAssistResponse: TextView
    private lateinit var btnAssistConfirm: Button
    private var assistInputBarHost: LinearLayout? = null
    private var orbAssist: AiVoiceOrbView? = null
    private var cp07VoiceCore: Cp07LiquidCoreView? = null
    private var useGpuCore: Boolean = false
    private var assistOrbState: AiVoiceOrbView.OrbState = AiVoiceOrbView.OrbState.IDLE
    private var assistAudioRms: Float = 0f
    private var organismPresentationListener: ((OrganismStateBus.State) -> Unit)? = null

    private lateinit var smartRecorder: SmartVoiceRecorder
    private lateinit var offlineVoiceManager: VoiceInputManager
    private val assistExecutor = Executors.newSingleThreadExecutor()
    private var pendingApproval: PendingApproval? = null
    private var approvalCancellationRegistration: (() -> Unit)? = null
    private var capturedScreenContext: String? = null
    private var handedOffToLivePill: Boolean = false

    private val liveListener = object : GeminiLiveClient.Listener {
        override fun onStateChanged(state: GeminiLiveClient.LiveState, statusText: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val activeOrConnecting = state == GeminiLiveClient.LiveState.ACTIVE ||
                    state == GeminiLiveClient.LiveState.CONNECTING
                updateMuteVisual(activeOrConnecting, if (activeOrConnecting) "إيقاف البث" else "تحدّث")
                if (statusText.isNotBlank()) {
                    renderTwoToneTranscript(cleanMd(statusText), "")
                }
                tvAssistHealth.text = when (state) {
                    GeminiLiveClient.LiveState.ACTIVE -> "تفضل، أنا أستمع إليك"
                    GeminiLiveClient.LiveState.CONNECTING -> "جارٍ الاتصال..."
                    else -> currentHealthSubtitle()
                }
                setVoiceOrbState(
                    when (state) {
                        GeminiLiveClient.LiveState.ACTIVE -> AiVoiceOrbView.OrbState.LIVE
                        GeminiLiveClient.LiveState.CONNECTING -> AiVoiceOrbView.OrbState.THINKING
                        else -> AiVoiceOrbView.OrbState.IDLE
                    }
                )
            }
        }

        override fun onUserTranscript(text: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderTwoToneTranscript("أنت: ", cleanMd(text))
            }
        }

        override fun onModelTranscript(text: String, isFinal: Boolean) {
            if (text.isBlank()) return
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val cleaned = cleanMd(text)
                if (isFinal) {
                    renderTwoToneTranscript(cleaned, "")
                } else {
                    renderTwoToneTranscript("", cleaned)
                }
            }
        }

        override fun onAudioAmplitude(level: Float) {
            setVoiceAudioRms(level)
        }

        override fun onError(message: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                updateMuteVisual(false, "تحدّث")
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                renderTwoToneTranscript("⚠️ ${cleanMd(message)}", "")
            }
        }

        override fun onScreenActionStarted(pillText: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!handedOffToLivePill) {
                    handedOffToLivePill = true
                    Toast.makeText(applicationContext, pillText, Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }
    }

    private val audioPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            toggleSmartAudioRecording()
        } else {
            renderTwoToneTranscript("مطلوب إذن الميكروفون للتسجيل الصوتي.", "")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_assist_overlay)

        val sheetCard = findViewById<LinearLayout>(R.id.assistSheetCard)
        val baseTopPad = sheetCard.paddingTop
        val baseBottomPad = sheetCard.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(sheetCard) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPaddingRelative(
                v.paddingStart,
                baseTopPad + bars.top,
                v.paddingEnd,
                baseBottomPad + bars.bottom
            )
            insets
        }

        if (JarvisMotion.isReducedMotion(this)) {
            sheetCard.translationY = 0f
            sheetCard.alpha = 1f
        } else {
            sheetCard.translationY = 120f
            sheetCard.alpha = 0f
            sheetCard.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }

        attachSwipeDownDismiss(findViewById<View?>(R.id.assistDragHandle), sheetCard)
        attachSwipeDownDismiss(sheetCard, sheetCard)

        smartRecorder = SmartVoiceRecorder(this)
        offlineVoiceManager = VoiceInputManager(
            context = this,
            onResult = { heard ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateMuteVisual(false, "تحدّث")
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    etAssistInput.setText(heard)
                    executeAssistText(heard, CoreC7PresentationSource.VOICE_COMMAND)
                }
            },
            onStatus = { status ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    renderTwoToneTranscript(status, "")
                }
            },
            onError = { err ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    updateMuteVisual(false, "تحدّث")
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    renderTwoToneTranscript("⚠️ $err", "")
                }
            },
            onAmplitude = { amp -> setVoiceAudioRms(amp) }
        )

        cp07VoiceCore = findViewById(R.id.cp07VoiceCore)
        orbAssist = findViewById(R.id.orbAssist)
        initVoiceOrbSurface()
        organismPresentationListener = { state ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                applyAssistPresentation(state)
            }
        }
        OrganismStateBus.addListener(organismPresentationListener!!)
        applyAssistPresentation(OrganismStateBus.current())

        tvAssistHealth = findViewById(R.id.tvAssistHealth)
        assistSupervisorBanner = findViewById(R.id.assistSupervisorBanner)
        tvAssistSupervisorInfo = findViewById(R.id.tvAssistSupervisorInfo)
        btnAssistMute = findViewById(R.id.btnAssistMute)
        tvAssistMuteLabel = findViewById(R.id.tvAssistMuteLabel)
        btnAssistReadScreen = findViewById(R.id.btnAssistReadScreen)
        etAssistInput = findViewById(R.id.etAssistInput)
        tvAssistResponse = findViewById(R.id.tvAssistResponse)
        btnAssistConfirm = findViewById(R.id.btnAssistConfirm)
        assistInputBarHost = findViewById(R.id.assistInputBarHost)
        approvalCancellationRegistration = InstantCommandRuntime.registerApprovalCancellation {
            runOnUiThread {
                pendingApproval = null
                CoreC7PresentationCommands.setApprovalPending(false)
                if (::btnAssistConfirm.isInitialized) btnAssistConfirm.visibility = View.GONE
            }
        }

        val btnBack = findViewById<ImageButton?>(R.id.btnVoiceBack)
        val btnMore = findViewById<ImageButton?>(R.id.btnVoiceMore)
        val btnClose = findViewById<Button>(R.id.btnAssistClose)
        val btnSend = findViewById<Button>(R.id.btnAssistSend)

        JarvisMotion.applyJarvisPressFeedback(btnAssistMute)
        JarvisMotion.applyJarvisPressFeedback(btnAssistReadScreen)
        JarvisMotion.applyJarvisPressFeedback(btnClose)
        JarvisMotion.applyJarvisPressFeedback(btnSend)
        btnBack?.let { JarvisMotion.applyJarvisPressFeedback(it) }
        btnMore?.let { JarvisMotion.applyJarvisPressFeedback(it) }

        btnBack?.setOnClickListener { finish() }
        btnMore?.contentDescription = "الكتابة • اضغط مطولًا للوارد وLive والإيقاف"
        btnMore?.setOnLongClickListener {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setItems(arrayOf("صندوق الوارد","Gemini Live","إيقاف الأتمتة")) { _, action ->
                    when (action) {
                        0 -> InteractiveInboxSheet.show(this)
                        1 -> toggleLiveSession()
                        2 -> { ActionEngine.stopAll(); refreshOverlayStatus() }
                    }
                }.show()
            true
        }
        btnMore?.setOnClickListener { v ->
            performSubtleHaptic(v)
            toggleInputBar()
        }

        etAssistInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            ) {
                val cmd = etAssistInput.text?.toString()?.trim().orEmpty()
                if (cmd.isNotEmpty()) executeAssistText(cmd)
                true
            } else false
        }

        findViewById<FrameLayout>(R.id.assistRootBackdrop).setOnClickListener { finish() }
        btnClose.setOnClickListener { finish() }

        refreshOverlayStatus()

        findViewById<Button>(R.id.btnAssistPauseAutomation).setOnClickListener {
            ActionEngine.stopAll("إيقاف مؤقت من نافذة المساعد العائم.")
            refreshOverlayStatus()
            renderTwoToneTranscript("تم إيقاف الأتمتة مؤقتاً ✅", "")
        }

        // Primary dock action: tap toggles live/voice; long-press toggles Gemini Live directly
        btnAssistMute.setOnClickListener { v ->
            performSubtleHaptic(v)
            if (GeminiLiveClient.isActive()) {
                toggleLiveSession(forceStop = true)
            } else if (!smartRecorder.hasAudioPermission()) {
                audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                toggleSmartAudioRecording()
            }
        }
        btnAssistMute.setOnLongClickListener { v ->
            performSubtleHaptic(v)
            toggleLiveSession()
            true
        }

        btnAssistReadScreen.setOnClickListener { v ->
            performSubtleHaptic(v)
            val txt = ActionEngine.captureVisibleScreenText(1800)
            if (txt.isBlank()) {
                capturedScreenContext = null
                val msg = if (!ActionEngine.hasService()) {
                    "خدمة الوصول مفصولة حالياً — فعّلها من الإعدادات ثم أعد المحاولة."
                } else {
                    "افتح تطبيقاً آخر ثم اضغط زر العين لقراءة الشاشة."
                }
                renderTwoToneTranscript(msg, "")
            } else {
                capturedScreenContext = txt
                renderTwoToneTranscript(
                    "تم التقاط نص الشاشة (${txt.length} حرف) ✅ ",
                    "اسألني عنه بالصوت أو الكتابة."
                )
            }
        }
        btnAssistReadScreen.setOnLongClickListener { v ->
            performSubtleHaptic(v)
            toggleInputBar()
            true
        }

        btnSend.setOnClickListener { v ->
            performSubtleHaptic(v)
            val q = etAssistInput.text.toString().trim()
            if (q.isNotEmpty()) executeAssistText(q)
        }

        btnAssistConfirm.setOnClickListener {
            val p = pendingApproval ?: return@setOnClickListener
            pendingApproval = null
            CoreC7PresentationCommands.setApprovalPending(false)
            btnAssistConfirm.visibility = View.GONE
            renderTwoToneTranscript("", "جاري التنفيذ...")
            setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
            assistExecutor.execute {
                val out = CommandGrammar.confirmPending(applicationContext, p)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    CoreC7PresentationCommands.complete(approvalPending = false)
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    renderTwoToneTranscript(out, "")
                    refreshOverlayStatus()
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    smartRecorder.isRecording() -> {
                        smartRecorder.cancel()
                        updateMuteVisual(false, "تحدّث")
                        setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                        renderTwoToneTranscript("تم إلغاء التسجيل.", "")
                    }
                    offlineVoiceManager.isListening() -> {
                        offlineVoiceManager.stopListening()
                        updateMuteVisual(false, "تحدّث")
                        setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    }
                    assistInputBarHost?.visibility == View.VISIBLE -> {
                        assistInputBarHost?.visibility = View.GONE
                    }
                    else -> finish()
                }
            }
        })

        if (intent?.action == Intent.ACTION_VOICE_COMMAND &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            SecureVault.hasApiKey(this)
        ) {
            toggleSmartAudioRecording()
        }
    }

    private fun isPowerSaveMode(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        return runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false)
    }

    private fun initVoiceOrbSurface() {
        val gpuAllowed = !JarvisMotion.isReducedMotion(this) && !isPowerSaveMode()
        useGpuCore = gpuAllowed && cp07VoiceCore != null
        if (useGpuCore) {
            cp07VoiceCore?.visibility = View.VISIBLE
            orbAssist?.visibility = View.GONE
            cp07VoiceCore?.initialize(R.raw.cp07_vert, R.raw.cp07_frag)
            // IN_APP sets pillBlend = 0f and centers hero orb at (0f, 0f)
            cp07VoiceCore?.coreRendererOrNull()?.apply {
                setContextMode(Cp07ContextMode.IN_APP)
                setHeroOrbMode(true)
                setPillBlendTarget(0f)
                setSystemState(Cp07SystemState.IDLE)
            }
            cp07VoiceCore?.updatePowerTier(Cp07FpsTier.IDLE_24)
        } else {
            cp07VoiceCore?.visibility = View.GONE
            orbAssist?.visibility = View.VISIBLE
        }
    }

    private fun setVoiceOrbState(state: AiVoiceOrbView.OrbState) {
        assistOrbState = state
        orbAssist?.setState(state)
        val current = OrganismStateBus.current().presentation
        // Orb IDLE/THINKING are transient UI expressions. Do not erase an actual TTS event
        // which is still playing; Live has its own RMS-driven ownership while it is active.
        val preserveTtsSpeech = !GeminiLiveClient.isActive() &&
            current.voiceState == CoreC7VoiceState.SPEAKING &&
            !current.voiceStateFromCommand &&
            current.source == CoreC7PresentationSource.SYSTEM_EVENT
        val nextVoice = if (preserveTtsSpeech) {
            CoreC7VoiceState.SPEAKING
        } else {
            when (state) {
                AiVoiceOrbView.OrbState.LISTENING -> CoreC7VoiceState.LISTENING
                AiVoiceOrbView.OrbState.THINKING -> CoreC7VoiceState.THINKING
                AiVoiceOrbView.OrbState.LIVE -> if (assistAudioRms >= CoreC7PresentationPolicy.SPEECH_RMS_THRESHOLD) {
                    CoreC7VoiceState.SPEAKING
                } else {
                    CoreC7VoiceState.LISTENING
                }
                AiVoiceOrbView.OrbState.SPEAKING -> CoreC7VoiceState.SPEAKING
                AiVoiceOrbView.OrbState.IDLE -> CoreC7VoiceState.NONE
            }
        }
        CoreC7PresentationCommands.setCommandOwnedVoiceState(
            nextVoice,
            commandOwned = !preserveTtsSpeech && state != AiVoiceOrbView.OrbState.LIVE
        )
        applyAssistPresentation(OrganismStateBus.current())
    }

    private fun setVoiceAudioRms(level: Float) {
        assistAudioRms = CoreC7PresentationPolicy.boundedAudio(level)
        orbAssist?.setAmplitude(assistAudioRms)
        if (GeminiLiveClient.isActive()) {
            CoreC7PresentationCommands.setVoiceState(
                if (assistAudioRms >= CoreC7PresentationPolicy.SPEECH_RMS_THRESHOLD) {
                    CoreC7VoiceState.SPEAKING
                } else {
                    CoreC7VoiceState.LISTENING
                },
                source = CoreC7PresentationSource.AUDIO
            )
        }
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(assistAudioRms) }
        applyAssistPresentation(OrganismStateBus.current())
    }

    /** Applies the same reducer snapshot used by Home and Dynamic Island to this voice Core. */
    private fun applyAssistPresentation(state: OrganismStateBus.State) {
        val spec = CoreC7PresentationPolicy.resolve(
            organism = state,
            islandState = state.presentation.islandState,
            islandHiddenSleepsHost = false,
            audioRms = assistAudioRms,
            isReducedMotionOrPowerSave = JarvisMotion.isReducedMotion(this) || isPowerSaveMode(),
            nowMs = MonotonicTtlClock.nowMs()
        )
        if (useGpuCore) {
            cp07VoiceCore?.applyPresentation(spec)
        } else {
            val fallbackState = when (spec.systemState) {
                com.jarvis.os.ui.cp07.Cp07SystemState.LISTENING -> AiVoiceOrbView.OrbState.LISTENING
                com.jarvis.os.ui.cp07.Cp07SystemState.THINKING -> AiVoiceOrbView.OrbState.THINKING
                com.jarvis.os.ui.cp07.Cp07SystemState.SPEAKING -> AiVoiceOrbView.OrbState.SPEAKING
                else -> AiVoiceOrbView.OrbState.IDLE
            }
            if (fallbackState != assistOrbState) {
                assistOrbState = fallbackState
                orbAssist?.setState(fallbackState)
            }
        }
    }

    /**
     * Open-canvas two-tone transcript renderer matching Reference 1 Middle:
     * confirmed text in #FFFFFF, interim tail in #6E7385.
     */
    private fun renderTwoToneTranscript(confirmed: String, tail: String) {
        val ssb = SpannableStringBuilder()
        if (confirmed.isNotEmpty()) {
            val start = ssb.length
            ssb.append(confirmed)
            ssb.setSpan(
                ForegroundColorSpan(Color.parseColor("#FFFFFF")),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (tail.isNotEmpty()) {
            val start = ssb.length
            ssb.append(tail)
            ssb.setSpan(
                ForegroundColorSpan(Color.parseColor("#6E7385")),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tvAssistResponse.text = ssb
    }

    private fun toggleInputBar() {
        val host = assistInputBarHost ?: return
        val show = host.visibility != View.VISIBLE
        host.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            etAssistInput.requestFocus()
        }
    }

    private fun attachSwipeDownDismiss(touchTarget: View?, sheetCard: View) {
        touchTarget ?: return
        val density = resources.displayMetrics.density
        val dismissDistPx = 72f * density
        val dismissVelPx = 520f * density
        var downY = 0f
        var tracker: VelocityTracker? = null

        touchTarget.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain()
                    tracker?.addMovement(ev)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(ev)
                    val dy = (ev.rawY - downY).coerceAtLeast(0f)
                    sheetCard.translationY = dy
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(ev)
                    tracker?.computeCurrentVelocity(1000)
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    tracker = null
                    val dy = (ev.rawY - downY).coerceAtLeast(0f)
                    if (dy > dismissDistPx || vy > dismissVelPx) {
                        finish()
                    } else if (JarvisMotion.isReducedMotion(this)) {
                        sheetCard.translationY = 0f
                    } else {
                        sheetCard.animate().translationY(0f).setDuration(180L).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun updateMuteVisual(active: Boolean, label: String) {
        tvAssistMuteLabel.text = label
        if (active) {
            btnAssistMute.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.jarvis_accent_danger)
            )
        } else {
            btnAssistMute.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.jarvis_cta_white)
            )
        }
        (btnAssistMute as? com.google.android.material.button.MaterialButton)?.iconTint =
            ColorStateList.valueOf(ContextCompat.getColor(this, R.color.jarvis_cta_ink))
    }

    private fun currentHealthSubtitle(): String {
        val h = SystemHealthGuard.check(this)
        val stateLabel = if (h.ok) "تفضل، أنا أستمع إليك" else "تنبيه • ${h.batteryPct}%"
        return if (h.ok) stateLabel else "${h.batteryPct}% • تنبيه"
    }

    override fun onResume() {
        super.onResume()
        assistAudioRms = 0f
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(0f) }
        GeminiLiveClient.attachListener(liveListener)
        if (useGpuCore) {
            cp07VoiceCore?.onResume()
        }
        applyAssistPresentation(OrganismStateBus.current())
        refreshOverlayStatus()
    }

    override fun onPause() {
        assistAudioRms = 0f
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(0f) }
        GeminiLiveClient.clearListener(liveListener)
        if (useGpuCore) {
            cp07VoiceCore?.onPause()
        }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshOverlayStatus()
        if (intent.action == Intent.ACTION_VOICE_COMMAND &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            SecureVault.hasApiKey(this)
        ) {
            toggleSmartAudioRecording()
        }
    }

    private fun isDeviceOnline(): Boolean = NetworkCircuitBreaker.canAttemptCloud(this)

    private fun resolveActiveSttModeAsync(onResolved: (SttEngineMode, Boolean) -> Unit) {
        val preferred = VoiceEngineRouter.getEffectiveSttMode(this)
        val offlineMode = JarvisFeatureFlags.ensureLoaded(this).offlineAssistantMode
        val online = isDeviceOnline()
        val hasOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && runCatching {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        }.getOrDefault(false)
        assistExecutor.execute {
            val hasNative = LocalWhisperBridgeClient.isNativeRuntimePresent()
            val hasBridge = if (preferred == SttEngineMode.WHISPER_LOCAL || !online) {
                LocalWhisperBridgeClient.isBridgeReachable(600L)
            } else {
                false
            }
            val chain = VoiceEngineRouter.selectSttChain(
                preferred = preferred,
                isOnline = online,
                hasWhisperNative = hasNative,
                hasWhisperBridge = hasBridge,
                hasAndroidOnDevice = hasOnDevice
            )
            val effectiveChain = if (offlineMode) {
                chain.filterNot { it == SttEngineMode.GEMINI_LIVE }
            } else {
                chain
            }
            val chosen = effectiveChain.firstOrNull() ?: SttEngineMode.ANDROID_OFFLINE
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                onResolved(chosen, hasBridge)
            }
        }
    }

    private fun toggleLiveSession(forceStart: Boolean = false, forceStop: Boolean = false) {
        if (!forceStop && !smartRecorder.hasAudioPermission()) {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (forceStop || (!forceStart && GeminiLiveClient.isActive())) {
            handedOffToLivePill = false
            GeminiLiveClient.stop("تم إيقاف البث الحي.")
            updateMuteVisual(false, "تحدّث")
            setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
            return
        }
        if (GeminiLiveClient.isActive()) return
        if (smartRecorder.isRecording()) smartRecorder.cancel()
        if (LocalWhisperBridgeClient.isRecording()) LocalWhisperBridgeClient.cancelRecording()
        if (offlineVoiceManager.isListening()) offlineVoiceManager.stopListening()

        val preferred = VoiceEngineRouter.getEffectiveSttMode(this)
        val online = isDeviceOnline()
        if (preferred != SttEngineMode.GEMINI_LIVE || !online || !SecureVault.hasApiKey(this)) {
            val msg = when {
                preferred == SttEngineMode.WHISPER_LOCAL -> "جارٍ الاستماع عبر المحرك المحلي..."
                preferred == SttEngineMode.ANDROID_OFFLINE -> "جارٍ الاستماع الأوفلاين..."
                !online -> "لا يوجد إنترنت — تم التحويل للاستماع المحلي."
                !SecureVault.hasApiKey(this) -> "أضف مفتاح Gemini API أو استخدم محركًا محليًا."
                else -> "جارٍ الاستماع المحلي..."
            }
            renderTwoToneTranscript("", msg)
            updateMuteVisual(true, "إيقاف")
            setVoiceOrbState(AiVoiceOrbView.OrbState.LISTENING)
            offlineVoiceManager.startListening()
            return
        }

        handedOffToLivePill = false
        GeminiLiveClient.start(applicationContext, liveListener)
    }

    private fun refreshOverlayStatus() {
        val h = SystemHealthGuard.check(this)
        tvAssistHealth.text = if (h.ok) "تفضل، أنا أستمع إليك" else "${h.batteryPct}% • تنبيه"

        if (AutomationSupervisor.isBusy()) {
            assistSupervisorBanner.visibility = View.VISIBLE
            tvAssistSupervisorInfo.text = "مهمة نشطة: ${AutomationSupervisor.summary()}"
        } else {
            assistSupervisorBanner.visibility = View.GONE
        }

        if (GeminiLiveClient.isActive()) {
            updateMuteVisual(true, "إيقاف البث")
            setVoiceOrbState(AiVoiceOrbView.OrbState.LIVE)
        } else {
            updateMuteVisual(false, "تحدّث")
        }
    }

    private fun toggleSmartAudioRecording() {
        if (offlineVoiceManager.isListening()) {
            offlineVoiceManager.stopListening()
            updateMuteVisual(false, "تحدّث")
            setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
            return
        }

        if (LocalWhisperBridgeClient.isRecording()) {
            updateMuteVisual(false, "تحدّث")
            val wavFile = File(cacheDir, "whisper_assist_${System.currentTimeMillis()}.wav")
            val (file, status) = LocalWhisperBridgeClient.stopAndWriteWav(wavFile)
            renderTwoToneTranscript("", status)
            if (file == null) {
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                return
            }
            setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
            assistExecutor.execute {
                val (ok, result) = try {
                    LocalWhisperBridgeClient.transcribeWavFile(file)
                } finally {
                    try { file.delete() } catch (_: Throwable) {}
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    if (ok && result.isNotBlank()) {
                        etAssistInput.setText(result)
                        executeAssistText(result, CoreC7PresentationSource.VOICE_COMMAND)
                    } else {
                        renderTwoToneTranscript("⚠️ $result", "")
                    }
                }
            }
            return
        }

        if (smartRecorder.isRecording()) {
            updateMuteVisual(false, "تحدّث")
            val (file, status) = smartRecorder.stopAndGetFile()
            renderTwoToneTranscript("", status)
            if (file == null) {
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                return
            }
            if (!SecureVault.hasApiKey(this)) {
                try { file.delete() } catch (_: Throwable) {}
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                renderTwoToneTranscript("أضف مفتاح Gemini API في تبويب النظام لاستخدام الصوت الذكي.", "")
                return
            }
            val screenCtx = capturedScreenContext
            capturedScreenContext = null
            btnAssistConfirm.visibility = View.GONE
            setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
            assistExecutor.execute {
                val res = try {
                    GeminiClient.askWithAudio(applicationContext, file, screenCtx)
                } finally {
                    try { file.delete() } catch (_: Throwable) {}
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    showAssistResponse(res)
                }
            }
            return
        }

        resolveActiveSttModeAsync { chosen, hasBridge ->
            when (chosen) {
                SttEngineMode.WHISPER_LOCAL -> {
                    if (hasBridge) {
                        val (ok, msg) = LocalWhisperBridgeClient.startRecording()
                        renderTwoToneTranscript("", msg)
                        if (ok) {
                            updateMuteVisual(true, "أوقف وأرسل")
                            setVoiceOrbState(AiVoiceOrbView.OrbState.LISTENING)
                        }
                    } else {
                        renderTwoToneTranscript("", "تم التحويل للاستماع المحلي.")
                        updateMuteVisual(true, "إيقاف")
                        setVoiceOrbState(AiVoiceOrbView.OrbState.LISTENING)
                        offlineVoiceManager.startListening()
                    }
                }
                SttEngineMode.ANDROID_OFFLINE -> {
                    updateMuteVisual(true, "إيقاف")
                    setVoiceOrbState(AiVoiceOrbView.OrbState.LISTENING)
                    offlineVoiceManager.startListening()
                }
                SttEngineMode.GEMINI_LIVE -> {
                    val (ok, msg) = smartRecorder.start {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (smartRecorder.isRecording()) toggleSmartAudioRecording()
                        }
                    }
                    renderTwoToneTranscript("", msg)
                    if (ok) {
                        updateMuteVisual(true, "أوقف وأرسل")
                        setVoiceOrbState(AiVoiceOrbView.OrbState.LISTENING)
                    }
                }
            }
        }
    }

    private fun executeAssistText(
        raw: String,
        source: CoreC7PresentationSource = CoreC7PresentationSource.TEXT_COMMAND
    ) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        CoreC7PresentationCommands.submit(trimmed, source)
        etAssistInput.setText("")
        btnAssistConfirm.visibility = View.GONE

        InstantCommandRuntime.handle(this, trimmed)?.let { response ->
            showAssistResponse(response)
            return
        }

        val screenCtx = capturedScreenContext
        capturedScreenContext = null

        if (OfflineLlmPolicy.extractExplicitLocalPrompt(trimmed) != null) {
            setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
            assistExecutor.execute {
                val response = GeminiClient.askCloud(applicationContext, trimmed)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                    showAssistResponse(response)
                }
            }
            return
        }

        if (screenCtx.isNullOrBlank()) {
            if (!SkydiveEngine.isSessionActive()) {
                val localFirst = CommandGrammar.handleLocalOnly(this, trimmed)
                if (localFirst != null) {
                    showAssistResponse(localFirst)
                    return
                }
            }
            val skyStep = SkydiveEngine.parseStep(trimmed)
            if (skyStep !is SkydiveEngine.ParsedStep.Unknown && skyStep !is SkydiveEngine.ParsedStep.Stop) {
                val needsBackgroundAppFocus = skyStep is SkydiveEngine.ParsedStep.OpenApp ||
                    skyStep is SkydiveEngine.ParsedStep.OpenAndSearch ||
                    SkydiveEngine.needsExternalForeground(skyStep)
                if (needsBackgroundAppFocus) {
                    Toast.makeText(applicationContext, "جارٍ التنفيذ على الشاشة الآن...", Toast.LENGTH_SHORT).show()
                    val appCtx = applicationContext
                    var preLaunchedPkg: String? = null
                    val targetAppName = when (skyStep) {
                        is SkydiveEngine.ParsedStep.OpenApp -> skyStep.appName
                        is SkydiveEngine.ParsedStep.OpenAndSearch -> skyStep.appName
                        else -> null
                    }
                    if (!targetAppName.isNullOrBlank()) {
                        val match = AppLauncherHelper.resolveApp(this, targetAppName)
                        if (match != null && AppLauncherHelper.launchApp(this, match)) {
                            preLaunchedPkg = match.packageName
                        }
                    }
                    finish()
                    SkydiveEngine.runStep(appCtx, trimmed, preLaunchedPkg = preLaunchedPkg) { status ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            CoreC7PresentationCommands.complete()
                            setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                            Toast.makeText(appCtx, status.take(90), Toast.LENGTH_LONG).show()
                        }
                    }
                    return
                }
                renderTwoToneTranscript("", "جارٍ تنفيذ الخطوة على الشاشة...")
                setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
                SkydiveEngine.runStep(applicationContext, trimmed) { status ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        CoreC7PresentationCommands.complete()
                        setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                        renderTwoToneTranscript(status, "")
                        refreshOverlayStatus()
                    }
                }
                return
            }
            if (skyStep is SkydiveEngine.ParsedStep.Stop && SkydiveEngine.isSessionActive()) {
                SkydiveEngine.stopSession(applicationContext, "تم إيقاف المساعدة المباشرة.")
                CoreC7PresentationCommands.complete()
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                renderTwoToneTranscript("تم الإيقاف ✅", "")
                refreshOverlayStatus()
                return
            }
            val local = CommandGrammar.handleLocalOnly(this, trimmed)
            if (local != null) {
                showAssistResponse(local)
                return
            }
        }
        val offlineMode = JarvisFeatureFlags.ensureLoaded(applicationContext).offlineAssistantMode
        if (OfflineAssistantPolicy.shouldBlockCloudFallback(offlineMode, trimmed)) {
            // Do not append captured screen content to a cloud request in local-first mode.
            renderTwoToneTranscript("", OfflineAssistantPolicy.LOCAL_ONLY_MESSAGE)
            setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
            return
        }
        renderTwoToneTranscript("", "جارٍ التفكير...")
        setVoiceOrbState(AiVoiceOrbView.OrbState.THINKING)
        val finalPrompt = if (!screenCtx.isNullOrBlank()) {
            "$trimmed\n\n[محتوى الشاشة الملتقط بطلب المستخدم]:\n$screenCtx"
        } else {
            trimmed
        }
        assistExecutor.execute {
            val res = GeminiClient.askCloud(applicationContext, finalPrompt)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
                showAssistResponse(res)
            }
        }
    }

    private fun performSubtleHaptic(v: View) {
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.KEYBOARD_TAP
        }
        v.performHapticFeedback(code)
    }

    private fun cleanMd(raw: String): String =
        raw.replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(Regex("(?m)^#{1,6}\\s+"), "")
            .trim()

    private fun showAssistResponse(res: CommandResponse) {
        CoreC7PresentationCommands.complete(approvalPending = res.pending != null)
        renderTwoToneTranscript(cleanMd(res.message), "")
        when (res.uiAction) {
            "INSTANT_STOP", "INSTANT_WAIT", "INSTANT_SILENT" -> {
                VoiceOutputManager.stop()
                if (res.uiAction == "INSTANT_STOP") setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
            }
            "INSTANT_SPEAK" -> VoiceOutputManager.speakAlways(this, res.message)
        }
        pendingApproval = res.pending
        if (res.pending != null) {
            btnAssistConfirm.text = res.pending.promptText
            btnAssistConfirm.visibility = View.VISIBLE
        } else {
            btnAssistConfirm.visibility = View.GONE
        }
        when (res.uiAction) {
            "START_LIVE" -> toggleLiveSession(forceStart = true)
            "STOP_LIVE" -> toggleLiveSession(forceStop = true)
        }
        refreshOverlayStatus()
    }

    override fun onDestroy() {
        assistAudioRms = 0f
        // Release only Assist-owned transient expressions; TTS may outlive this Activity.
        setVoiceOrbState(AiVoiceOrbView.OrbState.IDLE)
        organismPresentationListener?.let { OrganismStateBus.removeListener(it) }
        organismPresentationListener = null
        approvalCancellationRegistration?.invoke()
        approvalCancellationRegistration = null
        GeminiLiveClient.clearListener(liveListener)
        if (!handedOffToLivePill && !isChangingConfigurations && GeminiLiveClient.isActive()) {
            GeminiLiveClient.stop()
        }
        smartRecorder.cancel()
        if (LocalWhisperBridgeClient.isRecording()) {
            LocalWhisperBridgeClient.cancelRecording()
        }
        if (::offlineVoiceManager.isInitialized) {
            offlineVoiceManager.stopListening()
        }
        cp07VoiceCore?.release()
        assistExecutor.shutdownNow()
        super.onDestroy()
    }
}
