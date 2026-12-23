package pl.terrahud.map

import pl.terrahud.geo.Geo
import pl.terrahud.terrain.Place
import pl.terrahud.terrain.TileMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.sqrt

/** Budynek albo punkt POI leżący na mapie. */
class MapObject(
    val lat: Double, val lon: Double,
    val height: Double,
    val isBuilding: Boolean,
    var label: String,
    var name: String = "",
    var number: String = "",
    var street: String = "",
    var salience: Double = 1.2,
    /** Powierzchnia rzutu [m²]. */
    var area: Double = 500.0
)

/** Obszar (jezioro, cmentarz, kamieniołom…) albo linia (rzeka, droga, kolej). */
class MapZone(val label: String, var name: String, val salience: Double, val isWater: Boolean = false) {
    /** Powierzchnia w obrębie kafla [m²]; dla linii – odcinka 300 m. */
    var area = 0.0
}

/** Nazwa zbiornika / cieku do przypisania wodzie: łamana albo punkt. */
class WaterName(val name: String, val lat: DoubleArray, val lon: DoubleArray, val river: Boolean) {
    private val laMin = lat.min(); private val laMax = lat.max()
    private val loMin = lon.min(); private val loMax = lon.max()
    /** Szybkie odrzucenie przed liczeniem dokładnej odległości. */
    fun within(la: Double, lo: Double, m: Double): Boolean {
        val d = m / 111_320.0
        val e = d / cos(la * Geo.DEG)
        return la in laMin - d..laMax + d && lo in loMin - e..loMax + e
    }
}

/** Nazwany punkt terenowy (przełęcz, grań, dolina, zapora, schronisko, polana…). */
class Landmark(
    val label: String, val name: String, val lat: Double, val lon: Double,
    /** Zasięg [m], w którym nazwa opisuje wskazane miejsce. */
    val radius: Double, val salience: Double
)

/**
 * Kafel mapy (schemat OpenMapTiles) zrasteryzowany do siatki 256×256:
 * z14 ≈ 6 m, z12 ≈ 24 m na komórkę w Polsce. Odpowiedź „co tu leży” kosztuje O(1).
 */
class MapTile(val z: Int, val x: Int, val y: Int) {
    val cover = ByteArray(N * N)
    /** Budynki i POI są tylko w kaflach dokładnych – w ogólnych oszczędzamy pamięć. */
    private val objIdx = if (z >= 13) ShortArray(N * N) else ShortArray(0)
    private val areaIdx = ShortArray(N * N)
    private val lineIdx = ShortArray(N * N)
    private val parkIdx = ByteArray(PN * PN)
    val objects = ArrayList<MapObject>()
    val areas = ArrayList<MapZone>()
    val lines = ArrayList<MapZone>()
    val parks = ArrayList<String>()
    val waterNames = ArrayList<WaterName>()
    val places = ArrayList<Place>()
    val landmarks = ArrayList<Landmark>()

    fun objectAt(cell: Int): MapObject? = if (objIdx.isEmpty()) null else objIdx[cell].toInt().and(0xffff).let { if (it == 0) null else objects[it - 1] }
    fun areaAt(cell: Int): MapZone? = areaIdx[cell].toInt().and(0xffff).let { if (it == 0) null else areas[it - 1] }
    fun lineAt(cell: Int): MapZone? = lineIdx[cell].toInt().and(0xffff).let { if (it == 0) null else lines[it - 1] }
    fun parkAt(cell: Int): String {
        val i = parkIdx[(cell / N / PF) * PN + (cell % N) / PF].toInt().and(0xff)
        return if (i == 0) "" else parks[i - 1]
    }

    private fun lonOf(tx: Double) = (x + tx) / (1 shl z) * 360.0 - 180.0
    private fun latOf(ty: Double) = atan(sinh(PI * (1 - 2 * (y + ty) / (1 shl z)))) * Geo.RAD

    /** Rozmiar komórki [m] w środku kafla. */
    val cellM: Double = 40_075_016.7 * cos(latOf(0.5) * Geo.DEG) / (1 shl z) / N

    // ------------------------------------------------------------------ budowa

    private fun build(layers: Map<String, MvtLayer>) {
        fun each(layer: String, type: Int, f: (MvtFeature, Double) -> Unit) {
            val l = layers[layer] ?: return
            for (ft in l.features) if (ft.type == type) f(ft, l.extent.toDouble())
        }
        fun nm(f: MvtFeature) = f.str("name:pl").ifEmpty { f.str("name") }

        // 1. pokrycie terenu
        each("landcover", 3) { f, e ->
            val sub = f.str("subclass")
            val c = MapLabels.cover(f.str("class"), sub).ordinal.toByte()
            val lbl = MapLabels.coverArea(sub)
            val ai = if (lbl != null) addArea(MapZone(lbl, "", 1.4)) else 0
            fillPolygon(f.parts, e, N) { cover[it] = c; if (ai != 0) areaIdx[it] = ai.toShort() }
        }
        // 2. użytkowanie: najpierw zabudowa, potem miejsca szczególne
        for (pass in 0..1) each("landuse", 3) { f, e ->
            val (lbl, cov) = MapLabels.landuse(f.str("class"))
            if ((lbl == null) != (pass == 0)) return@each
            val ai = if (lbl != null) addArea(MapZone(lbl, "", 1.5)) else 0
            fillPolygon(f.parts, e, N) {
                if (cov != null && !(cov == Cover.BUILTUP && cover[it] == Cover.WOOD.ordinal.toByte())) cover[it] = cov.ordinal.toByte()
                if (ai != 0) areaIdx[it] = ai.toShort()
            }
        }
        each("aeroway", 3) { f, e ->
            val lbl = when (f.str("class")) {
                "aerodrome" -> "Lotnisko"; "heliport", "helipad" -> "Lądowisko"; "runway" -> "Pas startowy"; else -> null
            } ?: return@each
            val ai = addArea(MapZone(lbl, "", 1.8))
            fillPolygon(f.parts, e, N) { areaIdx[it] = ai.toShort() }
        }
        // 3. woda
        each("water", 3) { f, e ->
            if (f.str("brunnel") == "tunnel") return@each
            val cls = f.str("class")
            val ai = addArea(MapZone(MapLabels.water(cls), "", if (cls == "swimming_pool") 0.6 else 1.6, isWater = true))
            fillPolygon(f.parts, e, N) { cover[it] = Cover.WATER.ordinal.toByte(); areaIdx[it] = ai.toShort() }
        }
        for (t in 1..2) each("water_name", t) { f, e -> addWaterName(nm(f), f, e, false) }
        // 4. parki i rezerwaty (tylko nazwa)
        each("park", 3) { f, e ->
            val n = nm(f)
            if (n.isEmpty()) return@each
            var i = parks.indexOf(n) + 1
            if (i == 0) { if (parks.size >= 255) return@each; parks.add(n); i = parks.size }
            fillPolygon(f.parts, e, PN) { parkIdx[it] = i.toByte() }
        }
        // 5. linie: cieki, drogi, koleje (ważniejsze rysowane później)
        each("waterway", 2) { f, e ->
            if (f.str("brunnel") == "tunnel") return@each
            val cls = f.str("class")
            val n = nm(f)
            addWaterName(n, f, e, true)
            drawLine(f.parts, e, if (cls == "river") 8.0 else 3.0, addLine(MapZone(MapLabels.waterway(cls), n, if (cls == "river") 1.5 else 0.9, isWater = true)))
        }
        val roads = ArrayList<Triple<MvtFeature, Double, Triple<String, Double, Double>>>()
        each("transportation", 2) { f, e ->
            if (f.str("brunnel") == "tunnel") return@each
            MapLabels.transport(f.str("class"), f.str("subclass"), f.str("service"))?.let { roads.add(Triple(f, e, it)) }
        }
        roads.sortBy { it.third.third }
        for ((f, e, t) in roads) {
            val bridge = f.str("brunnel") == "bridge" && t.third >= 1.0
            drawLine(f.parts, e, t.second, addLine(MapZone(if (bridge) "Most / wiadukt · ${t.first.lowercase()}" else t.first, "", t.third)))
        }
        val streets = ArrayList<WaterName>()
        each("transportation_name", 2) { f, e ->
            val t = MapLabels.transport(f.str("class"), f.str("subclass"), "") ?: return@each
            val name = nm(f)
            val ref = f.str("ref")
            val full = listOf(ref, name).filter { it.isNotEmpty() }.joinToString(" ")
            if (full.isEmpty()) return@each
            if (name.isNotEmpty()) for (p in f.parts) if (p.size >= 2) streets.add(toGeo(name, p, e, false))
            // dopisz nazwę do narysowanej już drogi tej samej klasy, zachowując mosty
            val named = HashMap<Int, Int>()
            traceLine(f.parts, e, t.second) { c ->
                val old = lineIdx[c].toInt().and(0xffff)
                if (old != 0 && old <= lines.size) {
                    val z0 = lines[old - 1]
                    if (z0.name.isEmpty() && z0.label.lowercase().endsWith(t.first.lowercase())) {
                        val ni = named.getOrPut(old) { addLine(MapZone(z0.label, full, z0.salience).also { it.area = z0.area }) }
                        if (ni != 0) lineIdx[c] = ni.toShort()
                    }
                }
            }
        }
        // 6. budynki
        each("building", 3) { f, e ->
            if (objIdx.isEmpty() || objects.size >= 65_000 || f.parts.isEmpty()) return@each
            val c = centroid(f.parts[0])
            val h = f.num("render_height").let { if (it.isNaN() || it <= 0) 6.0 else it.coerceIn(3.0, 400.0) }
            val o = MapObject(latOf(c[1] / e), lonOf(c[0] / e), h, true, "Budynek", salience = if (h >= 25) 2.0 else 1.2)
            objects.add(o)
            val i = objects.size.toShort()
            var cells = 0
            fillPolygon(f.parts, e, N) { objIdx[it] = i; cells++ }
            if (cells == 0) cellOf(c[0], c[1], e)?.let { objIdx[it] = i }
            o.area = max(1, cells) * cellM * cellM
        }
        // 7. POI: nazwij budynek lub obszar, w którym leżą; reszta to obiekty punktowe
        each("poi", 1) { f, e ->
            val p = f.parts.firstOrNull() ?: return@each
            val n = nm(f)
            val (lbl, sal) = MapLabels.poi(f.str("class"), f.str("subclass"), n) ?: return@each
            val cell = cellOf(p[0].toDouble(), p[1].toDouble(), e) ?: return@each
            val area = areaAt(cell)
            if (area != null && area.name.isEmpty() && n.isNotEmpty() && MapLabels.poiNamesArea(lbl, area.label)) area.name = n
            val o = objectAt(cell)
            if (o != null && o.isBuilding) {
                if (sal > o.salience || o.label == "Budynek") { o.label = lbl; o.name = n; o.salience = max(o.salience, sal) }
            } else addPoint(MapObject(latOf(p[1] / e), lonOf(p[0] / e), 0.0, false, lbl, n, salience = sal), cell)
        }
        each("aerodrome_label", 1) { f, e ->
            val p = f.parts.firstOrNull() ?: return@each
            val cell = cellOf(p[0].toDouble(), p[1].toDouble(), e)
            areaAt(cell ?: return@each)?.let { if (it.label == "Lotnisko") it.name = nm(f) }
            if (nm(f).isNotEmpty()) landmarks.add(Landmark("Lotnisko", nm(f), latOf(p[1] / e), lonOf(p[0] / e), 400.0, 1.5))
        }
        // 8. numery domów + najbliższa ulica
        each("housenumber", 1) { f, e ->
            val p = f.parts.firstOrNull() ?: return@each
            val o = objectAt(cellOf(p[0].toDouble(), p[1].toDouble(), e) ?: return@each) ?: return@each
            if (o.isBuilding && o.number.isEmpty()) {
                o.number = f.str("housenumber").substringBefore(';')
                var best = 80.0
                for (s in streets) if (s.within(o.lat, o.lon, best)) { val d = s.distance(o.lat, o.lon); if (d < best) { best = d; o.street = s.name } }
            }
        }
        for (c in areaIdx) { val i = c.toInt().and(0xffff); if (i != 0) areas[i - 1].area += cellM * cellM }
        // 9. miejscowości i nazwane formy terenu
        each("place", 1) { f, e ->
            val p = f.parts.firstOrNull() ?: return@each
            val type = f.str("class").let { if (it == "borough" || it == "quarter") "suburb" else it }
            if (nm(f).isEmpty() || type !in PLACE_TYPES) return@each
            places.add(Place(-1, nm(f), type, latOf(p[1] / e), lonOf(p[0] / e), 0))
        }
        each("mountain_peak", 1) { f, e ->
            val p = f.parts.firstOrNull() ?: return@each
            val cls = f.str("class")
            // szczyty obsługuje PeakRepository (z linią wzroku)
            if (nm(f).isEmpty() || cls == "peak" || cls == "volcano") return@each
            landmarks.add(Landmark(MapLabels.peak(cls), nm(f), latOf(p[1] / e), lonOf(p[0] / e), 150.0, 1.5))
        }
    }

    private fun addArea(a: MapZone): Int { if (areas.size >= 65_000) return 0; areas.add(a); return areas.size }
    private fun addLine(a: MapZone): Int { if (lines.size >= 65_000) return 0; lines.add(a); return lines.size }

    private fun toGeo(name: String, p: IntArray, e: Double, river: Boolean) = WaterName(
        name, DoubleArray(p.size / 2) { latOf(p[2 * it + 1] / e) }, DoubleArray(p.size / 2) { lonOf(p[2 * it] / e) }, river
    )

    private fun addWaterName(name: String, f: MvtFeature, e: Double, river: Boolean) {
        if (name.isNotEmpty()) for (p in f.parts) if (p.size >= 2) waterNames.add(toGeo(name, p, e, river))
    }

    private fun cellOf(px: Double, py: Double, e: Double): Int? {
        val cx = floor(px / e * N).toInt()
        val cy = floor(py / e * N).toInt()
        return if (cx in 0 until N && cy in 0 until N) cy * N + cx else null
    }

    private fun addPoint(o: MapObject, cell: Int) {
        if (objIdx.isEmpty() || objects.size >= 65_000) return
        objects.add(o)
        val i = objects.size.toShort()
        val r = (12.0 / cellM).toInt()
        val cx = cell % N
        val cy = cell / N
        for (yy in max(0, cy - r)..min(N - 1, cy + r)) for (xx in max(0, cx - r)..min(N - 1, cx + r)) {
            val c = yy * N + xx
            if (objIdx[c].toInt() == 0) objIdx[c] = i
        }
    }

    private fun centroid(r: IntArray): DoubleArray {
        var a = 0.0; var sx = 0.0; var sy = 0.0
        val n = r.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            val c = r[2 * i].toDouble() * r[2 * j + 1] - r[2 * j].toDouble() * r[2 * i + 1]
            a += c; sx += (r[2 * i] + r[2 * j]) * c; sy += (r[2 * i + 1] + r[2 * j + 1]) * c
        }
        if (abs(a) < 1e-6) return doubleArrayOf(r[0].toDouble(), r[1].toDouble())
        return doubleArrayOf(sx / (3 * a), sy / (3 * a))
    }

    private fun drawLine(parts: List<IntArray>, e: Double, halfW: Double, idx: Int) {
        if (idx != 0) lines[idx - 1].area = 300.0 * max(2 * halfW, cellM)
        if (idx != 0) traceLine(parts, e, halfW) { lineIdx[it] = idx.toShort() }
    }

    private inline fun traceLine(parts: List<IntArray>, e: Double, halfW: Double, set: (Int) -> Unit) {
        val r = (halfW / cellM).toInt().coerceAtMost(3)
        val k = N / e
        for (p in parts) for (i in 0 until p.size / 2 - 1) {
            val x0 = p[2 * i] * k; val y0 = p[2 * i + 1] * k
            val x1 = p[2 * i + 2] * k; val y1 = p[2 * i + 3] * k
            val steps = ceil(max(abs(x1 - x0), abs(y1 - y0))).toInt().coerceIn(1, 4 * N)
            for (s in 0..steps) {
                val cx = floor(x0 + (x1 - x0) * s / steps).toInt()
                val cy = floor(y0 + (y1 - y0) * s / steps).toInt()
                for (yy in cy - r..cy + r) for (xx in cx - r..cx + r)
                    if (xx in 0 until N && yy in 0 until N) set(yy * N + xx)
            }
        }
    }

    companion object {
        const val N = 256
        private const val PF = 4
        private const val PN = N / PF
        private val PLACE_TYPES = setOf("city", "town", "village", "hamlet", "suburb", "neighbourhood", "isolated_dwelling", "island")
        val LAYERS = setOf(
            "landcover", "landuse", "aeroway", "water", "water_name", "park", "waterway", "transportation",
            "transportation_name", "building", "poi", "aerodrome_label", "housenumber", "place", "mountain_peak"
        )

        fun parse(z: Int, x: Int, y: Int, bytes: ByteArray): MapTile =
            MapTile(z, x, y).apply { build(Mvt.decode(bytes, LAYERS)) }

        /** Wypełnianie wielokąta z dziurami (reguła parzystości) w siatce n×n. */
        internal inline fun fillPolygon(parts: List<IntArray>, extent: Double, n: Int, set: (Int) -> Unit) {
            var minY = Int.MAX_VALUE
            var maxY = Int.MIN_VALUE
            for (p in parts) { var i = 1; while (i < p.size) { if (p[i] < minY) minY = p[i]; if (p[i] > maxY) maxY = p[i]; i += 2 } }
            if (minY > maxY) return
            val k = extent / n
            val r0 = max(0, floor(minY / k - 0.5).toInt())
            val r1 = min(n - 1, ceil(maxY / k).toInt())
            var xs = DoubleArray(16)
            for (row in r0..r1) {
                val yy = (row + 0.5) * k
                var m = 0
                for (p in parts) {
                    val c = p.size / 2
                    if (c < 3) continue
                    var j = c - 1
                    for (i in 0 until c) {
                        val ya = p[2 * j + 1]; val yb = p[2 * i + 1]
                        if ((ya > yy) != (yb > yy)) {
                            if (m == xs.size) xs = xs.copyOf(m * 2)
                            xs[m++] = p[2 * j] + (yy - ya) / (yb - ya) * (p[2 * i] - p[2 * j])
                        }
                        j = i
                    }
                }
                xs.sort(0, m)
                var i = 0
                while (i + 1 < m) {
                    val a = max(0, ceil(xs[i] / k - 0.5).toInt())
                    val b = min(n - 1, floor(xs[i + 1] / k - 0.5).toInt())
                    for (cx in a..b) set(row * n + cx)
                    i += 2
                }
            }
        }
    }
}

/** Odległość punktu od łamanej / punktu [m]. */
fun WaterName.distance(la: Double, lo: Double): Double {
    if (lat.size == 1) return pl.terrahud.terrain.StructureClassifier.flatDist(la, lo, lat[0], lon[0])
    var best = Double.MAX_VALUE
    for (i in 1 until lat.size) {
        val d = pl.terrahud.terrain.StructureClassifier.distToSegment(la, lo, lat[i - 1], lon[i - 1], lat[i], lon[i])
        if (d < best) best = d
    }
    return best
}

/** Wynik zapytania „co leży w punkcie”. */
class MapSample {
    var tile: MapTile? = null
    var cell = 0
    val cover: Cover get() = tile?.let { Cover.all[it.cover[cell].toInt()] } ?: Cover.NONE
    val obj: MapObject? get() = tile?.objectAt(cell)
    /** Wysokość tego, co stoi na gruncie [m]. */
    fun height(): Double {
        val o = obj
        if (o != null && o.isBuilding) return o.height
        val c = cover
        // w kaflach dokładnych budynki są osobno, a między nimi jest zwykły grunt
        return if (tile?.z == MapModel.Z_FINE && (c == Cover.BUILTUP || c == Cover.INDUSTRY)) 0.0 else c.height
    }
}

/**
 * Zbiór kafli mapy w pamięci: dokładne z14 blisko i wokół wskazanych miejsc,
 * z12 w pozostałym zasięgu.
 */
class MapModel {
    private val tiles = java.util.concurrent.ConcurrentHashMap<Long, MapTile>()

    fun put(t: MapTile) { tiles[key(t.z, t.x, t.y)] = t }
    fun has(z: Int, x: Int, y: Int) = tiles.containsKey(key(z, x, y))
    fun remove(k: Long) { tiles.remove(k) }
    fun keys(): Set<Long> = tiles.keys
    fun all(): Collection<MapTile> = tiles.values
    val isEmpty get() = tiles.isEmpty()

    /** Kursor pamięta ostatni kafel – kolejne próbki wzdłuż promienia zwykle trafiają w ten sam. */
    inner class Cursor {
        private var last: MapTile? = null
        private var missKey = -1L

        fun sample(lat: Double, lon: Double, out: MapSample) {
            val px = TileMath.lonToPx(lon, W14)
            val py = TileMath.latToPx(lat, W14)
            val tx = floor(px / MapTile.N).toInt()
            val ty = floor(py / MapTile.N).toInt()
            val l = last
            if (l != null && l.z == Z_FINE && l.x == tx && l.y == ty) return set(l, px, py, out)
            val k = key(Z_FINE, tx, ty)
            if (k != missKey) {
                val t = tiles[k]
                if (t != null) { last = t; return set(t, px, py, out) }
                missKey = k
            }
            val mx = tx shr DZ
            val my = ty shr DZ
            if (l != null && l.z == Z_MID && l.x == mx && l.y == my) return set(l, px, py, out)
            val t = tiles[key(Z_MID, mx, my)]
            last = t
            if (t == null) { out.tile = null; out.cell = 0 } else set(t, px, py, out)
        }

        private fun set(t: MapTile, px: Double, py: Double, out: MapSample) {
            val s = 1.0 / (1 shl (Z_FINE - t.z))
            val cx = (px * s - t.x.toDouble() * MapTile.N).toInt().coerceIn(0, MapTile.N - 1)
            val cy = (py * s - t.y.toDouble() * MapTile.N).toInt().coerceIn(0, MapTile.N - 1)
            out.tile = t
            out.cell = cy * MapTile.N + cx
        }
    }

    fun cursor() = Cursor()

    fun sampleAt(lat: Double, lon: Double): MapSample = MapSample().also { cursor().sample(lat, lon, it) }

    companion object {
        const val Z_FINE = 14
        const val Z_MID = 12
        private const val DZ = Z_FINE - Z_MID
        private const val W14 = 256.0 * (1 shl Z_FINE)
        fun key(z: Int, x: Int, y: Int): Long = (z.toLong() shl 48) or (x.toLong() shl 24) or y.toLong()
    }
}
