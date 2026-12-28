package com.jarvis.os.ui.cp07

import android.content.Context
import com.jarvis.os.LivingDynamicsEngine
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import androidx.annotation.RawRes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL ES 3.0 renderer for the CP07 Liquid Core.
 * Works seamlessly with TextureView+EGL14 (native View Z-order transparency) as well as GLSurfaceView.
 * Strict 5-tap mapSDF fragment budget, zero live GPU blur, bounded harmonics.
 */
class Cp07LiquidCoreRenderer(
    private val context: Context,
    @RawRes private val vertShaderRes: Int,
    @RawRes private val fragShaderRes: Int
) : GLSurfaceView.Renderer {

    private val lock = Any()
    private val livingDynamics = LivingDynamicsEngine(
        reducedMotion = !android.animation.ValueAnimator.areAnimatorsEnabled()
    )
    @Volatile private var livingActive = false

    /** User-directed detached organism; all simulation runs on GL frame thread. */
    fun launchLivingChild(x: Float, y: Float): Boolean = synchronized(lock) {
        val launched = livingDynamics.launch(x, y)
        if (launched) livingActive = true
        launched
    }

    fun launchParallelLivingChild(x: Float, y: Float): Boolean = synchronized(lock) {
        livingDynamics.launchParallel(x, y)
    }

    fun launchLivingTask(taskId: String, x: Float, y: Float): Boolean = synchronized(lock) {
        val launched = livingDynamics.launchTask(taskId, x, y)
        if (launched) livingActive = true
        launched
    }

    fun completeLivingTask(taskId: String): Boolean = synchronized(lock) {
        livingDynamics.completeTask(taskId)
    }

    fun recallLivingChild() = synchronized(lock) {
        if (livingDynamics.snapshot().children.none { it.taskId != null }) livingDynamics.returnHome()
    }

    fun stopLivingDynamics() = synchronized(lock) {
        livingDynamics.emergencyStop()
        livingActive = false
        desiredRuntimeTask = null
        continuityFrozen = false
        handoffX = 0f; handoffY = 0f
        inertialX = 0f; inertialY = 0f
    }


    private var continuityFrozen = false
    private var clockOffset = 0f
    private var visualClock = 0f
    private var lastMorph = 0f
    private var lastTint = 0f
    private var lastPulse = 0f
    private var handoffX = 0f
    private var handoffY = 0f

    fun exportContinuity(): CoreContinuitySnapshot = synchronized(lock) {
        continuityFrozen = true
        sampleContinuity()
    }

    /** Non-freezing mirror of the authoritative destination; the transit has no task authority. */
    fun sampleContinuity(): CoreContinuitySnapshot = synchronized(lock) {
        val gaze = touchGaze
        CoreContinuitySnapshot(livingDynamics.checkpoint(), systemState, morphGlyph,
            socialExpression, personality.checkpoint(), taskProgress, gaze.first, gaze.second,
            inertialX, inertialY, orbNormX + handoffX, orbNormY + handoffY, pillBlendSpring.value,
            morphSpring.value, semTintSpring.value, clickPulseSpring.value, visualClock,
            pillBlendSpring.velocity, morphSpring.velocity, semTintSpring.velocity, clickPulseSpring.velocity)
    }

    /** Mirror actual C7 state and geometry using the same shader; never re-render task actions. */
    fun mirrorFrom(source: Cp07LiquidCoreRenderer): Boolean {
        if (source === this) return false
        val config = synchronized(source.lock) {
            TravelRenderConfig(source.contextMode, source.heroOrbMode, source.haloScaleOverride,
                source.pillBlendSpring.target, source.audioRms, source.sampleContinuity())
        }
        synchronized(lock) {
            setContextMode(config.mode)
            setHeroOrbMode(config.hero)
            setHaloScaleOverride(config.halo)
            setPillBlendTarget(config.blendTarget)
            setAudioRms(config.rms)
            setOrbNormalizedPosition(config.snapshot.x, config.snapshot.y)
            return importContinuity(config.snapshot, Pair(0f, 0f))
        }
    }

    private data class TravelRenderConfig(val mode: Cp07ContextMode, val hero: Boolean,
        val halo: Float, val blendTarget: Float, val rms: Float, val snapshot: CoreContinuitySnapshot)

    /** Read only on the EGL thread. */
    fun hasRenderableProgram(): Boolean = programId != 0 && vaoId != 0

    /** Reconcile authoritative local runtime IDs, never infer them from notification text. */
    private var desiredRuntimeTask: String? = null
    fun syncRuntimeTask(taskId: String?) = synchronized(lock) {
        desiredRuntimeTask = taskId?.let { "runtime:$it" }
        reconcileRuntimeTask()
    }

    private fun reconcileRuntimeTask() {
        if (continuityFrozen) return
        val wanted = desiredRuntimeTask
        val existing = livingDynamics.snapshot().children
        existing.mapNotNull { it.taskId }.filter { it.startsWith("runtime:") && it != wanted }
            .forEach { livingDynamics.completeTask(it) }
        if (wanted != null && existing.none { it.taskId == wanted }) {
            // Legacy voice gesture is not an authoritative task; return it before reallocating.
            if (existing.any { it.taskId == null }) livingDynamics.returnHome()
            else if (livingDynamics.launchTask(wanted, 1.25f, -.42f)) livingActive = true
        }
    }

    fun continuityDiagnostics(): String = synchronized(lock) {
        val f = livingDynamics.snapshot()
        "phase=${f.phase}, massError=${f.massError}, bodies=${f.children.size}, named=${f.children.count { it.taskId != null }}"
    }

    fun resumeContinuity() = synchronized(lock) {
        continuityFrozen = false
        clockOffset = visualClock
        startTimeNs = System.nanoTime()
        lastFrameNs = startTimeNs
    }

    fun resumeIfFrozen(): Unit = synchronized(lock) {
        if (continuityFrozen) resumeContinuity()
    }

    fun importContinuity(s: CoreContinuitySnapshot, screenOffset: Pair<Float,Float>? = null): Boolean = synchronized(lock) {
        if (com.jarvis.os.EmergencyLatch.isStopped() ||
            listOf(s.progress,s.gazeX,s.gazeY,s.inertiaX,s.inertiaY,s.x,s.y,s.blend,s.morph,s.tint,s.pulse,
                s.clockSeconds,s.blendVelocity,s.morphVelocity,s.tintVelocity,s.pulseVelocity,
                s.eyes.width,s.eyes.height,s.eyes.x,s.eyes.y,s.eyes.leftTilt,s.eyes.rightTilt,
                s.eyes.asymmetry,s.eyes.visibility).any { !it.isFinite() } ||
            screenOffset?.let { !it.first.isFinite() || !it.second.isFinite() } == true ||
            !livingDynamics.restore(s.dynamics)) return@synchronized false
        livingActive = s.dynamics.phase != LivingDynamicsEngine.Phase.IDLE
        setSystemState(s.state)
        triggerGlyph(s.glyph)
        socialExpression = s.social
        personality.restore(s.eyes)
        taskProgress = s.progress
        touchGaze = Pair(s.gazeX, s.gazeY)
        inertialX = s.inertiaX; inertialY = s.inertiaY
        handoffX = screenOffset?.first ?: (s.x - orbNormX).coerceIn(-.25f,.25f)
        handoffY = screenOffset?.second ?: (s.y - orbNormY).coerceIn(-.25f,.25f)
        val destinationBlend = pillBlendSpring.target
        pillBlendSpring.snap(s.blend)
        pillBlendSpring.impulse(s.blendVelocity)
        pillBlendSpring.target = destinationBlend
        pillBlend = s.blend
        val morphTarget = morphSpring.target
        val tintTarget = semTintSpring.target
        morphSpring.snap(s.morph); morphSpring.impulse(s.morphVelocity); morphSpring.target = morphTarget
        semTintSpring.snap(s.tint); semTintSpring.impulse(s.tintVelocity); semTintSpring.target = tintTarget
        clickPulseSpring.snap(s.pulse); clickPulseSpring.impulse(s.pulseVelocity); clickPulseSpring.target = 0f
        lastMorph=s.morph; lastTint=s.tint; lastPulse=s.pulse
        clockOffset = s.clockSeconds
        visualClock = s.clockSeconds
        startTimeNs = System.nanoTime()
        lastFrameNs = startTimeNs
        continuityFrozen = false
        true
    }

    // Mutable simulation state updated from UI/Bus thread and consumed on GL thread
    private var contextMode = Cp07ContextMode.IN_APP
    private var systemState = Cp07SystemState.IDLE
    private var morphGlyph = Cp07MorphGlyph.NONE
    private var taskProgress = 0f
    private var pRadius = 0.42f
    private var orbNormX = 0f
    private var orbNormY = 0f
    private var islandW = 0.34f
    private var islandH = 0.068f
    private var pillBlend = 1f
    private var heroOrbMode = false
    private var haloScaleOverride = 1.0f

    // Springs on GL thread
    private val morphSpring = Cp07Spring(stiffness = 280f, dampingRatioIn = 0.66f, dampingRatioOut = 0.90f, initialValue = 0f)
    private val semTintSpring = Cp07Spring(stiffness = 180f, dampingRatioIn = 0.85f, initialValue = 0f)
    private val clickPulseSpring = Cp07Spring(stiffness = 340f, dampingRatioIn = 0.72f, initialValue = 0f)
    private val pillBlendSpring = Cp07Spring(stiffness = 380f, dampingRatioIn = 0.80f, dampingRatioOut = 0.90f, initialValue = 1f)

    private var programId = 0
    private var vaoId = 0
    private var vboId = 0
    private var viewportW = 1
    private var viewportH = 1
    private var startTimeNs = System.nanoTime()
    private var lastFrameNs = startTimeNs

    // Uniform locations
    private var uRes = -1
    private var uTime = -1
    private var uMat = -1
    private var uPPos = -1
    private var uPRad = -1
    private var uPillSize = -1
    private var uPillBlend = -1
    private var uCPos = -1
    private var uCRad = -1
    private var uCAng = -1
    private var uCStr = -1
    private var uChild2 = -1
    private var uChild3 = -1
    private var uAxis = -1
    private var uHarm = -1
    private var uInertial = -1
    private var uRipple = -1
    private var uNeck = -1
    private var uP1 = -1
    private var uP2 = -1
    private var uPR = -1
    private var uSaddle = -1
    private var uNuc = -1
    private var uTarget = -1
    private var uTargetPres = -1
    private var uMorphType = -1
    private var uMorphAmt = -1
    private var uCursorAng = -1
    private var uCursorPress = -1
    private var uClickPulse = -1
    private var uSemTint = -1
    private var uSemPulse = -1
    private var uHaloMult = -1
    private var uGlyphFlip = -1
    private var uProg = -1
    private var uEyePose = -1
    private var uEyeStyle = -1
    private val personality = Cp07EyeMotion()
    @Volatile private var socialExpression = Cp07SocialExpression.NEUTRAL
    @Volatile private var touchGaze = Pair(0f,0f)
    fun setSocialExpression(value: Cp07SocialExpression) { socialExpression = value }
    fun setTouchGaze(x: Float, y: Float) { touchGaze = Pair(x,y) }

    fun setContextMode(mode: Cp07ContextMode) {
        synchronized(lock) {
            contextMode = mode
            val targetBlend = if (mode == Cp07ContextMode.OUT_OF_APP) 1f else if (heroOrbMode) 0f else pillBlendSpring.target
            pillBlend = targetBlend
            pillBlendSpring.target = targetBlend
            orbNormX = 0f
            orbNormY = if (mode == Cp07ContextMode.OUT_OF_APP) 0.86f else 0f
        }
    }

    fun setPillBlendTarget(target: Float) {
        synchronized(lock) {
            val clamped = target.coerceIn(0f, 1f)
            pillBlend = clamped
            pillBlendSpring.target = clamped
        }
    }

    fun setHeroOrbMode(isHero: Boolean) {
        synchronized(lock) {
            heroOrbMode = isHero
            if (isHero) {
                pillBlend = 0f
                pillBlendSpring.snap(0f)
            }
        }
    }

    fun setSystemState(state: Cp07SystemState) {
        synchronized(lock) {
            systemState = state
            morphGlyph = state.defaultGlyph
            val preset = Cp07OrganismPreset.forState(state)
            morphSpring.target = if (state.defaultGlyph == Cp07MorphGlyph.NONE) 0f else 1.0f
            semTintSpring.target = if (state == Cp07SystemState.SPEAKING) preset.semTint else state.defaultGlyph.semanticTint
        }
    }

    fun setOrbNormalizedPosition(x: Float, y: Float) {
        synchronized(lock) {
            orbNormX = if (x.isFinite()) x.coerceIn(-0.9f, 0.9f) else 0f
            orbNormY = if (y.isFinite()) y.coerceIn(-0.9f, 0.9f) else 0f
        }
    }

    fun setHaloScaleOverride(mult: Float) {
        synchronized(lock) {
            haloScaleOverride = mult.coerceIn(0.25f, 1.25f)
        }
    }

    fun triggerGlyph(glyph: Cp07MorphGlyph) {
        synchronized(lock) {
            morphGlyph = glyph
            morphSpring.target = if (glyph == Cp07MorphGlyph.NONE) 0f else 1.05f
            semTintSpring.target = glyph.semanticTint
        }
    }

    fun triggerClickPulse() {
        synchronized(lock) {
            clickPulseSpring.snap(1.0f)
            clickPulseSpring.target = 0f
        }
    }

    fun setTaskProgress(progress: Float) {
        synchronized(lock) {
            taskProgress = progress.coerceIn(0f, 1f)
        }
    }

    @Volatile private var audioRms: Float = 0f
    @Volatile private var inertialX: Float = 0f
    @Volatile private var inertialY: Float = 0f

    /** Lock-free, zero-allocation live audio RMS setter feeding bounded u_harm & u_ripple. */
    fun setAudioRms(rms: Float) {
        audioRms = if (rms.isFinite()) rms.coerceIn(0f, 1f) else 0f
    }

    /** Lock-free drag/spring velocity setter feeding bounded u_inertial [-0.08..0.08]. */
    fun setInertialVelocity(vx: Float, vy: Float) {
        inertialX = if (vx.isFinite()) (vx * 0.00018f).coerceIn(-0.08f, 0.08f) else 0f
        inertialY = if (vy.isFinite()) (-vy * 0.00018f).coerceIn(-0.08f, 0.08f) else 0f
    }

    fun hasActiveMotion(): Boolean {
        synchronized(lock) {
            return livingActive || !morphSpring.isSettled() || !semTintSpring.isSettled() || !clickPulseSpring.isSettled() || !pillBlendSpring.isSettled() || audioRms > 0.02f
        }
    }

    fun onSurfaceCreatedInternal() {
        releaseGlResources()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val vertSrc = context.resources.openRawResource(vertShaderRes).bufferedReader().use { it.readText() }
        val fragSrc = context.resources.openRawResource(fragShaderRes).bufferedReader().use { it.readText() }

        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            programId = 0
            return
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            GLES30.glDeleteProgram(prog)
            programId = 0
            return
        }
        programId = prog

        cacheUniforms(programId)
        setupFullScreenQuad()
        synchronized(lock) {
            clockOffset = visualClock
            startTimeNs = System.nanoTime()
            lastFrameNs = startTimeNs
        }
        // Automatic state re-bind after EGL context loss (screen lock / app switch)
        synchronized(lock) {
            val g = morphGlyph
            morphSpring.target = if (g == Cp07MorphGlyph.NONE) 0f else 1f
            semTintSpring.target = g.semanticTint
        }
    }

    fun onSurfaceChangedInternal(width: Int, height: Int) {
        viewportW = width.coerceAtLeast(1)
        viewportH = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportW, viewportH)
    }

    fun onDrawFrameInternal() {
        val elapsed: Float
        val dt: Float
        val elapsedSec: Float
        synchronized(lock) {
            val now = System.nanoTime()
            elapsed = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
            dt = elapsed.coerceIn(0.001f, 0.033f)
            lastFrameNs = now
            elapsedSec = if (continuityFrozen) visualClock else clockOffset + (now - startTimeNs) / 1_000_000_000f
        }

        val mode: Cp07ContextMode
        val state: Cp07SystemState
        val glyph: Cp07MorphGlyph
        val prog: Float
        val px: Float
        val py: Float
        val blend: Float
        val morphVal: Float
        val tintVal: Float
        val pulseVal: Float
        val haloScale: Float

        synchronized(lock) {
            mode = contextMode
            state = systemState
            glyph = morphGlyph
            prog = taskProgress
            if (!continuityFrozen) {
                handoffX *= kotlin.math.exp(-dt * 10f)
                handoffY *= kotlin.math.exp(-dt * 10f)
                visualClock = elapsedSec
            }
            px = orbNormX + handoffX
            py = orbNormY + handoffY
            haloScale = haloScaleOverride
            morphVal = (if (continuityFrozen) morphSpring.value else morphSpring.step(dt)).coerceIn(0f, Cp07DesignTokens.MORPH_AMT_MAX)
            tintVal = (if (continuityFrozen) semTintSpring.value else semTintSpring.step(dt)).coerceIn(0f, 1f)
            pulseVal = (if (continuityFrozen) clickPulseSpring.value else clickPulseSpring.step(dt)).coerceIn(0f, 1f)
            blend = (if (continuityFrozen) pillBlendSpring.value else pillBlendSpring.step(dt)).coerceIn(0f, 1f)
            pillBlend = blend
            lastMorph = morphVal; lastTint = tintVal; lastPulse = pulseVal
        }

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (programId == 0 || vaoId == 0) return

        GLES30.glUseProgram(programId)
        GLES30.glBindVertexArray(vaoId)

        val rms = audioRms
        val t = elapsedSec
        val pRadScale = if (mode == Cp07ContextMode.OUT_OF_APP && state == Cp07SystemState.SLEEP_TUCKED) {
            Cp07DesignTokens.SLEEP_TUCKED_RADIUS
        } else if (state == Cp07SystemState.SLEEP_TUCKED) {
            (0.74f + kotlin.math.sin(t * 2.1f) * 0.018f + rms * 0.045f) * 0.45f
        } else {
            0.74f + kotlin.math.sin(t * 2.1f) * 0.018f + rms * 0.045f
        }

        val aspect = viewportW.toFloat() / viewportH.toFloat().coerceAtLeast(1f)
        if (aspect >= 1f) {
            islandW = kotlin.math.max(0.55f, aspect * 0.86f)
            islandH = 0.72f
        } else {
            islandW = 0.78f
            islandH = kotlin.math.max(0.55f, (1f / aspect.coerceAtLeast(0.01f)) * 0.72f)
        }

        val harm = Cp07UniformMath.computeHarmonics(rms)
        val ripple = Cp07UniformMath.computeRipple(rms, t)
        val preset = Cp07OrganismPreset.forState(state)
        val activeMorphType = if (glyph == Cp07MorphGlyph.NONE && state == Cp07SystemState.SPEAKING) {
            preset.morphType
        } else {
            glyph.uniformType
        }
        val activeProg = when {
            state == Cp07SystemState.THINKING -> 0.22f + 0.68f * (0.5f + 0.5f * kotlin.math.sin(t * 1.9f))
            prog > 0.001f -> prog
            else -> preset.prog
        }
        val pulseFreq = when (state) {
            Cp07SystemState.LOW_BATTERY, Cp07SystemState.THERMAL_GUARD -> 6.5f
            else -> 3.4f
        }
        val nucX = px + kotlin.math.cos(t * 1.3f) * 0.14f
        val nucY = py + kotlin.math.sin(t * 1.1f) * 0.14f + 0.12f

        val livingFrame = synchronized(lock) {
            if (com.jarvis.os.EmergencyLatch.isStopped()) {
                if (livingActive || desiredRuntimeTask != null) stopLivingDynamics()
            } else if (desiredRuntimeTask != null && !livingActive) reconcileRuntimeTask()
            val frame = if (livingActive && !continuityFrozen) livingDynamics.step(elapsed) else livingDynamics.snapshot()
            if (frame.phase == LivingDynamicsEngine.Phase.IDLE) livingActive = false
            frame
        }
        val daughter = livingFrame.children.firstOrNull()
        val daughterScale = pRadScale

        GLES30.glUniform2f(uRes, viewportW.toFloat(), viewportH.toFloat())
        GLES30.glUniform1f(uTime, t)
        GLES30.glUniform1f(uMat, Cp07UniformMath.normalizedMaterialFactor(state))
        GLES30.glUniform2f(uPPos, px, py)
        GLES30.glUniform1f(uPRad, pRadScale * livingFrame.parentRadius)
        GLES30.glUniform2f(uPillSize, islandW, islandH)
        GLES30.glUniform1f(uPillBlend, blend)
        GLES30.glUniform2f(uCPos,
            px + (daughter?.x ?: 0f) * daughterScale,
            py + (daughter?.y ?: 0f) * daughterScale)
        GLES30.glUniform1f(uCRad, (daughter?.radius ?: 0f) * daughterScale)
        GLES30.glUniform1f(uCAng, if (daughter == null) 0f else kotlin.math.atan2(daughter.vy, daughter.vx))
        val speed = daughter?.let { kotlin.math.sqrt(it.vx * it.vx + it.vy * it.vy) } ?: 0f
        GLES30.glUniform1f(uCStr, 1f + (speed * 0.12f).coerceIn(0f, 0.28f))
        val second = livingFrame.children.getOrNull(1)
        val third = livingFrame.children.getOrNull(2)
        GLES30.glUniform4f(uChild2,
            px + (second?.x ?: 0f) * daughterScale,
            py + (second?.y ?: 0f) * daughterScale,
            (second?.radius ?: 0f) * daughterScale,
            (second?.neck ?: 0f) * 0.14f)
        GLES30.glUniform4f(uChild3,
            px + (third?.x ?: 0f) * daughterScale,
            py + (third?.y ?: 0f) * daughterScale,
            (third?.radius ?: 0f) * daughterScale,
            (third?.neck ?: 0f) * 0.14f)
        GLES30.glUniform1f(uAxis, t * 0.42f)
        GLES30.glUniform3f(uHarm, harm.h1, harm.h2, harm.h3)
        GLES30.glUniform2f(uInertial, inertialX, inertialY)
        GLES30.glUniform3f(uRipple, ripple.amp, ripple.phase, t * 0.35f)
        // u_pR is a subtraction/cutout radius in cp07_frag.glsl,
        // not the daughter radius. Daughter geometry uses u_cPos/u_cRad.
        GLES30.glUniform1f(uNeck, daughter?.neck?.times(0.14f) ?: 0.001f)
        GLES30.glUniform2f(uP1, 0f, 0f)
        GLES30.glUniform2f(uP2, 0f, 0f)
        GLES30.glUniform1f(uPR, 0f)
        GLES30.glUniform2f(uSaddle, px, py)
        GLES30.glUniform2f(uNuc, nucX, nucY)
        GLES30.glUniform2f(uTarget, px, py)
        GLES30.glUniform1f(uTargetPres, 0f)
        GLES30.glUniform1f(uMorphType, activeMorphType)
        GLES30.glUniform1f(uMorphAmt, morphVal)
        GLES30.glUniform1f(uCursorAng, 0f)
        GLES30.glUniform1f(uCursorPress, 0f)
        GLES30.glUniform1f(uClickPulse, pulseVal)
        GLES30.glUniform1f(uSemTint, tintVal)
        GLES30.glUniform1f(uSemPulse, (0.5f + 0.5f * kotlin.math.sin(t * pulseFreq)).coerceIn(0f, 1f))
        GLES30.glUniform1f(uHaloMult, (state.haloMult * haloScale).coerceIn(0.25f, 1.25f))
        GLES30.glUniform1f(uGlyphFlip, mode.glyphFlip)
        GLES30.glUniform1f(uProg, activeProg.coerceIn(0f, 1f))
        val gaze = touchGaze
        val eyes = synchronized(lock) { personality.step(state, rms, inertialX, inertialY, if (continuityFrozen) 0f else dt, t, morphVal, activeMorphType, socialExpression, gaze.first, gaze.second) }
        GLES30.glUniform4f(uEyePose, eyes.width, eyes.height, eyes.x, eyes.y)
        GLES30.glUniform4f(uEyeStyle, eyes.leftTilt, eyes.rightTilt, eyes.asymmetry, eyes.visibility * (1f-blend))

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun releaseGlResources() {
        if (vboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vboId), 0)
            vboId = 0
        }
        if (vaoId != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
            vaoId = 0
        }
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
            programId = 0
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = onSurfaceCreatedInternal()
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) = onSurfaceChangedInternal(width, height)
    override fun onDrawFrame(gl: GL10?) = onDrawFrameInternal()

    private fun setupFullScreenQuad() {
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buf: FloatBuffer = ByteBuffer.allocateDirect(quad.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(quad)
        buf.position(0)

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        vaoId = vaos[0]
        vboId = vbos[0]

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES30.GL_STATIC_DRAW)

        val aPos = GLES30.glGetAttribLocation(programId, "a_pos")
        if (aPos >= 0) {
            GLES30.glEnableVertexAttribArray(aPos)
            GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, 0)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun cacheUniforms(prog: Int) {
        uRes = GLES30.glGetUniformLocation(prog, "u_res")
        uTime = GLES30.glGetUniformLocation(prog, "u_time")
        uMat = GLES30.glGetUniformLocation(prog, "u_mat")
        uPPos = GLES30.glGetUniformLocation(prog, "u_pPos")
        uPRad = GLES30.glGetUniformLocation(prog, "u_pRad")
        uPillSize = GLES30.glGetUniformLocation(prog, "u_pillSize")
        uPillBlend = GLES30.glGetUniformLocation(prog, "u_pillBlend")
        uCPos = GLES30.glGetUniformLocation(prog, "u_cPos")
        uCRad = GLES30.glGetUniformLocation(prog, "u_cRad")
        uCAng = GLES30.glGetUniformLocation(prog, "u_cAng")
        uCStr = GLES30.glGetUniformLocation(prog, "u_cStr")
        uChild2 = GLES30.glGetUniformLocation(prog, "u_child2")
        uChild3 = GLES30.glGetUniformLocation(prog, "u_child3")
        uAxis = GLES30.glGetUniformLocation(prog, "u_axis")
        uHarm = GLES30.glGetUniformLocation(prog, "u_harm")
        uInertial = GLES30.glGetUniformLocation(prog, "u_inertial")
        uRipple = GLES30.glGetUniformLocation(prog, "u_ripple")
        uNeck = GLES30.glGetUniformLocation(prog, "u_neck")
        uP1 = GLES30.glGetUniformLocation(prog, "u_p1")
        uP2 = GLES30.glGetUniformLocation(prog, "u_p2")
        uPR = GLES30.glGetUniformLocation(prog, "u_pR")
        uSaddle = GLES30.glGetUniformLocation(prog, "u_saddle")
        uNuc = GLES30.glGetUniformLocation(prog, "u_nuc")
        uTarget = GLES30.glGetUniformLocation(prog, "u_target")
        uTargetPres = GLES30.glGetUniformLocation(prog, "u_targetPres")
        uMorphType = GLES30.glGetUniformLocation(prog, "u_morphType")
        uMorphAmt = GLES30.glGetUniformLocation(prog, "u_morphAmt")
        uCursorAng = GLES30.glGetUniformLocation(prog, "u_cursorAng")
        uCursorPress = GLES30.glGetUniformLocation(prog, "u_cursorPress")
        uClickPulse = GLES30.glGetUniformLocation(prog, "u_clickPulse")
        uSemTint = GLES30.glGetUniformLocation(prog, "u_semTint")
        uSemPulse = GLES30.glGetUniformLocation(prog, "u_semPulse")
        uHaloMult = GLES30.glGetUniformLocation(prog, "u_haloMult")
        uGlyphFlip = GLES30.glGetUniformLocation(prog, "u_glyphFlip")
        uProg = GLES30.glGetUniformLocation(prog, "u_prog")
        uEyePose = GLES30.glGetUniformLocation(prog, "u_eyePose")
        uEyeStyle = GLES30.glGetUniformLocation(prog, "u_eyeStyle")
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) return 0
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}

