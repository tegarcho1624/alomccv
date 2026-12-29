package com.alo.xxmiviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.Matrix
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/** Iniciales de las partes del cuerpo dibujadas encima del modelo (no recibe toques). */
class BodyOverlay(context: Context, private val renderer: ModelRenderer) : View(context) {
    class Mark(val label: String, val color: Int, val x: Float, val y: Float, val z: Float)

    var marks: List<Mark> = emptyList()
        set(value) { field = value; invalidate() }

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 14 * resources.displayMetrics.density
        color = Color.parseColor("#1A1405")
    }

    override fun onDraw(c: Canvas) {
        if (marks.isEmpty() || height == 0) return
        // la misma camara que usa ModelRenderer
        val r = renderer
        val proj = FloatArray(16)
        val view = FloatArray(16)
        val mvp = FloatArray(16)
        Matrix.perspectiveM(proj, 0, 35f, width.toFloat() / height, r.dist * 0.02f, r.dist * 20f)
        Matrix.setLookAtM(view, 0,
            r.tx + r.dist * cos(r.pitch) * sin(r.yaw), r.ty + r.dist * sin(r.pitch), r.tz + r.dist * cos(r.pitch) * cos(r.yaw),
            r.tx, r.ty, r.tz, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
        val out = FloatArray(4)
        val rad = 15 * resources.displayMetrics.density
        for (m in marks) {
            Matrix.multiplyMV(out, 0, mvp, 0, floatArrayOf(m.x, m.y, m.z, 1f), 0)
            if (out[3] <= 0f) continue
            val x = (out[0] / out[3] + 1f) / 2f * width
            val y = (1f - out[1] / out[3]) / 2f * height
            dot.color = m.color
            c.drawCircle(x, y, rad, dot)
            c.drawText(m.label, x, y + txt.textSize * 0.36f, txt)
        }
    }
}
