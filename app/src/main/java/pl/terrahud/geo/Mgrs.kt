package pl.terrahud.geo

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Współrzędne UTM. */
data class Utm(val zone: Int, val band: Char, val easting: Double, val northing: Double)

/**
 * Konwersja WGS84 -> UTM -> MGRS (siatka wojskowa NATO), dokładność 1 m.
 * Formuły Snydera (USGS PP 1395), błąd < 1 mm w obrębie strefy.
 */
object Mgrs {
    private const val K0 = 0.9996
    private const val BANDS = "CDEFGHJKLMNPQRSTUVWX"
    private val COL_SETS = arrayOf("ABCDEFGH", "JKLMNPQR", "STUVWXYZ")
    private const val ROW_LETTERS = "ABCDEFGHJKLMNPQRSTUV"

    fun zoneFor(lat: Double, lon: Double): Int {
        var zone = floor((lon + 180.0) / 6.0).toInt() + 1
        if (zone > 60) zone = 60
        // Wyjątek Norwegii
        if (lat >= 56.0 && lat < 64.0 && lon >= 3.0 && lon < 12.0) zone = 32
        // Wyjątki Svalbardu
        if (lat >= 72.0 && lat < 84.0) {
            zone = when {
                lon >= 0.0 && lon < 9.0 -> 31
                lon >= 9.0 && lon < 21.0 -> 33
                lon >= 21.0 && lon < 33.0 -> 35
                lon >= 33.0 && lon < 42.0 -> 37
                else -> zone
            }
        }
        return zone
    }

    fun bandFor(lat: Double): Char {
        val idx = floor((lat + 80.0) / 8.0).toInt().coerceIn(0, BANDS.length - 1)
        return BANDS[idx]
    }

    fun toUtm(lat: Double, lon: Double): Utm {
        val zone = zoneFor(lat, lon)
        val lon0 = ((zone - 1) * 6 - 180 + 3) * Geo.DEG
        val phi = lat * Geo.DEG
        val lam = lon * Geo.DEG
        val a = Geo.WGS84_A
        val e2 = Geo.WGS84_E2
        val e4 = e2 * e2
        val e6 = e4 * e2
        val ep2 = e2 / (1 - e2)

        val sinPhi = sin(phi)
        val cosPhi = cos(phi)
        val tanPhi = tan(phi)
        val n = a / sqrt(1 - e2 * sinPhi * sinPhi)
        val t = tanPhi * tanPhi
        val c = ep2 * cosPhi * cosPhi
        val aa = cosPhi * (lam - lon0)
        val m = a * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi
                - (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * sin(2 * phi)
                + (15 * e4 / 256 + 45 * e6 / 1024) * sin(4 * phi)
                - (35 * e6 / 3072) * sin(6 * phi))

        val a2 = aa * aa
        val a3 = a2 * aa
        val a4 = a3 * aa
        val a5 = a4 * aa
        val a6 = a5 * aa
        val easting = K0 * n * (aa + (1 - t + c) * a3 / 6 +
                (5 - 18 * t + t * t + 72 * c - 58 * ep2) * a5 / 120) + 500000.0
        var northing = K0 * (m + n * tanPhi * (a2 / 2 + (5 - t + 9 * c + 4 * c * c) * a4 / 24 +
                (61 - 58 * t + t * t + 600 * c - 330 * ep2) * a6 / 720))
        if (lat < 0) northing += 10000000.0
        return Utm(zone, bandFor(lat), easting, northing)
    }

    /** Pełny zapis MGRS z dokładnością 1 m, np. "34U DA 12345 67890". */
    fun format(lat: Double, lon: Double): String {
        if (lat < -80.0 || lat > 84.0) return "MGRS n/d (UPS)"
        val u = toUtm(lat, lon)
        val colIdx = floor(u.easting / 100000.0).toInt()           // 1..8
        val colSet = COL_SETS[(u.zone - 1) % 3]
        val colLetter = colSet[(colIdx - 1).coerceIn(0, 7)]
        var rowIdx = floor(u.northing / 100000.0).toInt() % 20
        if (u.zone % 2 == 0) rowIdx = (rowIdx + 5) % 20
        val rowLetter = ROW_LETTERS[rowIdx]
        val e = floor(u.easting % 100000.0).toInt()
        val nn = floor(u.northing % 100000.0).toInt()
        return String.format(
            java.util.Locale.US, "%02d%c %c%c %05d %05d",
            u.zone, u.band, colLetter, rowLetter, e, nn
        )
    }
}
