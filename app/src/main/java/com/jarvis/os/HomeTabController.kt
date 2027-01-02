package com.jarvis.os

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.speech.RecognizerIntent
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * Home Tab Controller (v2.8.0 Modular Decomposition).
 * Owns: 5-state conversation canvas, unlimited chat bubbles with Copy/Retry,
 * command execution pipeline, voice capture, share intents, 3 starter chips,
 * and CP07 Liquid Organism overlay mount/release.
 */
class HomeTabController(
    private val host: MainUiHost,
    private val tabHome: View
) {
    private val act = host.activity
    internal var onShareToWorkspace:((String)->Boolean)?=null

    private lateinit var chatScrollView: ScrollView
    private lateinit var homeHeroEmpty: View
    private lateinit var chatFeedContainer: LinearLayout
    private lateinit var homeThinkingRow: View
    private lateinit var tvThinkingLabel: TextView
    private lateinit var tvResponse: TextView
    private lateinit var btnConfirmPending: Button
    lateinit var etCommand: EditText
        private set
    private var commandCapsuleHost: View? = null

    private var voiceInput: VoiceInputManager? = null
    private var pendingApproval: PendingApproval? = null
    private var approvalCancellationRegistration: (() -> Unit)? = null
    private val chatDedupPolicy = ChatBubbleDedupPolicy()
    private var lastUserCommand: String = ""

    // CP07 Liquid Organism programmatic mount
    var cp07CoreView: com.jarvis.os.ui.cp07.Cp07LiquidCoreView? = null
        private set
    var cp07OrbContainer: FrameLayout? = null
        private set
    var cp07OrbController: com.jarvis.os.ui.cp07.Cp07BottomOrbController? = null
        private set
    private var cp07OrganismBridge: com.jarvis.os.ui.cp07.Cp07OrganismBridge? = null
    private var cp07BusListener: ((OrganismStateBus.State) -> Unit)? = null
    var cp07TypingBar: com.jarvis.os.ui.cp07.Cp07TypingReactiveBar? = null
        private set
    private var featureFlagsListener: ((FeatureFlagKey, FeatureFlagsSnapshot) -> Unit)? = null
    private var cp07FeatureFlagsApplier: ((FeatureFlagsSnapshot, Boolean) -> Unit)? = null
    private var cp07StaticFallbackView: TextView? = null
    private var nowContextHandle: NowContextStrip.Handle? = null
    private val cp07AudioSmoother = OrganismFrameGovernor.AudioRmsSmoother()
    internal var audioGeneration: Long = 0L
        private set
    private var cp07AudioRms: Float = 0f
    private var cp07LastPresentation: CoreC7PresentationSpec? = null
    private var applyingCp07Presentation: Boolean = false
    private var pendingCommandSource: CoreC7PresentationSource = CoreC7PresentationSource.TEXT_COMMAND

    /** Optional Compose observation hook; legacy XML behavior is unchanged when it is absent. */
    var liquidEventListener: ((LiquidHomeEvent) -> Unit)? = null

    /** True only while the Compose host owns the visible page layer, not merely while observing events. */
    internal var composePresentationActive: Boolean = false

    /** Controls whether the legacy EGL renderer may be started or resumed. */
    private var activityResumed: Boolean = false

    val homeLiveListener = object : GeminiLiveClient.Listener {
        override fun onStateChanged(state: GeminiLiveClient.LiveState, statusText: String) {
            host.runUiSafe {
                val voiceState = when (state) {
                    GeminiLiveClient.LiveState.CONNECTING -> CoreC7VoiceState.THINKING
                    GeminiLiveClient.LiveState.ACTIVE -> if (cp07AudioRms >= CoreC7PresentationPolicy.SPEECH_RMS_THRESHOLD) {
                        CoreC7VoiceState.SPEAKING
                    } else {
                        CoreC7VoiceState.LISTENING
                    }
                    else -> CoreC7VoiceState.NONE
                }
                CoreC7PresentationCommands.setVoiceState(voiceState)
                when (state) {
                    GeminiLiveClient.LiveState.CONNECTING -> showThinking(statusText.ifBlank { "جارٍ الاتصال..." })
                    GeminiLiveClient.LiveState.ACTIVE -> showThinking(statusText.ifBlank { "جارٍ الاستماع..." })
                    else -> hideThinking()
                }
                if (statusText.isNotBlank() && state != GeminiLiveClient.LiveState.IDLE) {
                    tvResponse.visibility = View.VISIBLE
                    tvResponse.text = cleanMarkdownForUi(statusText)
                    liquidEventListener?.invoke(
                        LiquidHomeEvent(
                            kind = LiquidHomeEventKind.STATUS,
                            text = cleanMarkdownForUi(statusText)
                        )
                    )
                }
            }
        }

        override fun onUserTranscript(text: String) {
            host.runUiSafe {
                tvResponse.visibility = View.VISIBLE
                tvResponse.text = "أنت: ${cleanMarkdownForUi(text)}"
                liquidEventListener?.invoke(
                    LiquidHomeEvent(
                        kind = LiquidHomeEventKind.CHAT,
                        text = cleanMarkdownForUi(text),
                        isUser = true
                    )
                )
            }
        }

        override fun onModelTranscript(text: String, isFinal: Boolean) {
            if (text.isBlank()) return
            host.runUiSafe {
                tvResponse.visibility = View.VISIBLE
                tvResponse.text = "JARVIS: ${cleanMarkdownForUi(text)}"
                if (isFinal) {
                    appendChatBubble(cleanMarkdownForUi(text), isUser = false)
                } else {
                    // Streaming text is status, not a new completed chat bubble.
                    liquidEventListener?.invoke(
                        LiquidHomeEvent(
                            kind = LiquidHomeEventKind.STATUS,
                            text = cleanMarkdownForUi(text)
                        )
                    )
                }
            }
        }

        override fun onAudioAmplitude(level: Float) {
            publishAudioAmplitude(level)
        }

        override fun onError(message: String) {
            host.runUiSafe {
                hideThinking()
                tvResponse.visibility = View.VISIBLE
                tvResponse.text = "⚠️ ${cleanMarkdownForUi(message)}"
                liquidEventListener?.invoke(
                    LiquidHomeEvent(
                        kind = LiquidHomeEventKind.CHAT,
                        text = cleanMarkdownForUi(message),
                        isError = true
                    )
                )
            }
        }
    }

    fun expandCommandInput() {
        commandCapsuleHost?.visibility = View.VISIBLE
        if (::etCommand.isInitialized) {
            etCommand.requestFocus()
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(etCommand, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun collapseCommandInput() {
        if (::etCommand.isInitialized) {
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(etCommand.windowToken, 0)
            etCommand.clearFocus()
        }
        commandCapsuleHost?.visibility = View.GONE
    }

    fun isCommandInputExpanded(): Boolean = commandCapsuleHost?.visibility == View.VISIBLE

    fun bind() {
        chatScrollView = tabHome.findViewById(R.id.chatScrollView)
        homeHeroEmpty = tabHome.findViewById(R.id.homeHeroEmpty)
        chatFeedContainer = tabHome.findViewById(R.id.chatFeedContainer)
        homeThinkingRow = tabHome.findViewById(R.id.homeThinkingRow)
        tvThinkingLabel = tabHome.findViewById(R.id.tvThinkingLabel)
        tvResponse = tabHome.findViewById(R.id.tvResponse)
        btnConfirmPending = tabHome.findViewById(R.id.btnConfirmPending)
        etCommand = tabHome.findViewById(R.id.etCommand)
        val capId = act.resources.getIdentifier("commandCapsuleHost", "id", act.packageName)
        commandCapsuleHost = if (capId != 0) tabHome.findViewById(capId) else null

        val btnMic = tabHome.findViewById<Button>(R.id.btnMic)
        val btnRunCommand = tabHome.findViewById<Button>(R.id.btnRunCommand)
        val btnHomeLive = tabHome.findViewById<Button>(R.id.btnHomeLive)
        val btnChipDigest = tabHome.findViewById<View>(R.id.btnChipDigest)
        val btnChipPending = tabHome.findViewById<View>(R.id.btnChipPending)
        val btnChipReminders = tabHome.findViewById<View>(R.id.btnChipReminders)
        val heroVoiceCard = tabHome.findViewById<View?>(R.id.heroVoiceCard)
        val tileBentoWa = tabHome.findViewById<View?>(R.id.tileBentoWa)
        val tileBentoTools = tabHome.findViewById<View?>(R.id.tileBentoTools)

        listOfNotNull(
            btnMic, btnRunCommand, btnHomeLive, btnChipDigest, btnChipPending, btnChipReminders,
            heroVoiceCard, tileBentoWa, tileBentoTools
        ).forEach {
            JarvisMotion.applyJarvisPressFeedback(it)
        }

        // 3 Visible Recent Activity Rows
        btnChipDigest.setOnClickListener { MemoryReviewSheet.show(act) }
        btnChipPending.setOnClickListener {
            expandCommandInput()
            etCommand.setText("ذكرني بعد 15 دقيقة ")
            etCommand.setSelection(etCommand.length())
        }
        btnChipReminders.setOnClickListener { SmartReminderEngine.showRemindersSheet(act) }

        val launchAssistOverlay = {
            val mode = VoiceEngineRouter.getEffectiveMode(act)
            val assistIntent = Intent(act, JarvisAssistActivity::class.java).apply {
                putExtra("preferred_voice_mode", mode.name)
            }
            act.startActivity(assistIntent)
        }
        btnHomeLive.setOnClickListener { launchAssistOverlay() }
        heroVoiceCard?.setOnClickListener { launchAssistOverlay() }
        tileBentoWa?.setOnClickListener { MemoryReviewSheet.show(act) }
        tileBentoTools?.setOnClickListener { SmartReminderEngine.showRemindersSheet(act) }
        btnHomeLive.setOnLongClickListener {
            ScreenXRayOverlay.showFromCurrentScreen(act)
            true
        }

        btnMic.setOnClickListener {
            if (ContextCompat.checkSelfPermission(act, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                host.launchers.micPerm.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                startVoiceCapture()
            }
        }

        btnRunCommand.setOnClickListener {
            runCommandText(etCommand.text.toString().trim())
        }

        etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            ) {
                runCommandText(etCommand.text.toString().trim())
                true
            } else false
        }

        btnConfirmPending.setOnClickListener {
            val p = pendingApproval ?: return@setOnClickListener
            pendingApproval = null
            CoreC7PresentationCommands.setApprovalPending(false)
            btnConfirmPending.visibility = View.GONE
            showThinking("جارٍ التحقق والتنفيذ...")
            JarvisExecutors.cloudNet.execute {
                val out = CommandGrammar.confirmPending(act.applicationContext, p)
                host.runUiSafe {
                    hideThinking()
                    CoreC7PresentationCommands.complete(approvalPending = false)
                    appendChatBubble(cleanMarkdownForUi(out), isUser = false)
                    host.refreshDashboard()
                }
            }
        }

        approvalCancellationRegistration?.invoke()
        approvalCancellationRegistration = InstantCommandRuntime.registerApprovalCancellation {
            host.runUiSafe {
                pendingApproval = null
                CoreC7PresentationCommands.setApprovalPending(false)
                if (::btnConfirmPending.isInitialized) btnConfirmPending.visibility = View.GONE
            }
        }

        restoreRecentChatHistory()
    }

    fun mountCp07OrganismOverlay() {
        val contentRoot = act.findViewById<FrameLayout?>(android.R.id.content) ?: return
        val density = act.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val overlayHost = FrameLayout(act).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
        }

        val cp07Scrim = View(act).apply {
            setBackgroundColor(Color.parseColor("#C70B0F17"))
            visibility = View.GONE
            alpha = 0f
            isClickable = false
            setOnClickListener { cp07OrbController?.closeCore() }
        }
        overlayHost.addView(cp07Scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val tetherView = com.jarvis.os.ui.cp07.Cp07TetherView(act).apply {
            isClickable = false
            isFocusable = false
        }
        overlayHost.addView(tetherView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val droplets = com.jarvis.os.ui.cp07.Cp07Tab.values().map { tab ->
            TextView(act).apply {
                text = tab.arabicLabel
                textSize = 13f
                minHeight = dp(48)
                minWidth = dp(48)
                contentDescription = tab.arabicLabel
                letterSpacing = 0f
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = ObsidianSheetFactory.roundedBg(act, ObsidianSheetFactory.SURFACE_2, ObsidianSheetFactory.ACCENT_PRIMARY, radiusDp = 18)
                visibility = View.INVISIBLE
                alpha = 0f
                scaleX = 0.01f
                scaleY = 0.01f
            }.also { v ->
                overlayHost.addView(
                    v,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = dp(32)
                    }
                )
            }
        }

        val pillW = dp(176)
        val pillH = dp(46)
        val orbSize = dp(68)

        val orbBox = FrameLayout(act).apply {
            contentDescription = "جارفيس — اضغط للصوت، اضغط مطولًا للتنقل"
            elevation = dp(8).toFloat()
            clipChildren = false
            clipToPadding = false
        }
        val pm = act.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val flagsSnap = JarvisFeatureFlags.load(act)
        val zeroGpuMode = flagsSnap.zeroGpuModeOverride ||
            flagsSnap.cp07CoreMode == Cp07CoreMode.STATIC_VECTOR ||
            !com.jarvis.os.ui.cp07.Cp07LiquidCoreView.supportsOpenGlEs3(act) ||
            OrganismHaptics.isReduceMotionEnabled(act) ||
            (pm?.isPowerSaveMode == true)

        val coreView = com.jarvis.os.ui.cp07.Cp07LiquidCoreView(act).apply {
            isClickable = false
            isFocusable = false
            if (!zeroGpuMode && flagsSnap.cp07CoreMode == Cp07CoreMode.ON) {
                // The activity is still in onCreate(). Initialization is deferred until onResume().
                setPillBlendTarget(1f)
            } else {
                visibility = View.GONE
            }
        }
        orbBox.addView(coreView, FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER))

        val pillLabel = TextView(act).apply {
            text = "تحدث مع جارفيس"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#F7F7F9"))
            gravity = Gravity.CENTER
            letterSpacing = 0f
            isClickable = false
            isFocusable = false
        }
        orbBox.addView(pillLabel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val staticFallback = TextView(act).apply {
            text = "تحدث مع جارفيس"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F7F7F9"))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(23).toFloat()
                setColor(Color.parseColor("#E60F172A"))
                setStroke(dp(1), Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
            }
            visibility = if (zeroGpuMode && flagsSnap.cp07CoreMode != Cp07CoreMode.OFF_CLASSIC_NAV) View.VISIBLE else View.GONE
        }
        orbBox.addView(staticFallback, FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER))
        cp07StaticFallbackView = staticFallback
        coreView.setOnUnavailable {
            coreView.onPause()
            coreView.visibility = View.GONE
            staticFallback.visibility = View.VISIBLE
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            orbBox.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, v.width, v.height))
                }
            }
        }
        overlayHost.addView(
            orbBox,
            FrameLayout.LayoutParams(pillW, pillH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(14)
            }
        )
        contentRoot.addView(overlayHost, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        var pillMorphAnimator: android.animation.ValueAnimator? = null
        fun animateOrbBoxShape(isOrb: Boolean) {
            pillMorphAnimator?.cancel()
            val targetW = if (isOrb) orbSize else pillW
            val targetH = if (isOrb) orbSize else pillH
            val startW = orbBox.layoutParams.width.takeIf { it > 0 } ?: pillW
            val startH = orbBox.layoutParams.height.takeIf { it > 0 } ?: pillH
            coreView.setPillBlendTarget(if (isOrb) 0f else 1f)
            pillLabel.animate().cancel()
            pillLabel.animate().alpha(if (isOrb) 0f else 1f).setDuration(if (isOrb) 90L else 180L).start()
            pillMorphAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200L
                addUpdateListener { va ->
                    val f = va.animatedValue as Float
                    val cw = (startW + (targetW - startW) * f).toInt()
                    val ch = (startH + (targetH - startH) * f).toInt()
                    orbBox.layoutParams = orbBox.layoutParams.apply { width = cw; height = ch }
                    coreView.layoutParams = coreView.layoutParams.apply { width = cw; height = ch }
                }
                start()
            }
        }

        val bridge = com.jarvis.os.ui.cp07.Cp07OrganismBridge(
            onStateChanged = { sysState, fpsTier ->
                if (!applyingCp07Presentation) {
                    host.runUiSafe {
                        val spec = CoreC7PresentationPolicy.withSystemState(
                            currentCp07Presentation(),
                            sysState,
                            fpsTier
                        )
                        cp07LastPresentation = spec
                        applyCp07FallbackPresentation(spec)
                        runCatching { coreView.applyPresentation(spec) }
                        liquidEventListener?.invoke(
                            LiquidHomeEvent(
                                kind = LiquidHomeEventKind.CORE_STATE,
                                coreState = spec.systemState,
                                corePresentation = spec
                            )
                        )
                    }
                }
            },
            onOverlayAlphaClamped = { clampedAlpha -> overlayHost.alpha = clampedAlpha }
        )

        val openVoiceHud = {
            val mode = VoiceEngineRouter.getEffectiveMode(act)
            runCatching {
                act.startActivity(
                    Intent(act, JarvisAssistActivity::class.java).apply {
                        putExtra("preferred_voice_mode", mode.name)
                    }
                )
            }
            Unit
        }

        val controller = com.jarvis.os.ui.cp07.Cp07BottomOrbController(
            orbContainer = orbBox,
            tetherView = tetherView,
            dropletViews = droplets,
            onTabSelected = { tab ->
                OrganismHaptics.play(act, OrganismHaptics.Stage.TAB_CONFIRM, orbBox)
                host.selectTab(tab.index)
            },
            onOrbClicked = {
                OrganismHaptics.play(act, OrganismHaptics.Stage.ANTICIPATION, orbBox)
                runCatching { coreView.coreRendererOrNull()?.triggerClickPulse() }
                openVoiceHud()
            },
            onOrbLongPressed = {
                OrganismHaptics.play(act, OrganismHaptics.Stage.TAB_CONFIRM, orbBox)
                cp07OrbController?.toggleCore()
            },
            backdropScrim = cp07Scrim,
            onOrbPullUpToVoice = openVoiceHud,
            onPillMorphChanged = { isOrb -> animateOrbBoxShape(isOrb) },
            onDragVelocity = { vx, vy -> coreView.setInertialVelocity(vx, vy) },
            onPresentationGesture = { gesture -> CoreC7PresentationCommands.onGesture(gesture) }
        )

        cp07CoreView = coreView
        cp07OrbContainer = overlayHost
        cp07OrbController = controller
        cp07OrganismBridge = bridge

        val busListener: (OrganismStateBus.State) -> Unit = { st ->
            host.runUiSafe {
                bridge.onCallStateChanged(st.callYieldActive)
                bridge.onScreenStateChanged(!st.screenOffHibernated)
                applyCp07Presentation(currentCp07Presentation(st))
            }
        }
        cp07BusListener = busListener
        OrganismStateBus.addListener(busListener)
        busListener(OrganismStateBus.current())

        val typingBar = com.jarvis.os.ui.cp07.Cp07TypingReactiveBar(act, etCommand) { intent, raw ->
            when (intent) {
                com.jarvis.os.ui.cp07.Cp07TypingIntent.WHATSAPP_COMMERCE -> host.selectTab(1)
                com.jarvis.os.ui.cp07.Cp07TypingIntent.CURRENCY_SOURCING -> {
                    val first = CurrencyAndUnitParser.extractPrices(raw).firstOrNull()
                    if (first != null) {
                        val yer = CurrencyAndUnitParser.convertToYer(first.amount, first.currency).toLong()
                        showResultBanner("تحويل محلي فوري: ${first.amount} ${first.currency} ≈ $yer ر.ي")
                    } else {
                        host.selectTab(1)
                    }
                }
                com.jarvis.os.ui.cp07.Cp07TypingIntent.REMINDER_SCHEDULE -> host.selectTab(2)
                else -> Unit
            }
        }
        cp07TypingBar = typingBar
        typingBar.attachAboveCommandInput()

        if (flagsSnap.nowContextStrip) {
            (act as? MainActivity)?.let { mainAct ->
                nowContextHandle = NowContextStrip.attachToHomeTab(mainAct, tabHome as ViewGroup, JarvisDb.getInstance(mainAct))
            }
        }

        fun applyFeatureFlagsLive(snap: FeatureFlagsSnapshot, allowRendererResume: Boolean = true) {
            val navBar = act.findViewById<View?>(R.id.navBarContainer)
            val canResumeRenderer = allowRendererResume && activityResumed && !composePresentationActive
            if (composePresentationActive) {
                // Compose owns the visible layer. Do not initialize or resume the legacy GPU path.
                overlayHost.visibility = View.GONE
                coreView.onPause()
            } else {
                when {
                    snap.cp07CoreMode == Cp07CoreMode.OFF_CLASSIC_NAV -> {
                        overlayHost.visibility = View.GONE
                        coreView.onPause()
                        navBar?.visibility = View.VISIBLE
                    }
                    snap.cp07CoreMode == Cp07CoreMode.STATIC_VECTOR || snap.zeroGpuModeOverride ||
                        coreView.isUnavailable ||
                        !com.jarvis.os.ui.cp07.Cp07LiquidCoreView.supportsOpenGlEs3(act) ||
                        OrganismHaptics.isReduceMotionEnabled(act) || pm?.isPowerSaveMode == true -> {
                        overlayHost.visibility = View.VISIBLE
                        coreView.onPause()
                        coreView.visibility = View.GONE
                        cp07StaticFallbackView?.visibility = View.VISIBLE
                        navBar?.visibility = View.GONE
                    }
                    else -> {
                        overlayHost.visibility = View.VISIBLE
                        cp07StaticFallbackView?.visibility = View.GONE
                        coreView.visibility = View.VISIBLE
                        if (canResumeRenderer) {
                            if (!coreView.isRendererReady()) {
                                runCatching { coreView.initialize(R.raw.cp07_vert, R.raw.cp07_frag) }
                            }
                            coreView.onResume()
                        } else {
                            // Flag changes while paused must not create an EGL thread.
                            coreView.onPause()
                        }
                        navBar?.visibility = View.GONE
                    }
                }
            }
            if (!snap.dynamicIslandMaster) JarvisDynamicIslandOverlay.hide()
            if (snap.isClipboardPulseEnabled()) ClipboardPulseObserver.start(act) else ClipboardPulseObserver.stop(act)
            typingBar.containerView.visibility = if (snap.typingReactiveBar) typingBar.containerView.visibility else View.GONE
            nowContextHandle?.stripView?.visibility = if (snap.nowContextStrip) View.VISIBLE else View.GONE
        }
        cp07FeatureFlagsApplier = { snap, allowRendererResume ->
            applyFeatureFlagsLive(snap, allowRendererResume)
        }
        applyFeatureFlagsLive(flagsSnap)

        val flagListener: (FeatureFlagKey, FeatureFlagsSnapshot) -> Unit = { _, snap ->
            host.runUiSafe { applyFeatureFlagsLive(snap) }
        }
        featureFlagsListener = flagListener
        JarvisFeatureFlags.addListener(flagListener)
    }

    /** Restores XML visibility without starting a renderer while the activity is being destroyed. */
    fun restoreLegacyPresentation(allowRendererResume: Boolean = false) {
        cp07FeatureFlagsApplier?.invoke(JarvisFeatureFlags.load(act), allowRendererResume)
    }

    fun onResume(flags: FeatureFlagsSnapshot) {
        activityResumed = true
        audioGeneration++
        cp07AudioSmoother.resetSilence()
        cp07AudioRms = 0f
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(0f) }
        GeminiLiveClient.attachListener(homeLiveListener)
        if (!composePresentationActive) {
            val applier = cp07FeatureFlagsApplier
            if (applier != null) {
                // Reapply visibility and initialization together; onResume() alone cannot
                // initialize a renderer that was deferred during onCreate().
                applier(flags, true)
            } else {
                val pm = act.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val core = cp07CoreView
                if (flags.cp07CoreMode == Cp07CoreMode.ON && !flags.zeroGpuModeOverride &&
                    core?.isUnavailable != true &&
                    com.jarvis.os.ui.cp07.Cp07LiquidCoreView.supportsOpenGlEs3(act) &&
                    !OrganismHaptics.isReduceMotionEnabled(act) && pm?.isPowerSaveMode != true
                ) {
                    if (core != null) {
                        if (!core.isRendererReady()) {
                            runCatching { core.initialize(R.raw.cp07_vert, R.raw.cp07_frag) }
                        }
                        core.onResume()
                    }
                } else {
                    core?.onPause()
                }
            }
        } else {
            cp07CoreView?.onPause()
        }
        cp07OrganismBridge?.onScreenStateChanged(true)
        applyCp07Presentation(currentCp07Presentation())
        if (flags.nowContextStrip) nowContextHandle?.refresh?.invoke()
    }

    fun onPause() {
        activityResumed = false
        audioGeneration++
        cp07AudioSmoother.resetSilence()
        cp07AudioRms = 0f
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(0f) }
        cp07OrganismBridge?.onScreenStateChanged(false)
        cp07CoreView?.onPause()
        GeminiLiveClient.clearListener(homeLiveListener)
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus && JarvisFeatureFlags.ensureLoaded(act).nowContextStrip) {
            nowContextHandle?.refresh?.invoke()
        }
    }

    private fun currentCp07Presentation(
        state: OrganismStateBus.State = OrganismStateBus.current()
    ): CoreC7PresentationSpec {
        val pm = act.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val reduced = JarvisMotion.isReducedMotion(act) ||
            OrganismHaptics.isReduceMotionEnabled(act) || pm?.isPowerSaveMode == true
        return CoreC7PresentationPolicy.resolve(
            organism = state,
            // Share the Island context, but HIDDEN only hides Island and never sleeps this Core.
            islandState = state.presentation.islandState,
            islandHiddenSleepsHost = false,
            audioRms = cp07AudioRms,
            isReducedMotionOrPowerSave = reduced,
            nowMs = MonotonicTtlClock.nowMs()
        )
    }

    private fun applyCp07FallbackPresentation(spec: CoreC7PresentationSpec) {
        val fallback = cp07StaticFallbackView ?: return
        val glyph = when (spec.morphGlyph) {
            com.jarvis.os.ui.cp07.Cp07MorphGlyph.QUESTION_AR -> "?"
            com.jarvis.os.ui.cp07.Cp07MorphGlyph.EXCLAMATION -> "!"
            else -> null
        }
        val text = glyph ?: "تحدث مع جارفيس"
        if (fallback.text != text) fallback.text = text
    }

    private fun applyCp07Presentation(
        spec: CoreC7PresentationSpec,
        notifyCompose: Boolean = true
    ) {
        val core = cp07CoreView
        if (core == null) {
            applyCp07FallbackPresentation(spec)
            return
        }
        val bridge = cp07OrganismBridge
        var effective = spec
        applyingCp07Presentation = true
        try {
            effective = if (spec.systemState == com.jarvis.os.ui.cp07.Cp07SystemState.XRAY_LENS &&
                bridge?.requestState(spec.systemState) == false
            ) {
                // Preserve the existing WORK-consent gate without letting Island and Core diverge.
                currentCp07Presentation(OrganismStateBus.current().copy(xRayActive = false))
            } else {
                bridge?.requestState(spec.systemState)
                spec
            }
        } finally {
            applyingCp07Presentation = false
        }
        applyCp07FallbackPresentation(effective)
        val semanticChanged = cp07LastPresentation?.let {
            it.systemState != effective.systemState || it.morphGlyph != effective.morphGlyph
        } != false
        cp07LastPresentation = effective
        runCatching { core.applyPresentation(effective) }
        if (notifyCompose || semanticChanged) {
            liquidEventListener?.invoke(
                LiquidHomeEvent(
                    kind = LiquidHomeEventKind.CORE_STATE,
                    coreState = effective.systemState,
                    corePresentation = effective
                )
            )
        }
    }

    private fun publishAudioAmplitude(rawLevel: Float) {
        if (!activityResumed) {
            cp07AudioSmoother.resetSilence()
            cp07AudioRms = 0f
            runCatching { JarvisDynamicIslandOverlay.updateAudioRms(0f) }
            return
        }
        val smoothed = cp07AudioSmoother.update(rawLevel, 16f)
        cp07AudioRms = smoothed
        if (GeminiLiveClient.isActive()) {
            CoreC7PresentationCommands.setVoiceState(
                if (smoothed >= CoreC7PresentationPolicy.SPEECH_RMS_THRESHOLD) {
                    CoreC7VoiceState.SPEAKING
                } else {
                    CoreC7VoiceState.LISTENING
                },
                source = CoreC7PresentationSource.AUDIO
            )
        }
        runCatching { JarvisDynamicIslandOverlay.updateAudioRms(smoothed) }
        host.runUiSafe { applyCp07Presentation(currentCp07Presentation(), notifyCompose = false) }
        liquidEventListener?.invoke(
            LiquidHomeEvent(
                kind = LiquidHomeEventKind.AUDIO,
                audioRms = smoothed,
                audioGeneration = audioGeneration
            )
        )
    }

    fun onVoiceResult(heard: String) {
        pendingCommandSource = CoreC7PresentationSource.VOICE_COMMAND
        CoreC7PresentationCommands.setVoiceState(CoreC7VoiceState.NONE)
        commandCapsuleHost?.visibility = View.VISIBLE
        etCommand.setText(heard)
        tvResponse.visibility = View.VISIBLE
        tvResponse.text = "التقطت: «$heard» — اضغط إرسال أو عدّل النص."
        liquidEventListener?.invoke(LiquidHomeEvent(LiquidHomeEventKind.VOICE_TEXT, text = heard))
    }

    fun runCommandText(cmd: String) {
        val trimmed = cmd.trim()
        if (trimmed.isEmpty()) return
        val source = pendingCommandSource
        pendingCommandSource = CoreC7PresentationSource.TEXT_COMMAND
        CoreC7PresentationCommands.submit(trimmed, source)
        val offlineMode = JarvisFeatureFlags.ensureLoaded(act).offlineAssistantMode
        commandCapsuleHost?.visibility = View.VISIBLE
        if (etCommand.text.toString().trim() == trimmed) etCommand.setText("")
        appendChatBubble(trimmed, isUser = true)
        showThinking("جارٍ التفكير...")

        InstantCommandRuntime.handle(act, trimmed)?.let { response ->
            showResponse(response)
            host.refreshDashboard()
            return
        }

        if (OfflineLlmPolicy.extractExplicitLocalPrompt(trimmed) != null) {
            btnConfirmPending.visibility = View.GONE
            JarvisExecutors.cloudNet.execute {
                val response = GeminiClient.askCloud(act.applicationContext, trimmed)
                host.runUiSafe { showResponse(response); host.refreshDashboard() }
            }
            return
        }

        VoiceNoteAnalyzer.parseVoiceAnalyzeCommand(trimmed)?.let { spec ->
            if (offlineMode) {
                showResponse(CommandResponse(OfflineAssistantPolicy.LOCAL_AUDIO_MESSAGE))
                return
            }
            showThinking("جارٍ البحث عن التسجيل الصوتي وتفريغه...")
            btnConfirmPending.visibility = View.GONE
            JarvisExecutors.cloudNet.execute {
                val res = VoiceNoteAnalyzer.analyzeLatestVoiceNotes(act.applicationContext, spec)
                host.runUiSafe {
                    showResponse(res)
                    host.refreshDashboard()
                }
            }
            return
        }

        if (!SkydiveEngine.isSessionActive()) {
            val localFirst = CommandGrammar.handleLocalOnly(act, trimmed)
            if (localFirst != null) {
                showResponse(localFirst)
                host.refreshDashboard()
                return
            }
        }

        val skyStep = SkydiveEngine.parseStep(trimmed)
        if (skyStep !is SkydiveEngine.ParsedStep.Unknown && skyStep !is SkydiveEngine.ParsedStep.Stop) {
            showThinking("جارٍ التنفيذ على الشاشة...")
            btnConfirmPending.visibility = View.GONE
            val runAction = {
                SkydiveEngine.runStep(act.applicationContext, trimmed) { status ->
                    host.runUiSafe {
                        hideThinking()
                        CoreC7PresentationCommands.complete()
                        tvResponse.visibility = View.GONE
                        appendChatBubble(status, isUser = false)
                        host.refreshDashboard()
                    }
                }
            }
            if (SkydiveEngine.needsExternalForeground(skyStep)) {
                act.moveTaskToBack(true)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(runAction, 250L)
            } else {
                runAction()
            }
            return
        }
        if (skyStep is SkydiveEngine.ParsedStep.Stop && SkydiveEngine.isSessionActive()) {
            SkydiveEngine.stopSession(act.applicationContext, "تم إيقاف المساعدة المباشرة.")
            hideThinking()
            showResultBanner("تم إيقاف المساعدة المباشرة ✅")
            host.refreshDashboard()
            return
        }

        if (SkydiveEngine.isSessionActive()) {
            val local = CommandGrammar.handleLocalOnly(act, trimmed)
            if (local != null) {
                showResponse(local)
                host.refreshDashboard()
                return
            }
        }
        if (OfflineAssistantPolicy.shouldBlockCloudFallback(offlineMode, trimmed)) {
            showResponse(CommandResponse(OfflineAssistantPolicy.LOCAL_ONLY_MESSAGE))
            return
        }
        showThinking("جارٍ تجهيز الرد...")
        btnConfirmPending.visibility = View.GONE
        JarvisExecutors.cloudNet.execute {
            val aiRes = GeminiClient.askCloud(act.applicationContext, trimmed)
            host.runUiSafe {
                showResponse(aiRes)
                host.refreshDashboard()
            }
        }
    }

    @Suppress("DEPRECATION")
    fun handleIncomingShareIntent(inIntent: Intent?) {
        val action = inIntent?.action ?: return
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return
        val mime = inIntent.type.orEmpty()
        val uris = ArrayList<Uri>()
        if (action == Intent.ACTION_SEND) {
            val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                inIntent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                inIntent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (streamUri != null) uris.add(streamUri)
        } else {
            val list: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                inIntent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                inIntent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }
            if (list != null) uris.addAll(list)
        }

        if (uris.any { it.scheme.equals("file", ignoreCase = true) }) {
            host.toast("حماية أمنية: تم رفض رابط ملف محلي غير آمن.")
            inIntent.action = Intent.ACTION_MAIN
            return
        }

        if (mime == "text/plain" && uris.isEmpty()) {
            val shared = inIntent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            if (shared.isNotEmpty()) {
                inIntent.action = Intent.ACTION_MAIN
                host.selectTab(0)
                QuickCaptureSheet.show(activity = act, sharedText = shared, mimeType = mime, onWorkspaceText=onShareToWorkspace)
            }
            return
        }

        if (uris.isNotEmpty()) {
            inIntent.action = Intent.ACTION_MAIN
            host.selectTab(0)
            val sharedText = inIntent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            QuickCaptureSheet.show(
                activity = act,
                sharedText = sharedText,
                sharedUris = uris,
                mimeType = mime,
                onAnalyzeAudioOneShot = if (mime.startsWith("audio/") || mime == "application/ogg") {
                    { audioUri, audioMime ->
                        showThinking("جارٍ تفريغ وتحليل التسجيل الصوتي...")
                        btnConfirmPending.visibility = View.GONE
                        JarvisExecutors.cloudNet.execute {
                            val res = VoiceNoteAnalyzer.analyzeSharedAudioUri(act.applicationContext, audioUri, audioMime)
                            host.runUiSafe {
                                showResponse(res)
                                host.refreshDashboard()
                            }
                        }
                    }
                } else null
            )
        }
    }

    fun startVoiceCapture() {
        val mgr = voiceInput ?: VoiceInputManager(
            context = act,
            onResult = { text ->
                host.runUiSafe {
                    hideThinking()
                    onVoiceResult(text)
                }
            },
            onStatus = { st -> host.runUiSafe { showThinking(st) } },
            onError = { err ->
                host.runUiSafe {
                    hideThinking()
                    tvResponse.visibility = View.VISIBLE
                    val offlineMode = JarvisFeatureFlags.ensureLoaded(act).offlineAssistantMode
                    val errorText = if (offlineMode) {
                        // Never silently open a network recognizer after a local error.
                        "$err — لم يتم فتح مزود صوت سحابي بديلًا."
                    } else {
                        "$err — جارٍ فتح نافذة الصوت الرسمية..."
                    }
                    tvResponse.text = errorText
                    liquidEventListener?.invoke(
                        LiquidHomeEvent(
                            kind = LiquidHomeEventKind.CHAT,
                            text = errorText,
                            isError = true
                        )
                    )
                    if (!offlineMode) {
                        try {
                            val fallbackIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "تحدث بأمرك لـ JARVIS")
                            }
                            host.launchers.voiceActivity.launch(fallbackIntent)
                        } catch (_: Throwable) {
                            tvResponse.text = err
                            liquidEventListener?.invoke(
                                LiquidHomeEvent(
                                    kind = LiquidHomeEventKind.CHAT,
                                    text = err,
                                    isError = true
                                )
                            )
                        }
                    }
                }
            },
            onAmplitude = { level -> publishAudioAmplitude(level) }
        ).also { voiceInput = it }

        if (mgr.isListening()) {
            mgr.stopListening()
            CoreC7PresentationCommands.setVoiceState(CoreC7VoiceState.NONE)
            hideThinking()
        } else {
            showThinking("جارٍ الاستماع...")
            CoreC7PresentationCommands.setVoiceState(CoreC7VoiceState.LISTENING)
            mgr.startListening()
        }
    }

    private fun restoreRecentChatHistory() {
        JarvisExecutors.uiDb.execute {
            val turns = runCatching { JarvisDb.getInstance(act.applicationContext).getRecentChatTurns(20) }.getOrDefault(emptyList())
            if (turns.isEmpty()) return@execute
            host.runUiSafe {
                turns.forEach { (role, text) ->
                    appendChatBubble(text, isUser = role.equals("user", ignoreCase = true))
                }
            }
        }
    }

    private fun showThinking(label: String) {
        homeHeroEmpty.visibility = View.GONE
        tvThinkingLabel.text = label
        homeThinkingRow.visibility = View.VISIBLE
        chatScrollView.post { chatScrollView.fullScroll(View.FOCUS_DOWN) }
        liquidEventListener?.invoke(LiquidHomeEvent(LiquidHomeEventKind.THINKING, text = label))
    }

    private fun hideThinking() {
        homeThinkingRow.visibility = View.GONE
        liquidEventListener?.invoke(LiquidHomeEvent(LiquidHomeEventKind.THINKING))
    }

    /** Used by the Compose approval CTA; the original button listener remains the single execution path. */
    fun confirmPendingForCompose(): Boolean {
        if (pendingApproval == null || btnConfirmPending.visibility != View.VISIBLE) return false
        return btnConfirmPending.performClick()
    }

    /**
     * Unlimited conversation bubbles (#1E3A5F user / #161E2E AI) with inline Copy & Retry actions.
     */
    fun appendChatBubble(text: String, isUser: Boolean, isError: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        homeHeroEmpty.visibility = View.GONE
        if (isUser) lastUserCommand = clean
        if (!chatDedupPolicy.acceptAndRecord(clean, isUser, MonotonicTtlClock.nowMs())) return
        liquidEventListener?.invoke(
            LiquidHomeEvent(
                kind = LiquidHomeEventKind.CHAT,
                text = clean,
                isUser = isUser,
                isError = isError
            )
        )

        val d = { v: Int -> ObsidianSheetFactory.dp(act, v) }
        val wrapper = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = if (isUser) Gravity.START else Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = d(8) }
        }

        val bubble = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundResource(if (isUser) R.drawable.bg_bubble_user else R.drawable.bg_bubble_ai)
            setPadding(d(14), d(10), d(14), d(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        bubble.addView(TextView(act).apply {
            this.text = clean
            setTextColor(
                Color.parseColor(
                    when {
                        isError -> ObsidianSheetFactory.ACCENT_DANGER
                        isUser -> "#E0F2FE"
                        else -> ObsidianSheetFactory.INK_PRIMARY
                    }
                )
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            letterSpacing = 0f
            setLineSpacing(0f, 1.55f)
            setTextIsSelectable(true)
        })

        // Inline Copy / Retry actions on AI & error bubbles
        if (!isUser) {
            val actions = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(0, d(6), 0, 0)
            }
            val btnCopy = TextView(act).apply {
                this.text = "نسخ"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                letterSpacing = 0f
                setPadding(d(10), d(6), d(10), d(6))
                background = ObsidianSheetFactory.roundedBg(act, ObsidianSheetFactory.SURFACE_3, ObsidianSheetFactory.BORDER_HAIRLINE, radiusDp = 999)
                isClickable = true
                isFocusable = true
                JarvisMotion.applyJarvisPressFeedback(this)
                setOnClickListener {
                    val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("jarvis_reply", clean))
                    host.toast("تم نسخ الرد ✅")
                }
            }
            actions.addView(btnCopy)

            if (isError && lastUserCommand.isNotBlank()) {
                val cmdToRetry = lastUserCommand
                val btnRetry = TextView(act).apply {
                    this.text = "إعادة المحاولة"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_ON_ACCENT))
                    letterSpacing = 0f
                    setPadding(d(12), d(6), d(12), d(6))
                    background = ObsidianSheetFactory.roundedBg(act, ObsidianSheetFactory.ACCENT_PRIMARY, ObsidianSheetFactory.ACCENT_PRIMARY, radiusDp = 999, strokeDp = 0)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = d(8) }
                    isClickable = true
                    isFocusable = true
                    JarvisMotion.applyJarvisPressFeedback(this)
                    setOnClickListener { runCommandText(cmdToRetry) }
                }
                actions.addView(btnRetry)
            }
            bubble.addView(actions)
        }

        wrapper.addView(bubble)
        chatFeedContainer.addView(wrapper)
        chatScrollView.post { chatScrollView.fullScroll(View.FOCUS_DOWN) }
    }

    fun showResponse(res: CommandResponse) {
        hideThinking()
        CoreC7PresentationCommands.complete(approvalPending = res.pending != null)
        val clean = cleanMarkdownForUi(res.message)
        val isErrorOrTimeout = clean.contains("لا يوجد اتصال") ||
            clean.contains("انتهت المهلة") ||
            clean.contains("تعذّر") ||
            clean.contains("خطأ")
        tvResponse.visibility = View.GONE
        tvResponse.setOnClickListener(null)
        appendChatBubble(clean, isUser = false, isError = isErrorOrTimeout)
        when (res.uiAction) {
            "INSTANT_STOP", "INSTANT_WAIT", "INSTANT_SILENT" -> VoiceOutputManager.stop()
            "INSTANT_SPEAK" -> VoiceOutputManager.speakAlways(act, res.message)
            else -> VoiceOutputManager.speakIfHeadset(act, res.message, isSentinelAlert = false)
        }
        pendingApproval = res.pending
        btnConfirmPending.visibility = if (res.pending != null) View.VISIBLE else View.GONE
        if (res.pending != null) btnConfirmPending.text = res.pending.promptText
        liquidEventListener?.invoke(
            LiquidHomeEvent(
                kind = LiquidHomeEventKind.APPROVAL,
                text = res.pending?.promptText.orEmpty()
            )
        )
        when (res.uiAction) {
            "START_LIVE" -> act.startActivity(Intent(act, JarvisAssistActivity::class.java))
            "STOP_LIVE" -> if (GeminiLiveClient.isActive()) GeminiLiveClient.stop("تم إيقاف البث الحي.")
        }
    }

    fun showResultBanner(msg: String) {
        hideThinking()
        CoreC7PresentationCommands.complete()
        tvResponse.visibility = View.VISIBLE
        tvResponse.setOnClickListener(null)
        tvResponse.text = msg
        liquidEventListener?.invoke(LiquidHomeEvent(LiquidHomeEventKind.STATUS, text = msg))
        host.toast(msg.lines().firstOrNull()?.take(80) ?: msg)
    }

    fun release() {
        activityResumed = false
        approvalCancellationRegistration?.invoke()
        approvalCancellationRegistration = null
        liquidEventListener = null
        featureFlagsListener?.let { JarvisFeatureFlags.removeListener(it) }
        featureFlagsListener = null
        cp07FeatureFlagsApplier = null
        composePresentationActive = false
        cp07BusListener?.let { OrganismStateBus.removeListener(it) }
        cp07BusListener = null
        cp07OrbController?.release()
        cp07OrbController = null
        cp07CoreView?.release()
        cp07CoreView = null
        cp07TypingBar?.release()
        cp07TypingBar = null
        nowContextHandle?.detach?.invoke()
        nowContextHandle = null
        GeminiLiveClient.clearListener(homeLiveListener)
        voiceInput?.stopListening()
        VoiceOutputManager.stop()
    }

    private fun cleanMarkdownForUi(raw: String): String =
        raw.replace("**", "").replace("__", "").replace("`", "").replace(Regex("(?m)^#{1,6}\\s+"), "").trim()
}
