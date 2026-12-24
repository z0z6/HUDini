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
    const val USER_AGENT = "TerraHUD/1.2 (Android; +https://github.com/z0z6/hudini)"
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

/** Obiekty architektoniczne i miejscowości z OSM. */
class StructureData(val structures: List<pl.terrahud.terrain.Structure>, val places: List<pl.terrahud.terrain.Place>)

/**
 * Obiekty architektoniczne (wieże, kościoły, dzwonnice, maszty, kominy, wieże ciśnień,
 * turbiny wiatrowe, mosty, zamki, pałace…) oraz miejscowości – jedno zapytanie Overpass.
 * Mosty dostają nazwę rzeki, nad którą przechodzą; każdy obiekt – najbliższą miejscowość.
 */
class StructureRepository(context: Context) {
    private val dir = File(context.cacheDir, "structures").apply { mkdirs() }
    private val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    )

    suspend fun load(lat: Double, lon: Double, radius: Double, includeTurbines: Boolean): StructureData =
        withContext(Dispatchers.IO) {
            val r = radius.toInt()
            val key = String.format(Locale.US, "v2_%.2f_%.2f_%d_%b.json", lat, lon, r, includeTurbines)
            val cache = File(dir, key)
            val maxAge = 14L * 24 * 3600 * 1000
            val json = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < maxAge) {
                cache.readText()
            } else {
                val t = fetch(buildQuery(lat, lon, radius, includeTurbines))
                cache.writeText(t)
                t
            }
            parse(json)
        }

    private fun buildQuery(lat: Double, lon: Double, radius: Double, turbines: Boolean): String {
        val a = String.format(Locale.US, "(around:%d,%.6f,%.6f)", radius.toInt(), lat, lon)
        val dLat = radius / 111_320.0
        val dLon = radius / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)))
        val bbox = String.format(Locale.US, "(%.5f,%.5f,%.5f,%.5f)", lat - dLat, lon - dLon, lat + dLat, lon + dLon)
        val sb = StringBuilder("[out:json][timeout:180];(")
        sb.append("nwr[\"man_made\"~\"^(tower|communications_tower|mast|chimney|water_tower|lighthouse|windmill|silo|cooling_tower|storage_tank|gasometer|bell_tower|obelisk|cross)$\"]$a;")
        sb.append("nwr[\"building\"~\"^(church|cathedral|basilica|chapel|mosque|synagogue|temple|bell_tower|tower|castle|monastery|palace|manor|water_tower)$\"]$a;")
        sb.append("nwr[\"amenity\"=\"place_of_worship\"]$a;")
        sb.append("nwr[\"historic\"~\"^(castle|tower|manor|palace|monastery|church|fort|city_gate|monument)$\"]$a;")
        if (turbines) sb.append("nwr[\"power\"=\"generator\"][\"generator:source\"=\"wind\"]$a;")
        sb.append("node[\"place\"~\"^(city|town|village|hamlet|suburb|neighbourhood|isolated_dwelling)$\"]$a;")
        sb.append(");out center;")
        sb.append("(way[\"bridge\"][\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|track|service)$\"]$a;")
        sb.append("way[\"bridge\"][\"railway\"~\"^(rail|light_rail|narrow_gauge)$\"]$a;);out geom;")
        sb.append("(way[\"waterway\"~\"^(river|canal)$\"]$a;);out geom$bbox;")
        return sb.toString()
    }

    private fun fetch(q: String): String {
        var lastErr: Exception? = null
        for (ep in endpoints) {
            try {
                val req = Request.Builder().url(ep)
                    .header("User-Agent", Http.USER_AGENT)
                    .post(FormBody.Builder().add("data", q).build())
                    .build()
                Http.client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string()
                        if (body != null) return body
                    }
                    lastErr = IOException("HTTP ${resp.code}")
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw IOException("Overpass niedostępny: ${lastErr?.message}")
    }

    private class Line(val name: String, val lat: DoubleArray, val lon: DoubleArray)

    private fun parse(json: String): StructureData {
        val root = JSONObject(json)
        val arr = root.optJSONArray("elements") ?: return StructureData(emptyList(), emptyList())
        val structures = ArrayList<pl.terrahud.terrain.Structure>()
        val places = ArrayList<pl.terrahud.terrain.Place>()
        val rivers = ArrayList<Line>()
        val bridgesRaw = ArrayList<Pair<Map<String, String>, Line>>()
        val bridgeIds = ArrayList<Long>()

        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val tagsObj = o.optJSONObject("tags") ?: continue
            val tags = HashMap<String, String>()
            val keys = tagsObj.keys()
            while (keys.hasNext()) { val k = keys.next(); tags[k] = tagsObj.optString(k) }
            val id = o.optLong("id")
            val geom = o.optJSONArray("geometry")
            if (geom != null) {
                val n = geom.length()
                val la = DoubleArray(n) { geom.getJSONObject(it).getDouble("lat") }
                val lo = DoubleArray(n) { geom.getJSONObject(it).getDouble("lon") }
                val line = Line(tags["name:pl"] ?: tags["name"] ?: "", la, lo)
                if (tags["waterway"] != null) rivers.add(line)
                else if (tags["bridge"] != null && n >= 2) { bridgesRaw.add(tags to line); bridgeIds.add(id) }
                continue
            }
            val lat: Double
            val lon: Double
            when {
                o.has("lat") -> { lat = o.getDouble("lat"); lon = o.getDouble("lon") }
                o.has("center") -> {
                    val c = o.getJSONObject("center"); lat = c.getDouble("lat"); lon = c.getDouble("lon")
                }
                else -> continue
            }
            val place = tags["place"]
            if (place != null && tags["name"] != null) {
                places.add(pl.terrahud.terrain.Place(id, tags["name"] ?: "", place, lat, lon,
                    tags["population"]?.filter { c -> c.isDigit() }?.toIntOrNull() ?: 0))
                continue
            }
            val kind = pl.terrahud.terrain.StructureClassifier.classify(tags) ?: continue
            val (h, est) = pl.terrahud.terrain.StructureClassifier.height(kind, tags)
            structures.add(
                pl.terrahud.terrain.Structure(
                    id = id, kind = kind,
                    name = tags["name:pl"] ?: tags["name"] ?: "",
                    label = pl.terrahud.terrain.StructureClassifier.label(kind, tags),
                    lat = lat, lon = lon, height = h, heightEstimated = est,
                    halfWidth = kind.halfWidth
                )
            )
        }

        // Mosty: długość, rzeka pod spodem
        for ((idx, pair) in bridgesRaw.withIndex()) {
            val (tags, line) = pair
            val n = line.lat.size
            var len = 0.0
            for (k in 1 until n) len += pl.terrahud.terrain.StructureClassifier.flatDist(line.lat[k - 1], line.lon[k - 1], line.lat[k], line.lon[k])
            val cLat = line.lat.average()
            val cLon = line.lon.average()
            var river = ""
            var best = 120.0
            for (rv in rivers) {
                if (rv.name.isEmpty()) continue
                for (k in 1 until rv.lat.size) {
                    val d = pl.terrahud.terrain.StructureClassifier.distToSegment(cLat, cLon, rv.lat[k - 1], rv.lon[k - 1], rv.lat[k], rv.lon[k])
                    if (d < best) { best = d; river = rv.name }
                }
            }
            val name = tags["name:pl"] ?: tags["name"] ?: tags["bridge:name"] ?: ""
            // pomijamy drobne przepusty bez nazwy i bez rzeki
            if (len < 40 && river.isEmpty() && name.isEmpty()) continue
            val base = pl.terrahud.terrain.StructureClassifier.label(pl.terrahud.terrain.StructureKind.BRIDGE, tags)
            val label = if (river.isNotEmpty()) "$base na rzece $river" else base
            val (h, est) = pl.terrahud.terrain.StructureClassifier.height(pl.terrahud.terrain.StructureKind.BRIDGE, tags)
            structures.add(
                pl.terrahud.terrain.Structure(
                    id = bridgeIds[idx], kind = pl.terrahud.terrain.StructureKind.BRIDGE,
                    name = name, label = label, lat = cLat, lon = cLon, height = h, heightEstimated = est,
                    halfWidth = len / 2,
                    lat1 = line.lat[0], lon1 = line.lon[0], lat2 = line.lat[n - 1], lon2 = line.lon[n - 1],
                    river = river
                )
            )
        }

        // Najbliższa miejscowość dla każdego obiektu
        val withLoc = pl.terrahud.terrain.StructureClassifier.dedupe(structures).map { s ->
            var bestName = ""
            var bestScore = Double.MAX_VALUE
            for (p in places) {
                val d = pl.terrahud.terrain.StructureClassifier.flatDist(s.lat, s.lon, p.lat, p.lon)
                // większe miejscowości "przyciągają" z większej odległości
                val score = d / (1.0 + 0.25 * p.rank)
                if (score < bestScore && d < 6000) { bestScore = score; bestName = p.name }
            }
            s.copy(locality = bestName)
        }
        return StructureData(withLoc, places)
    }
}
