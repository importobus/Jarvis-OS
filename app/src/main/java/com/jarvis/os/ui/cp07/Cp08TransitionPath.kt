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
        require(source.isValid() && destination.isValid())
        require(velocityX.isFinite() && velocityY.isFinite())
    }
    data class Frame(val anchor: CoreScreenAnchor, val finished: Boolean,
                     val velocityX: Float = 0f, val velocityY: Float = 0f)
    fun sample(elapsedMs: Long, allowed: Boolean, currentEpoch: Long): Frame? {
        if (!allowed || currentEpoch != epoch) return null
        val t = (elapsedMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
        val q = t*t*(3f-2f*t)
        val carry = t*(1f-t)*(1f-t)
        fun lerp(a: Float,b: Float) = a+(b-a)*q
        val distance = kotlin.math.hypot(destination.centerX-source.centerX, destination.centerY-source.centerY)
        val limit = distance * .25f
        val seconds = durationMs / 1000f
        val magnitude = kotlin.math.hypot(velocityX.toDouble(), velocityY.toDouble()) * seconds
        val factor = if (magnitude > limit && magnitude > 0.0) limit / magnitude else 1.0
        val dx = (velocityX.toDouble() * seconds * factor).toFloat()
        val dy = (velocityY.toDouble() * seconds * factor).toFloat()
        val dq = 6f * t * (1f-t)
        val dc = 1f - 4f*t + 3f*t*t
        return Frame(CoreScreenAnchor(
            lerp(source.centerX,destination.centerX)+dx*carry,
            lerp(source.centerY,destination.centerY)+dy*carry,
            lerp(source.width,destination.width),
            lerp(source.height,destination.height)
        ), t >= 1f,
            ((destination.centerX-source.centerX)*dq+dx*dc)/seconds,
            ((destination.centerY-source.centerY)*dq+dy*dc)/seconds)
    }
}
