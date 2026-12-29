package com.jarvis.os.ui.cp07

import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.jarvis.os.CoreC7Gesture
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Coordinates the bottom CP07 pill-to-orb anchor, interruptible SpringAnimation radial bloom,
 * accurate tether-to-orb-center geometry, VelocityTracker flick/pull-up gestures,
 * and 1-handed horizontal tab swipe.
 */
class Cp07BottomOrbController(
    private val orbContainer: View,
    private val tetherView: Cp07TetherView,
    private val dropletViews: List<View>,
    private val onTabSelected: (Cp07Tab) -> Unit,
    private val onOrbClicked: () -> Unit,
    private val onOrbLongPressed: (() -> Unit)? = null,
    private val backdropScrim: View? = null,
    private val onOrbPullUpToVoice: (() -> Unit)? = null,
    private val onPillMorphChanged: ((isOrb: Boolean) -> Unit)? = null,
    private val onDragVelocity: ((vx: Float, vy: Float) -> Unit)? = null,
    private val onPresentationGesture: ((CoreC7Gesture) -> Unit)? = null
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = orbContainer.resources.displayMetrics.density

    private var isCoreOpen = false
    private var pulledOrb = false
    private var currentTab = Cp07Tab.COMMAND
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downRawX = 0f
    private var downRawY = 0f
    private var longPressTriggered = false
    private var velocityTracker: VelocityTracker? = null
    private val swipeThresholdPx = 36f * density
    private val pullUpVoiceThresholdPx = 92f * density
    private val pullUpVelocityThresholdPx = -550f * density
    private val pillToOrbThresholdPx = 22f * density
    private val maxDragRadiusPx = 170f * density
    private val activeSprings = mutableListOf<SpringAnimation>()

    private val longPressRunnable = Runnable {
        longPressTriggered = true
        onPresentationGesture?.invoke(CoreC7Gesture.LONG_PRESS)
        orbContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        startSpring(orbContainer, DynamicAnimation.SCALE_X, 1.07f, stiffness = 620f, damping = 0.74f)
        startSpring(orbContainer, DynamicAnimation.SCALE_Y, 1.07f, stiffness = 620f, damping = 0.74f)
        handler.postDelayed({
            if (onOrbLongPressed != null) {
                onOrbLongPressed.invoke()
            } else {
                toggleCore()
            }
            animateOrbScale(1.0f)
        }, 85L)
    }

    init {
        require(dropletViews.size == 4) { "CP07 requires exactly 4 RTL satellite droplets." }
        bindOrbTouch()
        dropletViews.forEachIndexed { index, view ->
            view.isFocusable = true
            view.setOnClickListener {
                val tab = Cp07Tab.values()[index]
                syncSelectedTab(tab.index)
                closeCore()
                onTabSelected(tab)
            }
        }
        syncSelectedTab(currentTab.index)
    }

    fun syncSelectedTab(index: Int) {
        currentTab = Cp07Tab.values().firstOrNull { it.index == index } ?: Cp07Tab.COMMAND
        dropletViews.forEachIndexed { i, view -> view.isSelected = Cp07Tab.values()[i] == currentTab }
    }

    private fun bindOrbTouch() {
        orbContainer.isFocusable = true
        orbContainer.setOnClickListener { onOrbClicked() }
        orbContainer.setOnLongClickListener { onOrbLongPressed?.invoke() ?: toggleCore(); true }
        orbContainer.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePointerId = ev.getPointerId(0)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    longPressTriggered = false
                    pulledOrb = false
                    onPresentationGesture?.invoke(CoreC7Gesture.TOUCH)
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()?.apply {
                        val copy = MotionEvent.obtain(ev)
                        copy.setLocation(ev.rawX, ev.rawY)
                        addMovement(copy)
                        copy.recycle()
                    }
                    animateOrbScale(0.94f)
                    handler.postDelayed(longPressRunnable, 460L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.let { vt ->
                        val copy = MotionEvent.obtain(ev)
                        copy.setLocation(ev.rawX, ev.rawY)
                        vt.addMovement(copy)
                        vt.computeCurrentVelocity(1000)
                        onDragVelocity?.invoke(vt.xVelocity, vt.yVelocity)
                        copy.recycle()
                    }
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist > 14f * density) {
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (!isCoreOpen && !pulledOrb && dist >= pillToOrbThresholdPx) {
                        pulledOrb = true
                        onPresentationGesture?.invoke(CoreC7Gesture.DRAG)
                        onPillMorphChanged?.invoke(true)
                    }
                    if (!isCoreOpen && dist > 10f * density) {
                        val damp = Cp07UniformMath.dampDragDisplacement(dist, maxDragRadiusPx)
                        val ratio = damp / dist.coerceAtLeast(1f)
                        val tx = dx * ratio
                        val ty = dy * ratio
                        orbContainer.translationX = tx
                        orbContainer.translationY = ty
                        val progress = (damp / maxDragRadiusPx).coerceIn(0f, 0.91f)
                        tetherView.updateTether(
                            0,
                            Cp07TetherMath.compute(tx, ty, progress, tetherView.width / 2f, resolveTetherOriginY(), density)
                        )
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    onPresentationGesture?.invoke(CoreC7Gesture.NONE)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    onDragVelocity?.invoke(0f, 0f)
                    if (pulledOrb && !isCoreOpen) {
                        pulledOrb = false
                        onPillMorphChanged?.invoke(false)
                    }
                    snapOrbHome()
                    animateOrbScale(1.0f)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPressRunnable)
                    animateOrbScale(1.0f)
                    var vy = 0f
                    velocityTracker?.let { vt ->
                        val copy = MotionEvent.obtain(ev)
                        copy.setLocation(ev.rawX, ev.rawY)
                        vt.addMovement(copy)
                        vt.computeCurrentVelocity(1000)
                        vy = vt.yVelocity
                        copy.recycle()
                        vt.recycle()
                    }
                    velocityTracker = null
                    onDragVelocity?.invoke(0f, 0f)
                    if (longPressTriggered) {
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        if (pulledOrb && !isCoreOpen) {
                            pulledOrb = false
                            onPillMorphChanged?.invoke(false)
                        }
                        snapOrbHome()
                        return@setOnTouchListener true
                    }
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    if (pulledOrb && !isCoreOpen) {
                        pulledOrb = false
                        onPillMorphChanged?.invoke(false)
                    }
                    snapOrbHome()
                    if ((vy < pullUpVelocityThresholdPx || dy < -pullUpVoiceThresholdPx) && onOrbPullUpToVoice != null) {
                        onPresentationGesture?.invoke(CoreC7Gesture.PULL_UP_VOICE)
                        v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        onOrbPullUpToVoice.invoke()
                    } else if (abs(dx) >= swipeThresholdPx && abs(dx) > abs(dy) * 1.4f) {
                        currentTab = if (dx < 0f) currentTab.next() else currentTab.prev()
                        onPresentationGesture?.invoke(CoreC7Gesture.TAB_SWIPE)
                        v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        onTabSelected(currentTab)
                    } else {
                        onPresentationGesture?.invoke(CoreC7Gesture.CLICK)
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapOrbHome() {
        if (!isCoreOpen) {
            tetherView.clearAll()
        }
        startSpring(orbContainer, DynamicAnimation.TRANSLATION_X, 0f, stiffness = 320f, damping = 0.78f)
        startSpring(orbContainer, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = 320f, damping = 0.78f)
    }

    private fun animateOrbScale(target: Float) {
        startSpring(orbContainer, DynamicAnimation.SCALE_X, target, stiffness = 520f, damping = 0.78f)
        startSpring(orbContainer, DynamicAnimation.SCALE_Y, target, stiffness = 520f, damping = 0.78f)
    }

    private fun startSpring(
        view: View,
        property: DynamicAnimation.ViewProperty,
        finalPosition: Float,
        stiffness: Float = SpringForce.STIFFNESS_MEDIUM,
        damping: Float = 0.82f,
        onUpdate: ((Float) -> Unit)? = null,
        onEnd: (() -> Unit)? = null
    ): SpringAnimation {
        val anim = SpringAnimation(view, property, finalPosition).apply {
            spring = SpringForce(finalPosition).apply {
                this.stiffness = stiffness
                this.dampingRatio = damping
            }
            if (onUpdate != null) {
                addUpdateListener { _, value, _ -> onUpdate(value) }
            }
            if (onEnd != null) {
                addEndListener { _, canceled, _, _ ->
                    if (!canceled) onEnd()
                }
            }
        }
        if (com.jarvis.os.JarvisMotion.isReducedMotion(view.context)) {
            property.setValue(view, finalPosition)
            onUpdate?.invoke(finalPosition)
            onEnd?.invoke()
            return anim
        }
        activeSprings.add(anim)
        anim.start()
        return anim
    }

    private fun cancelActiveSprings() {
        val copy = activeSprings.toList()
        activeSprings.clear()
        copy.forEach { runCatching { it.cancel() } }
    }

    private fun resolveTetherOriginY(): Float {
        val lp = orbContainer.layoutParams as? ViewGroup.MarginLayoutParams
        val orbBottomMargin = lp?.bottomMargin?.toFloat() ?: (18f * density)
        val orbH = if (orbContainer.height > 0) orbContainer.height.toFloat() else (76f * density)
        return Cp07GeometryMath.computeTetherCenterY(
            tetherHeightPx = tetherView.height.toFloat().coerceAtLeast(1f),
            orbBottomMarginPx = orbBottomMargin,
            orbHeightPx = orbH
        )
    }

    fun toggleCore() {
        if (isCoreOpen) closeCore() else openCore()
    }

    fun isCoreExpanded(): Boolean = isCoreOpen

    fun openCore() {
        if (isCoreOpen) return
        onPresentationGesture?.invoke(CoreC7Gesture.CORE_OPEN)
        isCoreOpen = true
        handler.removeCallbacksAndMessages(null)
        cancelActiveSprings()
        backdropScrim?.let { scrim ->
            scrim.animate().cancel()
            scrim.visibility = View.VISIBLE
            scrim.isClickable = true
            scrim.animate().alpha(1f).setDuration(180L).start()
        }

        // 45ms Anticipation micro-swell before interruptible spring bloom
        startSpring(orbContainer, DynamicAnimation.SCALE_X, 1.07f, stiffness = 620f, damping = 0.74f) {
            // noop
        }
        startSpring(orbContainer, DynamicAnimation.SCALE_Y, 1.07f, stiffness = 620f, damping = 0.74f)
        handler.postDelayed({ animateOrbScale(1.0f) }, Cp07DesignTokens.ANTICIPATION_SWELL_MS + 40L)

        val radiusPx = Cp07DesignTokens.ARC_R_BOTTOM_DP * density
        val cx = tetherView.width / 2f
        val cy = resolveTetherOriginY()

        dropletViews.forEachIndexed { idx, view ->
            val angleRad = Math.toRadians(Cp07DesignTokens.ARC_DEG[idx].toDouble())
            val tx = (cos(angleRad) * radiusPx).toFloat()
            val ty = (-sin(angleRad) * radiusPx).toFloat()

            handler.postDelayed({
                if (!isCoreOpen) return@postDelayed
                view.animate().cancel()
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.scaleX = 0.72f
                view.scaleY = 0.72f
                view.translationX = 0f
                view.translationY = 0f

                startSpring(view, DynamicAnimation.TRANSLATION_X, tx, stiffness = 360f, damping = 0.76f)
                startSpring(
                    view,
                    DynamicAnimation.TRANSLATION_Y,
                    ty,
                    stiffness = 360f,
                    damping = 0.76f,
                    onUpdate = { curY ->
                        val p = if (abs(ty) > 1f) (curY / ty).coerceIn(0f, 1f) else 1f
                        tetherView.updateTether(
                            idx,
                            Cp07TetherMath.compute(view.translationX, curY, p, cx, cy, density)
                        )
                    }
                )
                startSpring(view, DynamicAnimation.SCALE_X, 1f, stiffness = 420f, damping = 0.80f)
                startSpring(view, DynamicAnimation.SCALE_Y, 1f, stiffness = 420f, damping = 0.80f)
                startSpring(view, DynamicAnimation.ALPHA, 1f, stiffness = 500f, damping = 1.0f)
            }, Cp07DesignTokens.OPEN_STAGGER_MS[idx])
        }
    }

    fun closeCore() {
        if (!isCoreOpen) return
        onPresentationGesture?.invoke(CoreC7Gesture.CORE_CLOSE)
        isCoreOpen = false
        handler.removeCallbacksAndMessages(null)
        cancelActiveSprings()
        backdropScrim?.let { scrim ->
            scrim.animate().cancel()
            scrim.isClickable = false
            scrim.animate().alpha(0f).setDuration(150L).withEndAction {
                if (!isCoreOpen) scrim.visibility = View.GONE
            }.start()
        }

        val cx = tetherView.width / 2f
        val cy = resolveTetherOriginY()

        dropletViews.forEachIndexed { idx, view ->
            handler.postDelayed({
                if (isCoreOpen) return@postDelayed
                view.animate().cancel()
                startSpring(view, DynamicAnimation.TRANSLATION_X, 0f, stiffness = 480f, damping = 0.90f)
                startSpring(
                    view,
                    DynamicAnimation.TRANSLATION_Y,
                    0f,
                    stiffness = 480f,
                    damping = 0.90f,
                    onUpdate = { curY ->
                        val p = (abs(curY) / (Cp07DesignTokens.ARC_R_BOTTOM_DP * density).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        tetherView.updateTether(
                            idx,
                            Cp07TetherMath.compute(view.translationX, curY, p, cx, cy, density)
                        )
                    },
                    onEnd = {
                        view.visibility = View.INVISIBLE
                        if (Cp07CloseSequencer.shouldClearTethers(idx)) {
                            tetherView.clearAll()
                        }
                    }
                )
                startSpring(view, DynamicAnimation.SCALE_X, 0.72f, stiffness = 480f, damping = 0.92f)
                startSpring(view, DynamicAnimation.SCALE_Y, 0.72f, stiffness = 480f, damping = 0.92f)
                startSpring(view, DynamicAnimation.ALPHA, 0f, stiffness = 520f, damping = 1.0f)
            }, Cp07DesignTokens.CLOSE_STAGGER_MS[idx])
        }
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        velocityTracker?.recycle()
        velocityTracker = null
        cancelActiveSprings()
        orbContainer.animate().cancel()
        backdropScrim?.animate()?.cancel()
        dropletViews.forEach { it.animate().cancel() }
        tetherView.clearAll()
    }
}
