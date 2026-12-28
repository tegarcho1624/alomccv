package com.alo.xxmiviewer

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.io.ByteArrayOutputStream

/** Editor de texturas pixel a pixel: un dedo pinta, dos dedos mueven y amplian. */
class TexEditor(
    private val activity: Activity,
    bytes: ByteArray,
    private val button: (String, () -> Unit) -> Button,
    private val onApply: (ByteArray) -> Unit,
    private val onSave: (ByteArray) -> Unit,
) {
    private val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
        ?.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, true) }
        ?: throw IllegalStateException("Solo se pueden editar texturas PNG o JPG.")
    private val undo = ArrayList<IntArray>()
    private val redo = ArrayList<IntArray>()
    private val maxUndo = (64_000_000 / (bmp.width * bmp.height * 4)).coerceIn(3, 30)
    private var color = Color.BLACK
    private var tool = 0   // 0 pincel, 1 borrar, 2 gotero, 3 rellenar
    private var size = 1
    private var changed = false
    private lateinit var canvasView: PaintView
    private lateinit var colorButton: Button
    private lateinit var toolButtons: List<Button>

    private fun pixels() = IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
    private fun put(p: IntArray) = bmp.setPixels(p, 0, bmp.width, 0, 0, bmp.width, bmp.height)

    private fun remember() {
        undo.add(pixels()); redo.clear(); changed = true
        if (undo.size > maxUndo) undo.removeAt(0)
    }

    private fun step(from: ArrayList<IntArray>, to: ArrayList<IntArray>) {
        if (from.isEmpty()) return
        to.add(pixels()); put(from.removeAt(from.lastIndex)); changed = true
        canvasView.invalidate()
    }

    private fun png(): ByteArray = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun setColor(c: Int) {
        color = c
        colorButton.text = "#%06X".format(c and 0xFFFFFF)
        colorButton.setTextColor(c or (0xFF shl 24))
    }

    private fun setTool(t: Int) {
        tool = t
        toolButtons.forEachIndexed { i, b -> b.alpha = if (i == t) 1f else 0.5f }
    }

    private fun bar(items: List<View>) = HorizontalScrollView(activity).apply {
        addView(LinearLayout(activity).apply { items.forEach { addView(it) } })
    }

    init { bmp.setHasAlpha(true) }   // para que Borrar deje transparencia

    fun show() {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        canvasView = PaintView()
        toolButtons = listOf("Pincel", "Borrar", "Gotero", "Rellenar").mapIndexed { i, n -> button(n) { setTool(i) } }
        colorButton = button("Color") { askColor() }
        var sizeButton: Button? = null
        sizeButton = button("Tamaño 1") {
            size = if (size >= 8) 1 else size * 2
            sizeButton?.text = "Tamaño $size"
        }
        val colors = listOf("000000", "FFFFFF", "D93A3A", "E2B455", "4CAF50", "3A7BD9", "8E4FC0", "F2C29B", "7A4A2A", "F08FB0")
        val swatches = colors.map { hex ->
            val c = Color.parseColor("#$hex")
            button("■") { setColor(c) }.apply { setTextColor(c) }
        }
        val actions = listOf(
            button("Deshacer") { step(undo, redo) },
            button("Rehacer") { step(redo, undo) },
            button("Aplicar al modelo") { onApply(png()); changed = false },
            button("Guardar PNG") { onSave(png()) },
            button("Cerrar") { close(dialog) },
        )
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E1015"))
            addView(bar(actions))
            addView(canvasView, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar(swatches))
            addView(bar(toolButtons + colorButton + sizeButton!!))
        }
        setColor(color)
        setTool(0)
        dialog.setContentView(box)
        dialog.setOnKeyListener { _, key, e ->
            if (key == android.view.KeyEvent.KEYCODE_BACK) {
                if (e.action == android.view.KeyEvent.ACTION_UP) close(dialog)
                true
            } else false
        }
        dialog.show()
    }

    private fun close(dialog: Dialog) {
        if (!changed) { dialog.dismiss(); return }
        AlertDialog.Builder(activity).setTitle("Hay cambios sin aplicar")
            .setPositiveButton("Descartar") { _, _ -> dialog.dismiss() }
            .setNegativeButton("Seguir editando", null).show()
    }

    private fun askColor() {
        val input = EditText(activity).apply { setText("%06X".format(color and 0xFFFFFF)) }
        AlertDialog.Builder(activity).setTitle("Color (hexadecimal)").setView(input)
            .setPositiveButton("Usar") { _, _ ->
                input.text.toString().trim().removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)
                    ?.let { setColor(it.toInt() or (0xFF shl 24)) }
            }.show()
    }

    private fun paint(x: Int, y: Int) {
        if (x !in 0 until bmp.width || y !in 0 until bmp.height) return
        when (tool) {
            2 -> { setColor(bmp.getPixel(x, y) or (0xFF shl 24)); setTool(0) }
            3 -> fill(x, y)
            else -> {
                val c = if (tool == 1) 0 else color
                for (j in y - size / 2 until y - size / 2 + size) for (i in x - size / 2 until x - size / 2 + size)
                    if (i in 0 until bmp.width && j in 0 until bmp.height) bmp.setPixel(i, j, c)
            }
        }
    }

    private fun fill(x: Int, y: Int) {
        val p = pixels()
        val w = bmp.width
        val old = p[y * w + x]
        if (old == color) return
        val stack = ArrayList<Int>()
        stack.add(y * w + x)
        while (stack.isNotEmpty()) {
            val i = stack.removeAt(stack.lastIndex)
            if (p[i] != old) continue
            p[i] = color
            if (i % w > 0) stack.add(i - 1)
            if (i % w < w - 1) stack.add(i + 1)
            if (i >= w) stack.add(i - w)
            if (i + w < p.size) stack.add(i + w)
        }
        put(p)
    }

    private inner class PaintView : View(activity) {
        private val m = Matrix()
        private val inverse = Matrix()
        private val nearest = Paint().apply { isFilterBitmap = false }
        private val back = Paint().apply { color = Color.parseColor("#2A2F3C") }
        private var fitted = false
        private var painting = false
        private var lastX = 0f
        private var lastY = 0f
        private var lastDist = 0f

        override fun onDraw(c: Canvas) {
            if (!fitted) {
                val s = minOf(width / bmp.width.toFloat(), height / bmp.height.toFloat())
                m.setScale(s, s)
                m.postTranslate((width - bmp.width * s) / 2, (height - bmp.height * s) / 2)
                fitted = true
            }
            c.save()
            c.concat(m)
            c.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), back)
            c.drawBitmap(bmp, 0f, 0f, nearest)
            c.restore()
        }

        private fun at(x: Float, y: Float) {
            val pt = floatArrayOf(x, y)
            m.invert(inverse)
            inverse.mapPoints(pt)
            paint(kotlin.math.floor(pt[0]).toInt(), kotlin.math.floor(pt[1]).toInt())
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.pointerCount >= 2) {
                // si el primer dedo alcanzo a pintar, se deshace ese toque
                if (painting) { painting = false; if (undo.isNotEmpty()) put(undo.removeAt(undo.lastIndex)) }
                val cx = (e.getX(0) + e.getX(1)) / 2
                val cy = (e.getY(0) + e.getY(1)) / 2
                val d = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                if (e.actionMasked == MotionEvent.ACTION_MOVE && lastDist > 0f) {
                    m.postTranslate(cx - lastX, cy - lastY)
                    m.postScale(d / lastDist, d / lastDist, cx, cy)
                }
                lastX = cx; lastY = cy
                lastDist = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) 0f else d
            } else when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastDist = 0f
                    painting = tool != 2
                    if (painting) remember()
                    at(e.x, e.y)
                }
                MotionEvent.ACTION_MOVE -> if (painting && tool < 2) {
                    // interpola para que el trazo rapido no deje huecos
                    val fromX = lastX; val fromY = lastY
                    for (i in 1..16) at(fromX + (e.x - fromX) * i / 16, fromY + (e.y - fromY) * i / 16)
                }
                MotionEvent.ACTION_UP -> painting = false
            }
            if (e.pointerCount == 1) { lastX = e.x; lastY = e.y }
            invalidate()
            return true
        }
    }
}
