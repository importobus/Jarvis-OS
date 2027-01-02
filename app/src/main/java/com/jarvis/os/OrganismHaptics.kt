package com.jarvis.os

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 3-stage CP07 tactile curve (touch anticipation -> Pinch-Off medium pulse -> tab confirmation).
 * Respects Android API 26-35 and global Reduce Motion (ANIMATOR_DURATION_SCALE == 0f).
 */
object OrganismHaptics {

    enum class Stage {
        ANTICIPATION,      // Light crisp tick on touch-down / grab start
        PINCH_OFF,         // Medium tactile pulse on liquid detachment / morph peak
        TAB_CONFIRM        // Decisive confirmation settle on tab / action commit
    }

    val STAGE_TIMINGS_MS: Map<Stage, LongArray> = mapOf(
        Stage.ANTICIPATION to longArrayOf(0L, 12L),
        Stage.PINCH_OFF to longArrayOf(0L, 28L, 22L, 18L),
        Stage.TAB_CONFIRM to longArrayOf(0L, 16L)
    )

    val STAGE_AMPLITUDES: Map<Stage, IntArray> = mapOf(
        Stage.ANTICIPATION to intArrayOf(0, 72),
        Stage.PINCH_OFF to intArrayOf(0, 168, 0, 112),
        Stage.TAB_CONFIRM to intArrayOf(0, 128)
    )

    fun isReduceMotionEnabled(context: Context): Boolean = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    } catch (_: Throwable) {
        false
    }

    fun play(
        context: Context,
        stage: Stage,
        viewForFallback: View? = null,
        respectReduceMotion: Boolean = true
    ) {
        if (respectReduceMotion && isReduceMotionEnabled(context)) return

        val vibrator = resolveVibrator(context)
        if (vibrator != null && vibrator.hasVibrator()) {
            try {
                val effect = buildEffect(stage, vibrator)
                if (effect != null) {
                    vibrator.vibrate(effect)
                    return
                }
            } catch (_: Throwable) {
            }
        }

        val constant = when (stage) {
            Stage.ANTICIPATION -> HapticFeedbackConstants.CLOCK_TICK
            Stage.PINCH_OFF -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.GESTURE_START
            } else {
                HapticFeedbackConstants.VIRTUAL_KEY
            }
            Stage.TAB_CONFIRM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.CONTEXT_CLICK
            }
        }
        try {
            viewForFallback?.performHapticFeedback(constant)
        } catch (_: Throwable) {
        }
    }

    private fun resolveVibrator(context: Context): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildEffect(stage: Stage, vibrator: Vibrator): VibrationEffect? {
        val timings = STAGE_TIMINGS_MS[stage] ?: return null
        val amps = STAGE_AMPLITUDES[stage] ?: return null

        if (vibrator.hasAmplitudeControl()) {
            return if (timings.size == 2) {
                VibrationEffect.createOneShot(timings[1], amps[1].coerceIn(1, 255))
            } else {
                VibrationEffect.createWaveform(timings, amps, -1)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val predefined = when (stage) {
                Stage.ANTICIPATION -> VibrationEffect.EFFECT_TICK
                Stage.PINCH_OFF -> VibrationEffect.EFFECT_HEAVY_CLICK
                Stage.TAB_CONFIRM -> VibrationEffect.EFFECT_CLICK
            }
            return VibrationEffect.createPredefined(predefined)
        }

        return if (timings.size == 2) {
            VibrationEffect.createOneShot(timings[1], VibrationEffect.DEFAULT_AMPLITUDE)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
    }
}
