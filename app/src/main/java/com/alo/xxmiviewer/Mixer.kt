package com.alo.xxmiviewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Mezcla de modelos: los junta en pantalla y exporta un modelo Bedrock con un solo atlas de textura. */
object Mixer {
    val BODY = arrayOf("head", "body", "rightArm", "leftArm", "rightLeg", "leftLeg")
    val BODY_NAMES = arrayOf("Cabeza", "Torso", "Brazo derecho", "Brazo izquierdo", "Pierna derecha", "Pierna izquierda")

    private fun tag(s: CpuSection, m: CpuModel) {
        if (s.ini == null) s.ini = m.ini
        if (s.bedrock == null) s.bedrock = m.bedrock
    }

    /** Une dos modelos que comparten el mismo Archive. Los ids del primero no cambian. */
    fun merge(base: CpuModel, add: CpuModel): CpuModel {
        val n = "a${base.sections.size}:"
        base.sections.forEach { tag(it, base) }
        val extra = add.sections.map { s ->
            CpuSection(s.name, n + s.vertsKey, s.indices, s.draws.map { CpuDraw(n + it.id, it.name, it.count, it.start, it.conds) },
                s.diff, s.fixedTex, s.cull, s.alphaCut, s.pixel).also { tag(s, add); it.ini = s.ini; it.bedrock = s.bedrock }
        }
        val verts = HashMap(base.verts)
        for ((k, v) in add.verts) verts[n + k] = v
        val vars = LinkedHashMap(add.ini.vars)
        vars.putAll(base.ini.vars)
        val ini = IniModel(base.ini.dir, base.ini.res, add.ini.defs + base.ini.defs, base.ini.sections, vars)
        return CpuModel(base.archive, ini, verts, base.sections + extra,
            FloatArray(3) { minOf(base.min[it], add.min[it]) }, FloatArray(3) { maxOf(base.max[it], add.max[it]) })
            .also { it.bedrock = base.bedrock }
    }

    /** Parte del cuerpo sugerida segun el nombre del hueso y el de sus padres. */
    private fun guess(names: List<String>): String {
        for (raw in names) {
            val l = raw.lowercase()
            val left = l.contains("left") || l.contains("izq")
            if (l.contains("head") || l.contains("cabeza") || l.contains("hair")) return "head"
            if (l.contains("arm") && !l.contains("armor") || l.contains("brazo")) return if (left) "leftArm" else "rightArm"
            if (l.contains("leg") || l.contains("pierna")) return if (left) "leftLeg" else "rightLeg"
        }
        return "body"
    }

    private fun arr(vararg v: Double) = JSONArray().apply { v.forEach { put(it) } }
    private fun bone(name: String, parent: String?, x: Double, y: Double) =
        JSONObject().put("name", name).put("pivot", arr(x, y, 0.0)).apply { if (parent != null) put("parent", parent) }

    private class Part(val geo: JSONObject, val bone: JSONObject, val chain: List<JSONObject>, val draw: CpuDraw, val tex: String?) {
        val tw = geo.getJSONObject("description").optInt("texture_width", 64)
        val th = geo.getJSONObject("description").optInt("texture_height", 64)
        val key = "$tex|$tw|$th"
    }

    /** Zip con modelo.geo.json y modelo.png a partir de las partes visibles que son de Minecraft. */
    fun export(m: CpuModel, editor: Editor, hidden: Set<String>, texCfg: Map<Int, TexCfg>): ByteArray {
        val files = HashMap<String, List<JSONObject>>()
        val parts = ArrayList<Part>()
        for ((si, s) in m.sections.withIndex()) {
            val (path, id) = s.bedrock ?: m.bedrock.takeIf { s.ini == null } ?: continue
            val geos = files.getOrPut(path) {
                val a = JSONObject(String(m.archive.read(path), Charsets.UTF_8).removePrefix("\uFEFF")).getJSONArray("minecraft:geometry")
                (0 until a.length()).map { a.getJSONObject(it) }
            }
            val geo = geos.first { it.getJSONObject("description").optString("identifier") == id }
            val bones = geo.getJSONArray("bones").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val byName = bones.associateBy { it.optString("name").lowercase() }
            for (d in s.draws) {
                if (d.id in hidden) continue
                val b = byName[d.name.lowercase()] ?: continue
                val chain = generateSequence(b) { byName[it.optString("parent").lowercase()] }.take(64).toList()
                parts.add(Part(geo, b, chain, d, texCfg[si]?.path ?: s.fixedTex))
            }
        }
        if (parts.isEmpty()) throw IllegalStateException("No hay partes de Minecraft visibles.")

        // atlas: las texturas se apilan una debajo de otra
        val offY = LinkedHashMap<String, Int>()
        var w = 1
        var h = 0
        val bitmaps = HashMap<String, Bitmap?>()
        var scale = 1
        for (p in parts) {
            if (p.key in offY) continue
            offY[p.key] = h
            h += p.th
            w = maxOf(w, p.tw)
            val bmp = p.tex?.let { val b = m.archive.read(it); BitmapFactory.decodeByteArray(b, 0, b.size) }
            bitmaps[p.key] = bmp
            if (bmp != null) scale = maxOf(scale, bmp.width / maxOf(1, p.tw))
        }
        scale = scale.coerceAtMost(maxOf(1, 4096 / maxOf(w, h)))
        val atlas = Bitmap.createBitmap(w * scale, h * scale, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(atlas)
        for (p in parts) {
            val y = offY.getValue(p.key)
            val bmp = bitmaps.remove(p.key) ?: continue
            canvas.drawBitmap(bmp, null, RectF(0f, (y * scale).toFloat(), (p.tw * scale).toFloat(), ((y + p.th) * scale).toFloat()), Paint())
        }

        val out = JSONArray()
        out.put(bone("root", null, 0.0, 0.0)).put(bone("waist", "root", 0.0, 12.0)).put(bone("body", "waist", 0.0, 24.0))
            .put(bone("head", "body", 0.0, 24.0)).put(bone("rightArm", "body", -5.0, 22.0)).put(bone("leftArm", "body", 5.0, 22.0))
            .put(bone("rightLeg", "root", -1.9, 12.0)).put(bone("leftLeg", "root", 1.9, 12.0))
        for ((n, p) in parts.withIndex()) {
            var parent = editor.body[p.draw.id] ?: guess(p.chain.map { it.optString("name") })
            // los giros de los huesos padre se conservan con huesos vacios intermedios
            for ((j, a) in p.chain.drop(1).asReversed().withIndex()) {
                val r = a.optJSONArray("rotation") ?: continue
                val name = "p${n}_w$j"
                out.put(JSONObject().put("name", name).put("parent", parent).put("rotation", r)
                    .put("pivot", a.optJSONArray("pivot") ?: arr(0.0, 0.0, 0.0)))
                parent = name
            }
            val copy = JSONObject(p.bone.toString()).put("name", "p${n}_${p.draw.name}").put("parent", parent)
            editor.offsets[p.draw.id]?.let { editor.shiftBone(copy, listOf(copy) + p.chain.drop(1), it) }
            moveUv(copy, p, offY.getValue(p.key), w, h)
            out.put(copy)
        }
        val desc = JSONObject().put("identifier", "geometry.alomccv").put("texture_width", w).put("texture_height", h)
            .put("visible_bounds_width", 4).put("visible_bounds_height", 4).put("visible_bounds_offset", arr(0.0, 1.5, 0.0))
        val json = JSONObject().put("format_version", "1.12.0")
            .put("minecraft:geometry", JSONArray().put(JSONObject().put("description", desc).put("bones", out)))

        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            z.putNextEntry(ZipEntry("modelo.geo.json")); z.write(json.toString(2).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("modelo.png")); atlas.compress(Bitmap.CompressFormat.PNG, 100, z); z.closeEntry()
        }
        return bytes.toByteArray()
    }

    private fun moveUv(bone: JSONObject, p: Part, y: Int, w: Int, h: Int) {
        fun down(uv: JSONArray?) { if (uv != null) uv.put(1, uv.getDouble(1) + y) }
        bone.optJSONArray("cubes")?.let { c ->
            for (i in 0 until c.length()) {
                val cube = c.getJSONObject(i)
                val per = cube.optJSONObject("uv")
                if (per == null) down(cube.optJSONArray("uv"))
                else for (face in per.keys()) down(per.getJSONObject(face).optJSONArray("uv"))
            }
        }
        val pm = bone.optJSONObject("poly_mesh") ?: return
        val uvs = pm.optJSONArray("uvs") ?: return
        val norm = pm.optBoolean("normalized_uvs", false)
        for (i in 0 until uvs.length()) {
            val t = uvs.getJSONArray(i)
            val u = t.getDouble(0)
            val v = t.getDouble(1)   // medido desde abajo
            if (norm) {
                t.put(0, u * p.tw / w)
                t.put(1, 1.0 - (y + (1.0 - v) * p.th) / h)
            } else t.put(1, h - (y + p.th - v))
        }
    }
}
