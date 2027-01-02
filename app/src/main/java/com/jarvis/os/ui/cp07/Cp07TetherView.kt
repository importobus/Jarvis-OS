package com.jarvis.os.ui.cp07

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Hardware-accelerated vector view drawing the 4 metallic-cyan liquid tethers
 * connecting the bottom CP07 orb to the emerging RTL satellite droplets.
 * Zero blur; uses Paint.isAntiAlias + LinearGradient only (Mali-G57 MP1 safe).
 */
class Cp07TetherView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val geometries = Array<TetherGeometry?>(4) { null }

    fun updateTether(index: Int, geometry: TetherGeometry) {
        if (index in geometries.indices) {
            geometries[index] = geometry
            invalidate()
        }
    }

    fun clearAll() {
        for (i in geometries.indices) geometries[i] = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        paint.shader = LinearGradient(
            0f, h.toFloat(), 0f, 0f,
            intArrayOf(
                0xE038BDF8.toInt(), // 88% cyan base
                0x9E7DD3FC.toInt(), // 62% cyan mid
                0x4538BDF8.toInt()  // 27% cyan tip
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (g in geometries) {
            if (g == null || !g.visible) continue
            paint.alpha = (g.opacity * 255f).toInt().coerceIn(0, 255)
            path.reset()
            path.moveTo(g.startLeftX, g.startLeftY)
            path.quadTo(g.ctrlLeftX, g.ctrlLeftY, g.endLeftX, g.endLeftY)
            path.lineTo(g.endRightX, g.endRightY)
            path.quadTo(g.ctrlRightX, g.ctrlRightY, g.startRightX, g.startRightY)
            path.close()
            canvas.drawPath(path, paint)
        }
    }
}
