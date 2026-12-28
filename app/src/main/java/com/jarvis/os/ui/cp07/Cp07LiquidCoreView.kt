package com.jarvis.os.ui.cp07

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.util.AttributeSet
import android.view.Choreographer
import android.view.TextureView
import androidx.annotation.RawRes

/**
 * Transparent OpenGL ES 3.0 TextureView backed by a dedicated lightweight EGL14 render thread.
 *
 * Why TextureView + EGL14 instead of GLSurfaceView on Itel S25 Ultra (Android 15 / Mali-G57 MP1):
 * - Participates natively in Android's View Z-order (App cards < Tethers < Droplets < Orb < Sheets),
 *   permanently eliminating both the black-box occlusion and setZOrderOnTop(true) covering sheets.
 * - Strict 60fps Active -> 24fps Idle -> 0fps Sleep pacing with zero Choreographer/EGL leaks on pause or toggle OFF.
 */
class Cp07LiquidCoreView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), TextureView.SurfaceTextureListener {

    var continuityRole: CoreSurface? = null
    private val continuityToken = Any()
    companion object {
        // Main-thread, weak view registry for Island → already-visible Home and rapid route changes.
        private val mounted = mutableMapOf<CoreSurface, java.lang.ref.WeakReference<Cp07LiquidCoreView>>()

        /** Called only after a real, permitted notification island is mounted. */
        internal fun offerPassiveFromFocusedSurface(): CoreSurface? {
            val epoch = SharedCoreContinuity.safetyEpoch()
            return listOf(CoreSurface.VOICE, CoreSurface.HOME).firstOrNull { role ->
                mounted[role]?.get()?.let { view ->
                    view.hasWindowFocus() && view.canTravel(epoch) &&
                        view.offerContinuity(role, CoreSurface.ISLAND, spatialOnly = true)
                } == true
            }
        }

        internal fun hasVisibleSpatialDestination(role: CoreSurface): Boolean =
            mounted[role]?.get()?.canTravel(SharedCoreContinuity.safetyEpoch()) == true
    }
    private fun registerForContinuity() {
        val role = continuityRole ?: return
        if (participatesInContinuity() && isAttachedToWindow && !paused) mounted[role] = java.lang.ref.WeakReference(this)
    }
    private fun unregisterForContinuity() {
        val role = continuityRole ?: return
        if (mounted[role]?.get() === this) mounted.remove(role)
    }
    private fun notifyDestination(role: CoreSurface) {
        mainHandler.post {
            mounted[role]?.get()?.takeIf { it.participatesInContinuity() && !it.paused && it.isAttachedToWindow }
                ?.claimContinuity(role)
        }
    }
    private var deferredClaim: CoreSurface? = null
    private var layoutClaimListener: android.view.View.OnLayoutChangeListener? = null
    private var localTravelFrame: Cp08TransitionPath.Frame? = null
    private val frameMetrics = Cp08FrameMetrics()
    var onFirstRenderedFrame: (() -> Unit)? = null
    @Volatile private var firstSwapReported = false
    fun frameDiagnostics(): String = frameMetrics.diagnostics()
    internal fun canTravel(epoch: Long): Boolean =
        isAttachedToWindow && isShown && !paused && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0 &&
            continuityAllowed() && SharedCoreContinuity.safetyEpoch() == epoch
    private var runtimeBindingEnabled = true
    // Visual-only surfaces may opt in independently; task ownership remains disabled.
    private var visualContinuityEnabled = false
    private fun participatesInContinuity() = runtimeBindingEnabled || visualContinuityEnabled

    fun bindVisualContinuity(enabled: Boolean) {
        visualContinuityEnabled = enabled
        if (participatesInContinuity()) registerForContinuity()
        else {
            unregisterForContinuity()
            clearDeferredClaim()
            cancelScreenTransition("visual continuity disabled")
            continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
        }
    }

    fun bindRuntimeTasks(enabled: Boolean) {
        if (runtimeBindingEnabled == enabled) return
        runtimeBindingEnabled = enabled
        if (!enabled) {
            _coreRenderer?.resumeIfFrozen()
            _coreRenderer?.syncRuntimeTask(null)
            continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
            if (!participatesInContinuity()) {
                unregisterForContinuity()
            }
        } else registerForContinuity()
    }
    private var _coreRenderer: Cp07LiquidCoreRenderer? = null
    val coreRenderer: Cp07LiquidCoreRenderer
        get() = requireNotNull(_coreRenderer) { "Cp07LiquidCoreView renderer not initialized" }

    /** Explicit transitions only; notification cards cannot steal a core snapshot. */
    internal fun globalContinuityAllowed(): Boolean {
        val state = com.jarvis.os.OrganismStateBus.current()
        val flags = com.jarvis.os.JarvisFeatureFlags.ensureLoaded(context)
        val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        return power?.isInteractive != false && keyguard?.isDeviceLocked != true && !com.jarvis.os.EmergencyLatch.isStopped() &&
            !com.jarvis.os.OverlayCoordinator.isHibernated() && !com.jarvis.os.CallStateObserver.isInCall() &&
            !state.screenOffHibernated && !state.callYieldActive && !state.thermalWarning &&
            !state.lowVoltageAlert && CoreContinuityPolicy.allowsGpu(
                CoreSurface.ISLAND, flags.cp07CoreMode, flags.zeroGpuModeOverride,
                com.jarvis.os.JarvisMotion.isReducedMotion(context))
    }

    fun continuityAllowed(): Boolean = rendererInitialized && globalContinuityAllowed() &&
        CoreContinuityPolicy.allowsGpu(continuityRole ?: CoreSurface.ISLAND,
            com.jarvis.os.JarvisFeatureFlags.ensureLoaded(context).cp07CoreMode, false, false)

    internal fun transitFpsTier(): Cp07FpsTier = currentFpsTier

    internal fun baseScreenAnchor(): CoreScreenAnchor? {
        if (!isAttachedToWindow || width <= 0 || height <= 0) return null
        val xy = IntArray(2)
        getLocationOnScreen(xy)
        val w = width * scaleX
        val h = height * scaleY
        return CoreScreenAnchor(xy[0]+w*.5f,xy[1]+h*.5f,w,h).takeIf { it.isValid() }
    }

    fun syncRuntimeTask() {
        val renderer = _coreRenderer ?: return
        if (!runtimeBindingEnabled || !continuityAllowed() || paused || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0) return
        registerForContinuity()
        val role = continuityRole
        if (role != null && SharedCoreContinuity.engine.hasPendingFor(role, SharedCoreContinuity.safetyEpoch()) &&
            claimContinuity(role)) return
        if (continuityRole?.let { !SharedCoreContinuity.engine.activate(it, SharedCoreContinuity.safetyEpoch(), continuityToken) } == true) {
            renderer.syncRuntimeTask(null)
            return
        }
        renderer.resumeIfFrozen()
        val st = com.jarvis.os.OrganismStateBus.current()
        renderer.syncRuntimeTask(st.localTaskId.takeIf { st.localTaskActive })
    }

    fun offerContinuity(from: CoreSurface, to: CoreSurface, spatialOnly: Boolean = false): Boolean {
        val renderer = _coreRenderer ?: return false
        if (!continuityAllowed() || !participatesInContinuity() || continuityRole != from || paused || !isAttachedToWindow) return false
        val epoch = SharedCoreContinuity.safetyEpoch()
        val bridgeFrame = Cp08TravelOverlay.frameFor(this)
        val travel = bridgeFrame ?: localTravelFrame
        val spatial = spatialOnly || !runtimeBindingEnabled
        val snapshot = (if (spatial) renderer.sampleContinuity() else renderer.exportContinuity()).copy(
            screenAnchor = bridgeFrame?.anchor ?: baseScreenAnchor(),
            travelVelocityX = travel?.velocityX, travelVelocityY = travel?.velocityY,
            spatialOnly = spatial)
        val offered = continuityAllowed() && epoch == SharedCoreContinuity.safetyEpoch() &&
            SharedCoreContinuity.engine.offer(from, to, snapshot, true, epoch, continuityToken)
        if (!offered && !spatial) renderer.resumeContinuity()
        if (offered) { if (!spatial || !runtimeBindingEnabled) cancelScreenTransition("handoff"); notifyDestination(to) }
        return offered
    }

    private var transitionAnimator: android.animation.ValueAnimator? = null
    private fun cancelScreenTransition(reason: String = "cancelled") {
        Cp08TravelOverlay.cancelFor(this, reason)
        val previous = transitionAnimator
        transitionAnimator = null
        localTravelFrame = null
        previous?.cancel()
        translationX = 0f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
    }

    /** Unclipped trusted window when available; same-renderer local fallback otherwise. */
    private fun startScreenTransition(source: CoreScreenAnchor, destination: CoreScreenAnchor,
                                      epoch: Long, vx: Float, vy: Float) {
        cancelScreenTransition("replaced")
        if (!canTravel(epoch) || !source.isValid() || !destination.isValid() || !vx.isFinite() || !vy.isFinite()) return
        if (Cp08TravelOverlay.start(this, source, destination, epoch, vx, vy)) return
        Cp08TravelDiagnostics.record("fallback", 0L)
        val path = Cp08TransitionPath(source, destination, vx, vy, epoch = epoch)
        fun apply(frame: Cp08TransitionPath.Frame) {
            localTravelFrame = frame
            translationX = frame.anchor.centerX - destination.centerX
            translationY = frame.anchor.centerY - destination.centerY
            scaleX = (frame.anchor.width / destination.width).coerceIn(.1f, 8f)
            scaleY = (frame.anchor.height / destination.height).coerceIn(.1f, 8f)
        }
        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animation ->
                val frame = path.sample(animation.currentPlayTime, canTravel(epoch), SharedCoreContinuity.safetyEpoch())
                if (frame == null || frame.finished) cancelScreenTransition()
                else apply(frame)
            }
        }
        transitionAnimator = animator
        path.sample(0, true, epoch)?.let { apply(it) }
        animator.start()
    }

    private fun clearDeferredClaim() {
        deferredClaim = null
        layoutClaimListener?.let { removeOnLayoutChangeListener(it) }
        layoutClaimListener = null
    }

    /** Do not consume a checkpoint before the destination has a real screen-space rectangle. */
    fun claimContinuity(surface: CoreSurface): Boolean {
        val renderer = _coreRenderer ?: return false
        val engine = SharedCoreContinuity.engine
        val epoch = SharedCoreContinuity.safetyEpoch()
        if (!participatesInContinuity() || continuityRole != surface || !engine.hasPendingFor(surface, epoch, runtimeBindingEnabled)) { clearDeferredClaim(); return false }
        if (!continuityAllowed()) {
            engine.take(surface, false, epoch, continuityToken, runtimeBindingEnabled)
            clearDeferredClaim()
            return false
        }
        if (baseScreenAnchor() == null || !isLaidOut || paused || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0) {
            if (deferredClaim != surface) {
                clearDeferredClaim()
                deferredClaim = surface
                layoutClaimListener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    deferredClaim?.let { claimContinuity(it) }
                }.also { addOnLayoutChangeListener(it) }
            }
            return false
        }
        clearDeferredClaim()
        val state = engine.take(surface, true, epoch, continuityToken, runtimeBindingEnabled) ?: return false
        cancelScreenTransition("reclaim")
        val destination = baseScreenAnchor()
        val source = state.screenAnchor
        val offset = if (source != null && destination != null) Pair(0f,0f) else null
        // Passive presentations receive spatial continuity only, never another surface's
        // task bodies, progress, expression or runtime ownership.
        val restored = if (runtimeBindingEnabled && !state.spatialOnly) renderer.importContinuity(state, offset)
            else {
                renderer.resumeContinuity()
                true
            }
        if (!restored || !canTravel(epoch)) {
            if (!state.spatialOnly) {
                renderer.stopLivingDynamics()
                engine.deactivate(surface, continuityToken)
            }
            return false
        }
        if (source != null && destination != null && source != destination) {
            // Renderer inertia is normalized from px/s by 0.00018; invert it exactly.
            startScreenTransition(source, destination, epoch,
                state.travelVelocityX ?: state.inertiaX / .00018f,
                state.travelVelocityY ?: -state.inertiaY / .00018f)
        }
        if (runtimeBindingEnabled) syncRuntimeTask()
        else engine.deactivate(surface, continuityToken)
        requestRender()
        return true
    }

    internal fun debugTravelFromScreenCenter(): Boolean {
        val target = baseScreenAnchor() ?: return false
        val epoch = SharedCoreContinuity.safetyEpoch()
        if (!canTravel(epoch)) return false
        val metrics = resources.displayMetrics
        val size = maxOf(target.height * 1.4f, 72f * metrics.density)
        val source = CoreScreenAnchor(metrics.widthPixels * .5f, metrics.heightPixels * .55f, size, size)
        startScreenTransition(source, target, epoch, 0f, 0f)
        return true
    }

    internal fun debugInterruptTravel() {
        cancelScreenTransition("debug interrupt")
        stopLivingDynamics()
    }

    fun launchLivingTask(id: String, x: Float, y: Float): Boolean {
        if (!continuityAllowed()) return false
        val launched = _coreRenderer?.launchLivingTask(id,x,y) ?: false
        if (launched) requestRender()
        return launched
    }

    fun completeLivingTask(id: String): Boolean {
        val completed = _coreRenderer?.completeLivingTask(id) ?: false
        if (completed) requestRender()
        return completed
    }

    fun coreRendererOrNull(): Cp07LiquidCoreRenderer? = _coreRenderer
    fun isRendererReady(): Boolean = rendererInitialized && _coreRenderer != null

    @Volatile private var currentFpsTier = Cp07FpsTier.IDLE_24
    private val framePacer = Cp07FramePacer()
    private var attached = false
    @Volatile private var paused = false
    @Volatile private var rendererInitialized = false
    private val renderPending = java.util.concurrent.atomic.AtomicBoolean(false)

    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    @Volatile private var lastSurfaceTexture: SurfaceTexture? = null
    @Volatile private var surfaceReady = false
    @Volatile private var surfaceW = 1
    @Volatile private var surfaceH = 1

    private fun runOnUiThread(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun launchLivingChild(x: Float, y: Float): Boolean {
        if (!continuityAllowed()) return false
        val launched = _coreRenderer?.launchLivingChild(x, y) ?: false
        if (launched) requestRender()
        return launched
    }

    fun launchParallelLivingChild(x: Float, y: Float): Boolean {
        if (!continuityAllowed()) return false
        val launched = _coreRenderer?.launchParallelLivingChild(x, y) ?: false
        if (launched) requestRender()
        return launched
    }

    fun recallLivingChild() {
        _coreRenderer?.recallLivingChild()
        requestRender()
    }

    fun stopLivingDynamics() {
        _coreRenderer?.stopLivingDynamics()
        requestRender()
    }

    fun setPillBlendTarget(target: Float) {
        _coreRenderer?.setPillBlendTarget(target)
        requestRender()
    }

    fun setHeroOrbMode(isHero: Boolean) {
        _coreRenderer?.setHeroOrbMode(isHero)
        requestRender()
    }

    fun setAudioRms(rms: Float) {
        _coreRenderer?.setAudioRms(rms)
    }

    fun setInertialVelocity(vx: Float, vy: Float) {
        _coreRenderer?.setInertialVelocity(vx, vy)
        requestRender()
    }

    fun setSocialExpression(value: Cp07SocialExpression) {
        _coreRenderer?.setSocialExpression(value)
        requestRender()
    }

    fun setTouchGaze(x: Float, y: Float) {
        _coreRenderer?.setTouchGaze(x,y)
        requestRender()
    }

    fun setSystemState(state: Cp07SystemState) {
        _coreRenderer?.setSystemState(state)
        requestRender()
    }

    fun triggerGlyph(glyph: Cp07MorphGlyph) {
        _coreRenderer?.triggerGlyph(glyph)
        requestRender()
    }

    fun setTaskProgress(progress: Float) {
        _coreRenderer?.setTaskProgress(progress)
        requestRender()
    }

    fun setOrbNormalizedPosition(x: Float, y: Float) {
        _coreRenderer?.setOrbNormalizedPosition(x, y)
        requestRender()
    }

    fun triggerClickPulse() {
        _coreRenderer?.triggerClickPulse()
        requestRender()
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!attached || paused || !rendererInitialized || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0) {
                return
            }
            if (framePacer.shouldRender(frameTimeNanos, currentFpsTier)) {
                requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        isOpaque = false
        isClickable = false
        isFocusable = false
        surfaceTextureListener = this
    }

    fun initialize(@RawRes vertShaderRes: Int, @RawRes fragShaderRes: Int) {
        if (rendererInitialized) return
        val livingShader = if (fragShaderRes == com.jarvis.os.R.raw.cp07_frag) com.jarvis.os.R.raw.cp07_living_frag else fragShaderRes
        _coreRenderer = Cp07LiquidCoreRenderer(context.applicationContext, vertShaderRes, livingShader)
        val thread = HandlerThread("JarvisCp07GL").apply {
            isDaemon = true
            start()
        }
        glThread = thread
        glHandler = Handler(thread.looper)
        rendererInitialized = true
        if (isAvailable && surfaceTexture != null) {
            onSurfaceTextureAvailable(surfaceTexture!!, width.coerceAtLeast(1), height.coerceAtLeast(1))
        }
        if (attached && !paused && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
    }

    fun requestRender() {
        if (!rendererInitialized || !surfaceReady || paused) return
        if (!renderPending.compareAndSet(false, true)) return
        if (glHandler?.post {
            try { drawFrameOnGlThread() } finally { renderPending.set(false) }
        } != true) renderPending.set(false)
    }

    fun onResume() {
        if (!rendererInitialized) return
        paused = false
        registerForContinuity()
        frameMetrics.resetCadence()
        _coreRenderer?.resumeContinuity()
        deferredClaim?.let { claimContinuity(it) }
        if (attached && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
        requestRender()
    }

    fun onPause() {
        runOnUiThread { cancelScreenTransition(); clearDeferredClaim(); unregisterForContinuity() }
        continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
        framePacer.reset()
        frameMetrics.resetCadence()
        paused = true
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
    }

    fun updatePowerTier(tier: Cp07FpsTier) {
        if (currentFpsTier == tier) return
        val wasSleeping = (currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0)
        currentFpsTier = tier
        if (tier == Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread { cancelScreenTransition("safety sleep"); clearDeferredClaim() }
            frameMetrics.resetCadence()
            _coreRenderer?.stopLivingDynamics()
            if (!globalContinuityAllowed()) SharedCoreContinuity.engine.clear("safety sleep")
            else continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
            runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        } else if (wasSleeping && attached && !paused && rendererInitialized) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
            deferredClaim?.let { claimContinuity(it) }
            syncRuntimeTask()
            requestRender()
        }
    }

    fun release() {
        runOnUiThread { cancelScreenTransition(); clearDeferredClaim(); unregisterForContinuity() }
        continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
        _coreRenderer?.stopLivingDynamics()
        paused = true
        attached = false
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        val h = glHandler
        val t = glThread
        glHandler = null
        glThread = null
        lastSurfaceTexture = null
        rendererInitialized = false
        renderPending.set(false)
        onFirstRenderedFrame = null
        if (h != null) {
            h.post {
                teardownEglOnGlThread()
                t?.quitSafely()
            }
        } else {
            t?.quitSafely()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        registerForContinuity()
        deferredClaim?.let { post { claimContinuity(it) } }
        if (rendererInitialized && !paused && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
    }

    override fun onDetachedFromWindow() {
        runOnUiThread { cancelScreenTransition("detached"); clearDeferredClaim(); unregisterForContinuity() }
        continuityRole?.let { SharedCoreContinuity.engine.deactivate(it, continuityToken) }
        attached = false
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        lastSurfaceTexture = surface
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
        glHandler?.post {
            if (rendererInitialized && lastSurfaceTexture === surface) {
                initEglOnGlThread(surface, surfaceW, surfaceH)
                drawFrameOnGlThread()
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
        glHandler?.post {
            if (surfaceReady && makeCurrentOnGlThread()) {
                _coreRenderer?.onSurfaceChangedInternal(surfaceW, surfaceH)
                drawFrameOnGlThread()
            }
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        lastSurfaceTexture = null
        glHandler?.post { teardownEglOnGlThread() }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        // No-op: frame already swapped via eglSwapBuffers
    }

    private fun initEglOnGlThread(surface: SurfaceTexture, width: Int, height: Int) {
        teardownEglOnGlThread()
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0,
            EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT or 0x0040, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            EGL14.eglTerminate(display)
            return
        }
        val config = configs[0] ?: run {
            EGL14.eglTerminate(display)
            return
        }
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
            EGL14.eglTerminate(display)
            return
        }
        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        val surf = EGL14.eglCreateWindowSurface(display, config, surface, surfAttribs, 0)
        if (surf == null || surf == EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroyContext(display, ctx)
            EGL14.eglTerminate(display)
            return
        }

        eglDisplay = display
        eglContext = ctx
        eglSurface = surf
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            teardownEglOnGlThread()
            return
        }
        surfaceReady = true
        _coreRenderer?.onSurfaceCreatedInternal()
        _coreRenderer?.onSurfaceChangedInternal(width, height)
    }

    private fun makeCurrentOnGlThread(): Boolean {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE || eglContext == EGL14.EGL_NO_CONTEXT) {
            return false
        }
        return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun drawFrameOnGlThread() {
        if (!rendererInitialized || paused || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0 ||
            !surfaceReady) return
        val start = System.nanoTime()
        var success = false
        try {
            if (!makeCurrentOnGlThread()) return
            val renderer = _coreRenderer ?: return
            renderer.onDrawFrameInternal()
            val swapped = EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            success = swapped && renderer.hasRenderableProgram()
            if (success && !firstSwapReported) {
                firstSwapReported = true
                mainHandler.post {
                    if (rendererInitialized && isAttachedToWindow) {
                        val callback = onFirstRenderedFrame
                        onFirstRenderedFrame = null
                        callback?.invoke()
                    }
                }
            }
            if (!swapped && EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) {
                teardownEglOnGlThread()
                val st = lastSurfaceTexture
                if (st != null && rendererInitialized && !paused) initEglOnGlThread(st, surfaceW, surfaceH)
            }
        } catch (_: Throwable) {
            // Failure is captured in bounded metrics; never crash or spin the render thread.
        } finally {
            frameMetrics.record(start, System.nanoTime(), success)
        }
    }

    private fun teardownEglOnGlThread() {
        surfaceReady = false
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                if (eglSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                    _coreRenderer?.releaseGlResources()
                }
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }
}

