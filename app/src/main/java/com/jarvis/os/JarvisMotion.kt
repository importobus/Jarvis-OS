package com.jarvis.os

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

/**
 * JARVIS OS v2.8.0 — Motion & Tactile Primitives.
 * Zero blur, GPU-cheap transform/alpha only, respects system reduced-motion setting.
 */
object JarvisMotion {
    const val PRESS_SCALE = 0.97f
    const val PRESS_DURATION_MS = 140L
    const val SHEET_SPRING_STIFFNESS = 380f
    const val SHEET_SPRING_DAMPING = 0.86f

    val EASE_OUT = PathInterpolator(0.23f, 1f, 0.32f, 1f)

    fun isReducedMotion(context: Context): Boolean {
        return try {
            !ValueAnimator.areAnimatorsEnabled() ||
                JarvisFeatureFlags.ensureLoaded(context).zeroGpuModeOverride
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun applyJarvisPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            if (isReducedMotion(v.context)) {
                return@setOnTouchListener false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(PRESS_SCALE)
                        .scaleY(PRESS_SCALE)
                        .setDuration(PRESS_DURATION_MS)
                        .setInterpolator(EASE_OUT)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(PRESS_DURATION_MS)
                        .setInterpolator(EASE_OUT)
                        .start()
                }
            }
            false
        }
    }

    fun springSheetOpen(
        view: View,
        startTranslationY: Float = view.height.takeIf { it > 0 }?.toFloat() ?: 480f,
        onEnd: (() -> Unit)? = null
    ) {
        if (isReducedMotion(view.context)) {
            view.translationY = 0f
            view.alpha = 1f
            onEnd?.invoke()
            return
        }
        view.translationY = startTranslationY
        view.alpha = 1f
        SpringAnimation(view, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring = SpringForce(0f).apply {
                stiffness = SHEET_SPRING_STIFFNESS
                dampingRatio = SHEET_SPRING_DAMPING
            }
            if (onEnd != null) {
                addEndListener { _, _, _, _ -> onEnd() }
            }
            start()
        }
    }

    fun springSheetClose(
        view: View,
        targetTranslationY: Float = view.height.takeIf { it > 0 }?.toFloat() ?: 480f,
        onEnd: (() -> Unit)? = null
    ) {
        if (isReducedMotion(view.context)) {
            view.translationY = targetTranslationY
            onEnd?.invoke()
            return
        }
        SpringAnimation(view, DynamicAnimation.TRANSLATION_Y, targetTranslationY).apply {
            spring = SpringForce(targetTranslationY).apply {
                stiffness = SHEET_SPRING_STIFFNESS
                dampingRatio = SHEET_SPRING_DAMPING
            }
            if (onEnd != null) {
                addEndListener { _, _, _, _ -> onEnd() }
            }
            start()
        }
    }
}
