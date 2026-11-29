package pl.terrahud.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import pl.terrahud.terrain.Peak
import pl.terrahud.terrain.TerrainLayer
import pl.terrahud.terrain.TileMath
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
    const val USER_AGENT = "TerraHUD/1.0 (Android; peak identification)"
}

/**
 * Kafle wysokościowe Terrarium (Mapzen / AWS Open Data "Terrain Tiles").
 * Darmowe, bez klucza; źródła: SRTM, EU-DEM, ETOPO1, NED i inne.
 * Kafle są trwale zapisywane w pamięci aplikacji (działa później offline).
 */
class TerrainRepository(context: Context) {
    private val dir = File(context.filesDir, "terrain")
    private val urls = listOf(
        "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png",
        "https://elevation-tiles-prod.s3.amazonaws.com/terrarium/%d/%d/%d.png"
    )

    suspend fun loadLayer(
        zoom: Int, lat: Double, lon: Double, radius: Double,
        onProgress: (Int, Int) -> Unit
    ): TerrainLayer = withContext(Dispatchers.IO) {
        val rng = TileMath.tileRange(lat, lon, radius, zoom)
        val nx = rng[2] - rng[0] + 1
        val ny = rng[3] - rng[1] + 1
        val layer = TerrainLayer(zoom, rng[0], rng[1], nx, ny)
        val total = nx * ny
        val done = AtomicInteger(0)
        val sem = Semaphore(6)
        coroutineScope {
            for (ty in rng[1]..rng[3]) for (tx in rng[0]..rng[2]) {
                launch {
                    sem.withPermit {
                        val data = loadTile(zoom, tx, ty)
                        if (data != null) synchronized(layer) { layer.setTile(tx, ty, data) }
                        onProgress(done.incrementAndGet(), total)
                    }
                }
            }
        }
        layer
    }

    private fun loadTile(z: Int, x: Int, y: Int): FloatArray? {
        val f = File(dir, "$z/$x/$y.png")
        if (!f.exists() || f.length() == 0L) {
            f.parentFile?.mkdirs()
            var ok = false
            for (attempt in 0 until 2) {
                for (tpl in urls) {
                    if (download(String.format(Locale.US, tpl, z, x, y), f)) { ok = true; break }
                }
                if (ok) break
            }
            if (!ok) return null
        }
        return decode(f)
    }

    private fun download(url: String, target: File): Boolean {
        try {
            val req = Request.Builder().url(url).header("User-Agent", Http.USER_AGENT).build()
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body ?: return false
                val tmp = File(target.path + ".part")
                tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
                return tmp.renameTo(target)
            }
        } catch (e: IOException) {
            return false
        }
    }

    private fun decode(f: File): FloatArray? {
        val opts = BitmapFactory.Options().apply {
            inPremultiplied = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(f.path, opts)
        if (bmp == null) {
            f.delete()
            return null
        }
        if (bmp.width != 256 || bmp.height != 256) {
            bmp.recycle()
            return null
        }
        val px = IntArray(256 * 256)
        bmp.getPixels(px, 0, 256, 0, 0, 256, 256)
        bmp.recycle()
        return FloatArray(px.size) { TileMath.decodeTerrarium(px[it]) }
    }

    fun cacheSizeBytes(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clearCache() {
        dir.deleteRecursively()
    }
}

/**
 * Szczyty z OpenStreetMap przez Overpass API (natural=peak / volcano).
 * Odpowiedź buforowana na dysku (30 dni).
 */
class PeakRepository(context: Context) {
    private val dir = File(context.cacheDir, "peaks").apply { mkdirs() }
    private val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    )

    suspend fun load(lat: Double, lon: Double, radius: Double): List<Peak> = withContext(Dispatchers.IO) {
        val key = String.format(Locale.US, "%.2f_%.2f_%d.json", lat, lon, radius.toInt())
        val cache = File(dir, key)
        val maxAge = 30L * 24 * 3600 * 1000
        val json: String = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < maxAge) {
            cache.readText()
        } else {
            val q = String.format(
                Locale.US,
                "[out:json][timeout:90];(node[\"natural\"=\"peak\"](around:%d,%.6f,%.6f);" +
                        "node[\"natural\"=\"volcano\"](around:%d,%.6f,%.6f););out body;",
                radius.toInt(), lat, lon, radius.toInt(), lat, lon
            )
            var text: String? = null
            var lastErr: Exception? = null
            for (ep in endpoints) {
                try {
                    val req = Request.Builder().url(ep)
                        .header("User-Agent", Http.USER_AGENT)
                        .post(FormBody.Builder().add("data", q).build())
                        .build()
                    Http.client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) text = resp.body?.string()
                        else lastErr = IOException("HTTP ${resp.code}")
                    }
                    if (text != null) break
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            val t = text ?: throw IOException("Overpass niedostępny: ${lastErr?.message}")
            cache.writeText(t)
            t
        }
        parse(json)
    }

    private fun parse(json: String): List<Peak> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<Peak>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val tags = o.optJSONObject("tags")
            val name = tags?.optString("name:pl")?.takeIf { it.isNotBlank() }
                ?: tags?.optString("name")?.takeIf { it.isNotBlank() }
                ?: ""
            val ele = parseEle(tags?.optString("ele"))
            out.add(Peak(o.getLong("id"), name, o.getDouble("lat"), o.getDouble("lon"), ele))
        }
        return out
    }

    /** "2499", "2499 m", "2 499,5" -> liczba; brak -> NaN. */
    private fun parseEle(s: String?): Double {
        if (s.isNullOrBlank()) return Double.NaN
        val cleaned = s.replace(",", ".").replace(" ", "")
        val m = Regex("^-?\\d+(\\.\\d+)?").find(cleaned) ?: return Double.NaN
        val v = m.value.toDoubleOrNull() ?: return Double.NaN
        // stopy (rzadko, np. "8000 ft")
        return if (cleaned.contains("ft", ignoreCase = true)) v * 0.3048 else v
    }
}
