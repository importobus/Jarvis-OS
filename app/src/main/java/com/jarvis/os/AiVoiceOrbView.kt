package com.jarvis.os

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight 60fps Obsidian AI Voice Orb (Canvas, zero external deps, zero onDraw allocations).
 * Supports 5 live states: IDLE, LISTENING, THINKING, SPEAKING, LIVE.
 * Automatically pauses animations when detached or invisible to protect Unisoc T620 battery.
 */
class AiVoiceOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING, LIVE }

    companion object {
        private const val COLOR_RING_IDLE: Int = 0x4438BDF8
        private const val COLOR_RING_LISTENING_PRIMARY: Int = 0x9938BDF8.toInt()
        private const val COLOR_RING_LISTENING_SECONDARY: Int = 0x4438BDF8
        private const val COLOR_RING_THINKING: Int = 0xCC818CF8.toInt()
        private const val COLOR_RING_SPEAKING: Int = 0x8838BDF8.toInt()
        private const val COLOR_RING_LIVE: Int = 0xB8EF4444.toInt()

        /**
         * Pure JVM helper: maps Android SpeechRecognizer RMS dB (-2f..10f) to normalized [0.10f..1.0f].
         */
        fun normalizeRmsDb(rmsdB: Float): Float {
            if (rmsdB.isNaN() || rmsdB.isInfinite()) return 0.15f
            return ((rmsdB + 2f) / 12f).coerceIn(0.10f, 1.0f)
        }

        /**
         * Pure JVM helper: computes normalized RMS amplitude [0.08f..1.0f] from little-endian PCM-16 audio bytes.
         */
        fun computePcm16RmsNormalized(pcm: ByteArray, length: Int = pcm.size): Float {
            val safeLen = length.coerceIn(0, pcm.size)
            val samples = safeLen / 2
            if (samples <= 0) return 0.08f
            var sumSq = 0.0
            var idx = 0
            while (idx + 1 < safeLen) {
                val lo = pcm[idx].toInt() and 0xFF
                val hi = pcm[idx + 1].toInt() shl 8
                val sample = (hi or lo).toShort().toDouble() / 32768.0
                sumSq += sample * sample
                idx += 2
            }
            val rms = sqrt(sumSq / samples)
            return (rms * 3.6).toFloat().coerceIn(0.08f, 1.0f)
        }
    }

    private var state: OrbState = OrbState.IDLE
    private var phase: Float = 0f
    @Volatile private var targetAmp: Float = 0.25f
    private var smoothAmp: Float = 0.25f

    private var cx: Float = 0f
    private var cy: Float = 0f
    private var baseRadius: Float = 0f

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#F8FAFC")
    }
    private val arcBounds = RectF()

    private var idleGradient: RadialGradient? = null
    private var liveGradient: RadialGradient? = null
    private var coreGradient: RadialGradient? = null
    private var liveCoreGradient: RadialGradient? = null

    private var animator: ValueAnimator? = null

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
    }

    fun setState(newState: OrbState) {
        if (state == newState) return
        state = newState
        targetAmp = when (newState) {
            OrbState.IDLE -> 0.20f
            OrbState.LISTENING -> 0.72f
            OrbState.THINKING -> 0.50f
            OrbState.SPEAKING -> 0.80f
            OrbState.LIVE -> 0.90f
        }
        invalidate()
    }

    fun setAmplitude(level: Float) {
        targetAmp = level.coerceIn(0.08f, 1.0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w / 2f
        cy = h / 2f
        baseRadius = (min(w, h) * 0.28f).coerceAtLeast(12f)
        val haloR = (min(w, h) * 0.49f).coerceAtLeast(baseRadius + 8f)

        idleGradient = RadialGradient(
            cx, cy, haloR,
            intArrayOf(Color.parseColor("#5538BDF8"), Color.parseColor("#1838BDF8"), Color.TRANSPARENT),
            floatArrayOf(0.25f, 0.65f, 1.0f),
            Shader.TileMode.CLAMP
        )
        liveGradient = RadialGradient(
            cx, cy, haloR,
            intArrayOf(Color.parseColor("#66EF4444"), Color.parseColor("#1EEF4444"), Color.TRANSPARENT),
            floatArrayOf(0.25f, 0.68f, 1.0f),
            Shader.TileMode.CLAMP
        )
        coreGradient = RadialGradient(
            cx - baseRadius * 0.22f, cy - baseRadius * 0.22f, baseRadius * 1.25f,
            intArrayOf(Color.parseColor("#7DD3FC"), Color.parseColor("#1E293B"), Color.parseColor("#0F172A")),
            floatArrayOf(0.0f, 0.58f, 1.0f),
            Shader.TileMode.CLAMP
        )
        liveCoreGradient = RadialGradient(
            cx - baseRadius * 0.22f, cy - baseRadius * 0.22f, baseRadius * 1.25f,
            intArrayOf(Color.parseColor("#FCA5A5"), Color.parseColor("#DC2626"), Color.parseColor("#1F0D14")),
            floatArrayOf(0.0f, 0.58f, 1.0f),
            Shader.TileMode.CLAMP
        )
        barPaint.strokeWidth = (baseRadius * 0.14f).coerceAtLeast(3f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (baseRadius <= 0f) return

        val ampTarget = targetAmp
        val smoothing = if (ampTarget > smoothAmp) 0.32f else 0.14f
        smoothAmp += (ampTarget - smoothAmp) * smoothing
        val radPhase = (phase * 2.0 * PI).toFloat()
        val breath = (sin(radPhase.toDouble()).toFloat() * 0.5f + 0.5f)
        val isLive = state == OrbState.LIVE

        // 1. Soft radial glow halo
        haloPaint.shader = if (isLive) liveGradient else idleGradient
        val haloScale = 0.88f + breath * (if (state == OrbState.IDLE) 0.08f else 0.16f)
        canvas.drawCircle(cx, cy, (min(width, height) * 0.48f) * haloScale, haloPaint)

        // 2. State-specific outer ring (zero allocations)
        when (state) {
            OrbState.IDLE -> {
                ringPaint.color = COLOR_RING_IDLE
                ringPaint.strokeWidth = 2.2f
                canvas.drawCircle(cx, cy, baseRadius * (1.18f + breath * 0.08f), ringPaint)
            }
            OrbState.LISTENING -> {
                ringPaint.color = COLOR_RING_LISTENING_PRIMARY
                ringPaint.strokeWidth = 3.2f
                canvas.drawCircle(cx, cy, baseRadius * (1.22f + breath * 0.22f * smoothAmp), ringPaint)
                ringPaint.color = COLOR_RING_LISTENING_SECONDARY
                ringPaint.strokeWidth = 2f
                canvas.drawCircle(cx, cy, baseRadius * (1.42f + (1f - breath) * 0.18f), ringPaint)
            }
            OrbState.THINKING -> {
                val r = baseRadius * 1.28f
                arcBounds.set(cx - r, cy - r, cx + r, cy + r)
                ringPaint.color = COLOR_RING_THINKING
                ringPaint.strokeWidth = 4f
                canvas.drawArc(arcBounds, phase * 360f, 220f, false, ringPaint)
            }
            OrbState.SPEAKING -> {
                ringPaint.color = COLOR_RING_SPEAKING
                ringPaint.strokeWidth = 3f
                canvas.drawCircle(cx, cy, baseRadius * (1.20f + breath * 0.15f), ringPaint)
            }
            OrbState.LIVE -> {
                ringPaint.color = COLOR_RING_LIVE
                ringPaint.strokeWidth = 3.6f
                canvas.drawCircle(cx, cy, baseRadius * (1.24f + breath * 0.24f * smoothAmp), ringPaint)
            }
        }

        // 3. Core orb sphere
        corePaint.shader = if (isLive) liveCoreGradient else coreGradient
        val coreR = baseRadius * (0.96f + breath * 0.05f)
        canvas.drawCircle(cx, cy, coreR, corePaint)

        // 4. Centered 5-bar waveform when SPEAKING / LIVE / LISTENING
        if (state == OrbState.SPEAKING || state == OrbState.LIVE || state == OrbState.LISTENING) {
            val spacing = baseRadius * 0.26f
            val maxHalfH = baseRadius * 0.44f
            for (i in 0 until 5) {
                val offset = (i - 2) * spacing
                val wave = (sin((radPhase * 2f + i * 0.95f).toDouble()).toFloat() * 0.5f + 0.5f)
                val halfH = (maxHalfH * (0.28f + wave * 0.72f * smoothAmp)).coerceAtLeast(3f)
                canvas.drawLine(cx + offset, cy - halfH, cx + offset, cy + halfH, barPaint)
            }
        }
    }

    private fun isReducedMotion(): Boolean = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Throwable) {
        false
    }

    private fun startLoop() {
        if (animator?.isRunning == true || isReducedMotion()) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2_400L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                phase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopLoop() {
        animator?.cancel()
        animator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && state != OrbState.IDLE) {
            startLoop()
        } else {
            stopLoop()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow) startLoop() else stopLoop()
    }
}
