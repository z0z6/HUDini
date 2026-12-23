package pl.terrahud.map

/**
 * Minimalny dekoder kafli wektorowych Mapbox Vector Tile 2.1 (protobuf).
 * Czysty Kotlin, bez zależności – testowalny na JVM.
 */
class MvtLayer(val name: String, val extent: Int, val features: List<MvtFeature>)

class MvtFeature(
    /** 1 = punkty, 2 = linie, 3 = wielokąty. */
    val type: Int,
    val tags: Map<String, Any>,
    /** Części geometrii (pierścienie / linie / punkty) jako [x0, y0, x1, y1, …] w układzie kafla. */
    val parts: List<IntArray>
) {
    fun str(k: String): String = (tags[k] as? String) ?: tags[k]?.toString() ?: ""
    fun num(k: String): Double = when (val v = tags[k]) {
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }
}

object Mvt {
    private class Reader(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (true) {
                if (p >= end || s > 63) throw IllegalArgumentException("Uszkodzony kafel")
                val x = b[p++].toInt()
                r = r or ((x and 0x7f).toLong() shl s)
                if (x and 0x80 == 0) return r
                s += 7
            }
        }
        fun sub(): Reader {
            val n = varint()
            if (n < 0 || n > end - p) throw IllegalArgumentException("Uszkodzony kafel")
            val r = Reader(b, p, p + n.toInt())
            p += n.toInt()
            return r
        }
        fun string(): String { val s = sub(); return String(b, s.p, s.end - s.p, Charsets.UTF_8) }
        fun fixed(n: Int): Long {
            if (n > end - p) throw IllegalArgumentException("Uszkodzony kafel")
            var r = 0L
            for (i in 0 until n) r = r or ((b[p + i].toLong() and 0xff) shl (8 * i))
            p += n
            return r
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> fixed(8)
                2 -> sub()
                5 -> fixed(4)
                else -> throw IllegalArgumentException("Uszkodzony kafel")
            }
        }
    }

    private fun zigzag(v: Long): Long = (v ushr 1) xor -(v and 1)

    /** @param wanted nazwy potrzebnych warstw (pozostałe są pomijane bez dekodowania) */
    fun decode(bytes: ByteArray, wanted: Set<String>? = null): Map<String, MvtLayer> {
        val out = LinkedHashMap<String, MvtLayer>()
        val r = Reader(bytes, 0, bytes.size)
        while (r.more()) {
            val t = r.varint().toInt()
            if (t ushr 3 == 3 && t and 7 == 2) {
                val l = layer(r.sub(), wanted)
                if (l != null) out[l.name] = l
            } else r.skip(t and 7)
        }
        return out
    }

    private fun layer(r: Reader, wanted: Set<String>?): MvtLayer? {
        var name = ""
        var extent = 4096
        val feats = ArrayList<Reader>()
        val keys = ArrayList<String>()
        val vals = ArrayList<Any>()
        while (r.more()) {
            val t = r.varint().toInt()
            when (t ushr 3) {
                1 -> { name = r.string(); if (wanted != null && name !in wanted) return null }
                2 -> feats.add(r.sub())
                3 -> keys.add(r.string())
                4 -> vals.add(value(r.sub()))
                5 -> extent = r.varint().toInt()
                else -> r.skip(t and 7)
            }
        }
        if (wanted != null && name !in wanted) return null
        return MvtLayer(name, extent.coerceAtLeast(1), feats.map { feature(it, keys, vals) })
    }

    private fun value(r: Reader): Any {
        var v: Any = ""
        while (r.more()) {
            val t = r.varint().toInt()
            when (t ushr 3) {
                1 -> v = r.string()
                2 -> v = Float.fromBits(r.fixed(4).toInt()).toDouble()
                3 -> v = Double.fromBits(r.fixed(8))
                4, 5 -> v = r.varint()
                6 -> v = zigzag(r.varint())
                7 -> v = r.varint() != 0L
                else -> r.skip(t and 7)
            }
        }
        return v
    }

    private fun feature(r: Reader, keys: List<String>, vals: List<Any>): MvtFeature {
        var type = 0
        val tags = HashMap<String, Any>()
        var parts: List<IntArray> = emptyList()
        while (r.more()) {
            val t = r.varint().toInt()
            when (t ushr 3) {
                2 -> {
                    val s = r.sub()
                    while (s.more()) {
                        val k = s.varint().toInt()
                        val v = s.varint().toInt()
                        if (k in keys.indices && v in vals.indices) tags[keys[k]] = vals[v]
                    }
                }
                3 -> type = r.varint().toInt()
                4 -> parts = geometry(r.sub())
                else -> r.skip(t and 7)
            }
        }
        return MvtFeature(type, tags, parts)
    }

    private fun geometry(r: Reader): List<IntArray> {
        val parts = ArrayList<IntArray>()
        var cur = IntArray(16)
        var n = 0
        var x = 0
        var y = 0
        fun flush() { if (n > 0) parts.add(cur.copyOf(n)); n = 0 }
        while (r.more()) {
            val c = r.varint().toInt()
            val cmd = c and 7
            val count = c ushr 3
            if (cmd == 7) continue // ClosePath – pierścienie domykamy przy rasteryzacji
            for (i in 0 until count) {
                if (cmd == 1) flush()
                x += zigzag(r.varint()).toInt()
                y += zigzag(r.varint()).toInt()
                if (n + 2 > cur.size) cur = cur.copyOf(cur.size * 2)
                cur[n++] = x
                cur[n++] = y
            }
        }
        flush()
        return parts
    }
}
