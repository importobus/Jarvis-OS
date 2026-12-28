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
    private var runtimeBindingEnabled = true

    fun bindRuntimeTasks(enabled: Boolean) {
        if (runtimeBindingEnabled == enabled) return
        runtimeBindingEnabled = enabled
        if (!enabled) {
            _coreRenderer?.syncRuntimeTask(null)
            continuityRole?.let { SharedCoreContinuity.engine.deactivate(it) }
        }
    }
    private var _coreRenderer: Cp07LiquidCoreRenderer? = null
    val coreRenderer: Cp07LiquidCoreRenderer
        get() = requireNotNull(_coreRenderer) { "Cp07LiquidCoreView renderer not initialized" }

    /** Explicit transitions only; notification cards cannot steal a core snapshot. */
    fun continuityAllowed(): Boolean {
        val state = com.jarvis.os.OrganismStateBus.current()
        val flags = com.jarvis.os.JarvisFeatureFlags.ensureLoaded(context)
        val power = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        return rendererInitialized && power?.isInteractive != false && !com.jarvis.os.EmergencyLatch.isStopped() &&
            !com.jarvis.os.OverlayCoordinator.isHibernated() && !com.jarvis.os.CallStateObserver.isInCall() &&
            !state.screenOffHibernated && !state.callYieldActive && !state.thermalWarning &&
            !state.lowVoltageAlert && CoreContinuityPolicy.allowsGpu(
                continuityRole ?: CoreSurface.ISLAND, flags.cp07CoreMode, flags.zeroGpuModeOverride,
                com.jarvis.os.JarvisMotion.isReducedMotion(context))
    }

    private fun screenAnchor(): CoreScreenAnchor? {
        if (!isAttachedToWindow || width <= 0 || height <= 0) return null
        val xy = IntArray(2)
        getLocationOnScreen(xy)
        val w = width * scaleX
        val h = height * scaleY
        return CoreScreenAnchor(xy[0]+w*.5f,xy[1]+h*.5f,w,h)
    }

    fun syncRuntimeTask() {
        val renderer = _coreRenderer ?: return
        if (!runtimeBindingEnabled || !continuityAllowed() || paused || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0) return
        if (continuityRole?.let { !SharedCoreContinuity.engine.activate(it) } == true) {
            renderer.syncRuntimeTask(null)
            return
        }
        renderer.resumeIfFrozen()
        val st = com.jarvis.os.OrganismStateBus.current()
        renderer.syncRuntimeTask(st.localTaskId.takeIf { st.localTaskActive })
    }

    fun offerContinuity(from: CoreSurface, to: CoreSurface): Boolean {
        val renderer = _coreRenderer ?: return false
        if (!continuityAllowed()) return false
        val epoch = SharedCoreContinuity.safetyEpoch()
        val snapshot = renderer.exportContinuity().copy(screenAnchor = screenAnchor())
        val offered = continuityAllowed() && epoch == SharedCoreContinuity.safetyEpoch() &&
            SharedCoreContinuity.engine.offer(from, to, snapshot, true, epoch)
        if (!offered) renderer.resumeContinuity()
        return offered
    }

    private var transitionAnimator: android.animation.ValueAnimator? = null
    private fun cancelScreenTransition() {
        transitionAnimator?.cancel()
        transitionAnimator = null
        translationX = 0f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
    }

    /** Animate the existing texture, never substitute a different material. Parent clipping may limit travel. */
    private fun startScreenTransition(source: CoreScreenAnchor, destination: CoreScreenAnchor, epoch: Long, inertiaX: Float, inertiaY: Float) {
        cancelScreenTransition()
        val path = Cp08TransitionPath(source, destination,
            inertiaX * source.width / .00018f / 1000f,
            -inertiaY * source.height / .00018f / 1000f, epoch = epoch)
        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animation ->
                val frame = path.sample(animation.currentPlayTime,
                    isAttachedToWindow && !paused && continuityAllowed() &&
                        currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0,
                    SharedCoreContinuity.safetyEpoch())
                if (frame == null || frame.finished) {
                    cancelScreenTransition()
                } else {
                    translationX = frame.anchor.centerX - destination.centerX
                    translationY = frame.anchor.centerY - destination.centerY
                    scaleX = (frame.anchor.width / destination.width).coerceIn(.1f, 8f)
                    scaleY = (frame.anchor.height / destination.height).coerceIn(.1f, 8f)
                }
            }
        }
        transitionAnimator = animator
        translationX = source.centerX - destination.centerX
        translationY = source.centerY - destination.centerY
        scaleX = (source.width / destination.width).coerceIn(.1f, 8f)
        scaleY = (source.height / destination.height).coerceIn(.1f, 8f)
        animator.start()
    }

    fun claimContinuity(surface: CoreSurface): Boolean {
        val renderer = _coreRenderer ?: return false
        val epoch = SharedCoreContinuity.safetyEpoch()
        val state = SharedCoreContinuity.engine.take(surface, continuityAllowed(), epoch) ?: return false
        cancelScreenTransition()
        val destination = screenAnchor()
        val source = state.screenAnchor
        val offset = if (source != null && destination != null) Pair(0f,0f) else null
        val restored = renderer.importContinuity(state, offset)
        if (!restored || !continuityAllowed() || epoch != SharedCoreContinuity.safetyEpoch()) {
            renderer.stopLivingDynamics()
            SharedCoreContinuity.engine.deactivate(surface)
            return false
        }
        if (source != null && destination != null) startScreenTransition(source, destination, epoch, state.inertiaX, state.inertiaY)
        syncRuntimeTask()
        requestRender()
        return true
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

    private var currentFpsTier = Cp07FpsTier.IDLE_24
    private val framePacer = Cp07FramePacer()
    private var attached = false
    private var paused = false
    @Volatile private var rendererInitialized = false
    @Volatile private var renderPending = false

    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var lastSurfaceTexture: SurfaceTexture? = null
    private var surfaceReady = false
    private var surfaceW = 1
    private var surfaceH = 1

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
        if (renderPending) return
        renderPending = true
        glHandler?.post {
            renderPending = false
            drawFrameOnGlThread()
        }
    }

    fun onResume() {
        if (!rendererInitialized) return
        paused = false
        _coreRenderer?.resumeContinuity()
        if (attached && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
        requestRender()
    }

    fun onPause() {
        runOnUiThread { cancelScreenTransition() }
        continuityRole?.let { SharedCoreContinuity.engine.deactivate(it) }
        framePacer.reset()
        paused = true
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
    }

    fun updatePowerTier(tier: Cp07FpsTier) {
        if (currentFpsTier == tier) return
        val wasSleeping = (currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0)
        currentFpsTier = tier
        if (tier == Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread { cancelScreenTransition() }
            _coreRenderer?.stopLivingDynamics()
            if (!continuityAllowed()) SharedCoreContinuity.engine.clear("safety sleep")
            runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        } else if (wasSleeping && attached && !paused && rendererInitialized) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
            syncRuntimeTask()
            requestRender()
        }
    }

    fun release() {
        runOnUiThread { cancelScreenTransition() }
        continuityRole?.let { SharedCoreContinuity.engine.deactivate(it) }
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
        if (rendererInitialized && !paused && currentFpsTier != Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
    }

    override fun onDetachedFromWindow() {
        runOnUiThread { cancelScreenTransition() }
        attached = false
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        lastSurfaceTexture = surface
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
        glHandler?.post {
            initEglOnGlThread(surface, surfaceW, surfaceH)
            drawFrameOnGlThread()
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
        if (!surfaceReady || !makeCurrentOnGlThread()) return
        runCatching {
            _coreRenderer?.onDrawFrameInternal()
            val swapped = EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            if (!swapped && EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) {
                teardownEglOnGlThread()
                val st = lastSurfaceTexture
                if (st != null && rendererInitialized) {
                    initEglOnGlThread(st, surfaceW, surfaceH)
                }
            }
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

