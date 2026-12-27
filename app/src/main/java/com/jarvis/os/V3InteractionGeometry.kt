package com.jarvis.os

/** Legacy full-screen percentage geometry only; not a multi-window transform. */
internal object V3InteractionGeometry {
    fun valid(b: List<Int>): Boolean = b.size == 4 && b.all { it in 0..100 } && b[0] < b[2] && b[1] < b[3]
    fun center(b: List<Int>, width: Int, height: Int): Pair<Float, Float>? {
        if (!valid(b) || width <= 16 || height <= 16) return null
        return ((b[0]+b[2])/200f*width).coerceIn(8f,width-8f) to
            ((b[1]+b[3])/200f*height).coerceIn(8f,height-8f)
    }
}
