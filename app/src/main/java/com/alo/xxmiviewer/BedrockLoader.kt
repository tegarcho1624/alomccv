package com.alo.xxmiviewer

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Modelos de Minecraft Bedrock (.geo.json dentro de .mcaddon / .mcpack / zip).
 * Una seccion (parte) por hueso: cubos (uv de caja o por cara) y poly_mesh, en pose de reposo.
 */
object BedrockLoader {
    private fun json(ar: Archive, p: String) = JSONObject(String(ar.read(p), Charsets.UTF_8).removePrefix("\uFEFF"))

    private fun JSONArray.objs(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun vec(a: JSONArray?, def: Float = 0f) = FloatArray(3) { a?.optDouble(it, def.toDouble())?.toFloat() ?: def }

    /** Geometrias de un archivo; las del formato antiguo se presentan como las nuevas. */
    fun geometries(root: JSONObject): List<JSONObject> {
        root.optJSONArray("minecraft:geometry")?.let { return it.objs() }
        val out = ArrayList<JSONObject>()
        for (key in root.keys()) {
            if (!key.startsWith("geometry.")) continue
            val old = root.optJSONObject(key) ?: continue
            val bones = old.optJSONArray("bones") ?: continue
            val desc = JSONObject().put("identifier", key.substringBefore(':'))
                .put("texture_width", old.optInt("texturewidth", 64)).put("texture_height", old.optInt("textureheight", 64))
            out.add(JSONObject().put("description", desc).put("bones", bones))
        }
        return out
    }

    /** Identificadores de las geometrias de un archivo (lista vacia si no es un modelo Bedrock). */
    fun ids(ar: Archive, path: String): List<String> = try {
        geometries(json(ar, path)).mapNotNull { it.optJSONObject("description")?.optString("identifier") }
    } catch (_: Exception) {
        emptyList()
    }

    /** Gira [p] (coordenadas del archivo) alrededor de [piv]: primero X, luego Y, luego Z. */
    fun rotate(p: FloatArray, rot: FloatArray, piv: FloatArray) {
        var x = p[0] - piv[0]; var y = p[1] - piv[1]; var z = p[2] - piv[2]
        val ax = Math.toRadians(-rot[0].toDouble()); val ay = Math.toRadians(rot[1].toDouble()); val az = Math.toRadians(-rot[2].toDouble())
        var c = cos(ax).toFloat(); var s = sin(ax).toFloat()
        val y1 = c * y - s * z; z = s * y + c * z; y = y1
        c = cos(ay).toFloat(); s = sin(ay).toFloat()
        val x1 = c * x + s * z; z = -s * x + c * z; x = x1
        c = cos(az).toFloat(); s = sin(az).toFloat()
        val x2 = c * x - s * y; y = s * x + c * y; x = x2
        p[0] = x + piv[0]; p[1] = y + piv[1]; p[2] = z + piv[2]
    }

    /** Textura segun las entidades del paquete que usan esta geometria. */
    private fun texture(ar: Archive, root: String, id: String): String? {
        for (p in ar.paths) {
            if (!p.startsWith(root) || !p.endsWith(".json", true)) continue
            val dir = p.substring(root.length)
            if (!dir.startsWith("entity/") && !dir.startsWith("attachables/")) continue
            try {
                val j = json(ar, p)
                val d = (j.optJSONObject("minecraft:client_entity") ?: j.optJSONObject("minecraft:attachable"))
                    ?.optJSONObject("description") ?: continue
                val geo = d.optJSONObject("geometry") ?: continue
                val tex = d.optJSONObject("textures") ?: continue
                for (k in geo.keys()) {
                    if (geo.optString(k) != id) continue
                    val t = tex.optString(k).ifEmpty { tex.optString("default") }
                    val full = "$root$t.png"
                    if (ar.paths.contains(full)) return full
                }
            } catch (_: Exception) {
                // entidad con JSON danado: se ignora
            }
        }
        return ar.bestImage(id.substringAfterLast('.'))
    }

    private class Mesh {
        val data = ArrayList<Float>()
        val idx = ArrayList<Int>()
        fun vertex(p: FloatArray, n: FloatArray, u: Float, v: Float): Int {
            val i = data.size / 8
            data.add(p[0]); data.add(p[1]); data.add(-p[2])
            data.add(n[0]); data.add(n[1]); data.add(-n[2])
            data.add(u); data.add(v)
            return i
        }

        /** Agrega un triangulo con el giro que coincide con la normal de sus vertices. */
        fun triangle(a: Int, b: Int, c: Int) {
            fun d(i: Int, j: Int, k: Int) = data[j * 8 + k] - data[i * 8 + k]
            val dot = (d(a, b, 1) * d(a, c, 2) - d(a, b, 2) * d(a, c, 1)) * data[a * 8 + 3] +
                (d(a, b, 2) * d(a, c, 0) - d(a, b, 0) * d(a, c, 2)) * data[a * 8 + 4] +
                (d(a, b, 0) * d(a, c, 1) - d(a, b, 1) * d(a, c, 0)) * data[a * 8 + 5]
            idx.add(a); idx.add(if (dot >= 0) b else c); idx.add(if (dot >= 0) c else b)
        }
    }

    // Esquinas de cada cara vistas desde fuera (arriba-izq, arriba-der, abajo-der, abajo-izq).
    // Bits: 1 = x maxima, 2 = y maxima, 4 = frente (z minima del archivo)
    private val faces = linkedMapOf(
        "north" to intArrayOf(6, 7, 5, 4),
        "south" to intArrayOf(3, 2, 0, 1),
        "east" to intArrayOf(2, 6, 4, 0),
        "west" to intArrayOf(7, 3, 1, 5),
        "up" to intArrayOf(2, 3, 7, 6),
        "down" to intArrayOf(4, 5, 1, 0),
    )

    /** Rectangulo u, v, ancho, alto de una cara; null = la cara no se dibuja. */
    fun rect(cube: JSONObject, face: String, size: FloatArray, mirror: Boolean): FloatArray? {
        val per = cube.optJSONObject("uv")
        if (per != null) {
            val f = per.optJSONObject(face) ?: return null
            val uv = f.optJSONArray("uv") ?: return null
            val w = if (face == "east" || face == "west") size[2] else size[0]
            val h = if (face == "up" || face == "down") size[2] else size[1]
            val s = f.optJSONArray("uv_size")
            return floatArrayOf(uv.optDouble(0).toFloat(), uv.optDouble(1).toFloat(),
                s?.optDouble(0)?.toFloat() ?: w, s?.optDouble(1)?.toFloat() ?: h)
        }
        val uv = cube.optJSONArray("uv") ?: return null
        val u = uv.optDouble(0).toFloat(); val v = uv.optDouble(1).toFloat()
        val w = floor(size[0]); val h = floor(size[1]); val d = floor(size[2])
        val name = if (mirror && face == "east") "west" else if (mirror && face == "west") "east" else face
        val r = when (name) {
            "east" -> floatArrayOf(u, v + d, d, h)
            "north" -> floatArrayOf(u + d, v + d, w, h)
            "west" -> floatArrayOf(u + d + w, v + d, d, h)
            "south" -> floatArrayOf(u + 2 * d + w, v + d, w, h)
            "up" -> floatArrayOf(u + d, v, w, d)
            else -> floatArrayOf(u + d + w, v + d, w, -d)
        }
        if (mirror) { r[0] += r[2]; r[2] = -r[2] }
        return r
    }

    fun build(ar: Archive, path: String, id: String, progress: (String) -> Unit): CpuModel {
        progress("Leyendo modelo de Minecraft…")
        val geo = geometries(json(ar, path))
            .first { it.getJSONObject("description").optString("identifier") == id }
        val desc = geo.getJSONObject("description")
        val tw = desc.optDouble("texture_width", 64.0).toFloat()
        val th = desc.optDouble("texture_height", 64.0).toFloat()
        val bones = geo.optJSONArray("bones")?.objs() ?: emptyList()
        val byName = bones.associateBy { it.optString("name").lowercase() }
        val root = if (path.contains("models/")) path.substringBeforeLast("models/") else ""
        val tex = texture(ar, root, id)

        val verts = HashMap<String, CpuVerts>()
        val sections = ArrayList<CpuSection>()
        val mn = floatArrayOf(1e9f, 1e9f, 1e9f)
        val mx = floatArrayOf(-1e9f, -1e9f, -1e9f)

        for (bone in bones) {
            val name = bone.optString("name", "hueso")
            val chain = generateSequence(bone) { byName[it.optString("parent").lowercase()] }.take(64).toList()
            fun pose(p: FloatArray, dir: Boolean) {
                for (b in chain) {
                    val r = b.optJSONArray("rotation") ?: continue
                    rotate(p, vec(r), if (dir) FloatArray(3) else vec(b.optJSONArray("pivot")))
                }
            }
            val mesh = Mesh()

            for (cube in bone.optJSONArray("cubes")?.objs() ?: emptyList()) {
                val o = vec(cube.optJSONArray("origin"))
                val size = vec(cube.optJSONArray("size"))
                val inf = cube.optDouble("inflate", bone.optDouble("inflate", 0.0)).toFloat()
                val mirror = cube.optBoolean("mirror", bone.optBoolean("mirror", false))
                val rot = cube.optJSONArray("rotation")?.let { vec(it) }
                val piv = cube.optJSONArray("pivot")?.let { vec(it) } ?: FloatArray(3) { o[it] + size[it] / 2 }
                val corners = Array(8) { c ->
                    val p = floatArrayOf(
                        if (c and 1 != 0) o[0] + size[0] + inf else o[0] - inf,
                        if (c and 2 != 0) o[1] + size[1] + inf else o[1] - inf,
                        if (c and 4 != 0) o[2] - inf else o[2] + size[2] + inf,
                    )
                    if (rot != null) rotate(p, rot, piv)
                    pose(p, false)
                    p
                }
                for ((face, q) in faces) {
                    val r = rect(cube, face, size, mirror) ?: continue
                    val n = floatArrayOf(0f, 0f, 0f)
                    n[if (face == "east" || face == "west") 0 else if (face == "up" || face == "down") 1 else 2] =
                        if (face == "west" || face == "up" || face == "south") 1f else -1f
                    if (rot != null) rotate(n, rot, FloatArray(3))
                    pose(n, true)
                    val u0 = r[0] / tw; val v0 = r[1] / th; val u1 = (r[0] + r[2]) / tw; val v1 = (r[1] + r[3]) / th
                    val a = mesh.vertex(corners[q[0]], n, u0, v0)
                    val b = mesh.vertex(corners[q[1]], n, u1, v0)
                    val c = mesh.vertex(corners[q[2]], n, u1, v1)
                    val d = mesh.vertex(corners[q[3]], n, u0, v1)
                    mesh.idx.addAll(listOf(a, d, c, a, c, b))
                }
            }

            val pm = bone.optJSONObject("poly_mesh")
            val polys = pm?.optJSONArray("polys")
            if (pm != null && polys != null) {
                val pos = pm.getJSONArray("positions")
                val nrm = pm.getJSONArray("normals")
                val uvs = pm.getJSONArray("uvs")
                val norm = pm.optBoolean("normalized_uvs", false)
                for (i in 0 until polys.length()) {
                    val poly = polys.getJSONArray(i)
                    val ids = (0 until poly.length()).map { k ->
                        val v = poly.getJSONArray(k)
                        val p = vec(pos.getJSONArray(v.getInt(0))); pose(p, false)
                        val n = vec(nrm.getJSONArray(v.getInt(1))); pose(n, true)
                        val t = uvs.getJSONArray(v.getInt(2))
                        val u = t.getDouble(0).toFloat() / (if (norm) 1f else tw)
                        val w = t.getDouble(1).toFloat() / (if (norm) 1f else th)
                        mesh.vertex(p, n, u, 1f - w)
                    }
                    for (k in 1 until ids.size - 1) mesh.triangle(ids[0], ids[k], ids[k + 1])
                }
            }

            if (mesh.idx.isEmpty()) continue
            val data = mesh.data.toFloatArray()
            for (i in data.indices step 8) for (k in 0 until 3) {
                if (data[i + k] < mn[k]) mn[k] = data[i + k]
                if (data[i + k] > mx[k]) mx[k] = data[i + k]
            }
            val key = "be${sections.size}"
            verts[key] = CpuVerts(data, data.size / 8)
            val si = sections.size
            sections.add(
                CpuSection(name, key, mesh.idx.toIntArray(),
                    listOf(CpuDraw("$si:$name:0", name, mesh.idx.size, 0, emptyList())),
                    emptyList(), tex, alphaCut = true, pixel = true).also { it.body = Mixer.guess(chain.map { b -> b.optString("name") }) },
            )
        }
        if (sections.isEmpty()) throw IllegalStateException("Esta geometría no tiene cubos ni mallas.")
        val ini = IniModel("", emptyMap(), emptyMap(), emptyList(), LinkedHashMap())
        return CpuModel(ar, ini, verts, sections, mn, mx).also { it.bedrock = path to id }
    }
}
