package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Szczyt z OpenStreetMap. */
data class Peak(
    val id: Long,
    val name: String,
    val lat: Double,
    val lon: Double,
    /** Wysokość z OSM (tag ele) lub NaN. */
    val ele: Double
)

enum class Visibility { VISIBLE, MARGINAL, HIDDEN }

/** Szczyt widziany z pozycji obserwatora. */
data class PeakObs(
    val peak: Peak,
    val height: Double,       // wysokość użyta w obliczeniach [m n.p.m.]
    val azimuth: Double,
    val elevation: Double,    // pozorna elewacja [deg]
    val distance: Double,     // [m]
    val margin: Double,       // o ile [deg] szczyt wystaje ponad teren przed nim
    val visibility: Visibility
)

/** Punkt trafienia promienia celownika w teren ("dalmierz"). */
data class TerrainHit(
    val lat: Double,
    val lon: Double,
    val height: Double,
    val distance: Double,
    val azimuth: Double,
    val elevation: Double
)

/** Linia horyzontu (sylwetka terenu) w funkcji azymutu. */
class Skyline(val azStepDeg: Double, val angle: FloatArray, val dist: FloatArray) {
    val size get() = angle.size

    /** Elewacja pozorna linii horyzontu dla azymutu (interpolacja liniowa). */
    fun angleAt(azDeg: Double): Double {
        val p = Geo.normDeg(azDeg) / azStepDeg
        val i0 = floor(p).toInt() % size
        val i1 = (i0 + 1) % size
        val f = p - floor(p)
        return angle[i0] + (angle[i1] - angle[i0]) * f
    }

    fun distAt(azDeg: Double): Double {
        val i = (Geo.normDeg(azDeg) / azStepDeg + 0.5).toInt() % size
        return dist[i].toDouble()
    }
}

/** Wynik identyfikacji obiektu wskazanego przez użytkownika. */
data class Identification(
    val peak: PeakObs?,
    val hit: TerrainHit?,
    /** Szacowana pewność identyfikacji 0..1. */
    val confidence: Double,
    /** Separacja kątowa szczytu od promienia [deg]. */
    val separation: Double,
    /** Przedział odległości dla niepewności kątowej (dalmierz) [m]. */
    val rangeMin: Double,
    val rangeMax: Double,
    /** Kolejny kandydat (do informacji o niejednoznaczności). */
    val runnerUp: PeakObs?
)

/**
 * Silnik geometrii terenu: linia horyzontu, widoczność szczytów (linia wzroku),
 * rzutowanie promienia celownika na teren.
 */
class TerrainScene(
    val frame: ObserverFrame,
    private val elev: ElevationSource,
    val maxDist: Double,
    minStep: Double = 25.0,
    relStep: Double = 0.008,
    startDist: Double = 30.0
) {
    /** Wspólny harmonogram odległości próbek (gęsto blisko, rzadziej daleko). */
    val dist: DoubleArray
    private val sinD: DoubleArray
    private val cosD: DoubleArray
    private val delta: DoubleArray

    init {
        val list = ArrayList<Double>()
        var d = startDist
        while (d < maxDist) {
            list.add(d)
            d += max(minStep, d * relStep)
        }
        list.add(maxDist)
        dist = list.toDoubleArray()
        delta = DoubleArray(dist.size) { dist[it] / frame.radius }
        sinD = DoubleArray(dist.size) { sin(delta[it]) }
        cosD = DoubleArray(dist.size) { cos(delta[it]) }
    }

    /** Wysokość terenu [m n.p.m.] (NaN = brak danych). */
    fun elevationAt(lat: Double, lon: Double): Double = elev.elevation(lat, lon)

    /** Maksymalna pozorna elewacja terenu wzdłuż azymutu do odległości upTo [deg]. */
    fun maskAngle(azDeg: Double, upTo: Double, from: Double = 0.0): Double {
        val sa = sin(azDeg * Geo.DEG)
        val ca = cos(azDeg * Geo.DEG)
        val ll = DoubleArray(2)
        var maxA = -90.0
        for (j in dist.indices) {
            if (dist[j] >= upTo) break
            if (dist[j] < from) continue
            val a = sampleAngle(sa, ca, j, ll)
            if (!a.isNaN() && a > maxA) maxA = a
        }
        return maxA
    }

    /** Elewacja pozorna terenu w próbce j wzdłuż azymutu (NaN = brak danych). */
    private fun sampleAngle(sinAz: Double, cosAz: Double, j: Int, ll: DoubleArray): Double {
        frame.destinationFast(sinAz, cosAz, sinD[j], cosD[j], ll)
        val h = elev.elevation(ll[0], ll[1])
        if (h.isNaN()) return Double.NaN
        return frame.apparentElevationFast(sinD[j], cosD[j], delta[j], h)
    }

    private fun angleAtDistance(sinAz: Double, cosAz: Double, d: Double, ll: DoubleArray, hOut: DoubleArray?): Double {
        val de = d / frame.radius
        val sd = sin(de)
        val cd = cos(de)
        frame.destinationFast(sinAz, cosAz, sd, cd, ll)
        val h = elev.elevation(ll[0], ll[1])
        if (hOut != null) hOut[0] = h
        if (h.isNaN()) return Double.NaN
        return frame.apparentElevationFast(sd, cd, de, h)
    }

    /**
     * Linia horyzontu dla pełnych 360°.
     * @param progress wywoływane z postępem 0..1
     */
    fun computeSkyline(
        azStepDeg: Double = 0.2,
        progress: ((Float) -> Unit)? = null,
        cancelled: (() -> Boolean)? = null
    ): Skyline {
        val n = (360.0 / azStepDeg).toInt()
        val ang = FloatArray(n)
        val dst = FloatArray(n)
        val ll = DoubleArray(2)
        for (i in 0 until n) {
            if (cancelled?.invoke() == true) break
            val az = i * azStepDeg * Geo.DEG
            val sa = sin(az)
            val ca = cos(az)
            var best = -90.0
            var bestD = 0.0
            for (j in dist.indices) {
                val a = sampleAngle(sa, ca, j, ll)
                if (!a.isNaN() && a > best) {
                    best = a
                    bestD = dist[j]
                }
            }
            ang[i] = best.toFloat()
            dst[i] = bestD.toFloat()
            if (progress != null && i % 60 == 0) progress(i.toFloat() / n)
        }
        progress?.invoke(1f)
        return Skyline(azStepDeg, ang, dst)
    }

    /**
     * Obserwacja szczytu i test linii wzroku.
     * Wysokość: tag ele z OSM (prawdziwy wierzchołek); gdy brak – DEM.
     */
    fun observePeak(p: Peak): PeakObs? {
        val inv = frame.inverse(p.lat, p.lon)
        val d = inv[0]
        if (d > maxDist || d < 50.0) return null
        val az = inv[1]
        val demH = elev.elevation(p.lat, p.lon)
        val h = when {
            !p.ele.isNaN() -> p.ele
            !demH.isNaN() -> demH
            else -> return null
        }
        val peakAngle = frame.apparentElevation(d, h)
        // Wyklucz otoczenie samego wierzchołka (zbocza szczytu w DEM)
        val limit = d - max(80.0, d * 0.015)
        val sa = sin(az * Geo.DEG)
        val ca = cos(az * Geo.DEG)
        val ll = DoubleArray(2)
        var maxA = -90.0
        for (j in dist.indices) {
            if (dist[j] >= limit) break
            val a = sampleAngle(sa, ca, j, ll)
            if (!a.isNaN() && a > maxA) maxA = a
        }
        val margin = peakAngle - maxA
        val vis = when {
            margin >= 0.0 -> Visibility.VISIBLE
            margin > -0.15 -> Visibility.MARGINAL
            else -> Visibility.HIDDEN
        }
        return PeakObs(p, h, az, peakAngle, d, margin, vis)
    }

    /**
     * Rzut promienia (azymut, pozorna elewacja) na teren.
     * Zwraca pierwszy punkt, w którym linia wzroku przecina powierzchnię.
     */
    fun raycast(azDeg: Double, elDeg: Double): TerrainHit? {
        val sa = sin(azDeg * Geo.DEG)
        val ca = cos(azDeg * Geo.DEG)
        val ll = DoubleArray(2)
        var prevD = 0.0
        for (j in dist.indices) {
            val a = sampleAngle(sa, ca, j, ll)
            if (a.isNaN()) {
                prevD = dist[j]
                continue
            }
            if (a >= elDeg) {
                // bisekcja pomiędzy prevD i dist[j]
                var lo = prevD
                var hi = dist[j]
                val hBuf = DoubleArray(1)
                repeat(14) {
                    val mid = 0.5 * (lo + hi)
                    val am = angleAtDistance(sa, ca, mid, ll, null)
                    if (!am.isNaN() && am >= elDeg) hi = mid else lo = mid
                }
                angleAtDistance(sa, ca, hi, ll, hBuf)
                return TerrainHit(ll[0], ll[1], hBuf[0], hi, Geo.normDeg(azDeg), elDeg)
            }
            prevD = dist[j]
        }
        return null
    }

    /**
     * Identyfikacja tego, co wskazał użytkownik.
     *
     * Model probabilistyczny: każdy szczyt ma wiarygodność
     * L = exp(-0.5 (sep/σ)^2) * w(widoczność), gdzie σ łączy niepewność orientacji,
     * GPS (zależną od odległości) i wskazania palcem. Pewność = L_best / (ΣL + L_teren).
     *
     * @param sigmaOrientDeg niepewność orientacji (1σ) [deg]
     * @param gpsAccuracyM dokładność pozycji [m]
     * @param pointingTolDeg tolerancja wskazania (np. rozmiar palca) [deg]
     */
    fun identify(
        azDeg: Double,
        elDeg: Double,
        peaks: List<PeakObs>,
        sigmaOrientDeg: Double,
        gpsAccuracyM: Double,
        pointingTolDeg: Double
    ): Identification {
        val hit = raycast(azDeg, elDeg)
        // promień niżej trafia bliżej, wyżej – dalej (albo w niebo)
        val near = if (hit != null) raycast(azDeg, elDeg - sigmaOrientDeg) else null
        val far = if (hit != null) raycast(azDeg, elDeg + sigmaOrientDeg) else null

        var best: PeakObs? = null
        var bestL = 0.0
        var bestSep = Double.MAX_VALUE
        var second: PeakObs? = null
        var secondL = 0.0
        var sumL = 0.0
        for (p in peaks) {
            if (p.visibility == Visibility.HIDDEN) continue
            val sep = Geo.angularSeparation(azDeg, elDeg, p.azimuth, p.elevation)
            if (sep > 15.0) continue
            val gpsDeg = Math.toDegrees(kotlin.math.atan2(gpsAccuracyM, p.distance))
            val s2 = sigmaOrientDeg * sigmaOrientDeg + gpsDeg * gpsDeg + pointingTolDeg * pointingTolDeg
            var l = exp(-0.5 * sep * sep / s2)
            l *= if (p.visibility == Visibility.VISIBLE) 1.0 else 0.5
            // zgodność odległości z dalmierzem podnosi wiarygodność
            if (hit != null) {
                val rel = kotlin.math.abs(hit.distance - p.distance) / p.distance
                l *= if (rel < 0.1) 1.5 else 1.0
            }
            sumL += l
            if (l > bestL) {
                second = best; secondL = bestL
                best = p; bestL = l; bestSep = sep
            } else if (l > secondL) {
                second = p; secondL = l
            }
        }
        // Hipoteza "to nie jest żaden szczyt z bazy" (np. grań, przełęcz)
        val lNone = exp(-0.5 * 2.5 * 2.5)
        val conf = if (best != null) bestL / (sumL + lNone) else 0.0
        val chosen = if (best != null && conf >= 0.25) best else null

        val rMin = if (hit == null) Double.NaN else min(near?.distance ?: hit.distance, hit.distance)
        val rMax = if (hit == null) Double.NaN else max(far?.distance ?: Double.POSITIVE_INFINITY, hit.distance)
        val terrainConf = if (hit != null && rMax.isFinite()) {
            (1.0 - (rMax - rMin) / (2.0 * hit.distance)).coerceIn(0.0, 1.0)
        } else 0.0

        return Identification(
            peak = chosen,
            hit = hit,
            confidence = if (chosen != null) conf else terrainConf,
            separation = if (chosen != null) bestSep else Double.NaN,
            rangeMin = rMin,
            rangeMax = rMax,
            runnerUp = if (chosen != null) second else null
        )
    }
}
