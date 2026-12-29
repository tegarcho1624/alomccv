package com.alo.xxmiviewer

import android.app.Activity
import android.provider.OpenableColumns
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.app.Dialog
import android.widget.SeekBar
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.math.exp
import kotlin.math.hypot

class MainActivity : Activity() {

    private val cBg = Color.parseColor("#0E1015")
    private val cPanel = Color.parseColor("#171A22")
    private val cLine = Color.parseColor("#2A2F3C")
    private val cChip = Color.parseColor("#222633")
    private val cFg = Color.parseColor("#E8EAF0")
    private val cMuted = Color.parseColor("#8D95A8")
    private val cAccent = Color.parseColor("#E2B455")
    private val cAccentFg = Color.parseColor("#1A1405")
    private val cWarn = Color.parseColor("#F0A35E")

    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: ModelRenderer
    private lateinit var root: LinearLayout
    private lateinit var panel: ScrollView
    private lateinit var emptyView: LinearLayout
    private lateinit var hud: TextView
    private lateinit var status: TextView
    private lateinit var note: TextView
    private lateinit var varsHeader: TextView
    private lateinit var varsBox: LinearLayout
    private lateinit var partsBox: LinearLayout
    private val modeButtons = ArrayList<Button>()
    private val ui = Handler(Looper.getMainLooper())

    private var archive: Archive? = null
    private val vars = HashMap<String, Double>()
    private val hidden = HashSet<String>()
    private val partRows = ArrayList<Pair<CheckBox, CpuDraw>>()
    private var loadToken = 0
    private var model: CpuModel? = null
    private val texCfg = HashMap<Int, TexCfg>()
    private var texDialog: Dialog? = null
    private val editor = Editor()
    private lateinit var selLabel: TextView
    private var stepScale = 1f
    private var pendingSave: ByteArray? = null
    private var adding = false
    private lateinit var bodyOverlay: BodyOverlay
    private var showBody = false
    private var addBase: CpuModel? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        renderer = ModelRenderer(
            runGl = { glView.queueEvent(it) },
            redraw = { glView.requestRender() },
            onStats = { n -> ui.post { hud.text = "%,d triángulos visibles".format(n) } },
            onMessage = { m -> ui.post { note.text = m } },
        )
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 24, 0)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        setupTouch()

        hud = text("", 12f, cMuted).apply { setPadding(dp(12), 0, dp(12), dp(8)) }
        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            addView(text("Abre un mod o modelo", 20f, cFg, bold = true).apply { gravity = Gravity.CENTER })
            addView(text("Mods XXMI/3DMigoto y modelos FBX, OBJ, USDZ, Blender (.blend) glTF/GLB y Minecraft Bedrock (.mcaddon, .mcpack) con sus texturas. Acepta zips dentro de zips. Todo se lee en el dispositivo.", 14f, cMuted).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(16))
            })
            addView(button("Abrir archivo", primary = true) { pickZip() })
        }
        val stage = FrameLayout(this).apply {
            addView(glView, FrameLayout.LayoutParams(-1, -1))
            addView(emptyView, FrameLayout.LayoutParams(-1, -1))
            bodyOverlay = BodyOverlay(this@MainActivity, renderer)
            renderer.onFrame = { bodyOverlay.postInvalidate() }
            addView(bodyOverlay, FrameLayout.LayoutParams(-1, -1))
            addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        }

        status = text("Sin mod cargado.", 13f, cMuted)
        note = text("", 12f, cWarn)
        varsHeader = header("Variantes")
        varsBox = column()
        partsBox = column()

        val col = column().apply { setPadding(dp(14), dp(14), dp(14), dp(14)) }
        col.addView(text("alomccv", 18f, cFg, bold = true))
        col.addView(status)
        col.addView(button("Abrir archivo") { pickZip() }.apply { lp(top = 10) })

        buildEditPanel(col)

        col.addView(varsHeader.apply { lp(top = 18) })
        col.addView(varsBox)

        val partsRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        partsRow.addView(header("Partes"), LinearLayout.LayoutParams(0, -2, 1f))
        partsRow.addView(smallButton("Todas") { setAllParts(true) })
        partsRow.addView(smallButton("Ninguna") { setAllParts(false) }.apply { lp(left = 6) })
        col.addView(partsRow.apply { lp(top = 18) })
        col.addView(partsBox)

        col.addView(header("Vista").apply { lp(top = 18) })
        val modes = listOf("Textura", "Normales", "Gris", "Partes")
        val modeRow = LinearLayout(this)
        modes.forEachIndexed { i, name ->
            val b = smallButton(name) { setMode(i) }
            modeButtons.add(b)
            modeRow.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(4) })
        }
        col.addView(modeRow.apply { lp(top = 8) })
        val camRow = LinearLayout(this)
        camRow.addView(button("Centrar cámara") { glView.queueEvent { renderer.resetCam(); glView.requestRender() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        camRow.addView(button("Girar 180°") { renderer.yaw += Math.PI.toFloat(); glView.requestRender() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
        col.addView(camRow.apply { lp(top = 8) })
        col.addView(button("Texturas…") { showTextureWindow() }.apply { lp(top = 8) })
        col.addView(note.apply { lp(top = 10) })
        setMode(0)
        setVarsVisible(false)

        panel = ScrollView(this).apply {
            setBackgroundColor(cPanel)
            addView(col, ViewGroup.LayoutParams(-1, -2))
        }

        root = LinearLayout(this).apply {
            setBackgroundColor(cBg)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(stage)
            addView(panel)
        }
        setContentView(root)
        applyOrientation()
        handleIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation()
    }

    private fun applyOrientation() {
        val m = resources.displayMetrics
        val landscape = m.widthPixels > m.heightPixels
        root.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val stage = root.getChildAt(0)
        if (landscape) {
            stage.layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            panel.layoutParams = LinearLayout.LayoutParams(dp(330), -1).apply { leftMargin = dp(8) }
        } else {
            stage.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            panel.layoutParams = LinearLayout.LayoutParams(-1, (m.heightPixels * 0.42f).toInt()).apply { topMargin = dp(8) }
        }
        root.requestLayout()
    }

    override fun onResume() { super.onResume(); glView.onResume() }
    override fun onPause() { super.onPause(); glView.onPause() }
    override fun onDestroy() { super.onDestroy(); texDialog?.dismiss(); archive?.close() }

    // ---------------------------------------------------------------- Camara tactil

    private fun setupTouch() {
        var lx = 0f; var ly = 0f
        var lDist = 0f; var lmx = 0f; var lmy = 0f
        glView.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.pointerCount == 2) {
                        lDist = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                        lmx = (e.getX(0) + e.getX(1)) / 2; lmy = (e.getY(0) + e.getY(1)) / 2
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val keep = if (e.actionIndex == 0) 1 else 0
                    lx = e.getX(keep); ly = e.getY(keep)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount == 1) {
                        renderer.rotate(e.x - lx, e.y - ly)
                        lx = e.x; ly = e.y
                    } else if (e.pointerCount >= 2) {
                        val d = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                        val mx = (e.getX(0) + e.getX(1)) / 2
                        val my = (e.getY(0) + e.getY(1)) / 2
                        if (lDist > 0f && d > 0f) renderer.zoom(lDist / d)
                        renderer.pan(mx - lmx, my - lmy, glView.height.toFloat())
                        lDist = d; lmx = mx; lmy = my
                    }
                    glView.requestRender()
                }
            }
            true
        }
        // Rueda del raton / trackpad (tabletas con teclado)
        glView.setOnGenericMotionListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
                renderer.zoom(exp(-e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 0.12f))
                glView.requestRender(); true
            } else false
        }
    }

    // ---------------------------------------------------------------- Abrir archivos

    private fun pickZip(add: Boolean = false) {
        adding = add && model != null
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "model/vnd.usdz+zip", "application/octet-stream", "application/json", "text/plain"))
        }
        startActivityForResult(i, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) data?.data?.let { loadZip(it) }
        if (requestCode == 3 && resultCode == RESULT_OK) data?.data?.let { useImage(it) }
        if (requestCode == 2 && resultCode == RESULT_OK) data?.data?.let { u ->
            try {
                contentResolver.openOutputStream(u, "wt")!!.use { it.write(pendingSave!!) }
                setStatus("Guardado.")
            } catch (e: Exception) {
                setStatus("No se pudo guardar: ${e.message}", true)
            }
            pendingSave = null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val u = i?.data
        if (i?.action == Intent.ACTION_VIEW && u != null) loadZip(u)
    }

    private fun setStatus(t: String, err: Boolean = false) {
        ui.post { status.text = t; status.setTextColor(if (err) cWarn else cMuted) }
    }

    /** Si el archivo no es un zip (p. ej. un .geo.json suelto), lo mete en uno. */
    private fun wrapLoose(f: File, uri: Uri) {
        if (f.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }) return
        var name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "modelo.geo.json"
        name = name.substringAfterLast('/')
        if (name.endsWith(".json", true)) name = "models/$name"
        val bytes = f.readBytes()
        ZipOutputStream(f.outputStream()).use { z -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() }
    }

    private fun loadZip(uri: Uri) {
        val token = ++loadToken
        val base = if (adding) model else null
        adding = false
        addBase = base
        setStatus("Copiando el zip…")
        Thread {
            try {
                val f = File(cacheDir, "mod_${System.currentTimeMillis()}.zip")
                val ins = contentResolver.openInputStream(uri) ?: throw IllegalStateException("No se pudo abrir el archivo")
                ins.use { i -> f.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
                wrapLoose(f, uri)
                cacheDir.listFiles()?.filter { (it.name.startsWith("mod_") || it.name.startsWith("nested_")) && it != f }?.takeIf { base == null }?.forEach { it.delete() }
                val ar = base?.archive ?: Archive(f, cacheDir)
                val scan = if (base == null) ar.paths.toList() else ar.add(f)
                // text != null: mod 3DMigoto/XXMI (.ini); text == null: modelo FBX, OBJ, USD, Blender o glTF
                val cands = ArrayList<Pair<String, String?>>()
                for (p in scan) {
                    if (p.endsWith(".ini", true) && !p.endsWith("desktop.ini", true)) {
                        val t = String(ar.read(p), Charsets.UTF_8)
                        if (t.contains("drawindexed", true)) cands.add(p to t)
                    }
                }
                for (p in scan) if (p.endsWith(".fbx", true) || p.endsWith(".obj", true) || p.endsWith(".usdc", true) || p.endsWith(".usd", true) || p.endsWith(".blend", true) || p.endsWith(".gltf", true) || p.endsWith(".glb", true)) cands.add(p to null)
                // modelos de Minecraft Bedrock
                for (p in scan) {
                    val l = p.lowercase()
                    if (l.endsWith(".json") && (l.contains("models/") || l.endsWith(".geo.json")) && BedrockLoader.ids(ar, p).isNotEmpty()) cands.add(p to null)
                }
                if (cands.isEmpty()) throw IllegalStateException("No encontré un .ini de XXMI, ni un .fbx, .obj, .usdz, .blend o .gltf/.glb, ni un modelo de Minecraft, dentro del archivo.")
                if (cands.size == 1) startBuild(ar, cands[0].first, cands[0].second, token)
                else ui.post {
                    val names = cands.map { it.first }.toTypedArray()
                    AlertDialog.Builder(this).setTitle("¿Qué archivo abrir?")
                        .setItems(names) { _, i -> startBuild(ar, cands[i].first, cands[i].second, token) }
                        .setOnCancelListener { setStatus("Cancelado.") }
                        .show()
                }
            } catch (e: Throwable) {
                setStatus("No se pudo leer el zip: ${e.message}", true)
            }
        }.start()
    }

    private fun startBuild(ar: Archive, path: String, text: String?, token: Int, geoId: String? = null) {
        // un .geo.json puede traer varias geometrias: se pregunta cual
        var id = geoId
        if (path.endsWith(".json", true) && id == null) {
            val ids = BedrockLoader.ids(ar, path)
            if (ids.size > 1) {
                ui.post {
                    AlertDialog.Builder(this).setTitle("¿Qué modelo?")
                        .setItems(ids.toTypedArray()) { _, i -> startBuild(ar, path, text, token, ids[i]) }
                        .setOnCancelListener { setStatus("Cancelado.") }
                        .show()
                }
                return
            }
            id = ids.firstOrNull()
        }
        val chosen = id
        Thread {
            try {
                setStatus("Leyendo geometría…")
                val cpu = if (text != null) {
                    ModelLoader.build(ar, Ini.parse(text, path)) { setStatus(it) }
                } else if (path.endsWith(".json", true)) {
                    BedrockLoader.build(ar, path, chosen ?: "") { setStatus(it) }
                } else if (path.endsWith(".obj", true)) {
                    ObjLoader.build(ar, path) { setStatus(it) }
                } else if (path.endsWith(".usdc", true) || path.endsWith(".usd", true)) {
                    UsdLoader.build(ar, path) { setStatus(it) }
                } else if (path.endsWith(".blend", true)) {
                    BlendLoader.build(ar, path) { setStatus(it) }
                } else if (path.endsWith(".gltf", true) || path.endsWith(".glb", true)) {
                    GltfLoader.build(ar, path) { setStatus(it) }
                } else {
                    FbxLoader.build(ar, path) { setStatus(it) }
                }
                ui.post { if (token == loadToken) applyModel(cpu) }
            } catch (e: Throwable) {
                setStatus(e.message ?: e.toString(), true)
            }
        }.start()
    }

    // ---------------------------------------------------------------- Modelo cargado

    private fun applyModel(loaded: CpuModel) {
        val base = addBase
        addBase = null
        val cpu = if (base != null) Mixer.merge(base, loaded) else loaded
        val old = archive
        archive = cpu.archive
        if (old != null && old !== cpu.archive) old.close()

        texDialog?.dismiss()
        model = cpu
        if (base == null) { texCfg.clear(); editor.clear() }
        renderer.offsets = emptyMap()
        renderer.selected = null
        selLabel.text = "Ninguna parte elegida"
        renderer.texCfg = HashMap(texCfg)
        vars.clear()
        vars.putAll(cpu.ini.defs)
        for ((k, vd) in cpu.ini.vars) if (!vars.containsKey(k)) vars[k] = vd.values[0].toDouble()
        if (base == null) hidden.clear()
        if (base != null) {
            // el modelo anadido toma la altura del primero, con los pies al mismo nivel
            val h = loaded.max[1] - loaded.min[1]
            val k = if (h > 0f) (base.max[1] - base.min[1]) / h else 1f
            fun mid(m: CpuModel, a: Int) = (m.min[a] + m.max[a]) / 2
            editor.fit(cpu.sections.drop(base.sections.size).flatMap { s -> s.draws.map { it.id } },
                floatArrayOf(mid(base, 0) - k * mid(loaded, 0), base.min[1] - k * loaded.min[1], mid(base, 2) - k * mid(loaded, 2), k))
        }
        renderer.offsets = editor.offsets
        renderer.vars = HashMap(vars)
        renderer.hidden = HashSet(hidden)
        note.text = ""
        glView.queueEvent { renderer.setModel(cpu) }

        buildVars(cpu)
        buildParts(cpu)
        refreshBody()
        emptyView.visibility = View.GONE
        var draws = 0
        var tris = 0
        for (s in cpu.sections) for (d in s.draws) { draws++; tris += d.count / 3 }
        setStatus("$draws partes · %,d triángulos".format(tris))
        glView.requestRender()
    }

    // ---------------------------------------------------------------- Edicion

    private fun row(vararg items: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        items.forEachIndexed { i, (label, action) ->
            addView(smallButton(label) { action() }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(4) })
        }
    }

    private fun buildEditPanel(col: LinearLayout) {
        col.addView(header("Editar").apply { lp(top = 18) })
        selLabel = text("Ninguna parte elegida", 13f, cMuted)
        col.addView(selLabel)
        col.addView(button("Elegir parte…") { pickPart() }.apply { lp(top = 6) })
        col.addView(button("Añadir otro modelo…") { pickZip(true) }.apply { lp(top = 6) })
        col.addView(button("Editar textura de la parte…") { editTexture() }.apply { lp(top = 6) })
        col.addView(button("Ver partes del cuerpo (sí/no)") { showBody = !showBody; refreshBody(); if (showBody) note.text = "C cabeza, T torso, BD/BI brazos, PD/PI piernas. ? = adivinada." }.apply { lp(top = 6) })
        col.addView(button("Cargar imagen de textura…") { pickImage() }.apply { lp(top = 6) })
        col.addView(button("Parte del cuerpo…") { pickBody() }.apply { lp(top = 6) })
        col.addView(row("Alejar" to { move(0, 0, -1) }, "↑" to { move(0, 1, 0) }, "Acercar" to { move(0, 0, 1) }).apply { lp(top = 8) })
        col.addView(row("←" to { move(-1, 0, 0) }, "↓" to { move(0, -1, 0) }, "→" to { move(1, 0, 0) }).apply { lp(top = 4) })
        col.addView(row("Achicar" to { resize(false) }, "Agrandar" to { resize(true) }).apply { lp(top = 4) })
        col.addView(row("Paso fino" to { stepScale = 0.25f; note.text = "Paso fino" }, "Normal" to { stepScale = 1f; note.text = "Paso normal" },
            "Grande" to { stepScale = 4f; note.text = "Paso grande" }).apply { lp(top = 4) })
        col.addView(row("Deshacer" to { editor.undo(); showEdits() }, "Rehacer" to { editor.redo(); showEdits() }).apply { lp(top = 8) })
        col.addView(row("Guardar Minecraft" to { save(true) }, "Guardar OBJ" to { save(false) }).apply { lp(top = 4) })
    }

    private fun pickPart() {
        val cpu = model ?: return
        val draws = cpu.sections.flatMap { it.draws }.filter { it.id !in hidden && Ini.evalConds(it.conds, vars) }
        AlertDialog.Builder(this).setTitle("¿Qué parte?")
            .setItems(draws.map { it.name }.toTypedArray()) { _, i ->
                renderer.selected = draws[i].id
                selLabel.text = "Parte: ${draws[i].name}"
                glView.requestRender()
            }.show()
    }

    private fun editTexture() {
        val cpu = model ?: return
        val id = renderer.selected ?: run { note.text = "Primero elige una parte."; return }
        val si = cpu.sections.indexOfFirst { s -> s.draws.any { it.id == id } }
        if (si < 0) return
        val path = texCfg[si]?.path ?: cpu.sections[si].fixedTex
        if (path == null) {
            note.text = "Elige primero la imagen de esta parte en Texturas…"
            return
        }
        try {
            TexEditor(this, cpu.archive.read(path), { label, action -> smallButton(label) { action() } },
                onApply = { bytes ->
                    cpu.archive.addVirtual(path, bytes)
                    glView.queueEvent { renderer.reloadTexture(path); glView.requestRender() }
                    note.text = "Textura aplicada. Usa Guardar PNG para conservarla."
                },
                onSave = { bytes -> createFile(bytes, path.substringAfterLast('/').substringBeforeLast('.') + ".png") },
            ).show()
        } catch (e: Throwable) {
            note.text = "No se pudo editar: ${e.message}"
        }
    }

    private fun createFile(bytes: ByteArray, name: String) {
        pendingSave = bytes
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, name)
        }, 2)
    }

    /** Colorea cada parte segun su zona del cuerpo y pone las iniciales en el centro de cada zona. */
    private fun refreshBody() {
        val cpu = model
        if (!showBody || cpu == null) {
            renderer.bodyColors = emptyMap()
            bodyOverlay.marks = emptyList()
            glView.requestRender()
            return
        }
        val initials = arrayOf("C", "T", "BD", "BI", "PD", "PI")
        val argb = intArrayOf(0xFFE2B455.toInt(), 0xFF4CAF50.toInt(), 0xFF5B9BEF.toInt(), 0xFFB77BE0.toInt(), 0xFFF0706A.toInt(), 0xFF4DD0C8.toInt())
        val mn = Array(6) { FloatArray(3) { Float.MAX_VALUE } }
        val mx = Array(6) { FloatArray(3) { -Float.MAX_VALUE } }
        val manual = BooleanArray(6)
        val colors = HashMap<String, FloatArray>()
        for (s in cpu.sections) for (d in s.draws) {
            if (d.id in hidden || !Ini.evalConds(d.conds, vars)) continue
            val chosen = editor.body[d.id]
            val g = Mixer.BODY.indexOf(chosen ?: s.body ?: Mixer.guess(listOf(d.name))).coerceAtLeast(0)
            if (chosen != null) manual[g] = true
            colors[d.id] = floatArrayOf(Color.red(argb[g]) / 255f, Color.green(argb[g]) / 255f, Color.blue(argb[g]) / 255f)
            val data = cpu.verts.getValue(s.vertsKey).data
            val o = editor.offsets[d.id]
            for (t in d.start until d.start + d.count) for (a in 0 until 3) {
                val p = data[s.indices[t] * 8 + a]
                val value = if (o == null) p else p * o[3] + o[a]
                mn[g][a] = minOf(mn[g][a], value); mx[g][a] = maxOf(mx[g][a], value)
            }
        }
        renderer.bodyColors = colors
        bodyOverlay.marks = (0 until 6).filter { mx[it][0] >= mn[it][0] }.map { g ->
            BodyOverlay.Mark(initials[g] + if (manual[g]) "" else "?", argb[g],
                (mn[g][0] + mx[g][0]) / 2, (mn[g][1] + mx[g][1]) / 2, (mn[g][2] + mx[g][2]) / 2)
        }
        glView.requestRender()
    }

    private fun pickImage() {
        if (renderer.selected == null) { note.text = "Primero elige la parte que usará la imagen."; return }
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }, 3)
    }

    /** La imagen elegida se aplica a la parte y a las que compartian su textura. */
    private fun useImage(uri: Uri) {
        val cpu = model ?: return
        val id = renderer.selected ?: return
        val si = cpu.sections.indexOfFirst { s -> s.draws.any { it.id == id } }
        if (si < 0) return
        try {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val path = "importadas/${System.currentTimeMillis()}.png"
            cpu.archive.addVirtual(path, bytes)
            val old = cpu.sections[si].fixedTex
            val src = cpu.sections[si].bedrock
            cpu.sections.forEachIndexed { i, s ->
                if (i == si || (s.fixedTex == old && s.bedrock == src)) {
                    val c = texCfg[i]
                    texCfg[i] = TexCfg(path, false, c?.bright ?: 1f, c?.flipV ?: false, c?.cut, c?.cull)
                }
            }
            renderer.texCfg = HashMap(texCfg)
            glView.requestRender()
        } catch (e: Exception) {
            note.text = "No se pudo cargar la imagen: ${e.message}"
        }
    }

    private fun pickBody() {
        val id = renderer.selected ?: run { note.text = "Primero elige una parte."; return }
        AlertDialog.Builder(this).setTitle("¿Qué parte del cuerpo es?")
            .setItems(Mixer.BODY_NAMES) { _, i ->
                editor.body[id] = Mixer.BODY[i]
                note.text = "Asignada a: ${Mixer.BODY_NAMES[i]}"
                refreshBody()
            }.show()
    }

    /** [x] derecha, [y] arriba, [z] hacia la camara; se ajusta al eje mas cercano de la vista. */
    private fun move(x: Int, y: Int, z: Int) {
        val cpu = model ?: return
        val id = renderer.selected ?: run { note.text = "Primero elige una parte."; return }
        val c = kotlin.math.cos(renderer.yaw); val s = kotlin.math.sin(renderer.yaw)
        val front = kotlin.math.abs(c) >= kotlin.math.abs(s)
        val sc = if (c >= 0) 1f else -1f
        val ss = if (s >= 0) 1f else -1f
        val step = (if (cpu.bedrock != null) 1f else renderer.radius / 100f) * stepScale
        val dx = if (front) x * sc else z * ss
        val dz = if (front) z * sc else -x * ss
        editor.move(id, dx * step, y * step, dz * step)
        showEdits()
    }

    private fun resize(grow: Boolean) {
        val cpu = model ?: return
        val id = renderer.selected ?: run { note.text = "Primero elige una parte."; return }
        val s = cpu.sections.firstOrNull { sec -> sec.draws.any { it.id == id } } ?: return
        val d = s.draws.first { it.id == id }
        val data = cpu.verts.getValue(s.vertsKey).data
        val mn = FloatArray(3) { Float.MAX_VALUE }
        val mx = FloatArray(3) { -Float.MAX_VALUE }
        for (t in d.start until d.start + d.count) for (a in 0 until 3) {
            val value = data[s.indices[t] * 8 + a]
            mn[a] = minOf(mn[a], value); mx[a] = maxOf(mx[a], value)
        }
        val f = 1f + 0.05f * stepScale
        editor.resize(id, if (grow) f else 1f / f, FloatArray(3) { (mn[it] + mx[it]) / 2 })
        showEdits()
    }

    private fun showEdits() {
        renderer.offsets = editor.offsets
        refreshBody()
    }

    private fun save(minecraft: Boolean) {
        val cpu = model ?: return
        if (minecraft && cpu.bedrock == null && cpu.sections.none { it.bedrock != null }) {
            note.text = "Guardar Minecraft solo sirve para modelos Bedrock; la conversión llega en una fase posterior."
            return
        }
        val hid = HashSet(hidden)
        val v = HashMap(vars)
        val cfgs = HashMap(texCfg)
        val mixed = minecraft && (editor.body.isNotEmpty() || cpu.sections.any { it.bedrock != null && it.bedrock != cpu.bedrock })
        Thread {
            try {
                val bytes = if (mixed) Mixer.export(cpu, editor, hid, cfgs) else if (minecraft) editor.geoJson(cpu) else editor.obj(cpu, hid, v)
                ui.post {
                    createFile(bytes, if (mixed) "alomccv_modelo.zip" else if (minecraft) "modelo.geo.json" else "modelo.obj")
                }
            } catch (e: Throwable) {
                setStatus("No se pudo guardar: ${e.message}", true)
            }
        }.start()
    }

    private fun setVarsVisible(v: Boolean) {
        val vis = if (v) View.VISIBLE else View.GONE
        varsHeader.visibility = vis; varsBox.visibility = vis
    }

    private fun buildVars(cpu: CpuModel) {
        varsBox.removeAllViews()
        setVarsVisible(cpu.ini.vars.isNotEmpty())
        for ((k, vd) in cpu.ini.vars) {
            val title = LinearLayout(this)
            title.addView(text(vd.label, 14f, cFg, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            if (vd.key.isNotEmpty()) title.addView(text(vd.key, 12f, cMuted))
            varsBox.addView(title.apply { lp(top = 10) })
            val row = LinearLayout(this)
            val buttons = ArrayList<Pair<Int, Button>>()
            val distinct = vd.values.distinct()
            for ((n, value) in distinct.withIndex()) {
                val b = smallButton(value.toString()) { }
                buttons.add(value to b)
                b.setOnClickListener {
                    vars[k] = value.toDouble()
                    renderer.vars = HashMap(vars)
                    for ((v2, b2) in buttons) styleButton(b2, v2.toDouble() == vars[k], small = true)
                    refreshParts()
                    glView.requestRender()
                }
                row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (n > 0) leftMargin = dp(4) })
            }
            for ((v2, b2) in buttons) styleButton(b2, v2.toDouble() == vars[k], small = true)
            varsBox.addView(row.apply { lp(top = 4) })
        }
    }

    private fun buildParts(cpu: CpuModel) {
        partsBox.removeAllViews()
        partRows.clear()
        for (s in cpu.sections) for (d in s.draws) {
            val cb = CheckBox(this).apply {
                text = "${d.name}   ·   %,d".format(d.count / 3)
                setTextColor(cFg)
                textSize = 14f
                isChecked = true
                buttonTintList = ColorStateList.valueOf(cAccent)
                isChecked = d.id !in hidden
                setOnCheckedChangeListener { _, on ->
                    if (on) hidden.remove(d.id) else hidden.add(d.id)
                    renderer.hidden = HashSet(hidden)
                    refreshBody()
                }
            }
            partsBox.addView(cb)
            partRows.add(cb to d)
        }
        refreshParts()
    }

    private fun refreshParts() {
        for ((cb, d) in partRows) cb.alpha = if (Ini.evalConds(d.conds, vars)) 1f else 0.45f
    }

    private fun setAllParts(on: Boolean) {
        for ((cb, _) in partRows) cb.isChecked = on
    }

    private fun setMode(m: Int) {
        renderer.mode = m
        modeButtons.forEachIndexed { i, b -> styleButton(b, i == m, small = true) }
        if (::glView.isInitialized) glView.requestRender()
    }


    // ---------------------------------------------------------------- Ventana de texturas

    private fun applyTexCfg() {
        renderer.texCfg = HashMap(texCfg)
        glView.requestRender()
    }

    private fun shortName(p: String): String = p.substringAfterLast('/')

    /** Ventana flotante (no tapa el modelo ni bloquea el gesto de camara) para cambiar la textura de cada seccion. */
    private fun showTextureWindow() {
        val cpu = model
        val ar = archive
        if (cpu == null || ar == null) { note.text = "Abre un modelo primero."; return }
        texDialog?.dismiss()
        val imgs = ar.images()

        val col = column().apply { setPadding(dp(14), dp(12), dp(14), dp(14)) }
        val sc = ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(-1, -2)) }
        val box = column().apply {
            background = GradientDrawable().apply { setColor(cPanel); cornerRadius = dp(14).toFloat(); setStroke(dp(1), cLine) }
            val head = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(10), 0) }
            head.addView(text("Texturas", 17f, cFg, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(head)
            addView(sc, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val dlg = Dialog(this)
        run {
            val h = (box.getChildAt(0) as LinearLayout)
            h.addView(smallButton("Restablecer todo") { texCfg.clear(); applyTexCfg(); dlg.dismiss(); showTextureWindow() })
            h.addView(smallButton("Cerrar") { dlg.dismiss() }.apply { lp(left = 6) })
        }

        // --- misma imagen para todas las secciones
        if (imgs.isNotEmpty()) {
            col.addView(text("Usar una misma imagen en todas las partes", 12f, cMuted))
            val allBtn = smallButton("Elegir imagen…") {
                val names = imgs.map { shortName(it) }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Imagen para todas las partes")
                    .setItems(names) { _, i ->
                        for (si in cpu.sections.indices) texCfg[si] = (texCfg[si] ?: TexCfg()).let { TexCfg(imgs[i], false, it.bright, it.flipV, it.cut, it.cull) }
                        applyTexCfg(); dlg.dismiss(); showTextureWindow()
                    }.show()
            }
            col.addView(allBtn.apply { lp(top = 4) })
        }

        for ((si, s) in cpu.sections.withIndex()) {
            val cur = texCfg[si] ?: TexCfg()
            fun set(n: TexCfg) { texCfg[si] = n; applyTexCfg() }
            col.addView(text(s.name, 14f, cFg, bold = true).apply { lp(top = 16) })
            val label = when {
                cur.none -> "Sin textura"
                cur.path != null -> shortName(cur.path)
                s.fixedTex != null -> shortName(s.fixedTex) + "  (original)"
                else -> "Automática (según el modelo)"
            }
            val pick = smallButton(label) {
                val cur = texCfg[si] ?: TexCfg()
                val opts = ArrayList<String>(); val acts = ArrayList<() -> Unit>()
                opts.add("Original"); acts.add { set(TexCfg(null, false, cur.bright, cur.flipV, cur.cut, cur.cull)) }
                opts.add("Sin textura (gris)"); acts.add { set(TexCfg(null, true, cur.bright, cur.flipV, cur.cut, cur.cull)) }
                for (p in imgs) { opts.add(shortName(p)); acts.add { set(TexCfg(p, false, cur.bright, cur.flipV, cur.cut, cur.cull)) } }
                AlertDialog.Builder(this).setTitle(s.name)
                    .setItems(opts.toTypedArray()) { _, i -> acts[i](); dlg.dismiss(); showTextureWindow() }.show()
            }
            col.addView(pick.apply { lp(top = 4) })

            val br = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            br.addView(text("Brillo", 12f, cMuted))
            val sb = SeekBar(this).apply {
                max = 200; progress = (cur.bright * 100).toInt()
                progressTintList = ColorStateList.valueOf(cAccent); thumbTintList = ColorStateList.valueOf(cAccent)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, p: Int, user: Boolean) {
                        if (!user) return
                        val c = texCfg[si] ?: TexCfg()
                        set(TexCfg(c.path, c.none, p / 100f, c.flipV, c.cut, c.cull))
                    }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) {}
                })
            }
            br.addView(sb, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            col.addView(br.apply { lp(top = 4) })

            fun check(t: String, on: Boolean, f: (TexCfg, Boolean) -> TexCfg) = CheckBox(this).apply {
                text = t; setTextColor(cFg); textSize = 13f; isChecked = on
                buttonTintList = ColorStateList.valueOf(cAccent)
                setOnCheckedChangeListener { _, v -> set(f(texCfg[si] ?: TexCfg(), v)) }
            }
            col.addView(check("Invertir vertical (si la textura sale de cabeza)", cur.flipV) { c, v -> TexCfg(c.path, c.none, c.bright, v, c.cut, c.cull) })
            col.addView(check("Recortar transparencias", cur.cut ?: s.alphaCut) { c, v -> TexCfg(c.path, c.none, c.bright, c.flipV, v, c.cull) })
            col.addView(check("Ocultar caras traseras", cur.cull ?: s.cull) { c, v -> TexCfg(c.path, c.none, c.bright, c.flipV, c.cut, v) })
        }

        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dlg.setContentView(box)
        dlg.setCanceledOnTouchOutside(false)
        dlg.window?.let { w ->
            w.setBackgroundDrawable(GradientDrawable().apply { setColor(Color.TRANSPARENT) })
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            val m = resources.displayMetrics
            val landscape = m.widthPixels > m.heightPixels
            w.setLayout(if (landscape) dp(340) else (m.widthPixels * 0.94f).toInt(), (m.heightPixels * (if (landscape) 0.9f else 0.55f)).toInt())
            w.setGravity(if (landscape) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        }
        texDialog = dlg
        dlg.show()
    }

    // ---------------------------------------------------------------- Helpers de vistas

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun header(t: String) = text(t.uppercase(), 11f, cMuted, bold = true).apply { letterSpacing = 0.1f }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun styleButton(b: Button, selected: Boolean, small: Boolean = false, primary: Boolean = false) {
        val fill = when {
            primary -> cAccent
            selected -> cAccent
            else -> cChip
        }
        b.background = GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(8).toFloat(); setStroke(dp(1), if (selected || primary) fill else cLine)
        }
        b.setTextColor(if (primary || selected) cAccentFg else cFg)
        b.isAllCaps = false
        b.stateListAnimator = null
        b.minHeight = 0; b.minimumHeight = 0; b.minWidth = 0; b.minimumWidth = 0
        b.textSize = if (small) 12.5f else 14f
        val v = if (small) dp(8) else dp(12)
        b.setPadding(dp(12), v, dp(12), v)
    }

    private fun button(t: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        text = t
        styleButton(this, false, primary = primary)
        setOnClickListener { onClick() }
    }

    private fun smallButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        styleButton(this, false, small = true)
        setOnClickListener { onClick() }
    }

    /** Margenes rapidos (dp) para una vista dentro de un LinearLayout padre. */
    private fun View.lp(top: Int = 0, left: Int = 0) {
        val p = layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(-2, -2)
        p.topMargin = dp(top); p.leftMargin = dp(left)
        layoutParams = p
    }
}
