package pl.terrahud.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stałe i proste funkcje geodezyjne (WGS84).
 * Kod jest czystym Kotlinem (bez Androida) – testowalny na JVM.
 */
object Geo {
    const val WGS84_A = 6378137.0
    const val WGS84_F = 1.0 / 298.257223563
    const val WGS84_E2 = WGS84_F * (2 - WGS84_F)
    const val DEG = PI / 180.0
    const val RAD = 180.0 / PI

    /** Średni promień Gaussa sqrt(M*N) dla szerokości geodezyjnej [m]. */
    fun gaussianRadius(latDeg: Double): Double {
        val s = sin(latDeg * DEG)
        val w = 1.0 - WGS84_E2 * s * s
        val m = WGS84_A * (1.0 - WGS84_E2) / (w * sqrt(w))
        val n = WGS84_A / sqrt(w)
        return sqrt(m * n)
    }

    /** Normalizacja kąta do [0, 360). */
    fun normDeg(a: Double): Double {
        var x = a % 360.0
        if (x < 0) x += 360.0
        return x
    }

    /** Różnica kątów a-b w zakresie [-180, 180). */
    fun angleDiff(a: Double, b: Double): Double {
        var d = (a - b) % 360.0
        if (d >= 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    /** Wektor jednostkowy ENU dla azymutu i elewacji (stopnie). */
    fun dirFromAzEl(azDeg: Double, elDeg: Double): Vec3 {
        val az = azDeg * DEG
        val el = elDeg * DEG
        val ce = cos(el)
        return Vec3(ce * sin(az), ce * cos(az), sin(el))
    }

    /** Azymut [0,360) i elewacja [deg] wektora ENU. */
    fun azElFromDir(v: Vec3): DoubleArray {
        val n = v.norm()
        val az = normDeg(atan2(v.x, v.y) * RAD)
        val el = asin((v.z / n).coerceIn(-1.0, 1.0)) * RAD
        return doubleArrayOf(az, el)
    }

    /** Kąt pomiędzy dwoma kierunkami (az/el) w stopniach. */
    fun angularSeparation(az1: Double, el1: Double, az2: Double, el2: Double): Double {
        val a = dirFromAzEl(az1, el1)
        val b = dirFromAzEl(az2, el2)
        // atan2(|a×b|, a·b) – stabilne numerycznie także dla małych kątów
        val c = a.cross(b).norm()
        val d = a.dot(b)
        return abs(atan2(c, d)) * RAD
    }

    /** Współrzędne geodezyjne -> ECEF [m]. */
    fun toEcef(latDeg: Double, lonDeg: Double, h: Double): DoubleArray {
        val p = latDeg * DEG
        val l = lonDeg * DEG
        val sp = sin(p)
        val cp = cos(p)
        val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sp * sp)
        return doubleArrayOf((n + h) * cp * cos(l), (n + h) * cp * sin(l), (n * (1.0 - WGS84_E2) + h) * sp)
    }

    private val B = WGS84_A * (1.0 - WGS84_F)
    private val EP2 = WGS84_E2 / (1.0 - WGS84_E2)

    /** ECEF -> szerokość/długość geodezyjna (metoda Bowringa, błąd < 1 mm przy h < 10 km). */
    fun ecefToLatLon(x: Double, y: Double, z: Double, out: DoubleArray) {
        val p = sqrt(x * x + y * y)
        val th = atan2(z * WGS84_A, p * B)
        val st = sin(th)
        val ct = cos(th)
        val lat = atan2(z + EP2 * B * st * st * st, p - WGS84_E2 * WGS84_A * ct * ct * ct)
        out[0] = lat * RAD
        out[1] = atan2(y, x) * RAD
    }

    fun formatLat(lat: Double): String =
        String.format(java.util.Locale.US, "%.5f° %s", abs(lat), if (lat >= 0) "N" else "S")

    fun formatLon(lon: Double): String =
        String.format(java.util.Locale.US, "%.5f° %s", abs(lon), if (lon >= 0) "E" else "W")
}

/** Lekki niemutowalny wektor 3D. */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm() = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val n = norm()
        return if (n > 0) Vec3(x / n, y / n, z / n) else this
    }
}

/** Wynik obserwacji punktu z pozycji obserwatora. */
data class Observation(
    val azimuth: Double,      // azymut geograficzny [deg]
    val elevation: Double,    // pozorna elewacja (z refrakcją) [deg]
    val distance: Double,     // odległość po powierzchni Ziemi [m]
    val slantRange: Double    // odległość skośna (w linii prostej) [m]
)

/**
 * Geometria obserwacji wokół obserwatora.
 *
 * Kierunki i położenie w poziomie liczone są DOKŁADNIE na elipsoidzie WGS84
 * (ECEF -> lokalny układ ENU), więc azymut jest zgodny z elipsoidą.
 * Geometria pionowa (spadek krzywizny) używa promienia Gaussa – różnica względem
 * promienia w danym azymucie daje < 0.002° elewacji przy 150 km.
 *
 * Uwzględnia: krzywiznę Ziemi oraz refrakcję atmosferyczną (współczynnik k).
 *
 * Wysokości: wszystkie wysokości (DEM, OSM, obserwator) są w tym samym układzie
 * (n.p.m.), więc wolnozmienne przesunięcie geoidy praktycznie się znosi.
 */
class ObserverFrame(
    val lat: Double,
    val lon: Double,
    /** Wysokość oczu/aparatu obserwatora n.p.m. [m] */
    val height: Double,
    val refractionK: Double = 0.13
) {
    val radius: Double = Geo.gaussianRadius(lat)

    // punkt obserwatora na elipsoidzie (h = 0) i baza ENU w ECEF
    private val o: DoubleArray = Geo.toEcef(lat, lon, 0.0)
    private val ex: Double; private val ey: Double; private val ez: Double
    private val nx: Double; private val ny: Double; private val nz: Double
    private val ux: Double; private val uy: Double; private val uz: Double

    init {
        val p = lat * Geo.DEG
        val l = lon * Geo.DEG
        val sp = sin(p); val cp = cos(p); val sl = sin(l); val cl = cos(l)
        ex = -sl; ey = cl; ez = 0.0
        nx = -sp * cl; ny = -sp * sl; nz = cp
        ux = cp * cl; uy = cp * sl; uz = sp
    }

    /** Odległość po powierzchni [m] i azymut [deg] do punktu (elipsoida). */
    fun inverse(lat2: Double, lon2: Double): DoubleArray {
        val q = Geo.toEcef(lat2, lon2, 0.0)
        val dx = q[0] - o[0]; val dy = q[1] - o[1]; val dz = q[2] - o[2]
        val e = dx * ex + dy * ey + dz * ez
        val n = dx * nx + dy * ny + dz * nz
        val chord = sqrt(dx * dx + dy * dy + dz * dz)
        val arc = 2.0 * radius * asin((chord / (2.0 * radius)).coerceAtMost(1.0))
        val az = Geo.normDeg(atan2(e, n) * Geo.RAD)
        return doubleArrayOf(arc, az)
    }

    /** Punkt docelowy dla azymutu i odległości po powierzchni. out = [lat, lon]. */
    fun destination(azDeg: Double, dist: Double, out: DoubleArray) {
        val th = azDeg * Geo.DEG
        val d = dist / radius
        destinationFast(sin(th), cos(th), sin(d), cos(d), out)
    }

    /** Wersja z przeliczonymi sin/cos azymutu i kąta środkowego. */
    fun destinationFast(sinAz: Double, cosAz: Double, sinD: Double, cosD: Double, out: DoubleArray) {
        val e = radius * sinD * sinAz
        val n = radius * sinD * cosAz
        val u = -radius * (1.0 - cosD)
        val x = o[0] + e * ex + n * nx + u * ux
        val y = o[1] + e * ey + n * ny + u * uy
        val z = o[2] + e * ez + n * nz + u * uz
        Geo.ecefToLatLon(x, y, z, out)
    }

    /** Pozorna elewacja [deg] punktu na wysokości h w odległości dist. */
    fun apparentElevation(dist: Double, h: Double): Double {
        val delta = dist / radius
        return apparentElevationFast(sin(delta), cos(delta), delta, h)
    }

    fun apparentElevationFast(sinD: Double, cosD: Double, delta: Double, h: Double): Double {
        val rt = radius + h
        val ro = radius + height
        val el = atan2(rt * cosD - ro, rt * sinD)
        return (el + refractionK * delta * 0.5) * Geo.RAD
    }

    /** Odległość skośna [m]. */
    fun slantRange(dist: Double, h: Double): Double {
        val delta = dist / radius
        val rt = radius + h
        val ro = radius + height
        return sqrt(rt * rt + ro * ro - 2 * rt * ro * cos(delta))
    }

    fun observe(lat2: Double, lon2: Double, h2: Double): Observation {
        val inv = inverse(lat2, lon2)
        return Observation(inv[1], apparentElevation(inv[0], h2), inv[0], slantRange(inv[0], h2))
    }
}
