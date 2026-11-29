package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** Źródło wysokości terenu n.p.m. [m]; NaN = brak danych. */
fun interface ElevationSource {
    fun elevation(lat: Double, lon: Double): Double
}

/**
 * Jedna warstwa (poziom zoom) kafli Terrarium 256x256 w projekcji Web Mercator,
 * trzymana w siatce nx*ny. Wysokość liczona interpolacją dwuliniową.
 */
class TerrainLayer(
    val zoom: Int,
    val tx0: Int,
    val ty0: Int,
    val nx: Int,
    val ny: Int
) : ElevationSource {
    val tiles: Array<FloatArray?> = arrayOfNulls(nx * ny)
    private val worldPx = 256.0 * (1 shl zoom)

    fun setTile(tx: Int, ty: Int, data: FloatArray) {
        val ix = tx - tx0
        val iy = ty - ty0
        if (ix in 0 until nx && iy in 0 until ny) tiles[iy * nx + ix] = data
    }

    private fun raw(gx: Int, gy: Int): Float {
        if (gx < 0 || gy < 0) return Float.NaN
        val ix = (gx shr 8) - tx0
        val iy = (gy shr 8) - ty0
        if (ix < 0 || iy < 0 || ix >= nx || iy >= ny) return Float.NaN
        val t = tiles[iy * nx + ix] ?: return Float.NaN
        return t[((gy and 255) shl 8) or (gx and 255)]
    }

    override fun elevation(lat: Double, lon: Double): Double {
        val px = TileMath.lonToPx(lon, worldPx) - 0.5
        val py = TileMath.latToPx(lat, worldPx) - 0.5
        val x0 = floor(px).toInt()
        val y0 = floor(py).toInt()
        val fx = px - x0
        val fy = py - y0
        val h00 = raw(x0, y0)
        val h10 = raw(x0 + 1, y0)
        val h01 = raw(x0, y0 + 1)
        val h11 = raw(x0 + 1, y0 + 1)
        if (h00.isNaN() || h10.isNaN() || h01.isNaN() || h11.isNaN()) {
            // brzeg danych – weź najbliższy dostępny piksel
            val near = raw(if (fx < 0.5) x0 else x0 + 1, if (fy < 0.5) y0 else y0 + 1)
            return near.toDouble()
        }
        val top = h00 + (h10 - h00) * fx
        val bot = h01 + (h11 - h01) * fx
        return top + (bot - top) * fy
    }

    /** Czy punkt leży wewnątrz warstwy z marginesem [px]. */
    fun covers(lat: Double, lon: Double, marginPx: Int = 2): Boolean {
        val px = TileMath.lonToPx(lon, worldPx)
        val py = TileMath.latToPx(lat, worldPx)
        val minX = tx0 * 256.0 + marginPx
        val minY = ty0 * 256.0 + marginPx
        val maxX = (tx0 + nx) * 256.0 - marginPx
        val maxY = (ty0 + ny) * 256.0 - marginPx
        return px in minX..maxX && py in minY..maxY
    }

    fun loadedCount(): Int = tiles.count { it != null }
}

/** Model wielorozdzielczy: dokładna warstwa blisko, zgrubna daleko. */
class TerrainModel(private val fine: TerrainLayer?, private val coarse: TerrainLayer?) : ElevationSource {
    override fun elevation(lat: Double, lon: Double): Double {
        if (fine != null && fine.covers(lat, lon)) {
            val h = fine.elevation(lat, lon)
            if (!h.isNaN()) return h
        }
        return coarse?.elevation(lat, lon) ?: Double.NaN
    }
}

object TileMath {
    fun lonToPx(lon: Double, worldPx: Double): Double = (lon + 180.0) / 360.0 * worldPx

    fun latToPx(lat: Double, worldPx: Double): Double {
        val l = lat.coerceIn(-85.05112878, 85.05112878) * Geo.DEG
        return (1.0 - ln(tan(l) + 1.0 / cos(l)) / PI) / 2.0 * worldPx
    }

    /** Zakres kafli (x0, y0, x1, y1 włącznie) pokrywający okrąg o promieniu radius [m]. */
    fun tileRange(lat: Double, lon: Double, radius: Double, zoom: Int): IntArray {
        val dLat = radius / 111_320.0
        val dLon = radius / (111_320.0 * cos(lat * Geo.DEG).coerceAtLeast(0.01))
        val world = 256.0 * (1 shl zoom)
        val x0 = floor(lonToPx(lon - dLon, world) / 256.0).toInt()
        val x1 = floor(lonToPx(lon + dLon, world) / 256.0).toInt()
        val y0 = floor(latToPx(lat + dLat, world) / 256.0).toInt()
        val y1 = floor(latToPx(lat - dLat, world) / 256.0).toInt()
        val max = (1 shl zoom) - 1
        return intArrayOf(x0.coerceIn(0, max), y0.coerceIn(0, max), x1.coerceIn(0, max), y1.coerceIn(0, max))
    }

    /** Dekodowanie piksela Terrarium (ARGB int) do wysokości [m]. */
    fun decodeTerrarium(argb: Int): Float {
        val r = (argb shr 16) and 0xff
        val g = (argb shr 8) and 0xff
        val b = argb and 0xff
        return (r * 256f + g + b / 256f) - 32768f
    }
}
