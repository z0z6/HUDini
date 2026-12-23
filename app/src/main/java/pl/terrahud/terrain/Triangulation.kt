package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Jeden namiar: skąd i w jakim kierunku. */
data class Sighting(
    val lat: Double, val lon: Double, val height: Double,
    /** Dokładność pozycji [m]. */
    val posSigma: Double,
    val azimuth: Double, val elevation: Double,
    val sigmaAz: Double, val sigmaEl: Double,
    /** Celownik wyraźnie poniżej linii terenu – elewacja też mówi, jak daleko jest cel. */
    val onGround: Boolean
)

/** Wynik triangulacji. */
data class Fix(
    val lat: Double, val lon: Double,
    /** Półosie elipsy błędu 1σ [m] i azymut dłuższej osi. */
    val sigmaMajor: Double, val sigmaMinor: Double, val axisAz: Double,
    /** Największy kąt przecięcia namiarów [deg]. */
    val crossing: Double,
    /** Średni błąd dopasowania w jednostkach σ (dla ≥3 namiarów; >2 = namiary na różne cele). */
    val misfit: Double,
    /** Wysokość wskazanego punktu n.p.m. z kątów pionowych [m] i jej σ. */
    val height: Double, val heightSigma: Double,
    val count: Int
)

sealed class FixResult {
    data class Ok(val fix: Fix) : FixResult()
    data class Fail(val reason: String) : FixResult()
}

/**
 * Triangulacja: przecięcie namiarów z kilku stanowisk metodą najmniejszych kwadratów
 * (Gauss-Newton z tłumieniem, azymuty na elipsoidzie). Waga każdego namiaru uwzględnia błąd kursu
 * i GPS. Dla celów na ziemi dochodzi zgodność kąta pionowego z modelem terenu.
 */
object Triangulator {
    const val MIN_CROSSING = 2.0

    /**
     * Najpierw same azymuty; zgodność z terenem dokładamy tylko wtedy, gdy nie kłóci się z nimi
     * (celem mógł być np. wierzchołek masztu, a nie punkt na ziemi).
     */
    fun solveRobust(obs: List<Sighting>, elev: ElevationSource?): FixResult {
        val a = solve(obs, null)
        if (a !is FixResult.Ok || elev == null || obs.none { it.onGround }) return a
        val b = solve(obs, elev)
        if (b !is FixResult.Ok || b.fix.misfit > 1.5) return a
        val dn = (b.fix.lat - a.fix.lat) * 111_320.0
        val de = (b.fix.lon - a.fix.lon) * 111_320.0 * cos(a.fix.lat * Geo.DEG)
        val ax = a.fix.axisAz * Geo.DEG
        val u = (dn * cos(ax) + de * sin(ax)) / a.fix.sigmaMajor
        val v = (-dn * sin(ax) + de * cos(ax)) / max(a.fix.sigmaMinor, 1.0)
        return if (u * u + v * v < 6.0) b else a
    }

    fun solve(obs: List<Sighting>, elev: ElevationSource?, maxDist: Double = 80_000.0): FixResult {
        if (obs.size < 2) return FixResult.Fail("Potrzebne są co najmniej dwa namiary")
        val frames = obs.map { ObserverFrame(it.lat, it.lon, it.height) }

        // punkt startowy: para namiarów o najlepszym kącie przecięcia
        var bi = 0; var bj = 1; var cross = -1.0
        for (i in obs.indices) for (j in i + 1 until obs.size) {
            val c = abs(sin(Geo.angleDiff(obs[i].azimuth, obs[j].azimuth) * Geo.DEG))
            if (c > cross) { cross = c; bi = i; bj = j }
        }
        val crossDeg = Math.toDegrees(kotlin.math.asin(cross.coerceIn(0.0, 1.0)))
        if (crossDeg < MIN_CROSSING) return FixResult.Fail("Namiary prawie równoległe – odejdź dalej w bok")
        val sig = hypot(obs[bi].sigmaAz, obs[bj].sigmaAz)
        if (crossDeg < 1.2 * sig) return FixResult.Fail("Kąt przecięcia mniejszy niż błąd kompasu – odejdź dalej w bok albo skalibruj")
        val inv = frames[bi].inverse(obs[bj].lat, obs[bj].lon)
        val bx = inv[0] * sin(inv[1] * Geo.DEG)
        val by = inv[0] * cos(inv[1] * Geo.DEG)
        val a1 = obs[bi].azimuth * Geo.DEG
        val a2 = obs[bj].azimuth * Geo.DEG
        val det = sin(a1) * cos(a2) - cos(a1) * sin(a2)
        val t1 = (bx * cos(a2) - by * sin(a2)) / det
        val t2 = (bx * cos(a1) - by * sin(a1)) / det
        if (t1 <= 0 || t2 <= 0) return FixResult.Fail("Namiary rozchodzą się – czy oba są na ten sam cel?")
        if (t1 > maxDist) return FixResult.Fail("Przecięcie poza zasięgiem – odejdź dalej w bok")
        val ll = DoubleArray(2)
        frames[bi].destination(obs[bi].azimuth, t1, ll)
        var lat = ll[0]
        var lon = ll[1]

        val useEl = elev != null
        var lambda = 1e-3
        var cur = linearize(obs, frames, elev, useEl, lat, lon)
        for (it in 0 until 40) {
            val m11 = cur.a11 * (1 + lambda); val m22 = cur.a22 * (1 + lambda)
            val dt = m11 * m22 - cur.a12 * cur.a12
            if (dt <= 0) break
            val de = (m22 * cur.b1 - cur.a12 * cur.b2) / dt
            val dn = (m11 * cur.b2 - cur.a12 * cur.b1) / dt
            val nLat = lat + dn / 111_320.0
            val nLon = lon + de / (111_320.0 * cos(lat * Geo.DEG))
            val nx = linearize(obs, frames, elev, useEl, nLat, nLon)
            if (nx.cost < cur.cost) {
                lat = nLat; lon = nLon; cur = nx
                lambda = max(lambda / 5, 1e-9)
                if (hypot(de, dn) < 0.05) break
            } else { lambda *= 8; if (lambda > 1e8) break }
        }

        for (i in obs.indices) {
            val az = frames[i].inverse(lat, lon)[1]
            if (abs(Geo.angleDiff(az, obs[i].azimuth)) > 90) return FixResult.Fail("Namiary rozchodzą się – czy oba są na ten sam cel?")
        }
        // kowariancja = (JᵀWJ)⁻¹, powiększona, gdy namiary do siebie nie pasują
        val dt = cur.a11 * cur.a22 - cur.a12 * cur.a12
        if (dt <= 0) return FixResult.Fail("Układ nieoznaczony – odejdź dalej w bok")
        val dof = cur.count - 2
        val chi = if (dof > 0) cur.cost / dof else 0.0
        val k = max(1.0, chi)
        val cee = cur.a22 / dt * k; val cnn = cur.a11 / dt * k; val cen = -cur.a12 / dt * k
        val tr = (cee + cnn) / 2
        val df = sqrt(((cee - cnn) / 2).let { it * it } + cen * cen)
        val axis = 0.5 * atan2(2 * cen, cnn - cee) * Geo.RAD

        var sw = 0.0; var sh = 0.0
        for (i in obs.indices) {
            val d = frames[i].inverse(lat, lon)[0]
            val s = hypot(d * obs[i].sigmaEl * Geo.DEG, 4.0)
            val h = heightAt(frames[i], d, obs[i].elevation)
            sw += 1 / (s * s); sh += h / (s * s)
        }
        return FixResult.Ok(Fix(
            lat, lon, sqrt(tr + df), sqrt(max(tr - df, 0.0)), Geo.normDeg(axis),
            crossDeg, sqrt(chi), sh / sw, sqrt(1 / sw), obs.size
        ))
    }

    private class Lin(val a11: Double, val a12: Double, val a22: Double, val b1: Double, val b2: Double, val cost: Double, val count: Int)

    private fun linearize(obs: List<Sighting>, fr: List<ObserverFrame>, elev: ElevationSource?, useEl: Boolean, lat: Double, lon: Double): Lin {
        var a11 = 0.0; var a12 = 0.0; var a22 = 0.0; var b1 = 0.0; var b2 = 0.0; var cost = 0.0; var n = 0
        fun add(je: Double, jn: Double, r: Double, s: Double) {
            val w = 1 / (s * s)
            a11 += w * je * je; a12 += w * je * jn; a22 += w * jn * jn
            b1 += w * je * r; b2 += w * jn * r; cost += w * r * r; n++
        }
        for (i in obs.indices) {
            val o = obs[i]
            val inv = fr[i].inverse(lat, lon)
            val d = max(inv[0], 1.0)
            val th = inv[1] * Geo.DEG
            val s = hypot(o.sigmaAz, o.posSigma / d * Geo.RAD)
            add(cos(th) / d * Geo.RAD, -sin(th) / d * Geo.RAD, Geo.angleDiff(o.azimuth, inv[1]), s)
            if (useEl && o.onGround && elev != null) {
                fun el(la: Double, lo: Double): Double {
                    val h = elev.elevation(la, lo)
                    return if (h.isNaN()) Double.NaN else fr[i].apparentElevation(fr[i].inverse(la, lo)[0], h)
                }
                val e0 = el(lat, lon)
                // pochodna po 40 m: wygładza szum modelu terenu
                val stE = 40 / (111_320.0 * cos(lat * Geo.DEG)); val stN = 40 / 111_320.0
                val ge = (el(lat, lon + stE) - el(lat, lon - stE)) / 80
                val gn = (el(lat + stN, lon) - el(lat - stN, lon)) / 80
                if (!e0.isNaN() && !ge.isNaN() && !gn.isNaN()) {
                    // 10 m: wysokość celu nad gruntem + błąd modelu terenu
                    add(ge, gn, o.elevation - e0, hypot(o.sigmaEl, 10.0 / d * Geo.RAD))
                }
            }
        }
        return Lin(a11, a12, a22, b1, b2, cost, n)
    }

    /** Wysokość n.p.m. punktu widzianego pod pozorną elewacją el z odległości d. */
    fun heightAt(f: ObserverFrame, d: Double, el: Double): Double {
        var h = f.height + d * kotlin.math.tan(el * Geo.DEG)
        repeat(4) {
            val e = f.apparentElevation(d, h)
            h += (el - e) * Geo.DEG * d / cos(e * Geo.DEG).let { c -> c * c }
        }
        return h
    }

    /** Ile metrów odejść w bok, żeby odległość do celu znać z błędem rel (np. 0,1 = 10%). */
    fun baselineFor(distance: Double, sigmaAz: Double, rel: Double = 0.1): Double =
        distance * max(sqrt(2.0) * sigmaAz * Geo.DEG / rel, 0.05)
}
