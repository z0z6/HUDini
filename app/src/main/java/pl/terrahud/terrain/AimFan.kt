package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.map.Cover
import pl.terrahud.map.MapModel
import pl.terrahud.map.MapSample
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Zbiór możliwych punktów, w które celuje użytkownik, z wagami (suma = 1 - sky). */
class GroundSamples(
    val n: Int,
    val lat: DoubleArray, val lon: DoubleArray, val dist: DoubleArray, val h: DoubleArray, val w: DoubleArray,
    /** Prawdopodobieństwo, że celownik mija teren (niebo). */
    val sky: Double,
    /** Trafienie osi celownika (bez błędów) lub null. */
    val center: TerrainHit?
) {
    /** Kwantyl odległości trafienia (tylko próbki, które trafiły w teren). */
    fun distQuantile(q: Double): Double {
        if (n == 0) return Double.NaN
        val idx = (0 until n).sortedBy { dist[it] }
        val total = (0 until n).sumOf { w[it] }
        var s = 0.0
        for (i in idx) { s += w[i]; if (s >= q * total) return dist[i] }
        return dist[idx.last()]
    }
}

/**
 * Rzut wiązki celowania na powierzchnię z pokryciem (teren + las + budynki).
 *
 * Zamiast jednego promienia liczony jest wachlarz kierunków ważony rozkładem normalnym błędów:
 * kursu, pochylenia i wysokości obserwatora. Dla każdego azymutu wystarcza jeden przebieg po
 * profilu terenu – wszystkie elewacje odczytuje się z rosnącego maksimum kąta.
 */
object AimFan {
    private const val SIGMAS = 2.6
    /**
     * Model wysokości (~30 m) zaokrągla krawędzie, więc grunt tuż przed obserwatorem potrafi
     * „zasłonić” dolinę, którą w rzeczywistości widać. Sam grunt bliżej niż 120 m nie zatrzymuje
     * promienia; budynki – tak.
     */
    const val NEAR_SKIP = 120.0

    fun cast(
        frame: ObserverFrame, elev: ElevationSource, map: MapModel?,
        azDeg: Double, elDeg: Double, sigmaAz: Double, sigmaEl: Double,
        maxDist: Double, nAz: Int = 25, nEl: Int = 25, sigmaH: Double = 3.0
    ): GroundSamples {
        val azN = nodes(nAz)
        val elN = nodes(nEl)
        val azW = weights(azN)
        val elW = weights(elN)
        // błąd wysokości: kwadratura Gaussa-Hermite'a z 3 węzłami
        val hN = if (sigmaH > 0) doubleArrayOf(-sqrt(3.0), 0.0, sqrt(3.0)) else doubleArrayOf(0.0)
        val hW = if (sigmaH > 0) doubleArrayOf(1 / 6.0, 2 / 3.0, 1 / 6.0) else doubleArrayOf(1.0)
        val hMid = hN.size / 2

        val cap = nAz * nEl * hN.size
        val la = DoubleArray(cap); val lo = DoubleArray(cap); val dd = DoubleArray(cap)
        val hh = DoubleArray(cap); val ww = DoubleArray(cap)
        var n = 0
        var sky = 0.0
        var center: TerrainHit? = null

        val els = DoubleArray(nEl) { elDeg + elN[it] * sigmaEl }
        val ll = DoubleArray(2)
        val sm = MapSample()
        val steps = schedule(maxDist)
        val next = IntArray(hN.size)
        val prevA = DoubleArray(hN.size)

        for (ia in 0 until nAz) {
            val az = azDeg + azN[ia] * sigmaAz
            val sa = sin(az * Geo.DEG)
            val ca = cos(az * Geo.DEG)
            val cur = map?.cursor()
            next.fill(0)
            prevA.fill(-90.0)
            var prevD = 0.0
            // stoisz w lesie / w budynku: pokrycie liczy się dopiero po wyjściu na otwarte
            var open = false
            for (d in steps) {
                val de = d / frame.radius
                val sd = sin(de)
                val cd = cos(de)
                frame.destinationFast(sa, ca, sd, cd, ll)
                val g = elev.elevation(ll[0], ll[1])
                if (g.isNaN()) { prevD = d; prevA.fill(-90.0); continue }
                var ch = 0.0
                if (cur != null) {
                    cur.sample(ll[0], ll[1], sm)
                    ch = sm.height()
                    if (!open) { if (d > 40 && ch < 2.5) open = true; ch = 0.0 }
                }
                val building = ch > 0 && sm.obj?.isBuilding == true
                val aG = frame.apparentElevationFast(sd, cd, de, g)
                val aS = if (ch > 0) frame.apparentElevationFast(sd, cd, de, g + ch) else aG
                val c2 = cos(aG * Geo.DEG).let { it * it }
                // błąd DEM jest lokalnie wspólny dla obserwatora i celu – narasta z odległością
                val k = sigmaH * d / (d + 300.0) / d * c2 * Geo.RAD
                var done = true
                for (s in hN.indices) {
                    val shift = -hN[s] * k
                    val ground = aG + shift
                    val top = aS + shift
                    while ((d >= NEAR_SKIP || building) && next[s] < nEl && els[next[s]] <= top) {
                        val e = els[next[s]]
                        val hd = if (e > ground || ground <= prevA[s]) d
                        else prevD + (d - prevD) * ((e - prevA[s]) / (ground - prevA[s])).coerceIn(0.0, 1.0)
                        val w = azW[ia] * elW[next[s]] * hW[s]
                        if (hd != d) { frame.destination(az, hd, ll); hh[n] = elev.elevation(ll[0], ll[1]) }
                        else { frame.destinationFast(sa, ca, sd, cd, ll); hh[n] = g }
                        if (hh[n].isNaN()) hh[n] = g
                        la[n] = ll[0]; lo[n] = ll[1]; dd[n] = hd; ww[n] = w
                        if (ia == nAz / 2 && next[s] == nEl / 2 && s == hMid)
                            center = TerrainHit(ll[0], ll[1], hh[n], hd, Geo.normDeg(azDeg), elDeg)
                        n++
                        next[s]++
                    }
                    prevA[s] = ground
                    if (next[s] < nEl) done = false
                }
                prevD = d
                if (done) break
            }
            for (s in hN.indices) for (e in next[s] until nEl) sky += azW[ia] * elW[e] * hW[s]
        }
        return GroundSamples(n, la, lo, dd, hh, ww, sky, center)
    }

    /** Próbki z rozkładu normalnego wokół punktu (wynik triangulacji). */
    fun around(
        frame: ObserverFrame, elev: ElevationSource, lat: Double, lon: Double,
        sigmaMajor: Double, sigmaMinor: Double, axisAzDeg: Double, nodes: Int = 21
    ): GroundSamples {
        val x = nodes(nodes)
        val w = weights(x)
        val cap = nodes * nodes
        val la = DoubleArray(cap); val lo = DoubleArray(cap); val dd = DoubleArray(cap)
        val hh = DoubleArray(cap); val ww = DoubleArray(cap)
        val kx = 111_320.0 * cos(lat * Geo.DEG)
        val s = sin(axisAzDeg * Geo.DEG)
        val c = cos(axisAzDeg * Geo.DEG)
        var n = 0
        for (i in 0 until nodes) for (j in 0 until nodes) {
            val a = x[i] * sigmaMajor
            val b = x[j] * sigmaMinor
            la[n] = lat + (a * c - b * s) / 111_320.0
            lo[n] = lon + (a * s + b * c) / kx
            dd[n] = frame.inverse(la[n], lo[n])[0]
            hh[n] = elev.elevation(la[n], lo[n]).let { if (it.isNaN()) 0.0 else it }
            ww[n] = w[i] * w[j]
            n++
        }
        val inv = frame.inverse(lat, lon)
        val h = elev.elevation(lat, lon)
        val center = TerrainHit(lat, lon, h, inv[0], inv[1], frame.apparentElevation(inv[0], if (h.isNaN()) 0.0 else h))
        return GroundSamples(n, la, lo, dd, hh, ww, 0.0, center)
    }

    /** Krok 5 m blisko (żeby nie przeskoczyć budynku), 0,3% odległości dalej. */
    private fun schedule(maxDist: Double): DoubleArray {
        val l = ArrayList<Double>(1600)
        var d = 5.0
        while (d < maxDist) { l.add(d); d += max(5.0, min(d * 0.003, 120.0)) }
        l.add(maxDist)
        return l.toDoubleArray()
    }

    private fun nodes(n: Int) = if (n == 1) doubleArrayOf(0.0) else DoubleArray(n) { -SIGMAS + 2 * SIGMAS * it / (n - 1) }

    private fun weights(x: DoubleArray): DoubleArray {
        val w = DoubleArray(x.size) { exp(-0.5 * x[it] * x[it]) }
        val s = w.sum()
        return DoubleArray(w.size) { w[it] / s }
    }
}
