package com.alo.xxmiviewer

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** Movimientos de partes (por id de parte), con deshacer/rehacer y exportacion. */
class Editor {
    var offsets: Map<String, FloatArray> = emptyMap()   // se reemplaza completo, nunca se modifica en sitio
        private set
    private val undo = ArrayList<Map<String, FloatArray>>()
    private val redo = ArrayList<Map<String, FloatArray>>()

    val body = HashMap<String, String>()   // parte del cuerpo elegida por id de parte

    fun clear() { offsets = emptyMap(); undo.clear(); redo.clear(); body.clear() }

    fun move(id: String, dx: Float, dy: Float, dz: Float) {
        undo.add(offsets); redo.clear()
        val o = offsets[id] ?: FloatArray(3)
        offsets = offsets + (id to floatArrayOf(o[0] + dx, o[1] + dy, o[2] + dz))
    }

    fun undo() { if (undo.isNotEmpty()) { redo.add(offsets); offsets = undo.removeAt(undo.lastIndex) } }
    fun redo() { if (redo.isNotEmpty()) { undo.add(offsets); offsets = redo.removeAt(redo.lastIndex) } }

    /** El .geo.json original con los cubos y mallas movidos. Los pivotes de hueso no cambian. */
    fun geoJson(m: CpuModel): ByteArray {
        val (path, geoId) = m.bedrock ?: throw IllegalStateException("No es un modelo de Minecraft.")
        val root = JSONObject(String(m.archive.read(path), Charsets.UTF_8).removePrefix("\uFEFF"))
        val geos = root.getJSONArray("minecraft:geometry")
        val geo = (0 until geos.length()).map { geos.getJSONObject(it) }
            .first { it.getJSONObject("description").optString("identifier") == geoId }
        val bones = geo.getJSONArray("bones")
        val all = (0 until bones.length()).map { bones.getJSONObject(it) }
        val byName = all.associateBy { it.optString("name").lowercase() }
        for (s in m.sections) for (d in s.draws) {
            val o = offsets[d.id] ?: continue
            val bone = byName[d.name.lowercase()] ?: continue
            shiftBone(bone, generateSequence(bone) { byName[it.optString("parent").lowercase()] }.take(64).toList(), o)
        }
        return root.toString(2).toByteArray()
    }

    /** Mueve cubos y mallas de [bone]; el desplazamiento se pasa al espacio del hueso deshaciendo los giros de [chain]. */
    fun shiftBone(bone: JSONObject, chain: List<JSONObject>, o: FloatArray) {
        val v = floatArrayOf(o[0], o[1], -o[2])
        for (b in chain.asReversed()) b.optJSONArray("rotation")?.let { unrotate(v, it) }
        fun shift(a: JSONArray?) {
            if (a != null) for (k in 0 until 3) a.put(k, Math.round((a.getDouble(k) + v[k]) * 10000.0) / 10000.0)
        }
        bone.optJSONArray("cubes")?.let { c ->
            for (i in 0 until c.length()) c.getJSONObject(i).let { shift(it.optJSONArray("origin")); shift(it.optJSONArray("pivot")) }
        }
        bone.optJSONObject("poly_mesh")?.optJSONArray("positions")?.let { p ->
            for (i in 0 until p.length()) shift(p.getJSONArray(i))
        }
    }

    private fun unrotate(v: FloatArray, r: JSONArray) {
        val a = floatArrayOf(-r.optDouble(0).toFloat(), r.optDouble(1).toFloat(), -r.optDouble(2).toFloat())
        for (axis in intArrayOf(2, 1, 0)) {
            val t = -Math.toRadians(a[axis].toDouble())
            val c = cos(t).toFloat(); val s = sin(t).toFloat()
            val i = (axis + 1) % 3; val j = (axis + 2) % 3
            val x = v[i]; val y = v[j]
            v[i] = c * x - s * y; v[j] = s * x + c * y
        }
    }

    /** OBJ (forma y UV, sin imagenes) de las partes visibles. */
    fun obj(m: CpuModel, hidden: Set<String>, vars: Map<String, Double>): ByteArray {
        val out = StringBuilder()
        var base = 1
        for (s in m.sections) {
            val data = m.verts.getValue(s.vertsKey).data
            for (d in s.draws) {
                if (d.id in hidden || !Ini.evalConds(d.conds, vars)) continue
                val o = offsets[d.id] ?: FloatArray(3)
                val map = LinkedHashMap<Int, Int>()
                val faces = StringBuilder()
                for (t in d.start until d.start + d.count - 2 step 3) {
                    faces.append('f')
                    for (k in 0 until 3) {
                        val n = map.getOrPut(s.indices[t + k]) { base + map.size }
                        faces.append(' ').append(n).append('/').append(n).append('/').append(n)
                    }
                    faces.append('\n')
                }
                out.append("o ").append(d.name.replace(' ', '_')).append('\n')
                for (vi in map.keys) {
                    val p = vi * 8
                    out.append(String.format(Locale.US, "v %f %f %f\nvt %f %f\nvn %f %f %f\n",
                        data[p] + o[0], data[p + 1] + o[1], data[p + 2] + o[2],
                        data[p + 6], 1f - data[p + 7], data[p + 3], data[p + 4], data[p + 5]))
                }
                out.append(faces)
                base += map.size
            }
        }
        return out.toString().toByteArray()
    }
}
