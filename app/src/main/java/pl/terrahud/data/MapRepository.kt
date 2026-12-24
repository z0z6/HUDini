package pl.terrahud.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import pl.terrahud.map.Landmark
import pl.terrahud.map.MapModel
import pl.terrahud.map.MapTile
import pl.terrahud.terrain.GroundSamples
import pl.terrahud.terrain.StructureClassifier
import pl.terrahud.terrain.TileMath
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlin.math.floor

/**
 * Kafle wektorowe OpenStreetMap z OpenFreeMap (schemat OpenMapTiles, bez klucza).
 * Budynki z wysokością, lasy, wody, drogi, POI i miejscowości. Zapisywane na dysku – działają offline.
 *
 * Zasady serwera: najwyżej 4 równoległe pobrania i własny User-Agent.
 */
class MapRepository(context: Context) {
    private val dir = File(context.filesDir, "map")
    private val http = Http.client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    private val sem = Semaphore(4)
    private val templateLock = Mutex()
    @Volatile private var template: String? = null

    val model = MapModel()

    /** Kafle dociągnięte wokół wskazanych celów (najstarsze wypadają z pamięci). */
    private val focus = LinkedHashSet<Long>()
    @Volatile private var base: Set<Long> = emptySet()

    private class TileId(val z: Int, val x: Int, val y: Int) { val key = MapModel.key(z, x, y) }

    /** Adres kafli zmienia się z każdą edycją danych, dlatego czytamy go z TileJSON. */
    private suspend fun tileTemplate(): String? = templateLock.withLock {
        template?.let { return@withLock it }
        val f = File(dir, "template.txt")
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 2 * DAY
        val saved = if (f.exists()) f.readText() else null
        if (!fresh) {
            try {
                val req = Request.Builder().url(TILEJSON).header("User-Agent", Http.USER_AGENT).build()
                http.newCall(req).execute().use { r ->
                    val t = if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}").optJSONArray("tiles")?.optString(0) else null
                    if (t != null && t.startsWith("https://")) { dir.mkdirs(); f.writeText(t); template = t; return@withLock t }
                }
            } catch (_: Exception) { /* brak sieci – próbujemy zapisanego adresu */ }
        }
        template = saved
        saved
    }

    private suspend fun loadTile(id: TileId): MapTile? {
        val f = File(dir, "${id.z}/${id.x}/${id.y}.pbf")
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 60 * DAY
        if (!fresh) {
            val t = tileTemplate()
            if (t != null) download(t.replace("{z}", "${id.z}").replace("{x}", "${id.x}").replace("{y}", "${id.y}"), f)
        }
        if (!f.exists()) return null
        return try {
            var b = f.readBytes()
            if (b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) b = GZIPInputStream(b.inputStream()).readBytes()
            MapTile.parse(id.z, id.x, id.y, b)
        } catch (e: Exception) {
            f.delete()
            null
        }
    }

    private fun download(url: String, target: File): Boolean = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", Http.USER_AGENT).build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) false else {
                target.parentFile?.mkdirs()
                val tmp = File(target.path + ".part")
                tmp.outputStream().use { o -> body.byteStream().copyTo(o) }
                tmp.renameTo(target)
            }
        }
    } catch (e: IOException) { false }

    /** Wczytuje kafle, których nie ma w pamięci. Zwraca liczbę wczytanych. */
    private suspend fun load(ids: List<TileId>, onProgress: (Int, Int) -> Unit): Int = withContext(Dispatchers.IO) {
        val todo = ids.filter { !model.has(it.z, it.x, it.y) }
        val done = AtomicInteger(0)
        val ok = AtomicInteger(0)
        coroutineScope {
            for (id in todo) launch {
                sem.withPermit {
                    ensureActive()
                    loadTile(id)?.let { model.put(it); ok.incrementAndGet() }
                }
                onProgress(done.incrementAndGet(), todo.size)
            }
        }
        ok.get()
    }

    /** Dokładna mapa w promieniu nearR i ogólniejsza w promieniu midR. */
    suspend fun loadAround(lat: Double, lon: Double, nearR: Double, midR: Double, onProgress: (Int, Int) -> Unit) {
        val ids = tiles(lat, lon, nearR, MapModel.Z_FINE) + tiles(lat, lon, midR, MapModel.Z_MID)
        base = ids.mapTo(HashSet()) { it.key }
        load(ids, onProgress)
        synchronized(focus) { for (k in model.keys().toList()) if (k !in base && k !in focus) model.remove(k) }
    }

    /**
     * Dokładne kafle dokładnie tam, gdzie pada wiązka celowania – budynki i POI także 20 km dalej.
     * @return true, gdy doszło coś nowego (warto przeliczyć identyfikację)
     */
    suspend fun loadFocus(s: GroundSamples): Boolean {
        val world = 256.0 * (1 shl MapModel.Z_FINE)
        val weight = HashMap<Pair<Int, Int>, Double>()
        for (i in 0 until s.n) {
            val k = floor(TileMath.lonToPx(s.lon[i], world) / 256).toInt() to floor(TileMath.latToPx(s.lat[i], world) / 256).toInt()
            weight.merge(k, s.w[i]) { a, b -> a + b }
        }
        val ids = weight.entries.sortedByDescending { it.value }.take(9).filter { it.value > 0.01 }
            .map { TileId(MapModel.Z_FINE, it.key.first, it.key.second) }
        synchronized(focus) {
            for (id in ids) { focus.remove(id.key); focus.add(id.key) }
            while (focus.size > 36) { val k = focus.first(); focus.remove(k); if (k !in base) model.remove(k) }
        }
        return load(ids) { _, _ -> } > 0
    }

    /** Dokładna mapa wokół jednego punktu (np. wybranego w wyszukiwarce). */
    suspend fun loadPoint(lat: Double, lon: Double): Boolean {
        val ids = tiles(lat, lon, 300.0, MapModel.Z_FINE)
        synchronized(focus) { for (id in ids) focus.add(id.key) }
        return load(ids) { _, _ -> } > 0
    }

    private fun tiles(lat: Double, lon: Double, r: Double, z: Int): List<TileId> {
        val g = TileMath.tileRange(lat, lon, r, z)
        val world = 256.0 * (1 shl z)
        val cx = TileMath.lonToPx(lon, world) / 256 - 0.5
        val cy = TileMath.latToPx(lat, world) / 256 - 0.5
        val out = ArrayList<TileId>()
        for (y in g[1]..g[3]) for (x in g[0]..g[2]) out.add(TileId(z, x, y))
        return out.sortedBy { (it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy) }
    }

    fun cacheSizeBytes(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clearCache() { dir.deleteRecursively() }

    companion object {
        private const val TILEJSON = "https://tiles.openfreemap.org/planet"
        private const val DAY = 24L * 3600 * 1000
    }
}

/**
 * Nazwane miejsca, których nie ma w kaflach: polany, doliny, przełęcze, jaskinie, zapory,
 * schroniska, ruiny, wyciągi, duże zakłady (Overpass API, 30 dni w pamięci).
 */
class LandmarkRepository(context: Context) {
    private val dir = File(context.cacheDir, "landmarks").apply { mkdirs() }

    suspend fun load(lat: Double, lon: Double, radius: Double): List<Landmark> = withContext(Dispatchers.IO) {
        val f = File(dir, String.format(Locale.US, "v2_%.2f_%.2f_%d.json", lat, lon, radius.toInt()))
        val json = if (f.exists() && System.currentTimeMillis() - f.lastModified() < 30L * 24 * 3600 * 1000) f.readText()
        else {
            val a = String.format(Locale.US, "(around:%d,%.6f,%.6f)", radius.toInt(), lat, lon)
            val q = "[out:json][timeout:90];(" +
                    "nwr[\"natural\"~\"^(saddle|valley|ridge|cliff|rock|stone|cave_entrance|glacier|peninsula|cape|bay|beach)$\"][\"name\"]$a;" +
                    "node[\"place\"~\"^(locality|farm)$\"][\"name\"]$a;" +
                    "nwr[\"tourism\"~\"^(alpine_hut|wilderness_hut|viewpoint)$\"][\"name\"]$a;" +
                    "nwr[\"historic\"~\"^(ruins|archaeological_site|battlefield)$\"][\"name\"]$a;" +
                    "nwr[\"waterway\"~\"^(dam|waterfall)$\"][\"name\"]$a;" +
                    "nwr[\"man_made\"~\"^(works|mineshaft|wastewater_plant|water_works)$\"][\"name\"]$a;" +
                    "nwr[\"power\"~\"^(plant|substation)$\"][\"name\"]$a;" +
                    "nwr[\"landuse\"~\"^(quarry|landfill)$\"][\"name\"]$a;" +
                    "way[\"aerialway\"][\"name\"]$a;" +
                    ");out center;"
            Overpass.fetch(q).also { f.writeText(it) }
        }
        parse(json)
    }

    private fun parse(json: String): List<Landmark> {
        val arr = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<Landmark>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optJSONObject("tags") ?: continue
            val c = if (o.has("lat")) o else o.optJSONObject("center") ?: continue
            val name = t.optString("name:pl").ifEmpty { t.optString("name") }
            if (name.isEmpty()) continue
            val (label, r, sal) = kind(t) ?: continue
            out.add(Landmark(label, name, c.getDouble("lat"), c.getDouble("lon"), r, sal))
        }
        // ten sam obiekt bywa węzłem i obrysem
        val uniq = ArrayList<Landmark>()
        for (l in out) if (uniq.none { it.name == l.name && StructureClassifier.flatDist(it.lat, it.lon, l.lat, l.lon) < 400 }) uniq.add(l)
        return uniq
    }

    private fun kind(t: JSONObject): Triple<String, Double, Double>? {
        when (t.optString("natural")) {
            "saddle" -> return Triple("Przełęcz", 150.0, 1.5)
            "valley" -> return Triple("Dolina", 500.0, 0.8)
            "ridge" -> return Triple("Grzbiet / grań", 300.0, 0.9)
            "cliff" -> return Triple("Ściana skalna", 100.0, 1.6)
            "rock", "stone" -> return Triple("Skała", 40.0, 1.6)
            "cave_entrance" -> return Triple("Jaskinia", 20.0, 1.2)
            "glacier" -> return Triple("Lodowiec", 400.0, 1.4)
            "peninsula", "cape" -> return Triple("Półwysep / przylądek", 300.0, 1.2)
            "bay" -> return Triple("Zatoka", 300.0, 1.0)
            "beach" -> return Triple("Plaża", 100.0, 1.4)
        }
        when (t.optString("tourism")) {
            "alpine_hut" -> return Triple("Schronisko", 25.0, 4.0)
            "wilderness_hut" -> return Triple("Schron turystyczny", 20.0, 3.0)
            "viewpoint" -> return Triple("Punkt widokowy", 25.0, 2.0)
        }
        if (t.has("historic")) return Triple(if (t.optString("historic") == "ruins") "Ruiny" else "Zabytek", 40.0, 2.5)
        when (t.optString("waterway")) {
            "dam" -> return Triple("Zapora", 80.0, 3.0)
            "waterfall" -> return Triple("Wodospad", 25.0, 2.5)
        }
        when (t.optString("man_made")) {
            "works" -> return Triple("Zakład przemysłowy", 150.0, 2.0)
            "mineshaft" -> return Triple("Szyb kopalniany", 40.0, 2.5)
            "wastewater_plant" -> return Triple("Oczyszczalnia ścieków", 80.0, 1.4)
            "water_works" -> return Triple("Stacja uzdatniania wody", 50.0, 1.4)
        }
        when (t.optString("power")) {
            "plant" -> return Triple("Elektrownia", 150.0, 2.5)
            "substation" -> return Triple("Stacja energetyczna", 60.0, 1.3)
        }
        when (t.optString("landuse")) {
            "quarry" -> return Triple("Kamieniołom / kopalnia odkrywkowa", 150.0, 2.0)
            "landfill" -> return Triple("Składowisko odpadów", 120.0, 1.4)
        }
        if (t.has("aerialway")) return Triple("Wyciąg / kolej linowa", 60.0, 1.8)
        if (t.has("place")) return Triple("Miejsce (nazwa lokalna)", 250.0, 0.9)
        return null
    }
}

/** Zapytania Overpass z zapasowym serwerem. */
internal object Overpass {
    fun fetch(q: String, client: okhttp3.OkHttpClient = Http.client): String {
        var err = "brak odpowiedzi"
        for (ep in listOf("https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter")) {
            try {
                val req = Request.Builder().url(ep).header("User-Agent", Http.USER_AGENT)
                    .post(FormBody.Builder().add("data", q).build()).build()
                client.newCall(req).execute().use { r ->
                    val b = if (r.isSuccessful) r.body?.string() else null
                    // Overpass potrafi zwrócić 200 z błędem przekroczenia czasu i pustą listą
                    if (b != null && !b.contains("runtime error")) return b
                    err = "HTTP ${r.code}"
                }
            } catch (e: IOException) { err = e.message ?: err }
        }
        throw IOException("Overpass niedostępny: $err")
    }
}
