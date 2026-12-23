package pl.terrahud.ui

import android.location.Location
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Uśrednianie pozycji GPS, gdy użytkownik stoi w miejscu (ważone 1/σ²).
 * Zmniejsza szum pozycji o rząd kilku metrów – ważne dla bliskich celów.
 */
class LocationFilter {
    private val buf = ArrayDeque<Location>()

    /** Zwraca [lat, lon, dokładność_m]. */
    fun add(l: Location): DoubleArray {
        val last = buf.lastOrNull()
        val acc = if (l.hasAccuracy()) l.accuracy.toDouble().coerceAtLeast(1.0) else 30.0
        if (last != null && last.distanceTo(l) > 15.0 + acc) buf.clear()
        // powolny marsz: kolejne fixy są blisko siebie, ale średnia zostaje z tyłu (ważne przy triangulacji)
        val first = buf.firstOrNull()
        if (first != null && first.distanceTo(l) > 8.0 + acc) { while (buf.size > 3) buf.removeFirst() }
        if (l.hasSpeed() && l.speed > 1.0f) buf.clear()
        buf.addLast(l)
        while (buf.size > 30) buf.removeFirst()

        var sw = 0.0
        var sLat = 0.0
        var sLon = 0.0
        var minAcc = Double.MAX_VALUE
        for (x in buf) {
            val a = if (x.hasAccuracy()) x.accuracy.toDouble().coerceAtLeast(1.0) else 30.0
            val w = 1.0 / (a * a)
            sw += w
            sLat += x.latitude * w
            sLon += x.longitude * w
            if (a < minAcc) minAcc = a
        }
        // błędy GPS są skorelowane w czasie – nie zakładamy pełnego zysku z uśredniania
        val eff = max(minAcc * 0.6, 1.0 / sqrt(sw))
        return doubleArrayOf(sLat / sw, sLon / sw, eff)
    }

    fun clear() = buf.clear()
}
