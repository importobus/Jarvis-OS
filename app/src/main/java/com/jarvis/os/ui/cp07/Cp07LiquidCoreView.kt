package com.jarvis.os.ui.cp07

import android.app.ActivityManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.AttributeSet
import android.view.Choreographer
import android.view.TextureView
import androidx.annotation.RawRes
import com.jarvis.os.CoreC7PresentationSpec
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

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

    companion object {
        /** Conservative hardware gate; unsupported devices use the existing Vector/static path. */
        fun supportsOpenGlEs3(context: Context): Boolean {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            val requested = manager.deviceConfigurationInfo?.reqGlEsVersion ?: 0
            return requested >= 0x00030000
        }
    }

    @Volatile private var _coreRenderer: Cp07LiquidCoreRenderer? = null
    /** Retains the shared snapshot while EGL is paused or not initialized yet. */
    @Volatile private var pendingPresentation: CoreC7PresentationSpec? = null
    val coreRenderer: Cp07LiquidCoreRenderer
        get() = requireNotNull(_coreRenderer) { "Cp07LiquidCoreView renderer not initialized" }

    fun coreRendererOrNull(): Cp07LiquidCoreRenderer? = _coreRenderer
    fun isRendererReady(): Boolean = rendererInitialized && _coreRenderer != null
    val isUnavailable: Boolean get() = unavailableNotified

    /** Asynchronous EGL/shader failures use the same fallback contract as synchronous initialization. */
    fun setOnUnavailable(listener: (() -> Unit)?) {
        if (released) {
            unavailableListener = null
            return
        }
        unavailableListener = listener
        if (unavailableNotified) {
            runOnUiThread { if (!released) listener?.invoke() }
        }
    }

    private fun notifyUnavailable() {
        if (released || unavailableNotified) return
        unavailableNotified = true
        paused = true
        framePacer.reset()
        runOnUiThread {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            // Keep the listener registered across onPause(); release() is the only operation
            // that invalidates a pending fallback callback.
            if (!released) unavailableListener?.invoke()
        }
    }

    private var currentFpsTier = Cp07FpsTier.IDLE_24
    private val framePacer = Cp07FramePacer()
    private var requestedVertShaderRes: Int? = null
    private var requestedFragShaderRes: Int? = null
    @Volatile private var attached = false
    @Volatile private var paused = true
    @Volatile private var released = false
    @Volatile private var rendererInitialized = false
    @Volatile private var renderPending = false
    @Volatile private var unavailableNotified = false
    @Volatile private var unavailableListener: (() -> Unit)? = null

    private val mainHandler = Handler(android.os.Looper.getMainLooper())
    private var glThread: HandlerThread? = null
    @Volatile private var glHandler: Handler? = null
    private val eglInitPending = AtomicBoolean(false)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    /** The SurfaceTexture owned by the current EGL window surface; written on the GL thread. */
    @Volatile private var eglSurfaceTexture: SurfaceTexture? = null
    @Volatile private var lastSurfaceTexture: SurfaceTexture? = null
    @Volatile private var surfaceGeneration = 0L
    @Volatile private var surfaceReady = false
    @Volatile private var surfaceW = 1
    @Volatile private var surfaceH = 1

    /*
     * TextureView requires false from onSurfaceTextureDestroyed when the listener keeps the
     * SurfaceTexture. These identity sets make that ownership explicit and prevent a late
     * callback from releasing a surface twice. They are small and bounded by view lifetime.
     */
    private val retiredSurfaces: MutableSet<SurfaceTexture> = Collections.synchronizedSet(
        Collections.newSetFromMap(IdentityHashMap<SurfaceTexture, Boolean>())
    )
    private val releasedSurfaces: MutableSet<SurfaceTexture> = Collections.synchronizedSet(
        Collections.newSetFromMap(IdentityHashMap<SurfaceTexture, Boolean>())
    )
    @Volatile private var shutdownPosted = false
    @Volatile private var shutdownCompleted = false

    private fun runOnUiThread(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    /** Quits only after EGL teardown and every owned SurfaceTexture have been released. */
    private fun finishShutdownIfNeeded() {
        if (!released || !shutdownPosted || !shutdownCompleted || retiredSurfaces.isNotEmpty()) return
        val thread = glThread
        glHandler = null
        glThread = null
        _coreRenderer = null
        thread?.quitSafely()
    }

    private fun completeShutdownOnGlThread() {
        teardownEglOnGlThread()
        _coreRenderer = null
        shutdownCompleted = true
        finishShutdownIfNeeded()
    }

    /** Runs on the GL thread whenever a handler is available. */
    private fun releaseSurfaceOnGlThread(surface: SurfaceTexture) {
        try {
            if (eglSurfaceTexture === surface) teardownEglOnGlThread()
            if (retiredSurfaces.remove(surface)) {
                releasedSurfaces.add(surface)
                surface.release()
            }
        } finally {
            if (!released && !paused && rendererInitialized) {
                lastSurfaceTexture?.let { requestEglInitialization(it) }
            }
            finishShutdownIfNeeded()
        }
    }

    private fun postSurfaceRetirement(surface: SurfaceTexture): Boolean {
        val handler = glHandler ?: return false
        return handler.post { releaseSurfaceOnGlThread(surface) }
    }

    /** Takes ownership of a destroyed SurfaceTexture and releases it after EGL teardown. */
    private fun retireSurface(surface: SurfaceTexture) {
        if (releasedSurfaces.contains(surface) || !retiredSurfaces.add(surface)) return
        if (!postSurfaceRetirement(surface)) {
            // Last-resort cleanup if the GL looper has already stopped.
            releaseSurfaceOnGlThread(surface)
        }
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
        val safeRms = if (rms.isFinite()) rms.coerceIn(0f, 1f) else 0f
        pendingPresentation = pendingPresentation?.copy(audioRms = safeRms)
        _coreRenderer?.setAudioRms(safeRms)
    }

    /**
     * Applies one shared Core C7 snapshot to this view. The snapshot is cached until the GL
     * renderer exists, so a state emitted during mount is not lost when EGL starts later.
     */
    fun applyPresentation(spec: CoreC7PresentationSpec) {
        pendingPresentation = spec
        applyPresentationToRenderer(spec)
        updatePowerTier(spec.fpsTier)
        requestRender()
    }

    private fun applyPresentationToRenderer(spec: CoreC7PresentationSpec) {
        val renderer = _coreRenderer ?: return
        renderer.setSystemState(spec.systemState)
        renderer.triggerGlyph(spec.morphGlyph)
        renderer.setOrbNormalizedPosition(0f, spec.orbNormY)
        renderer.setTaskProgress(spec.progress)
        renderer.setAudioRms(spec.audioRms)
    }

    fun setInertialVelocity(vx: Float, vy: Float) {
        _coreRenderer?.setInertialVelocity(vx, vy)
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
            if (released || !attached || paused || !rendererInitialized || currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0) {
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

    /**
     * Records the shader request immediately, but starts EGL only after attachment and resume.
     * This covers both early XML mounting and Compose's AndroidView factory callback.
     */
    fun initialize(@RawRes vertShaderRes: Int, @RawRes fragShaderRes: Int) {
        if (released) return
        requestedVertShaderRes = vertShaderRes
        requestedFragShaderRes = fragShaderRes
        unavailableNotified = false
        if (!paused && attached) startRendererIfNeeded()
    }

    private fun startRendererIfNeeded() {
        if (released || paused || !attached || rendererInitialized || unavailableNotified) return
        val vert = requestedVertShaderRes ?: return
        val frag = requestedFragShaderRes ?: return
        try {
            _coreRenderer = Cp07LiquidCoreRenderer(context.applicationContext, vert, frag)
            pendingPresentation?.let(::applyPresentationToRenderer)
            val thread = HandlerThread("JarvisCp07GL").apply {
                isDaemon = true
                start()
            }
            glThread = thread
            glHandler = Handler(thread.looper)
            rendererInitialized = true
            val surface = lastSurfaceTexture ?: surfaceTexture
            if (surface != null && isAvailable) {
                onSurfaceTextureAvailable(surface, width.coerceAtLeast(1), height.coerceAtLeast(1))
            }
            scheduleFrameCallback()
        } catch (t: Throwable) {
            Log.w("JarvisCp07", "Unable to start the OpenGL render thread; using fallback", t)
            glHandler = null
            glThread?.quitSafely()
            glThread = null
            rendererInitialized = false
            _coreRenderer = null
            notifyUnavailable()
        }
    }

    private fun scheduleFrameCallback() {
        runOnUiThread {
            if (released || paused || !attached || !rendererInitialized ||
                currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0
            ) return@runOnUiThread
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    /** Posts at most one EGL initialization/reconciliation for the current SurfaceTexture. */
    private fun requestEglInitialization(surface: SurfaceTexture) {
        if (released || paused || !rendererInitialized ||
            !eglInitPending.compareAndSet(false, true)
        ) return
        val generation = surfaceGeneration
        val handler = glHandler
        if (handler == null || !handler.post {
            eglInitPending.set(false)
            if (released || paused || !rendererInitialized) return@post
            if (generation != surfaceGeneration || lastSurfaceTexture !== surface) {
                // A newer SurfaceTexture arrived while this request was queued.
                lastSurfaceTexture?.let { requestEglInitialization(it) }
                return@post
            }
            if (!surfaceReady || eglSurfaceTexture !== surface) {
                // initEglOnGlThread tears down any old EGL surface before creating this one.
                // This is required when a replacement arrives before the old destroy callback.
                initEglOnGlThread(surface, surfaceW, surfaceH, generation)
            }
            if (generation != surfaceGeneration || lastSurfaceTexture !== surface) {
                lastSurfaceTexture?.let { requestEglInitialization(it) }
            } else if (!released && !paused && surfaceReady) {
                drawFrameOnGlThread()
            }
        }) {
            eglInitPending.set(false)
        }
    }

    fun requestRender() {
        if (released || paused || !attached || !rendererInitialized || !surfaceReady) return
        if (renderPending) return
        renderPending = true
        val handler = glHandler
        if (handler == null || !handler.post {
            renderPending = false
            if (!released && !paused && attached) drawFrameOnGlThread()
        }) {
            renderPending = false
        }
    }

    fun onResume() {
        if (released || unavailableNotified) return
        paused = false
        if (!rendererInitialized) startRendererIfNeeded()
        if (rendererInitialized) {
            lastSurfaceTexture?.let { requestEglInitialization(it) }
            scheduleFrameCallback()
        }
    }

    fun onPause() {
        paused = true
        framePacer.reset()
        pendingPresentation = pendingPresentation?.copy(audioRms = 0f)
        _coreRenderer?.setAudioRms(0f)
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
    }

    fun updatePowerTier(tier: Cp07FpsTier) {
        if (released || currentFpsTier == tier) return
        val wasSleeping = (currentFpsTier == Cp07FpsTier.STATIC_SLEEP_0)
        currentFpsTier = tier
        if (tier == Cp07FpsTier.STATIC_SLEEP_0) {
            runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        } else if (wasSleeping && attached && !paused && rendererInitialized) {
            scheduleFrameCallback()
            requestRender()
        }
    }

    fun release() {
        if (released) return
        released = true
        paused = true
        attached = false
        requestedVertShaderRes = null
        requestedFragShaderRes = null
        pendingPresentation = null
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }

        val h = glHandler
        shutdownPosted = true
        shutdownCompleted = false
        val surfaces = linkedSetOf<SurfaceTexture>()
        lastSurfaceTexture?.let(surfaces::add)
        surfaceTexture?.let(surfaces::add)
        eglSurfaceTexture?.let(surfaces::add)
        val newlyRetired = linkedSetOf<SurfaceTexture>()
        surfaces.forEach { surface ->
            if (!releasedSurfaces.contains(surface) && retiredSurfaces.add(surface)) {
                newlyRetired.add(surface)
            }
        }

        // Keep the handler alive until the queued teardown and surface releases finish.
        lastSurfaceTexture = null
        surfaceGeneration++
        surfaceReady = false
        rendererInitialized = false
        unavailableNotified = true
        unavailableListener = null
        eglInitPending.set(false)

        if (h != null) {
            val shutdownQueued = h.post { completeShutdownOnGlThread() }
            newlyRetired.forEach { surface ->
                if (!h.post { releaseSurfaceOnGlThread(surface) }) {
                    releaseSurfaceOnGlThread(surface)
                }
            }
            if (!shutdownQueued) {
                completeShutdownOnGlThread()
                retiredSurfaces.toList().forEach { releaseSurfaceOnGlThread(it) }
            }
        } else {
            completeShutdownOnGlThread()
            retiredSurfaces.toList().forEach { releaseSurfaceOnGlThread(it) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (!released && !paused) {
            if (!rendererInitialized) startRendererIfNeeded()
            if (rendererInitialized) {
                lastSurfaceTexture?.let { requestEglInitialization(it) }
                scheduleFrameCallback()
            }
        }
    }

    override fun onDetachedFromWindow() {
        attached = false
        runOnUiThread { Choreographer.getInstance().removeFrameCallback(frameCallback) }
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released) {
            retireSurface(surface)
            return
        }
        surfaceGeneration++
        lastSurfaceTexture = surface
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
        // Do not use surfaceReady as an early return: a replacement may arrive while the
        // previous EGL surface is still current. The GL request reconciles that state.
        requestEglInitialization(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (released || lastSurfaceTexture !== surface) return
        surfaceW = width.coerceAtLeast(1)
        surfaceH = height.coerceAtLeast(1)
        val generation = surfaceGeneration
        if (!surfaceReady) {
            requestEglInitialization(surface)
            return
        }
        glHandler?.post {
            if (!released && !paused && surfaceReady && generation == surfaceGeneration &&
                lastSurfaceTexture === surface && makeCurrentOnGlThread()
            ) {
                _coreRenderer?.onSurfaceChangedInternal(surfaceW, surfaceH)
                if (!released && !paused) drawFrameOnGlThread()
            }
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (lastSurfaceTexture === surface) {
            surfaceGeneration++
            lastSurfaceTexture = null
            surfaceReady = false
        }
        // Returning false transfers release ownership to this listener. The GL runnable tears
        // down EGL first when necessary, then releases this exact SurfaceTexture. A stale
        // destruction callback therefore cannot tear down a replacement's EGL state.
        retireSurface(surface)
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        // No-op: frame already swapped via eglSwapBuffers
    }

    private fun initEglOnGlThread(
        surface: SurfaceTexture,
        width: Int,
        height: Int,
        expectedGeneration: Long
    ) {
        if (released || paused || !rendererInitialized || lastSurfaceTexture !== surface ||
            expectedGeneration != surfaceGeneration
        ) return
        val result = runCatching {
            initEglOnGlThreadInternal(surface, width, height)
        }
        if (released || paused || !rendererInitialized || lastSurfaceTexture !== surface ||
            expectedGeneration != surfaceGeneration
        ) {
            teardownEglOnGlThread()
            return
        }
        if (result.isFailure || !surfaceReady || eglDisplay == EGL14.EGL_NO_DISPLAY ||
            _coreRenderer?.isShaderProgramReady() != true
        ) {
            result.exceptionOrNull()?.let {
                Log.w("JarvisCp07", "EGL initialization failed; using fallback", it)
            }
            teardownEglOnGlThread()
            notifyUnavailable()
        }
    }

    private fun initEglOnGlThreadInternal(surface: SurfaceTexture, width: Int, height: Int) {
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
        eglSurfaceTexture = surface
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
        if (released || paused || !attached || !rendererInitialized || !surfaceReady) return
        if (!makeCurrentOnGlThread()) {
            teardownEglOnGlThread()
            if (!released && !paused) notifyUnavailable()
            return
        }
        try {
            _coreRenderer?.onDrawFrameInternal()
            val swapped = EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            if (!swapped) {
                val error = EGL14.eglGetError()
                if (error == EGL14.EGL_CONTEXT_LOST && !released && !paused) {
                    teardownEglOnGlThread()
                    lastSurfaceTexture?.let { requestEglInitialization(it) }
                } else if (!released && !paused) {
                    Log.w("JarvisCp07", "EGL swap failed with error 0x${error.toString(16)}; using fallback")
                    teardownEglOnGlThread()
                    notifyUnavailable()
                }
            }
        } catch (t: Throwable) {
            if (!released && !paused) {
                Log.w("JarvisCp07", "OpenGL frame failed; using fallback", t)
                teardownEglOnGlThread()
                notifyUnavailable()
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
        eglSurfaceTexture = null
    }
}
