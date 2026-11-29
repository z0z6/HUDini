package pl.terrahud.geo

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Pozycja Słońca (algorytm NOAA, dokładność ~0.01° w latach 1950–2050)
 * z poprawką refrakcji Bennetta – do kalibracji kursu na Słońce.
 */
object Sun {
    /** @return [azymut geograficzny, pozorna elewacja z refrakcją] w stopniach. */
    fun position(utcMillis: Long, lat: Double, lon: Double, pressureHpa: Double = 1010.0, tempC: Double = 10.0): DoubleArray {
        val jd = utcMillis / 86_400_000.0 + 2440587.5
        val t = (jd - 2451545.0) / 36525.0
        val l0 = Geo.normDeg(280.46646 + t * (36000.76983 + t * 0.0003032))
        val m = 357.52911 + t * (35999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val mr = m * Geo.DEG
        val c = sin(mr) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
                sin(2 * mr) * (0.019993 - 0.000101 * t) + sin(3 * mr) * 0.000289
        val trueLong = l0 + c
        val omega = (125.04 - 1934.136 * t) * Geo.DEG
        val lambda = (trueLong - 0.00569 - 0.00478 * sin(omega)) * Geo.DEG
        val eps0 = 23.0 + (26.0 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60.0) / 60.0
        val eps = (eps0 + 0.00256 * cos(omega)) * Geo.DEG
        val decl = asin(sin(eps) * sin(lambda))
        val y = tan(eps / 2) * tan(eps / 2)
        val l0r = l0 * Geo.DEG
        val eot = 4.0 * Geo.RAD * (y * sin(2 * l0r) - 2 * e * sin(mr) + 4 * e * y * sin(mr) * cos(2 * l0r) -
                0.5 * y * y * sin(4 * l0r) - 1.25 * e * e * sin(2 * mr))   // minuty
        val dayMs = utcMillis - floor(utcMillis / 86_400_000.0).toLong() * 86_400_000L
        val minutes = dayMs / 60_000.0
        val tst = minutes + eot + 4.0 * lon
        val ha = (tst / 4.0 - 180.0) * Geo.DEG
        val phi = lat * Geo.DEG
        val sinEl = sin(phi) * sin(decl) + cos(phi) * cos(decl) * cos(ha)
        val el = asin(sinEl.coerceIn(-1.0, 1.0)) * Geo.RAD
        val az = Geo.normDeg(atan2(sin(ha), cos(ha) * sin(phi) - tan(decl) * cos(phi)) * Geo.RAD + 180.0)
        return doubleArrayOf(az, el + refraction(el, pressureHpa, tempC))
    }

    /** Refrakcja astronomiczna (Bennett/Saemundsson) [deg] dla elewacji prawdziwej. */
    fun refraction(trueElDeg: Double, pressureHpa: Double = 1010.0, tempC: Double = 10.0): Double {
        if (trueElDeg < -2.0) return 0.0
        val h = trueElDeg
        val rArcMin = 1.02 / tan((h + 10.3 / (h + 5.11)) * Geo.DEG)
        return rArcMin / 60.0 * (pressureHpa / 1010.0) * (283.0 / (273.0 + tempC))
    }
}
