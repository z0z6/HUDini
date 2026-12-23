package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.map.Cover
import pl.terrahud.map.Landmark
import pl.terrahud.map.MapModel
import pl.terrahud.map.MapSample
import pl.terrahud.map.MapTile
import pl.terrahud.map.MapZone
import pl.terrahud.map.WaterName
import pl.terrahud.map.distance
import kotlin.math.max
import kotlin.math.min

/** Na jakim poziomie szczegółowości da się uczciwie odpowiedzieć. */
enum class GroundLevel { OBJECT, GROUP, PLACE, TERRAIN }

data class GroundCandidate(
    val title: String,
    val kindLabel: String,
    val probability: Double,
    val lat: Double, val lon: Double,
    val distance: Double,
    /** Wysokość obiektu nad gruntem [m], NaN = nie dotyczy. */
    val height: Double,
    val isObject: Boolean
)

data class GroundAnswer(
    val level: GroundLevel,
    val title: String,
    val kindLabel: String,
    val confidence: Double,
    val candidates: List<GroundCandidate>,
    /** Najbardziej prawdopodobny punkt. */
    val lat: Double, val lon: Double, val h: Double,
    val distance: Double, val distMin: Double, val distMax: Double,
    val sky: Double,
    val place: String, val placeProb: Double,
    /** Np. "w Zawoi" nie odmieniamy – "Zawoja" albo "1,2 km na płd. od: Zawoja". */
    val placeText: String,
    val coverText: String,
    val slopeOf: String,
    val region: String,
    val samples: GroundSamples
)

/**
 * „Co leży w miejscu, w które celuję?” – dla celów na linii horyzontu i poniżej.
 *
 * Każda próbka z wachlarza celowania trafia w dokładnie jedną rzecz na mapie (budynek, POI, droga,
 * jezioro, las…). Suma wag razy to, jak chętnie ludzie celują w dany typ obiektu, daje rozkład
 * prawdopodobieństwa. Gdy żaden pojedynczy obiekt nie dominuje, odpowiedź schodzi poziom wyżej:
 * obiekt → zabudowa miejscowości / las / pola → okolica miejscowości.
 *
 * Ludzie celują w rzeczy, nie w hektary: schronisko jest celem częściej niż łąka wokół niego, choć
 * zajmuje ułamek jej powierzchni. Dlatego waga na m² rośnie dla małych obiektów ([focus]).
 */
object GroundIdentifier {

    private class Ent(
        val title: String, val label: String, val salience: Double, val group: String,
        val isObject: Boolean, val height: Double, val fixLat: Double = Double.NaN, val fixLon: Double = Double.NaN
    ) {
        var w = 0.0; var la = 0.0; var lo = 0.0; var d = 0.0
    }

    private const val PATCH = 90_000.0

    /** Waga typu × (typowy płat terenu / powierzchnia obiektu)^½. */
    internal fun focus(salience: Double, area: Double): Double =
        salience * kotlin.math.sqrt((PATCH / max(area, 150.0)).coerceAtLeast(1.0))

    fun identify(
        s: GroundSamples, frame: ObserverFrame, elev: ElevationSource, map: MapModel?,
        places: List<Place>, peaks: List<PeakObs>, landmarks: List<Landmark>
    ): GroundAnswer? {
        if (s.n == 0) return null
        val hitW = (0 until s.n).sumOf { s.w[it] }
        if (hitW < 0.02) return null

        var laMin = 90.0; var laMax = -90.0; var loMin = 180.0; var loMax = -180.0
        for (i in 0 until s.n) {
            laMin = min(laMin, s.lat[i]); laMax = max(laMax, s.lat[i])
            loMin = min(loMin, s.lon[i]); loMax = max(loMax, s.lon[i])
        }
        val near = (landmarks.asSequence() + (map?.all()?.asSequence()?.flatMap { it.landmarks } ?: emptySequence()))
            .filter { it.lat in laMin - 0.008..laMax + 0.008 && it.lon in loMin - 0.012..loMax + 0.012 }
            .distinctBy { it.name + it.label }
            .sortedByDescending { it.salience }.take(80).toList()
        val small = near.filter { it.radius <= 160 }
        val broad = near.filter { it.radius > 160 }.sortedBy { it.radius }

        val placeAt = PlaceIndex(places)
        val water = WaterNames(map)
        val cur = map?.cursor()
        val sm = MapSample()
        val ents = HashMap<Any, Ent>()
        val placeW = HashMap<Place, Double>()
        val coverW = DoubleArray(Cover.all.size)
        val regions = HashMap<String, Double>()
        var mapped = 0.0

        for (i in 0 until s.n) {
            val la = s.lat[i]
            val lo = s.lon[i]
            val w = s.w[i] / hitW
            cur?.sample(la, lo, sm)
            val t = sm.tile
            val cover = sm.cover
            if (t != null) mapped += w
            coverW[cover.ordinal] += w
            val pl = placeAt.nearest(la, lo)
            if (pl != null) placeW.merge(pl, w, Double::plus)
            val plName = pl?.name ?: ""
            if (t != null) t.parkAt(sm.cell).let { if (it.isNotEmpty()) regions.merge(it, w, Double::plus) }

            val coverGroup = if (cover == Cover.BUILTUP) "Z|$plName" else "C|${cover.ordinal}"
            val e: Ent = run {
                val o = sm.obj
                if (o != null) return@run ents.getOrPut(o) {
                    val addr = listOf(o.street.ifEmpty { plName }, o.number).filter { o.number.isNotEmpty() }.joinToString(" ")
                    val title = when {
                        o.name.isNotEmpty() -> o.name
                        addr.isNotEmpty() -> "${o.label}, $addr"
                        else -> o.label
                    }
                    Ent(title, o.label, focus(o.salience, o.area), "Z|$plName", true, if (o.isBuilding) o.height else Double.NaN, o.lat, o.lon)
                }
                for (m in small) if (StructureClassifier.flatDist(la, lo, m.lat, m.lon) < m.radius)
                    return@run ents.getOrPut(m) { Ent(m.name, m.label, focus(m.salience, Math.PI * m.radius * m.radius), coverGroup, true, Double.NaN, m.lat, m.lon) }
                val line = t?.lineAt(sm.cell)
                if (line != null) return@run zone(ents, line, line.name, coverGroup, plName)
                val area = t?.areaAt(sm.cell)
                if (area != null) {
                    val nm = if (area.isWater) area.name.ifEmpty { water.nameFor(area, la, lo) } else area.name
                    return@run zone(ents, area, nm, "", plName)
                }
                for (m in broad) if (StructureClassifier.flatDist(la, lo, m.lat, m.lon) < m.radius)
                    return@run ents.getOrPut(m) { Ent(m.name, m.label, m.salience, coverGroup, false, Double.NaN) }
                if (cover == Cover.BUILTUP) ents.getOrPut(coverGroup) {
                    Ent(if (plName.isEmpty()) "Zabudowa" else "Zabudowa · $plName", "Zabudowa", cover.salience, coverGroup, false, Double.NaN)
                } else ents.getOrPut(coverGroup) {
                    Ent(cover.label.replaceFirstChar { it.uppercase() }, "Pokrycie terenu", cover.salience, coverGroup, false, Double.NaN)
                }
            }
            e.w += w; e.la += w * la; e.lo += w * lo; e.d += w * s.dist[i]
        }

        val total = ents.values.sumOf { it.w * it.salience }.coerceAtLeast(1e-9)
        fun cand(e: Ent, p: Double, title: String = e.title, label: String = e.label): GroundCandidate {
            val la = if (e.fixLat.isNaN()) e.la / e.w else e.fixLat
            val lo = if (e.fixLon.isNaN()) e.lo / e.w else e.fixLon
            return GroundCandidate(title, label, p, la, lo, frame.inverse(la, lo)[0], e.height, e.isObject)
        }
        val ranked = ents.values.sortedByDescending { it.w * it.salience }
        val cands = ranked.take(8).map { cand(it, it.w * it.salience / total) }
        val groups = HashMap<String, Double>()
        for (e in ents.values) if (e.group.isNotEmpty()) groups.merge(e.group, e.w * e.salience / total, Double::plus)

        val bestPlace = placeW.maxByOrNull { it.value }
        val (pLa, pLo) = representative(s)
        val placeName = bestPlace?.key?.name ?: ""
        val top = cands.first()
        val grp = groups.maxByOrNull { it.value }
        val summit = summitAbove(pLa, pLo, elev, peaks)
        val hasMap = mapped > 0.5
        // „pola” rozciągnięte na kilometry to nie odpowiedź – wtedy lepiej podać okolicę
        val dMin = s.distQuantile(0.1)
        val dMax = s.distQuantile(0.9)
        val wide = dMax - dMin > max(1200.0, 0.4 * s.distQuantile(0.5))
        fun vague(group: String): Boolean = group.startsWith("C|") &&
                Cover.all[group.substring(2).toInt()].let { it == Cover.NONE || (wide && it.isBackground && placeName.isNotEmpty()) }
        val topIsCover = ranked.first().label == "Pokrycie terenu"
        val level: GroundLevel
        val title: String
        val label: String
        val conf: Double
        when {
            hasMap && top.probability >= 0.45 && !(topIsCover && vague(ranked.first().group)) -> {
                level = if (top.isObject) GroundLevel.OBJECT else GroundLevel.GROUP
                title = top.title; label = top.kindLabel; conf = top.probability
            }
            hasMap && grp != null && grp.value >= 0.45 && !vague(grp.key) -> {
                level = GroundLevel.GROUP
                conf = grp.value
                if (grp.key.startsWith("Z|")) {
                    val p = grp.key.substring(2)
                    title = if (p.isEmpty()) "Zabudowa" else "Zabudowa · $p"
                    label = "Zabudowa"
                } else {
                    title = Cover.all[grp.key.substring(2).toInt()].label.replaceFirstChar { it.uppercase() }
                    label = "Pokrycie terenu"
                }
            }
            bestPlace != null && bestPlace.value >= 0.5 -> {
                level = GroundLevel.PLACE; title = "Okolica: $placeName"; label = "Miejscowość"; conf = bestPlace.value
            }
            else -> { level = GroundLevel.TERRAIN; title = "Teren"; label = "Teren"; conf = top.probability }
        }
        // punkt: obiekt ma własne współrzędne, reszta – trafienie osi celownika
        val useObj = level == GroundLevel.OBJECT
        val la = if (useObj) top.lat else pLa
        val lo = if (useObj) top.lon else pLo
        val covers = coverW.withIndex().filter { it.value >= 0.12 }.sortedByDescending { it.value }.take(3)
        return GroundAnswer(
            level = level, title = title, kindLabel = label, confidence = conf * (1 - s.sky).coerceIn(0.0, 1.0),
            candidates = cands,
            lat = la, lon = lo, h = elev.elevation(la, lo), distance = frame.inverse(la, lo)[0],
            distMin = dMin, distMax = dMax, sky = s.sky,
            place = placeName, placeProb = bestPlace?.value ?: 0.0,
            placeText = bestPlace?.key?.let { relation(la, lo, it, map) } ?: "",
            coverText = if (!hasMap) "" else covers.joinToString(" · ") {
                "${Cover.all[it.index].label} ${Math.round(it.value * 100)}%"
            },
            slopeOf = summit, region = regions.filter { it.value > 0.5 }.maxByOrNull { it.value }?.key ?: "",
            samples = s
        )
    }

    private fun zone(ents: HashMap<Any, Ent>, z: MapZone, name: String, group: String, place: String): Ent {
        // ta sama rzeka / droga / jezioro w sąsiednich kaflach to jeden obiekt
        val key = if (name.isNotEmpty()) "N|${z.label}|$name" else "U|${z.label}|$place"
        return ents.getOrPut(key) {
            Ent(if (name.isEmpty()) z.label else if (name[0].isDigit() || name.length <= 4) "${z.label} $name" else name,
                z.label, focus(z.salience, z.area), group.ifEmpty { key }, false, Double.NaN)
        }
    }

    /** Trafienie osi celownika; gdy oś mija teren – najbardziej typowy punkt z próbek. */
    private fun representative(s: GroundSamples): Pair<Double, Double> {
        s.center?.let { return it.lat to it.lon }
        val med = s.distQuantile(0.5)
        var bi = 0
        var bs = -1.0
        for (i in 0 until s.n) {
            val sc = s.w[i] / (1 + Math.abs(s.dist[i] - med) / med)
            if (sc > bs) { bs = sc; bi = i }
        }
        return s.lat[bi] to s.lon[bi]
    }

    /** Szczyt, na którego zboczu leży punkt: najbliższy, do którego idzie się pod górę bez przełęczy po drodze. */
    fun summitAbove(lat: Double, lon: Double, elev: ElevationSource, peaks: List<PeakObs>): String {
        val h = elev.elevation(lat, lon)
        if (h.isNaN()) return ""
        var best = ""
        var bd = 5000.0
        for (p in peaks) {
            if (p.peak.name.isEmpty() || p.height < h + 25) continue
            val d = StructureClassifier.flatDist(lat, lon, p.peak.lat, p.peak.lon)
            if (d >= bd || (p.height - h) / max(d, 1.0) < 0.05) continue
            var run = h
            var dip = 0.0
            for (k in 1..24) {
                val g = elev.elevation(lat + (p.peak.lat - lat) * k / 24, lon + (p.peak.lon - lon) * k / 24)
                if (g.isNaN()) continue
                run = max(run, g)
                dip = max(dip, run - g)
            }
            if (dip <= max(15.0, 0.15 * (p.height - h))) {
                bd = d
                best = "${p.peak.name} (${Math.round(p.height)} m)"
            }
        }
        return best
    }

    private val DIRS = arrayOf("płn.", "płn.-wsch.", "wsch.", "płd.-wsch.", "płd.", "płd.-zach.", "zach.", "płn.-zach.")

    /** "Zawoja" (w zabudowie) albo "1.2 km na płd. od: Zawoja". */
    fun relation(lat: Double, lon: Double, p: Place, map: MapModel?): String {
        val d = StructureClassifier.flatDist(lat, lon, p.lat, p.lon)
        val built = map?.sampleAt(lat, lon)?.let { it.cover == Cover.BUILTUP || it.obj?.isBuilding == true } ?: false
        val core = when (p.type) { "city" -> 3000.0; "town" -> 1200.0; "village", "suburb" -> 500.0; else -> 250.0 }
        if (d < core || (built && d < core * 5)) return p.name
        val az = ObserverFrame(p.lat, p.lon, 0.0).inverse(lat, lon)[1]
        val dir = DIRS[((az + 22.5) / 45).toInt() % 8]
        return String.format(java.util.Locale.US, "%.1f km na %s od: %s", d / 1000, dir, p.name)
    }

    /** Najbliższa miejscowość z pamięcią podręczną w siatce ~150 m. */
    private class PlaceIndex(places: List<Place>) {
        private val list = places.filter { it.name.isNotEmpty() }
        private val cache = HashMap<Long, Place?>()
        fun nearest(lat: Double, lon: Double): Place? {
            val k = ((lat * 700).toLong() shl 32) xor ((lon * 450).toLong() and 0xffffffffL)
            if (cache.containsKey(k)) return cache[k]
            var best: Place? = null
            var bs = Double.MAX_VALUE
            for (p in list) {
                if (Math.abs(p.lat - lat) > 0.12) continue
                val d = StructureClassifier.flatDist(lat, lon, p.lat, p.lon)
                val sc = d / (1.0 + 0.25 * p.rank)
                if (sc < bs && d < 8000) { bs = sc; best = p }
            }
            cache[k] = best
            return best
        }
    }

    /** Nazwy jezior i rzek leżą w osobnej warstwie – dopasowanie do wody pod celownikiem. */
    private class WaterNames(private val map: MapModel?) {
        private val names: List<WaterName> by lazy { map?.all()?.flatMap { it.waterNames } ?: emptyList() }
        private val cache = HashMap<MapZone, String>()
        fun nameFor(z: MapZone, lat: Double, lon: Double): String = cache.getOrPut(z) {
            val river = z.label == "Rzeka" || z.label == "Kanał"
            var best = ""
            var bd = if (river) 300.0 else 8000.0
            for (n in names) {
                if (!n.within(lat, lon, bd)) continue
                val d = n.distance(lat, lon)
                if (d >= bd) continue
                if (n.river && !river && d > 60) continue
                if (!n.river && d > 150 && !connected(lat, lon, n)) continue
                bd = d
                best = n.name
            }
            best
        }

        /** Etykieta należy do tego akwenu, jeśli droga do niej prowadzi głównie po wodzie. */
        private fun connected(lat: Double, lon: Double, n: WaterName): Boolean {
            val m = map ?: return false
            var bi = 0
            var bd = Double.MAX_VALUE
            for (i in n.lat.indices) {
                val d = StructureClassifier.flatDist(lat, lon, n.lat[i], n.lon[i])
                if (d < bd) { bd = d; bi = i }
            }
            val c = m.cursor()
            val sm = MapSample()
            var wet = 0
            for (k in 1..20) {
                c.sample(lat + (n.lat[bi] - lat) * k / 20, lon + (n.lon[bi] - lon) * k / 20, sm)
                if (sm.cover == Cover.WATER) wet++
            }
            return wet >= 12
        }
    }
}
