package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Obiekt widziany z pozycji obserwatora: obszar kątowy. */
data class StructObs(
    val s: Structure,
    val azimuth: Double,          // środek [deg]
    val azHalf: Double,           // połowa szerokości kątowej [deg]
    val distance: Double,         // [m]
    val groundH: Double,          // grunt pod obiektem [m n.p.m.]
    val topH: Double,             // wierzchołek [m n.p.m.]
    val elTop: Double,            // pozorna elewacja wierzchołka [deg]
    val elBase: Double,           // pozorna elewacja podstawy [deg]
    val elVisLow: Double,         // dolna granica widocznej części (nad terenem) [deg]
    val margin: Double,           // wierzchołek ponad maską terenu [deg]
    val visibility: Visibility,
    /** Nazwa bliższego obiektu, który zasłania ten obiekt (pusty = brak). */
    val occludedBy: String = ""
) {
    /** Wysokość kątowa widocznej części [deg]. */
    val visibleSpan: Double get() = max(0.0, elTop - elVisLow)
}

/** Miejscowość widziana z pozycji obserwatora. */
data class PlaceObs(
    val p: Place,
    val azimuth: Double,
    val distance: Double,
    val elevation: Double,        // pozorna elewacja zabudowy (~8 m nad gruntem) [deg]
    val visible: Boolean
)

/** Kandydat identyfikacji. */
data class Candidate(
    val title: String,            // np. "Kościół św. Anny"
    val kindLabel: String,        // np. "Kościół", "Szczyt"
    val locality: String,
    val peak: PeakObs?,
    val struct: StructObs?,
    val probability: Double,
    val separation: Double,       // odchylenie kątowe od obszaru obiektu [deg]
    val lat: Double,
    val lon: Double,
    val distance: Double,
    val azimuth: Double,
    val elevation: Double,        // elewacja punktu celowania na obiekcie [deg]
    val topH: Double,             // wysokość wierzchołka n.p.m.
    val structHeight: Double,     // wysokość konstrukcji (NaN dla szczytów)
    val heightEstimated: Boolean
)

/** Miejscowość leżąca w korytarzu celowania. */
data class CorridorPlace(val place: Place, val along: Double, val offset: Double, val likely: Boolean)

/** Pełny wynik wskazania celownikiem. */
data class Identification2(
    val azimuth: Double,
    val elevation: Double,
    val candidates: List<Candidate>,
    val best: Candidate?,
    val hit: TerrainHit?,
    val rangeMin: Double,
    val rangeMax: Double,
    /** Najbardziej prawdopodobne współrzędne wskazanego punktu (NaN = brak). */
    val estLat: Double,
    val estLon: Double,
    val estDistance: Double,
    val estSource: String,
    /** Miejscowości wzdłuż kierunku celowania (od najbliższej). */
    val corridor: List<CorridorPlace>,
    /** Miejscowość najbliższa szacowanemu punktowi. */
    val nearestPlace: String,
    val sigmaAz: Double,
    val corridorLength: Double,
    /** Suma wiarygodności (z hipotezą „nic z bazy”) – do łączenia z identyfikacją na mapie. */
    val likelihoodSum: Double = 1.0
)

/**
 * Identyfikacja wielohipotezowa: szczyty + obiekty architektoniczne + teren + miejscowości.
 *
 * Każdy obiekt to obszar kątowy [az ± azHalf] × [elVisLow, elTop]. Odchylenie promienia
 * od obszaru (osobno w poziomie i pionie) ocenia rozkład normalny z niepewnościami:
 *  σaz² = σ_kurs² + σ_GPS(d)² + σ_wskazania²,   σel² = σ_pochylenia² + σ_wysokości² + σ_wskazania²
 * Wiarygodność mnożona jest przez: widoczność (linia wzroku), prior typu obiektu,
 * rozmiar kątowy oraz zgodność z dalmierzem (jeśli promień trafia w teren PRZED obiektem,
 * obiekt nie może być widoczny w tym kierunku).
 */
object Identifier {

    fun observeStructure(ts: TerrainScene, s: Structure, maxDist: Double): StructObs? {
        val f = ts.frame
        val inv = f.inverse(s.lat, s.lon)
        val d = inv[0]
        if (d > maxDist || d < 15.0) return null
        var az = inv[1]
        var azHalf: Double
        val ground: Double
        if (s.isBridge && !s.lat1.isNaN()) {
            val a1 = f.inverse(s.lat1, s.lon1)
            val a2 = f.inverse(s.lat2, s.lon2)
            val half = Geo.angleDiff(a2[1], a1[1]) / 2
            az = Geo.normDeg(a1[1] + half)
            azHalf = abs(half)
            val g1 = ts.elevationAt(s.lat1, s.lon1)
            val g2 = ts.elevationAt(s.lat2, s.lon2)
            ground = when {
                !g1.isNaN() && !g2.isNaN() -> max(g1, g2)
                !g1.isNaN() -> g1
                else -> ts.elevationAt(s.lat, s.lon)
            }
        } else {
            azHalf = atan(s.halfWidth / d) * Geo.RAD
            ground = ts.elevationAt(s.lat, s.lon)
        }
        if (ground.isNaN()) return null
        azHalf = max(azHalf, 0.01)
        val top = ground + s.height
        val elTop = f.apparentElevation(d, top)
        val elBase = f.apparentElevation(d, if (s.isBridge) ground - 3.0 else ground)
        // zaokrąglona w modelu krawędź pod stopami nie może zasłonić obiektu w dolinie
        val mask = ts.maskAngle(az, d - max(30.0, d * 0.01), if (d > 400) AimFan.NEAR_SKIP else 0.0)
        val margin = elTop - mask
        val vis = when {
            margin >= 0.0 -> Visibility.VISIBLE
            margin > -0.1 -> Visibility.MARGINAL
            else -> Visibility.HIDDEN
        }
        return StructObs(s, az, azHalf, d, ground, top, elTop, elBase, max(elBase, mask), margin, vis)
    }

    /** Bryły, które mogą zasłaniać dalsze obiekty (turbiny, maszty i mosty są "ażurowe"). */
    private fun isSolid(k: StructureKind) =
        k != StructureKind.WIND_TURBINE && k != StructureKind.MAST && k != StructureKind.BRIDGE

    /**
     * Zasłanianie przez bliższe bryły: dalszy obiekt, którego wierzchołek chowa się
     * za bliższą, wyższą kątowo bryłą (w obrębie 80% jej szerokości), jest niewidoczny.
     */
    fun applyOcclusion(list: List<StructObs>): List<StructObs> {
        val sorted = list.sortedBy { it.distance }
        val out = ArrayList<StructObs>(sorted.size)
        for (far in sorted) {
            var occ: StructObs? = null
            for (near in out) {
                if (!isSolid(near.s.kind) || near.visibility == Visibility.HIDDEN) continue
                if (near.distance > far.distance * 0.9) continue
                if (abs(Geo.angleDiff(far.azimuth, near.azimuth)) < near.azHalf * 0.8 &&
                    far.elTop < near.elTop - 0.02) { occ = near; break }
            }
            out.add(if (occ != null) far.copy(visibility = Visibility.HIDDEN, occludedBy = occ.s.displayName) else far)
        }
        return out
    }

    fun observePlace(ts: TerrainScene, p: Place, maxDist: Double): PlaceObs? {
        val inv = ts.frame.inverse(p.lat, p.lon)
        val d = inv[0]
        if (d > maxDist || d < 200) return null
        val g = ts.elevationAt(p.lat, p.lon)
        if (g.isNaN()) return null
        val el = ts.frame.apparentElevation(d, g + 8.0)
        val mask = ts.maskAngle(inv[1], d - max(150.0, d * 0.03), if (d > 400) AimFan.NEAR_SKIP else 0.0)
        return PlaceObs(p, inv[1], d, el, el >= mask)
    }

    fun identify(
        ts: TerrainScene,
        azDeg: Double,
        elDeg: Double,
        peaks: List<PeakObs>,
        structs: List<StructObs>,
        places: List<PlaceObs>,
        sigmaAz: Double,
        sigmaEl: Double,
        gpsAccuracyM: Double,
        pointingTolDeg: Double,
        maxRange: Double,
        /** Wachlarz celowania (z budynkami i lasem); null = sam teren, pojedyncze promienie. */
        fan: GroundSamples? = null
    ): Identification2 {
        val hit = if (fan != null) fan.center else ts.raycast(azDeg, elDeg)
        val near = if (hit != null && fan == null) ts.raycast(azDeg, elDeg - sigmaEl) else null
        val far = if (hit != null && fan == null) ts.raycast(azDeg, elDeg + sigmaEl) else null
        val rMin = if (hit == null) Double.NaN else if (fan != null) fan.distQuantile(0.1) else min(near?.distance ?: hit.distance, hit.distance)
        val rMax = if (hit == null) Double.NaN else if (fan != null) (if (fan.sky > 0.1) Double.POSITIVE_INFINITY else fan.distQuantile(0.9)) else max(far?.distance ?: Double.POSITIVE_INFINITY, hit.distance)
        val cosEl = cos(elDeg * Geo.DEG)
        val tol2 = pointingTolDeg * pointingTolDeg

        class Raw(val c: Candidate, val l: Double)
        val raw = ArrayList<Raw>()

        // najbliższa bryła, wewnątrz której leży punkt celowania – dalsze obiekty są za nią
        var front = Double.NaN
        for (o in structs) {
            if (o.visibility == Visibility.HIDDEN || !isSolid(o.s.kind)) continue
            if (abs(Geo.angleDiff(azDeg, o.azimuth)) <= o.azHalf && elDeg >= o.elVisLow && elDeg <= o.elTop) {
                if (front.isNaN() || o.distance < front) front = o.distance
            }
        }

        fun rangePenalty(dist: Double): Double {
            var k = if (hit != null && hit.distance < dist * 0.85 - 100.0) 0.15 else 1.0
            if (!front.isNaN() && dist > front * 1.1) k *= 0.35
            return k
        }

        // --- szczyty: punkt (wierzchołek), z tolerancją w dół (zbocza)
        for (p in peaks) {
            if (p.visibility == Visibility.HIDDEN) continue
            val dAzRaw = Geo.angleDiff(azDeg, p.azimuth)
            if (abs(dAzRaw) > 20) continue
            val gps = Math.toDegrees(atan2(gpsAccuracyM, p.distance))
            val sAz2 = sigmaAz * sigmaAz + gps * gps + tol2
            val sEl2 = sigmaEl * sigmaEl + tol2
            val dAz = dAzRaw * cosEl
            val dEl = when {
                elDeg > p.elevation -> elDeg - p.elevation
                elDeg < p.elevation - 0.4 -> p.elevation - 0.4 - elDeg
                else -> 0.0
            }
            val chi2 = dAz * dAz / sAz2 + dEl * dEl / sEl2
            var l = exp(-0.5 * chi2) * (if (p.visibility == Visibility.VISIBLE) 1.0 else 0.5)
            l *= rangePenalty(p.distance)
            if (l < 1e-6) continue
            raw.add(Raw(Candidate(
                title = p.peak.name.ifEmpty { "Szczyt bez nazwy" }, kindLabel = "Szczyt", locality = "",
                peak = p, struct = null, probability = 0.0, separation = sqrt(dAz * dAz + dEl * dEl),
                lat = p.peak.lat, lon = p.peak.lon, distance = p.distance, azimuth = p.azimuth,
                elevation = p.elevation, topH = p.height, structHeight = Double.NaN, heightEstimated = p.peak.ele.isNaN()
            ), l))
        }

        // --- obiekty architektoniczne: obszar kątowy
        for (o in structs) {
            if (o.visibility == Visibility.HIDDEN) continue
            val dAzRaw = Geo.angleDiff(azDeg, o.azimuth)
            if (abs(dAzRaw) > 20) continue
            val gps = Math.toDegrees(atan2(gpsAccuracyM, o.distance))
            val span = o.elTop - o.elBase
            val hUnc = if (o.s.heightEstimated) 0.35 * span else 0.05 * span
            val sAz2 = sigmaAz * sigmaAz + gps * gps + tol2
            val sEl2 = sigmaEl * sigmaEl + hUnc * hUnc + tol2
            val dAz = max(0.0, abs(dAzRaw) - o.azHalf) * cosEl
            val dEl = when {
                elDeg > o.elTop -> elDeg - o.elTop
                elDeg < o.elVisLow -> o.elVisLow - elDeg
                else -> 0.0
            }
            val chi2 = dAz * dAz / sAz2 + dEl * dEl / sEl2
            var l = exp(-0.5 * chi2) * o.s.kind.prior
            l *= if (o.visibility == Visibility.VISIBLE) 1.0 else 0.5
            // małe kątowo obiekty trudniej zobaczyć i trudniej w nie wycelować
            l *= sqrt(min(1.0, o.visibleSpan / 0.15).coerceAtLeast(0.02))
            l *= rangePenalty(o.distance)
            if (l < 1e-6) continue
            val aimEl = elDeg.coerceIn(o.elVisLow, o.elTop)
            raw.add(Raw(Candidate(
                title = o.s.displayName, kindLabel = o.s.label, locality = o.s.locality,
                peak = null, struct = o, probability = 0.0, separation = sqrt(dAz * dAz + dEl * dEl),
                lat = o.s.lat, lon = o.s.lon, distance = o.distance, azimuth = o.azimuth,
                elevation = aimEl, topH = o.topH, structHeight = o.s.height, heightEstimated = o.s.heightEstimated
            ), l))
        }

        // hipoteza "obiekt spoza bazy / sam teren"
        val lNone = exp(-0.5 * 2.5 * 2.5)
        val sum = raw.sumOf { it.l } + lNone
        val cands = raw.sortedByDescending { it.l }.take(6).map { it.c.copy(probability = it.l / sum) }
        val best = cands.firstOrNull()?.takeIf { it.probability >= 0.35 }

        // --- najbardziej prawdopodobne współrzędne
        var estLat = Double.NaN
        var estLon = Double.NaN
        var estD = Double.NaN
        var src = "BRAK"
        val top = cands.firstOrNull()
        when {
            best != null && best.probability >= 0.5 -> {
                estLat = best.lat; estLon = best.lon; estD = best.distance; src = "OBIEKT"
            }
            hit != null && rMax.isFinite() && (rMax - rMin) / hit.distance < 0.5 -> {
                estLat = hit.lat; estLon = hit.lon; estD = hit.distance; src = "TEREN"
            }
            top != null && top.probability >= 0.2 -> {
                estLat = top.lat; estLon = top.lon; estD = top.distance; src = "PRAWDOPODOBNY OBIEKT"
            }
            hit != null -> {
                estLat = hit.lat; estLon = hit.lon; estD = hit.distance; src = "TEREN (PRZYBLIŻONY)"
            }
        }

        // --- miejscowości w korytarzu celowania
        val sAzE = sqrt(sigmaAz * sigmaAz + tol2)
        val corridorLen = when {
            hit != null && rMax.isFinite() -> min(maxRange, rMax * 1.3 + 1000)
            else -> maxRange
        }
        val corridor = ArrayList<CorridorPlace>()
        for (po in places) {
            val dA = Geo.angleDiff(po.azimuth, azDeg)
            if (abs(dA) > 60) continue
            val along = po.distance * cos(dA * Geo.DEG)
            val off = po.distance * sin(dA * Geo.DEG)
            if (along <= 0 || along > corridorLen) continue
            val halfW = along * tan(2.5 * sAzE * Geo.DEG) + 300.0 + 100.0 * po.p.rank
            if (abs(off) > halfW) continue
            val likely = when {
                !estD.isNaN() -> abs(along - estD) < max(1500.0, estD * 0.15)
                hit != null -> along in (rMin - 1000)..(if (rMax.isFinite()) rMax + 1000 else maxRange)
                else -> false
            }
            corridor.add(CorridorPlace(po.p, along, off, likely))
        }
        corridor.sortBy { it.along }
        // ogranicz do najbardziej sensownych: bliższe i większe
        val corridorTop = corridor.sortedByDescending { (if (it.likely) 10 else 0) + it.place.rank - it.along / 5000.0 }
            .take(8).sortedBy { it.along }

        var nearest = ""
        if (!estLat.isNaN()) {
            var bd = Double.MAX_VALUE
            for (po in places) {
                val d = StructureClassifier.flatDist(estLat, estLon, po.p.lat, po.p.lon) / (1.0 + 0.25 * po.p.rank)
                if (d < bd && d < 5000) { bd = d; nearest = po.p.name }
            }
        }

        return Identification2(
            azimuth = Geo.normDeg(azDeg), elevation = elDeg, candidates = cands, best = best,
            hit = hit, rangeMin = rMin, rangeMax = rMax,
            estLat = estLat, estLon = estLon, estDistance = estD, estSource = src,
            corridor = corridorTop, nearestPlace = nearest,
            sigmaAz = sAzE, corridorLength = corridorLen, likelihoodSum = sum
        )
    }
}
