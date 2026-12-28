package com.jarvis.os.ui.cp07

/** Pure screen-space trajectory. Does not own a window or execute tasks. */
class Cp08TransitionPath(
    private val source: CoreScreenAnchor,
    private val destination: CoreScreenAnchor,
    private val velocityX: Float = 0f,
    private val velocityY: Float = 0f,
    private val durationMs: Long = 420L,
    private val epoch: Long
) {
    init {
        require(durationMs in 1L..2000L)
        require(listOf(source, destination).all {
            it.centerX.isFinite() && it.centerY.isFinite() &&
                it.width.isFinite() && it.height.isFinite() && it.width > 0f && it.height > 0f
        })
        require(velocityX.isFinite() && velocityY.isFinite())
    }
    data class Frame(val anchor: CoreScreenAnchor, val finished: Boolean)
    fun sample(elapsedMs: Long, allowed: Boolean, currentEpoch: Long): Frame? {
        if (!allowed || currentEpoch != epoch) return null
        val t = (elapsedMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
        val q = t*t*(3f-2f*t)
        val carry = t*(1f-t)*(1f-t)
        fun lerp(a: Float,b: Float) = a+(b-a)*q
        val distance = kotlin.math.hypot(destination.centerX-source.centerX, destination.centerY-source.centerY)
        val limit = distance * .25f
        val dx = (velocityX * durationMs / 1000f).coerceIn(-limit,limit)
        val dy = (velocityY * durationMs / 1000f).coerceIn(-limit,limit)
        return Frame(CoreScreenAnchor(
            lerp(source.centerX,destination.centerX)+dx*carry,
            lerp(source.centerY,destination.centerY)+dy*carry,
            lerp(source.width,destination.width),
            lerp(source.height,destination.height)
        ), t >= 1f)
    }
}
