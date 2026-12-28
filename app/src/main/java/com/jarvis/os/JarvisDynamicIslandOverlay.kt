package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07LiquidCoreView
import com.jarvis.os.ui.cp07.Cp07MorphGlyph
import com.jarvis.os.ui.cp07.Cp07SystemState
import com.jarvis.os.ui.cp07.Cp07SocialExpression
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import kotlin.math.abs

enum class IslandPriority(val rank: Int) {
    CALL_OR_ALARM(100),
    CALIBRATION(90),
    LIVE_VOICE_OR_SILENT(80),
    AMBIENT_COMPANION(70),
    ACTIVE_TASK(60),
    INCOMING_NOTIFICATION(50)
}

enum class IslandState {
    HIDDEN,
    LIVE_VOICE,
    AI_CONSENT_SESSION,
    CAMPAIGN_PROGRESS,
    CALIBRATION_MODE,
    INCOMING_NOTIFICATION,
    TIMER_ALARM,
    SILENT_COMPANION,
    MEDIA_COMPANION,
    ACTIVE_TASK
}

data class DynamicIslandCp07Spec(
    val systemState: Cp07SystemState,
    val morphGlyph: Cp07MorphGlyph,
    val fpsTier: Cp07FpsTier,
    val orbNormY: Float,
    val progress: Float
)

/**
 * Pure-JVM Core C7 Dynamic Island expression mapper.
 * Maps IslandState + OrganismStateBus + live audio RMS into CP07 liquid states,
 * morph glyphs (! / ؟ / speaking harmonic), normalized orb anchor, and Mali-G57 FPS tier.
 */
object DynamicIslandCp07Mapper {
    fun resolve(
        islandState: IslandState,
        organism: OrganismStateBus.State,
        progressPct: Int? = null,
        audioRms: Float = 0f,
        isReducedMotionOrPowerSave: Boolean = false,
        renderFpsCap: Int = 60
    ): DynamicIslandCp07Spec {
        val safeRms = if (audioRms.isFinite()) audioRms.coerceIn(0f, 1f) else 0f
        val rawProgress = progressPct?.let { (it / 100f).coerceIn(0f, 1f) }
            ?: organism.orbitProgress?.coerceIn(0f, 1f)
            ?: 0f

        if (organism.screenOffHibernated || organism.callYieldActive || islandState == IslandState.HIDDEN) {
            return DynamicIslandCp07Spec(
                systemState = Cp07SystemState.SLEEP_TUCKED,
                morphGlyph = Cp07MorphGlyph.NONE,
                fpsTier = Cp07FpsTier.STATIC_SLEEP_0,
                orbNormY = 0f,
                progress = rawProgress
            )
        }

        if (organism.thermalWarning && islandState != IslandState.INCOMING_NOTIFICATION) {
            return DynamicIslandCp07Spec(
                systemState = Cp07SystemState.THERMAL_GUARD,
                morphGlyph = Cp07MorphGlyph.EXCLAMATION,
                fpsTier = Cp07FpsTier.STATIC_SLEEP_0,
                orbNormY = -0.24f,
                progress = rawProgress
            )
        }

        val baseState: Cp07SystemState
        val baseGlyph: Cp07MorphGlyph
        val activeMotion: Boolean

        when {
            islandState == IslandState.INCOMING_NOTIFICATION -> {
                baseState = Cp07SystemState.IDLE
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
            organism.lowBatteryAlert || organism.lowVoltageAlert -> {
                baseState = Cp07SystemState.LOW_BATTERY
                baseGlyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = false
            }
            organism.reminderActive || islandState == IslandState.TIMER_ALARM -> {
                baseState = Cp07SystemState.REMINDER_ALERT
                baseGlyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = true
            }
            organism.xRayActive -> {
                baseState = Cp07SystemState.XRAY_LENS
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            islandState == IslandState.AI_CONSENT_SESSION -> {
                baseState = Cp07SystemState.APPROVAL
                baseGlyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            islandState == IslandState.LIVE_VOICE -> {
                val isSpeaking = safeRms >= 0.08f
                baseState = if (isSpeaking) Cp07SystemState.SPEAKING else Cp07SystemState.LISTENING
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            islandState == IslandState.MEDIA_COMPANION -> {
                baseState = Cp07SystemState.SPEAKING
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            islandState == IslandState.CALIBRATION_MODE -> {
                baseState = Cp07SystemState.THINKING
                baseGlyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            islandState == IslandState.CAMPAIGN_PROGRESS || islandState == IslandState.ACTIVE_TASK -> {
                baseState = Cp07SystemState.APPROVAL
                baseGlyph = when (organism.emotion) {
                    OrganismStateBus.Emotion.SURPRISED -> Cp07MorphGlyph.EXCLAMATION
                    OrganismStateBus.Emotion.WAITING -> Cp07MorphGlyph.QUESTION_AR
                    else -> Cp07MorphGlyph.NONE
                }
                activeMotion = true
            }
            organism.emotion == OrganismStateBus.Emotion.SURPRISED -> {
                baseState = Cp07SystemState.REMINDER_ALERT
                baseGlyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = true
            }
            organism.emotion == OrganismStateBus.Emotion.WAITING -> {
                baseState = Cp07SystemState.THINKING
                baseGlyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            organism.offlineQueueCount > 0 -> {
                baseState = Cp07SystemState.OFFLINE_LOCAL
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
            else -> {
                baseState = Cp07SystemState.IDLE
                baseGlyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
        }

        val fpsTier = when {
            isReducedMotionOrPowerSave || renderFpsCap <= 0 || organism.thermalWarning -> Cp07FpsTier.STATIC_SLEEP_0
            renderFpsCap <= 24 -> Cp07FpsTier.IDLE_24
            activeMotion || safeRms > 0.02f -> Cp07FpsTier.ACTIVE_60
            else -> Cp07FpsTier.IDLE_24
        }

        val orbNormY = if (baseGlyph != Cp07MorphGlyph.NONE) -0.24f else 0f

        return DynamicIslandCp07Spec(
            systemState = baseState,
            morphGlyph = baseGlyph,
            fpsTier = fpsTier,
            orbNormY = orbNormY,
            progress = rawProgress
        )
    }
}

/**
 * Native JARVIS Dynamic Island 2.0 interactive overlay.
 * - Prefers TYPE_ACCESSIBILITY_OVERLAY when AccessibilityService is attached (renders above status bar,
 *   avoiding Android 15 status-bar touch interception).
 * - Falls back to TYPE_APPLICATION_OVERLAY with a taller touchable compact pill (+10dp) otherwise.
 * - Pure #000000 rounded fill with crisp 1dp accent border and zero blur (Unisoc T620 60fps safe).
 * - Animates alpha/translationY/scaleX on the inner container instead of per-frame WindowManager relayouts.
 */
object JarvisDynamicIslandOverlay {

    private data class IslandItem(
        val state: IslandState,
        val priority: IslandPriority,
        val title: String,
        val subtitle: String,
        val onPrimaryAction: (() -> Unit)? = null,
        val pendingIntent: PendingIntent? = null,
        val targetPackageName: String? = null,
        val autoCollapseMs: Long = 0L,
        val autoHideOnCollapse: Boolean = false,
        val expandImmediately: Boolean = false,
        val progressPct: Int? = null,
        val customAccentColor: Int? = null,
        val customActionLabel: String? = null,
        val socialExpression: Cp07SocialExpression = Cp07SocialExpression.NEUTRAL,
        val createdAtMs: Long = android.os.SystemClock.elapsedRealtime()
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val itemQueue = ArrayDeque<IslandItem>()

    @Volatile private var a11yServiceRef: WeakReference<AccessibilityService>? = null
    @Volatile private var appContextRef: Context? = null

    @Volatile private var visible = false
    @Volatile private var expanded = false
    @Volatile private var currentHostIsA11y = false
    @Volatile private var currentState: IslandState = IslandState.HIDDEN
    @Volatile private var currentPriority: IslandPriority = IslandPriority.INCOMING_NOTIFICATION
    @Volatile private var currentTitle: String = ""
    @Volatile private var currentSubtitle: String = ""
    @Volatile private var currentProgressPct: Int? = null
    @Volatile private var currentAutoHideOnCollapse = false
    @Volatile private var currentAutoCollapseMs = 6000L
    @Volatile private var silentMuted = false
    @Volatile private var lastProgressBannerMs = 0L
    @Volatile private var lastProgressBannerPct = -1

    @Volatile private var primaryAction: (() -> Unit)? = null
    @Volatile private var currentPendingIntent: PendingIntent? = null
    @Volatile private var currentTargetPackageName: String? = null
    @Volatile private var currentCustomAccentColor: Int? = null
    @Volatile private var currentSocialExpression = Cp07SocialExpression.NEUTRAL
    @Volatile private var currentCreatedAtMs = 0L
    @Volatile private var currentCustomActionLabel: String? = null

    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var rootView: LinearLayout? = null
    @Volatile private var contentContainer: LinearLayout? = null
    @Volatile private var titleTv: TextView? = null
    @Volatile private var subtitleTv: TextView? = null
    @Volatile private var dotView: View? = null
    // Main-thread only: a passive card returns to its actual foreground origin, never guesses HOME.
    private var passiveOrigin: com.jarvis.os.ui.cp07.CoreSurface? = null
    @Volatile private var cp07CoreView: Cp07LiquidCoreView? = null
    private var livingTaskVisualActive = false
    // Tracks the last painted island geometry, not the incoming event state.
    // Prevents spurious liquid click pulses during high-frequency progress/RMS updates.
    private var lastRenderedExpanded: Boolean? = null
    @Volatile private var lastAudioRms: Float = 0f
    @Volatile private var glyphTv: TextView? = null
    @Volatile private var orbitBadgeTv: TextView? = null
    @Volatile private var progressBar: ProgressBar? = null
    @Volatile private var lowVoltageStartedMs: Long = 0L
    @Volatile private var organismListener: ((OrganismStateBus.State) -> Unit)? = null
    @Volatile private var actionsRow: LinearLayout? = null
    @Volatile private var actionBtn: TextView? = null
    @Volatile private var dismissBtn: TextView? = null
    @Volatile private var pillBg: GradientDrawable? = null
    @Volatile private var currentParams: WindowManager.LayoutParams? = null
    private val activeSprings = mutableListOf<SpringAnimation>()

    @Volatile private var screenOffReceiver: BroadcastReceiver? = null
    @Volatile private var screenOffReceiverContext: Context? = null

    private val autoCollapseRunnable = Runnable {
        if (!visible || rootView == null) return@Runnable
        val ctx = resolveOverlayContext(appContextRef) ?: return@Runnable
        if (expanded) {
            if (currentAutoHideOnCollapse) {
                dismissCurrentOrHide(ctx)
            } else {
                setExpanded(ctx, targetExpanded = false)
            }
        } else if (currentAutoHideOnCollapse) {
            dismissCurrentOrHide(ctx)
        }
    }

    fun attachAccessibilityService(svc: AccessibilityService?) {
        a11yServiceRef = if (svc != null) WeakReference(svc) else null
    }

    fun isVisible(): Boolean = visible

    /** Only the real live/task surface can claim the explicitly addressed transfer. */
    private const val CONTINUITY_LIVE_TITLE = "JARVIS · Live"
    private val continuityLiveWatch = object : Runnable {
        override fun run() {
            if (!visible || currentTitle != CONTINUITY_LIVE_TITLE || currentState != IslandState.LIVE_VOICE) return
            if (!GeminiLiveClient.isActive() || EmergencyLatch.isStopped() ||
                OverlayCoordinator.isHibernated() || CallStateObserver.isInCall()) {
                com.jarvis.os.ui.cp07.SharedCoreContinuity.engine.clear("live ended or safety")
                hideInternal()
            } else mainHandler.postDelayed(this, 1000L)
        }
    }

    fun claimLiveContinuity(context: Context) {
        mainHandler.post {
            if (EmergencyLatch.isStopped() || !GeminiLiveClient.isActive()) return@post
            if (visible && currentState in setOf(IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS)) {
                claimLiveContinuityOnMain()
            } else if (!visible && canUseCp07Core(context)) {
                // Existing live session and action ownership remain in Gemini/Skydive.
                // This is only a second visual surface, subject to existing overlay gates.
                show(context, IslandState.LIVE_VOICE, CONTINUITY_LIVE_TITLE, "الجلسة الحية نشطة")
            }
        }
    }

    private fun claimLiveContinuityOnMain() {
        if (visible && !currentTitle.startsWith("TEST ·") && currentState in setOf(IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS, IslandState.INCOMING_NOTIFICATION)) {
            cp07CoreView?.claimContinuity(com.jarvis.os.ui.cp07.CoreSurface.ISLAND)
            if (currentTitle == CONTINUITY_LIVE_TITLE) {
                mainHandler.removeCallbacks(continuityLiveWatch)
                mainHandler.postDelayed(continuityLiveWatch, 1000L)
            }
        }
    }

    fun handoffToVoice(): Boolean {
        if (!visible || currentTitle.startsWith("TEST ·") || currentState !in setOf(IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS)) return false
        return cp07CoreView?.offerContinuity(com.jarvis.os.ui.cp07.CoreSurface.ISLAND,
            com.jarvis.os.ui.cp07.CoreSurface.VOICE) == true
    }

    fun handoffFromHome(source: Cp07LiquidCoreView) {
        val continuity = com.jarvis.os.ui.cp07.SharedCoreContinuity.engine
        val epoch = com.jarvis.os.ui.cp07.SharedCoreContinuity.safetyEpoch()
        val passive = currentState == IslandState.INCOMING_NOTIFICATION
        val pending = if (passive) continuity.hasPendingFor(com.jarvis.os.ui.cp07.CoreSurface.ISLAND, epoch, allowRuntime = false)
            else continuity.hasRuntimePending(epoch)
        if (!pending && visible && !currentTitle.startsWith("TEST ·") && currentState in setOf(
                IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS, IslandState.INCOMING_NOTIFICATION) &&
            cp07CoreView?.continuityAllowed() == true &&
            source.offerContinuity(com.jarvis.os.ui.cp07.CoreSurface.HOME, com.jarvis.os.ui.cp07.CoreSurface.ISLAND,
                spatialOnly = currentState == IslandState.INCOMING_NOTIFICATION)) {
            if (currentState == IslandState.INCOMING_NOTIFICATION)
                passiveOrigin = com.jarvis.os.ui.cp07.CoreSurface.HOME
            claimLiveContinuityOnMain()
        }
    }

    fun debugNamedTask(id: String, complete: Boolean): Boolean {
        if (!visible || currentState != IslandState.ACTIVE_TASK || !currentTitle.startsWith("TEST ·")) return false
        val core = cp07CoreView ?: return false
        if (!core.continuityAllowed()) return false
        return if (complete) core.completeLivingTask(id) else core.launchLivingTask(id, 1.25f, -.42f)
    }

    /** Visible synthetic TEST card only; no runtime task, network or live voice action. */
    fun debugTravel(interrupt: Boolean): Boolean {
        if (!visible || !currentTitle.startsWith("TEST ·")) return false
        val core = cp07CoreView ?: return false
        if (interrupt) { core.debugInterruptTravel(); return true }
        return core.debugTravelFromScreenCenter()
    }

    fun debugStatus(context: Context): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        return listOf(
            "State: $currentState / visible=$visible",
            "Renderer: " + if (!visible) "not mounted" else if (cp07CoreView != null) "CP07 mounted (GPU output unverified)" else "Fallback",
            "Overlay permission: " + Settings.canDrawOverlays(context),
            "Accessibility connected: " + JarvisState.a11yLiveConnected,
            "Notification listener connected: " + JarvisState.nlsLiveConnected,
            "Power saver: " + (pm?.isPowerSaveMode == true),
            "Reduced motion: " + JarvisMotion.isReducedMotion(context),
            "Core mode: " + flags.cp07CoreMode,
            "Zero GPU override: " + flags.zeroGpuModeOverride,
            "Emergency stop: " + EmergencyLatch.isStopped(),
            com.jarvis.os.ui.cp07.SharedCoreContinuity.engine.status(),
            cp07CoreView?.coreRendererOrNull()?.continuityDiagnostics() ?: "No live simulation",
            cp07CoreView?.frameDiagnostics() ?: "No GL frame samples",
            com.jarvis.os.ui.cp07.Cp08TravelDiagnostics.status()
        ).joinToString("\n")
    }


    /** Feeds live microphone / TTS RMS amplitude [0..1] into the Dynamic Island CP07 liquid core. */
    fun updateAudioRms(level: Float) {
        val clamped = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        lastAudioRms = clamped
        val core = cp07CoreView ?: return
        core.setAudioRms(clamped)
        if (visible && currentState == IslandState.LIVE_VOICE) {
            mainHandler.post {
                val ctx = resolveOverlayContext(appContextRef) ?: return@post
                syncCp07Expression(ctx, OrganismStateBus.current())
            }
        }
    }

    fun show(
        context: Context,
        state: IslandState,
        title: String,
        subtitle: String = "",
        onPrimaryAction: (() -> Unit)? = null
    ) {
        if (state == IslandState.HIDDEN) {
            hide()
            return
        }
        val item = IslandItem(
            state = state,
            priority = defaultPriorityFor(state),
            title = title,
            subtitle = subtitle,
            onPrimaryAction = onPrimaryAction,
            autoCollapseMs = 0L,
            autoHideOnCollapse = false,
            expandImmediately = false
        )
        enqueueOrShow(context, item)
    }

    /**
     * App-aware Dynamic Island capsule (v2.4.0) with custom edge color, action label, and privacy TTL.
     */
    fun showAppAwareCapsule(
        context: Context,
        title: String,
        subtitle: String,
        accentColor: Int,
        actionLabel: String,
        autoHideMs: Long = 6000L,
        pendingIntent: PendingIntent? = null,
        socialExpression: Cp07SocialExpression = Cp07SocialExpression.NEUTRAL,
        onAction: (() -> Unit)? = null
    ) {
        val item = IslandItem(
            state = IslandState.INCOMING_NOTIFICATION,
            priority = IslandPriority.INCOMING_NOTIFICATION,
            title = title,
            subtitle = subtitle,
            onPrimaryAction = onAction,
            pendingIntent = pendingIntent,
            autoCollapseMs = autoHideMs.coerceAtLeast(2000L),
            autoHideOnCollapse = true,
            expandImmediately = true,
            customAccentColor = accentColor,
            customActionLabel = actionLabel,
            socialExpression = socialExpression
        )
        enqueueOrShow(context, item)
    }

    fun showNotificationBanner(
        context: Context,
        title: String,
        preview: String,
        pendingIntent: PendingIntent? = null,
        packageName: String? = null,
        autoCollapseMs: Long = 6000L
    ) {
        val item = IslandItem(
            state = IslandState.INCOMING_NOTIFICATION,
            priority = IslandPriority.INCOMING_NOTIFICATION,
            title = title.ifBlank { "إشعار جديد" },
            subtitle = preview,
            pendingIntent = pendingIntent,
            targetPackageName = packageName,
            autoCollapseMs = autoCollapseMs.coerceAtLeast(1000L),
            autoHideOnCollapse = false,
            expandImmediately = true
        )
        enqueueOrShow(context, item)
    }

    fun showSilentModeBadge(
        context: Context,
        muted: Boolean,
        note: String = ""
    ) {
        silentMuted = muted
        val title = if (muted) "الوضع الصامت مفعّل" else "الصوت مفعّل"
        val subtitle = note.ifBlank { if (muted) "تم كتم التنبيهات الصوتية مؤقتاً" else "تمت استعادة التنبيهات الصوتية" }
        val item = IslandItem(
            state = IslandState.SILENT_COMPANION,
            priority = IslandPriority.LIVE_VOICE_OR_SILENT,
            title = title,
            subtitle = subtitle,
            autoCollapseMs = 4000L,
            autoHideOnCollapse = !muted,
            expandImmediately = true
        )
        enqueueOrShow(context, item)
    }

    fun showAlarmBanner(
        context: Context,
        label: String,
        timeText: String,
        autoCollapseMs: Long = 6000L
    ) {
        val title = label.ifBlank { "منبّه JARVIS" }
        val subtitle = if (timeText.isNotBlank()) "الوقت: $timeText" else "حان الآن موعد التنبيه"
        val item = IslandItem(
            state = IslandState.TIMER_ALARM,
            priority = IslandPriority.CALL_OR_ALARM,
            title = title,
            subtitle = subtitle,
            autoCollapseMs = autoCollapseMs.coerceAtLeast(1500L),
            autoHideOnCollapse = false,
            expandImmediately = true
        )
        enqueueOrShow(context, item)
    }

    fun showProgressBanner(
        context: Context,
        title: String,
        progressPct: Int,
        subtitle: String = ""
    ) {
        val clamped = progressPct.coerceIn(0, 100)
        val nowMs = System.currentTimeMillis()
        val isBoundary = clamped == 0 || clamped >= 100
        val enoughDelta = lastProgressBannerPct < 0 || kotlin.math.abs(clamped - lastProgressBannerPct) >= 5
        val enoughTime = (nowMs - lastProgressBannerMs) >= 250L
        if (!isBoundary && !enoughDelta && !enoughTime) return
        lastProgressBannerMs = nowMs
        lastProgressBannerPct = clamped

        val label = if (subtitle.isNotBlank()) subtitle else "التقدّم: $clamped%"
        val item = IslandItem(
            state = IslandState.ACTIVE_TASK,
            priority = IslandPriority.ACTIVE_TASK,
            title = title.ifBlank { "مهمة قيد التنفيذ" },
            subtitle = label,
            progressPct = clamped,
            autoCollapseMs = 0L,
            autoHideOnCollapse = false,
            expandImmediately = false
        )
        enqueueOrShow(context, item)
    }

    fun update(title: String, subtitle: String = "") {
        currentTitle = title
        currentSubtitle = subtitle
        mainHandler.post {
            try {
                titleTv?.text = title
                subtitleTv?.text = subtitle
                subtitleTv?.visibility = if (expanded && subtitle.isNotBlank()) View.VISIBLE else View.GONE
            } catch (_: Throwable) {
            }
        }
    }

    fun updateProgress(title: String, progressPct: Int, subtitle: String = "") {
        val clamped = progressPct.coerceIn(0, 100)
        currentTitle = title
        currentProgressPct = clamped
        currentSubtitle = subtitle.ifBlank { "التقدّم: $clamped%" }
        mainHandler.post {
            try {
                titleTv?.text = currentTitle
                subtitleTv?.text = currentSubtitle
                progressBar?.progress = clamped
                progressBar?.visibility = if (expanded) View.VISIBLE else View.GONE
                subtitleTv?.visibility = if (expanded && currentSubtitle.isNotBlank()) View.VISIBLE else View.GONE
            } catch (_: Throwable) {
            }
        }
    }

    fun toggleExpanded(context: Context) {
        mainHandler.post {
            if (!visible || rootView == null || wmRef == null) return@post
            cancelAutoCollapse()
            setExpanded(context, !expanded)
        }
    }

    fun showNotice(context: Context, message: String, durationMs: Long = 2_000L) {
        if (OverlayCoordinator.isHibernated() || CallStateObserver.isInCall()) return
        showNotificationBanner(
            context = context,
            title = "JARVIS",
            preview = message.take(80)
        )
    }

    fun hide() {
        mainHandler.post {
            itemQueue.clear()
            offerReturnToHome()
            hideInternal()
        }
    }

    fun saveCalibrationOffsets(context: Context, offsetXPx: Int, offsetYPx: Int) {
        AppCalibrationStore.saveIslandOffsets(context, offsetXPx, offsetYPx)
        mainHandler.post {
            if (!visible || rootView == null || wmRef == null) return@post
            val geom = computeCurrentGeometry(context, isExpanded = expanded)
            applyGeometryImmediate(geom)
        }
    }

    fun applyCalibrationOffset(context: Context, offsetXPx: Int, offsetYPx: Int) {
        saveCalibrationOffsets(context, offsetXPx, offsetYPx)
    }

    // --- Internal State & Queue ---

    private fun mayPresent(context: Context, item: IslandItem): Boolean {
        if (!JarvisFeatureFlags.ensureLoaded(context).dynamicIslandMaster || OverlayCoordinator.isHibernated() || CallStateObserver.isInCall()) return false
        if (item.state != IslandState.INCOMING_NOTIFICATION) return true
        if (android.os.SystemClock.elapsedRealtime() - item.createdAtMs > 60_000L) return false
        return (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isDeviceLocked == false
    }

    private fun enqueueOrShow(context: Context, item: IslandItem) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!JarvisFeatureFlags.ensureLoaded(appCtx).dynamicIslandMaster) return
        if (OverlayCoordinator.isHibernated() || CallStateObserver.isInCall()) return
        val hasA11y = a11yServiceRef?.get() != null || context is AccessibilityService
        if (!hasA11y && !Settings.canDrawOverlays(appCtx)) {
            return
        }

        mainHandler.post {
            if (!mayPresent(appCtx,item)) return@post
            if (visible && currentState != IslandState.HIDDEN && (item.priority.rank < currentPriority.rank ||
                    (item.state == IslandState.INCOMING_NOTIFICATION && currentState == IslandState.INCOMING_NOTIFICATION))) {
                if (itemQueue.size >= 8) itemQueue.removeFirst()
                itemQueue.addLast(item)
                return@post
            }
            if (visible && currentState != IslandState.HIDDEN && isTransientState(currentState) && item.priority.rank > currentPriority.rank) {
                if (itemQueue.size >= 8) itemQueue.removeFirst()
                itemQueue.addLast(
                    IslandItem(
                        state = currentState,
                        priority = currentPriority,
                        title = currentTitle,
                        subtitle = currentSubtitle,
                        onPrimaryAction = primaryAction,
                        pendingIntent = currentPendingIntent,
                        targetPackageName = currentTargetPackageName,
                        autoCollapseMs = currentAutoCollapseMs,
                        autoHideOnCollapse = currentAutoHideOnCollapse,
                        expandImmediately = false,
                        progressPct = currentProgressPct,
                        customAccentColor = currentCustomAccentColor,
                        customActionLabel = currentCustomActionLabel,
                        socialExpression = currentSocialExpression,
                        createdAtMs = currentCreatedAtMs
                    )
                )
            }
            showItemOnMain(context, item)
        }
    }

    private fun showItemOnMain(context: Context, item: IslandItem) {
        try {
            cancelAutoCollapse()
            val overlayCtx = resolveOverlayContext(context) ?: return
            val isA11yHost = overlayCtx is AccessibilityService
            val hostChanged = visible && currentHostIsA11y != isA11yHost
            val freshPassive = !visible && item.state == IslandState.INCOMING_NOTIFICATION && !item.title.startsWith("TEST ·")
            val retainedOrigin = passiveOrigin.takeIf {
                visible && currentState == IslandState.INCOMING_NOTIFICATION && item.state == IslandState.INCOMING_NOTIFICATION
            }
            passiveOrigin = retainedOrigin
            val samePresentation = visible && currentState == item.state && currentTitle == item.title &&
                !currentTitle.startsWith("TEST ·") && currentState in setOf(
                    IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS)
            if (samePresentation && (hostChanged || rootView?.isAttachedToWindow != true) &&
                !com.jarvis.os.ui.cp07.SharedCoreContinuity.engine.hasRuntimePending(com.jarvis.os.ui.cp07.SharedCoreContinuity.safetyEpoch())) {
                cp07CoreView?.offerContinuity(com.jarvis.os.ui.cp07.CoreSurface.ISLAND,
                    com.jarvis.os.ui.cp07.CoreSurface.ISLAND)
            }

            currentState = item.state
            currentPriority = item.priority
            currentTitle = item.title
            currentSubtitle = item.subtitle
            currentProgressPct = item.progressPct
            primaryAction = item.onPrimaryAction
            currentPendingIntent = item.pendingIntent
            currentTargetPackageName = item.targetPackageName
            currentAutoCollapseMs = item.autoCollapseMs
            currentAutoHideOnCollapse = item.autoHideOnCollapse
            currentCustomAccentColor = item.customAccentColor
            currentSocialExpression = item.socialExpression
            currentCreatedAtMs = item.createdAtMs
            currentCustomActionLabel = item.customActionLabel

            if (visible && !hostChanged && rootView != null && rootView?.isAttachedToWindow == true) {
                applyContentAndStyle(overlayCtx)
                claimLiveContinuityOnMain()
                if (item.expandImmediately && !expanded) {
                    setExpanded(overlayCtx, targetExpanded = true)
                }
                scheduleAutoCollapse(item.autoCollapseMs)
                return
            }

            hideInternal()
            val wm = overlayCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            wmRef = wm
            currentHostIsA11y = isA11yHost
            currentState = item.state
            currentPriority = item.priority
            currentTitle = item.title
            currentSubtitle = item.subtitle
            currentProgressPct = item.progressPct
            primaryAction = item.onPrimaryAction
            currentPendingIntent = item.pendingIntent
            currentTargetPackageName = item.targetPackageName
            currentAutoCollapseMs = item.autoCollapseMs
            currentAutoHideOnCollapse = item.autoHideOnCollapse
            currentCustomAccentColor = item.customAccentColor
            currentSocialExpression = item.socialExpression
            currentCreatedAtMs = item.createdAtMs
            currentCustomActionLabel = item.customActionLabel

            val accent = item.customAccentColor ?: stateAccentColor(item.state)
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.BLACK)
                cornerRadius = dp(overlayCtx, if (item.expandImmediately) 24 else 999).toFloat()
                setStroke(dp(overlayCtx, 1).coerceAtLeast(1), accent)
            }
            pillBg = bg

            val root = LinearLayout(overlayCtx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                background = bg
                elevation = dp(overlayCtx, 8).toFloat()
                isClickable = true
                isFocusable = false
            }

            val container = LinearLayout(overlayCtx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(overlayCtx, 12), dp(overlayCtx, 4), dp(overlayCtx, 12), dp(overlayCtx, 4))
            }

            val topRow = LinearLayout(overlayCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val cp07Core = if (canUseCp07Core(overlayCtx)) {
                try {
                    Cp07LiquidCoreView(overlayCtx).apply {
                        continuityRole = com.jarvis.os.ui.cp07.CoreSurface.ISLAND
                        initialize(R.raw.cp07_vert, R.raw.cp07_frag)
                        // CP07 uses one living material for both compact and expanded island.
                        // Hero mode hard-locks the shader to orb (blend=0); disable it here
                        // so the existing spring can morph between pill and orb without
                        // replacing the approved island layout or its actions.
                        setHeroOrbMode(false)
                        setPillBlendTarget(if (item.expandImmediately) 0f else 1f)
                        coreRendererOrNull()?.setHaloScaleOverride(0.95f)
                        onResume()
                    }
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            if (cp07Core != null) {
                val orbSizePx = dp(overlayCtx, if (item.expandImmediately) 36 else 26)
                topRow.addView(cp07Core, LinearLayout.LayoutParams(orbSizePx, orbSizePx).apply {
                    marginEnd = dp(overlayCtx, 6)
                })
            }

            val dot = View(overlayCtx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accent)
                }
                visibility = if (cp07Core != null) View.GONE else View.VISIBLE
            }
            topRow.addView(dot, LinearLayout.LayoutParams(dp(overlayCtx, 8), dp(overlayCtx, 8)).apply {
                marginEnd = dp(overlayCtx, 8)
            })

            val gTv = TextView(overlayCtx).apply {
                text = ""
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                visibility = View.GONE
            }
            topRow.addView(gTv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(overlayCtx, 5) })

            val tTv = TextView(overlayCtx).apply {
                text = item.title
                setTextColor(Color.parseColor("#F8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            topRow.addView(tTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val oTv = TextView(overlayCtx).apply {
                text = ""
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                visibility = View.GONE
            }
            topRow.addView(oTv, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(overlayCtx, 6) })
            glyphTv = gTv
            orbitBadgeTv = oTv
            container.addView(topRow)
            attachOrganismStateListener()

            val sTv = TextView(overlayCtx).apply {
                text = item.subtitle
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(overlayCtx, 6), 0, 0)
            }
            container.addView(sTv)

            val pBar = ProgressBar(overlayCtx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = item.progressPct ?: 0
                visibility = View.GONE
            }
            container.addView(pBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(overlayCtx, 4)
            ).apply {
                topMargin = dp(overlayCtx, 6)
            })

            val actRow = LinearLayout(overlayCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }

            val dBtn = TextView(overlayCtx).apply {
                text = "إخفاء"
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(overlayCtx, 12), dp(overlayCtx, 5), dp(overlayCtx, 12), dp(overlayCtx, 5))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = dp(overlayCtx, 99).toFloat()
                    setStroke(1, Color.parseColor("#334155"))
                }
                setOnClickListener {
                    cancelAutoCollapse()
                    dismissCurrentOrHide(overlayCtx)
                }
            }
            actRow.addView(dBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(overlayCtx, 8)
            })

            val aBtn = TextView(overlayCtx).apply {
                text = item.customActionLabel ?: actionLabelFor(item.state)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#0B0F17"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(overlayCtx, 12), dp(overlayCtx, 5), dp(overlayCtx, 12), dp(overlayCtx, 5))
                background = GradientDrawable().apply {
                    setColor(accent)
                    cornerRadius = dp(overlayCtx, 99).toFloat()
                }
                setOnClickListener {
                    cancelAutoCollapse()
                    invokePrimaryActionOrOpen(overlayCtx)
                }
            }
            actRow.addView(aBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            container.addView(actRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(overlayCtx, 8)
            })

            root.addView(container, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            root.setOnTouchListener(createTouchListener(overlayCtx))

            expanded = item.expandImmediately
            rootView = root
            contentContainer = container
            titleTv = tTv
            subtitleTv = sTv
            dotView = dot
            cp07CoreView = cp07Core
            progressBar = pBar
            actionsRow = actRow
            actionBtn = aBtn
            dismissBtn = dBtn

            applyContentAndStyle(overlayCtx)
            val geom = computeCurrentGeometry(overlayCtx, isExpanded = expanded)
            val params = createParams(overlayCtx, geom)
            currentParams = params
            wm.addView(root, params)
            visible = true
            passiveOrigin = retainedOrigin
            if (freshPassive && cp07CoreView?.continuityAllowed() == true) {
                passiveOrigin = Cp07LiquidCoreView.offerPassiveFromFocusedSurface()
            }
            claimLiveContinuityOnMain()

            ensureScreenOffReceiver(overlayCtx.applicationContext)

            // Subtle GPU-cheap spring entrance transition on inner container (respects reduced motion)
            cancelActiveSprings()
            if (JarvisMotion.isReducedMotion(overlayCtx)) {
                container.alpha = 1f
                container.scaleX = 1f
                container.translationY = 0f
            } else {
                val stiffness = if (expanded) 340f else 440f
                val damping = if (expanded) 0.70f else 0.82f
                container.alpha = 0.0f
                container.scaleX = if (expanded) 0.96f else 0.98f
                container.translationY = -dp(overlayCtx, 6).toFloat()
                launchSpring(container, DynamicAnimation.ALPHA, 1f, stiffness, damping)
                launchSpring(container, DynamicAnimation.SCALE_X, 1f, stiffness, damping)
                launchSpring(container, DynamicAnimation.TRANSLATION_Y, 0f, stiffness, damping)
            }

            if (item.autoCollapseMs > 0L) {
                scheduleAutoCollapse(item.autoCollapseMs)
            }
        } catch (_: Throwable) {
            hideInternal()
        }
    }

    private fun createTouchListener(overlayCtx: Context): View.OnTouchListener {
        val density = overlayCtx.resources.displayMetrics.density
        val tapSlopPx = dp(overlayCtx, 16).toFloat()
        val swipeThresholdPx = 28f * density
        val swipeVelocityThresholdPx = 260f * density
        val swipeSidePx = dp(overlayCtx, 48).toFloat()
        val longPressMs = 520L

        var downRawX = 0f
        var downRawY = 0f
        var longPressTriggered = false
        var velocityTracker: VelocityTracker? = null

        val longPressRunnable = Runnable {
            longPressTriggered = true
            cancelAutoCollapse()
            try {
                rootView?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } catch (_: Throwable) {
            }
            if (currentState == IslandState.SILENT_COMPANION) {
                dismissCurrentOrHide(overlayCtx)
            } else {
                showSilentModeBadge(overlayCtx, muted = !silentMuted)
            }
        }

        return View.OnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelAutoCollapse()
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    longPressTriggered = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    velocityTracker?.addMovement(ev)
                    mainHandler.postDelayed(longPressRunnable, longPressMs)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (abs(dx) > tapSlopPx || abs(dy) > tapSlopPx) {
                        mainHandler.removeCallbacks(longPressRunnable)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    velocityTracker?.addMovement(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    if (longPressTriggered) {
                        return@OnTouchListener true
                    }
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    when {
                        dy > swipeThresholdPx || vy > swipeVelocityThresholdPx -> {
                            if (!expanded) {
                                setExpanded(overlayCtx, targetExpanded = true)
                            }
                            if (currentAutoCollapseMs > 0L) {
                                scheduleAutoCollapse(currentAutoCollapseMs)
                            }
                        }
                        dy < -swipeThresholdPx || vy < -swipeVelocityThresholdPx -> {
                            if (expanded) {
                                setExpanded(overlayCtx, targetExpanded = false)
                            } else {
                                dismissCurrentOrHide(overlayCtx)
                            }
                        }
                        abs(dx) > swipeSidePx -> {
                            dismissCurrentOrHide(overlayCtx)
                        }
                        abs(dx) <= tapSlopPx && abs(dy) <= tapSlopPx -> {
                            if (!expanded) {
                                setExpanded(overlayCtx, targetExpanded = true)
                                if (currentAutoCollapseMs > 0L) {
                                    scheduleAutoCollapse(currentAutoCollapseMs)
                                }
                            } else {
                                invokePrimaryActionOrOpen(overlayCtx)
                            }
                        }
                        else -> {
                            if (expanded && currentAutoCollapseMs > 0L) {
                                scheduleAutoCollapse(currentAutoCollapseMs)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPressRunnable)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    true
                }
                else -> false
            }
        }
    }

    private fun invokePrimaryActionOrOpen(context: Context) {
        val pi = currentPendingIntent
        val pkg = currentTargetPackageName
        val act = primaryAction
        when {
            act != null -> {
                try {
                    act.invoke()
                } catch (_: Throwable) {
                }
                setExpanded(context, targetExpanded = false)
            }
            pi != null -> {
                try {
                    pi.send()
                } catch (_: Throwable) {
                    launchPackageIfPossible(context, pkg)
                }
                setExpanded(context, targetExpanded = false)
            }
            !pkg.isNullOrBlank() -> {
                launchPackageIfPossible(context, pkg)
                setExpanded(context, targetExpanded = false)
            }
            else -> {
                setExpanded(context, targetExpanded = false)
            }
        }
    }

    private fun launchPackageIfPossible(context: Context, packageName: String?) {
        if (packageName.isNullOrBlank()) return
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
        } catch (_: Throwable) {
        }
    }

    private fun offerReturnToHome() {
        if (!visible || currentTitle.startsWith("TEST ·") || currentState !in setOf(
                IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS,
                IslandState.INCOMING_NOTIFICATION)) return
        val target = if (currentState == IslandState.INCOMING_NOTIFICATION) {
            passiveOrigin?.takeIf { Cp07LiquidCoreView.hasVisibleSpatialDestination(it) } ?: return
        } else com.jarvis.os.ui.cp07.CoreSurface.HOME
        cp07CoreView?.takeIf { it.continuityAllowed() }?.offerContinuity(
            com.jarvis.os.ui.cp07.CoreSurface.ISLAND, target,
            spatialOnly = currentState == IslandState.INCOMING_NOTIFICATION)
    }

    private fun dismissCurrentOrHide(context: Context) {
        cancelAutoCollapse()
        while (itemQueue.isNotEmpty()) {
            val next = itemQueue.pollFirst() ?: break
            if (mayPresent(context,next)) {
                showItemOnMain(context,next)
                return
            }
        }
        offerReturnToHome()
        hideInternal()
    }

    private fun setExpanded(context: Context, targetExpanded: Boolean) {
        val container = contentContainer ?: return
        expanded = targetExpanded
        applyContentAndStyle(context)
        val geom = computeCurrentGeometry(context, isExpanded = targetExpanded)
        applyGeometryImmediate(geom)

        container.animate().cancel()
        cancelActiveSprings()
        if (JarvisMotion.isReducedMotion(context)) {
            container.alpha = 1f
            container.scaleX = 1f
            container.translationY = 0f
        } else if (targetExpanded) {
            container.alpha = 0.85f
            container.scaleX = 0.96f
            container.translationY = -dp(context, 4).toFloat()
            launchSpring(container, DynamicAnimation.ALPHA, 1f, stiffness = 340f, dampingRatio = 0.70f)
            launchSpring(container, DynamicAnimation.SCALE_X, 1f, stiffness = 340f, dampingRatio = 0.70f)
            launchSpring(container, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = 340f, dampingRatio = 0.70f)
        } else {
            container.alpha = 0.9f
            container.scaleX = 1.02f
            container.translationY = 0f
            launchSpring(container, DynamicAnimation.ALPHA, 1f, stiffness = 440f, dampingRatio = 0.82f)
            launchSpring(container, DynamicAnimation.SCALE_X, 1f, stiffness = 440f, dampingRatio = 0.82f)
            launchSpring(container, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = 440f, dampingRatio = 0.82f)
        }
    }

    private fun launchSpring(
        target: View,
        property: DynamicAnimation.ViewProperty,
        finalPosition: Float,
        stiffness: Float,
        dampingRatio: Float
    ) {
        val anim = SpringAnimation(target, property, finalPosition).apply {
            spring = SpringForce(finalPosition).apply {
                this.stiffness = stiffness
                this.dampingRatio = dampingRatio
            }
        }
        anim.addEndListener { a, _, _, _ ->
            activeSprings.remove(a)
        }
        activeSprings.add(anim)
        anim.start()
    }

    private fun cancelActiveSprings() {
        val copy = activeSprings.toList()
        activeSprings.clear()
        for (a in copy) {
            a.cancel()
        }
    }

    private fun applyGeometryImmediate(geom: PillGeometry) {
        val v = rootView ?: return
        val params = currentParams ?: return
        val wm = wmRef ?: return
        params.x = geom.xPx
        params.y = geom.yPx
        params.width = geom.widthPx
        params.height = geom.heightPx
        try {
            if (v.isAttachedToWindow) {
                wm.updateViewLayout(v, params)
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyContentAndStyle(context: Context) {
        val accent = currentCustomAccentColor ?: stateAccentColor(currentState)
        pillBg?.apply {
            setStroke(dp(context, 1).coerceAtLeast(1), accent)
            cornerRadius = dp(context, if (expanded) 24 else 999).toFloat()
        }
        (dotView?.background as? GradientDrawable)?.setColor(accent)
        titleTv?.text = currentTitle
        subtitleTv?.text = currentSubtitle
        subtitleTv?.visibility = if (expanded && currentSubtitle.isNotBlank()) View.VISIBLE else View.GONE

        val pct = currentProgressPct
        progressBar?.apply {
            if (pct != null) {
                progress = pct
                visibility = if (expanded) View.VISIBLE else View.GONE
            } else {
                visibility = View.GONE
            }
        }

        val hasAction = primaryAction != null || currentPendingIntent != null || !currentTargetPackageName.isNullOrBlank()
        actionsRow?.visibility = if (expanded) View.VISIBLE else View.GONE
        dismissBtn?.visibility = if (expanded) View.VISIBLE else View.GONE
        actionBtn?.apply {
            text = currentCustomActionLabel?.takeIf { it.isNotBlank() } ?: actionLabelFor(currentState)
            (background as? GradientDrawable)?.setColor(accent)
            visibility = if (expanded && hasAction) View.VISIBLE else View.GONE
        }

        cp07CoreView?.let { core ->
            val targetPx = dp(context, if (expanded) 36 else 26)
            val lp = core.layoutParams
            if (lp != null && (lp.width != targetPx || lp.height != targetPx)) {
                lp.width = targetPx
                lp.height = targetPx
                core.layoutParams = lp
            }
            // The approved island's compact geometry uses the pill silhouette;
            // expansion reveals the orb. The CP07 renderer interpolates both
            // states with its existing damped spring, without a second renderer.
            core.setPillBlendTarget(if (expanded) 0f else 1f)
            if (lastRenderedExpanded != null && lastRenderedExpanded != expanded) {
                core.triggerClickPulse()
            }
            lastRenderedExpanded = expanded
        }

        contentContainer?.let { c ->
            if (expanded) {
                c.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            } else {
                c.setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 4))
            }
        }
        syncCp07Expression(context, OrganismStateBus.current())
    }

    private fun computeCurrentGeometry(context: Context, isExpanded: Boolean): PillGeometry {
        val dm = context.resources.displayMetrics
        val (offsetX, offsetY) = AppCalibrationStore.loadIslandOffsets(context)
        val statusBarH = statusBarHeightPx(context)

        var cutoutCenterX = dm.widthPixels / 2
        var cutoutTop = 0
        var cutoutBottom = statusBarH

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                val cutout = wm?.currentWindowMetrics?.windowInsets?.displayCutout
                val topRect = cutout?.boundingRects?.firstOrNull { it.top <= statusBarH && it.width() > 0 && it.height() > 0 }
                    ?: cutout?.boundingRectTop
                if (topRect != null && topRect.width() > 0 && topRect.height() > 0) {
                    cutoutCenterX = topRect.centerX()
                    cutoutTop = topRect.top
                    cutoutBottom = topRect.bottom
                }
            } catch (_: Throwable) {
            }
        }

        val config = DynamicIslandConfig(
            enabled = true,
            offsetXPx = offsetX,
            offsetYPx = offsetY
        )
        val base = DynamicIslandGeometry.computePillRect(
            screenWidthPx = dm.widthPixels,
            cutoutCenterXPx = cutoutCenterX,
            cutoutTopPx = cutoutTop,
            cutoutBottomPx = cutoutBottom,
            statusBarHeightPx = statusBarH,
            density = dm.density,
            expanded = isExpanded,
            config = config
        )
        // Fallback TYPE_APPLICATION_OVERLAY gets +10dp compact height for reliable touch hit-testing on Android 15.
        return if (!currentHostIsA11y && !isExpanded) {
            base.copy(heightPx = base.heightPx + dp(context, 10))
        } else {
            base
        }
    }

    private fun createParams(context: Context, geom: PillGeometry): WindowManager.LayoutParams {
        val type = when {
            context is AccessibilityService -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            geom.widthPx,
            geom.heightPx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = geom.xPx
            y = geom.yPx
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            OverlayCoordinator.applyStandardParams(this, clampAlphaForTouchPassthrough = type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
    }

    private fun scheduleAutoCollapse(delayMs: Long) {
        cancelAutoCollapse()
        if (delayMs > 0L) {
            mainHandler.postDelayed(autoCollapseRunnable, delayMs)
        }
    }

    private fun cancelAutoCollapse() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
    }

    private fun ensureScreenOffReceiver(appCtx: Context) {
        if (screenOffReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    hide()
                }
            }
        }
        try {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
            screenOffReceiver = receiver
            screenOffReceiverContext = appCtx
        } catch (_: Throwable) {
        }
    }

    private fun unregisterScreenOffReceiver() {
        val r = screenOffReceiver
        val ctx = screenOffReceiverContext
        screenOffReceiver = null
        screenOffReceiverContext = null
        if (r != null && ctx != null) {
            try {
                ctx.unregisterReceiver(r)
            } catch (_: Throwable) {
            }
        }
    }

    /** CP08 reuses the existing trusted overlay host; never requests a new permission. */
    internal fun continuityTravelHost(context: Context): AccessibilityService? {
        if (!JarvisFeatureFlags.ensureLoaded(context).dynamicIslandMaster ||
            EmergencyLatch.isStopped() || OverlayCoordinator.isHibernated() ||
            CallStateObserver.isInCall()) return null
        return a11yServiceRef?.get()
    }

    private fun resolveOverlayContext(fallback: Context?): Context? {
        a11yServiceRef?.get()?.let { return it }
        if (fallback is AccessibilityService) return fallback
        return fallback?.applicationContext ?: appContextRef
    }

    private fun hideInternal() {
        mainHandler.removeCallbacks(continuityLiveWatch)
        cancelAutoCollapse()
        unregisterScreenOffReceiver()
        contentContainer?.animate()?.cancel()
        cancelActiveSprings()

        visible = false
        passiveOrigin = null
        expanded = false
        currentHostIsA11y = false
        currentState = IslandState.HIDDEN
        currentPriority = IslandPriority.INCOMING_NOTIFICATION
        currentProgressPct = null
        currentAutoHideOnCollapse = false
        currentAutoCollapseMs = 0L
        primaryAction = null
        currentPendingIntent = null
        currentTargetPackageName = null
        currentCustomAccentColor = null
        currentSocialExpression = Cp07SocialExpression.NEUTRAL
        currentCreatedAtMs = 0L
        currentCustomActionLabel = null

        val core = cp07CoreView
        cp07CoreView = null
        livingTaskVisualActive = false
        lastRenderedExpanded = null
        lastAudioRms = 0f
        try {
            core?.onPause()
            core?.release()
        } catch (_: Throwable) {
        }

        val v = rootView
        val wm = wmRef
        rootView = null
        contentContainer = null
        titleTv = null
        subtitleTv = null
        detachOrganismStateListener()
        dotView = null
        glyphTv = null
        orbitBadgeTv = null
        progressBar = null
        actionsRow = null
        actionBtn = null
        dismissBtn = null
        pillBg = null
        currentParams = null

        if (v != null && wm != null) {
            try {
                wm.removeViewImmediate(v)
            } catch (_: Throwable) {
                try {
                    wm.removeView(v)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun attachOrganismStateListener() {
        detachOrganismStateListener()
        val listener: (OrganismStateBus.State) -> Unit = { st ->
            mainHandler.post {
                if (organismListener != null) applyOrganismVisualSpec(OrganismStateBus.current())
            }
        }
        organismListener = listener
        OrganismStateBus.addListener(listener)
        applyOrganismVisualSpec(OrganismStateBus.current())
    }

    private fun detachOrganismStateListener() {
        organismListener?.let { OrganismStateBus.removeListener(it) }
        organismListener = null
        lowVoltageStartedMs = 0L
    }

    private fun applyOrganismVisualSpec(st: OrganismStateBus.State) {
        if (!visible) return
        val nowMs = MonotonicTtlClock.nowMs()
        if (st.lowVoltageAlert) {
            if (lowVoltageStartedMs == 0L) lowVoltageStartedMs = nowMs
        } else {
            lowVoltageStartedMs = 0L
        }
        val spec = OrganismFrameGovernor.mapStateToVisualSpec(st, lowVoltageStartedMs, nowMs)

        val notificationOwnsPresentation = currentState == IslandState.INCOMING_NOTIFICATION
        (dotView?.background as? GradientDrawable)?.setColor(
            if (notificationOwnsPresentation) (currentCustomAccentColor ?: stateAccentColor(currentState)) else spec.accentColor
        )

        glyphTv?.let { g ->
            if (!notificationOwnsPresentation && spec.quickGlyph.isNotBlank()) {
                g.text = spec.quickGlyph
                g.setTextColor(spec.accentColor)
                g.visibility = View.VISIBLE
            } else {
                g.visibility = View.GONE
            }
        }

        orbitBadgeTv?.let { o ->
            val label = when {
                notificationOwnsPresentation -> ""
                spec.showOrbitArc && spec.orbitLabel.isNotBlank() -> "◉ ${spec.orbitLabel}"
                spec.badges.isNotEmpty() -> spec.badges.first().text
                else -> ""
            }
            if (label.isNotBlank()) {
                o.text = label
                o.setTextColor(spec.badges.firstOrNull()?.color ?: spec.accentColor)
                o.visibility = View.VISIBLE
            } else {
                o.visibility = View.GONE
            }
        }

        if (notificationOwnsPresentation || spec.renderFpsCap == 0) {
            dotView?.animate()?.cancel()
            dotView?.alpha = 1f
        } else if (spec.voltageMode == OrganismFrameGovernor.VoltageMode.PULSING) {
            dotView?.animate()?.alpha(0.35f)?.setDuration(300L)?.withEndAction {
                dotView?.animate()?.alpha(1f)?.setDuration(300L)?.start()
            }?.start()
        }

        val ctx = resolveOverlayContext(appContextRef)
        if (ctx != null) {
            syncCp07Expression(ctx, st, spec.renderFpsCap)
        }
    }

    private fun canUseCp07Core(context: Context): Boolean {
        if (JarvisMotion.isReducedMotion(context)) return false
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        return !flags.zeroGpuModeOverride && flags.cp07CoreMode != Cp07CoreMode.STATIC_VECTOR
    }

    private fun syncCp07Expression(
        context: Context,
        organism: OrganismStateBus.State,
        renderFpsCap: Int = 60
    ) {
        val core = cp07CoreView ?: return
        core.bindVisualContinuity(!currentTitle.startsWith("TEST ·") &&
            currentState == IslandState.INCOMING_NOTIFICATION)
        core.bindRuntimeTasks(!currentTitle.startsWith("TEST ·") &&
            currentState in setOf(IslandState.LIVE_VOICE, IslandState.ACTIVE_TASK, IslandState.CAMPAIGN_PROGRESS))
        val mapped = DynamicIslandCp07Mapper.resolve(
            islandState = currentState,
            organism = organism,
            progressPct = currentProgressPct,
            audioRms = lastAudioRms,
            isReducedMotionOrPowerSave = !canUseCp07Core(context),
            renderFpsCap = if ((context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true) minOf(renderFpsCap, 24) else renderFpsCap
        )
        core.setSocialExpression(if(currentState == IslandState.INCOMING_NOTIFICATION) currentSocialExpression else Cp07SocialExpression.NEUTRAL)
        core.setSystemState(mapped.systemState)
        core.triggerGlyph(mapped.morphGlyph)
        core.setOrbNormalizedPosition(0f, mapped.orbNormY)
        core.setTaskProgress(mapped.progress)
        core.setAudioRms(lastAudioRms)
        val blocked = EmergencyLatch.isStopped() || organism.screenOffHibernated ||
            organism.callYieldActive || organism.thermalWarning ||
            mapped.fpsTier == Cp07FpsTier.STATIC_SLEEP_0 || !canUseCp07Core(context)
        val taskActive = organism.localTaskActive || currentState == IslandState.ACTIVE_TASK ||
            currentState == IslandState.CAMPAIGN_PROGRESS
        if (blocked) {
            if (!core.globalContinuityAllowed())
                com.jarvis.os.ui.cp07.SharedCoreContinuity.engine.clear("island safety")
            core.stopLivingDynamics()
            livingTaskVisualActive = false
        } else if (currentState == IslandState.INCOMING_NOTIFICATION) {
            if (livingTaskVisualActive) core.stopLivingDynamics()
            livingTaskVisualActive = false
        } else if (organism.localTaskId != null && taskActive) {
            core.syncRuntimeTask()
            livingTaskVisualActive = false
        } else if (currentState == IslandState.ACTIVE_TASK && currentTitle.startsWith("TEST ·")) {
            // Named debug bodies are controlled independently by the Lab.
            livingTaskVisualActive = false
        } else if (taskActive && !livingTaskVisualActive) {
            livingTaskVisualActive = core.launchLivingChild(1.25f, -0.42f)
        } else if (!taskActive && livingTaskVisualActive) {
            core.recallLivingChild()
            livingTaskVisualActive = false
        }
        if (!blocked && currentState != IslandState.INCOMING_NOTIFICATION &&
            !currentTitle.startsWith("TEST ·")) core.syncRuntimeTask()
        core.updatePowerTier(mapped.fpsTier)
    }

    private fun defaultPriorityFor(state: IslandState): IslandPriority = when (state) {
        IslandState.TIMER_ALARM -> IslandPriority.CALL_OR_ALARM
        IslandState.CALIBRATION_MODE -> IslandPriority.CALIBRATION
        IslandState.LIVE_VOICE, IslandState.SILENT_COMPANION -> IslandPriority.LIVE_VOICE_OR_SILENT
        IslandState.MEDIA_COMPANION, IslandState.AI_CONSENT_SESSION -> IslandPriority.AMBIENT_COMPANION
        IslandState.CAMPAIGN_PROGRESS, IslandState.ACTIVE_TASK -> IslandPriority.ACTIVE_TASK
        IslandState.INCOMING_NOTIFICATION, IslandState.HIDDEN -> IslandPriority.INCOMING_NOTIFICATION
    }

    private fun isTransientState(state: IslandState): Boolean =
        state == IslandState.INCOMING_NOTIFICATION || state == IslandState.TIMER_ALARM

    private fun stateAccentColor(state: IslandState): Int = when (state) {
        IslandState.LIVE_VOICE,
        IslandState.MEDIA_COMPANION,
        IslandState.ACTIVE_TASK,
        IslandState.INCOMING_NOTIFICATION,
        IslandState.HIDDEN -> Color.parseColor("#38BDF8")
        IslandState.AI_CONSENT_SESSION,
        IslandState.SILENT_COMPANION -> Color.parseColor("#F59E0B")
        IslandState.CAMPAIGN_PROGRESS -> Color.parseColor("#22C55E")
        IslandState.TIMER_ALARM -> Color.parseColor("#EF4444")
        IslandState.CALIBRATION_MODE -> Color.parseColor("#818CF8")
    }

    private fun actionLabelFor(state: IslandState): String = when (state) {
        IslandState.LIVE_VOICE -> "إيقاف"
        IslandState.AI_CONSENT_SESSION -> "موافقة"
        IslandState.CAMPAIGN_PROGRESS, IslandState.ACTIVE_TASK -> "عرض"
        IslandState.CALIBRATION_MODE -> "إنهاء"
        IslandState.INCOMING_NOTIFICATION -> "فتح"
        IslandState.TIMER_ALARM -> "إيقاف"
        IslandState.SILENT_COMPANION -> "إلغاء الكتم"
        IslandState.MEDIA_COMPANION -> "تشغيل"
        IslandState.HIDDEN -> "إغلاق"
    }

    private fun statusBarHeightPx(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(context, 28)
    }

    private fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}

