package pl.terrahud.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import pl.terrahud.map.MapLabels
import pl.terrahud.search.Query
import pl.terrahud.search.SearchItem
import pl.terrahud.search.SearchText
import pl.terrahud.terrain.Place
import pl.terrahud.terrain.StructureClassifier
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos

/**
 * Wyszukiwanie w sieci: Photon (podpowiedzi w trakcie pisania) i Overpass (komplet obiektów
 * o danej nazwie lub typie w okolicy). Oba na danych OpenStreetMap, bez klucza.
 */
class SearchRepository {
    private val http: OkHttpClient = Http.client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS).callTimeout(9, TimeUnit.SECONDS).build()
    private val slow: OkHttpClient = Http.client.newBuilder().callTimeout(35, TimeUnit.SECONDS).build()

    /** Podpowiedzi; przy rozpoznanej miejscowości szukamy tylko w niej i wokół niej. */
    suspend fun suggest(q: Query, lat: Double, lon: Double): List<SearchItem> = withContext(Dispatchers.IO) {
        val p = q.place
        if (p != null && q.core.isNotEmpty()) {
            val km = if (p.rank >= 5) 15.0 else 9.0
            val a = photon(q.core.joinToString(" "), p.lat, p.lon, box(p.lat, p.lon, km))
            val main = SearchText.mainWord(q)
            // adres bywa zapisany inaczej, niż go wpisano: weź wszystkie o tej nazwie i zawęź u siebie
            if (main != null && main != q.core.joinToString(" ")) a + photon(main, p.lat, p.lon, box(p.lat, p.lon, km)) else a
        } else photon(q.core.ifEmpty { q.tokens }.joinToString(" "), lat, lon, null)
    }

    /** Wszystkie obiekty o tej nazwie / typie w promieniu; uzupełnia brakującą ulicę. */
    suspend fun nearby(q: Query, lat: Double, lon: Double): List<SearchItem> = withContext(Dispatchers.IO) {
        val p = q.place
        val la = p?.lat ?: lat
        val lo = p?.lon ?: lon
        if (la.isNaN()) return@withContext emptyList()
        val radius = if (p == null) 25_000 else if (p.rank >= 5) 14_000 else 8_000
        val oq = SearchText.overpassQuery(q, la, lo, radius) ?: return@withContext emptyList()
        withStreets(parseOverpass(Overpass.fetch(oq, slow)), p)
    }

    /** Miejscowość spoza pobranego obszaru („… w Łomży”). */
    suspend fun findPlace(names: List<String>, lat: Double, lon: Double): Place? = withContext(Dispatchers.IO) {
        for (n in names) {
            val hit = try { photon(n, lat, lon, null, "&layer=city&layer=locality&layer=district") } catch (_: IOException) { break }
            hit.firstOrNull { it.placeRank > 0 && SearchText.fold(it.name) == SearchText.fold(n) }?.let {
                return@withContext Place(-1, it.name, if (it.placeRank >= 4) "town" else "village", it.lat, it.lon, 0)
            }
        }
        if (lat.isNaN()) return@withContext null
        val re = names.joinToString("|") { SearchText.overpassRegex(it) }
        val q = String.format(Locale.US, "[out:json][timeout:25];node[\"place\"~\"^(city|town|village)$\"][\"name\"~\"^(%s)$\",i](around:150000,%.4f,%.4f);out;", re, lat, lon)
        parseOverpass(Overpass.fetch(q, slow)).maxByOrNull { it.placeRank - StructureClassifier.flatDist(lat, lon, it.lat, it.lon) / 60_000 }
            ?.let { Place(-1, it.name, if (it.placeRank >= 4) "town" else "village", it.lat, it.lon, 0) }
    }

    private fun box(lat: Double, lon: Double, km: Double): String {
        val dn = km / 111.32
        val de = dn / cos(Math.toRadians(lat))
        return String.format(Locale.US, "&bbox=%.4f,%.4f,%.4f,%.4f", lon - de, lat - dn, lon + de, lat + dn)
    }

    private fun photon(q: String, lat: Double, lon: Double, bbox: String?, extra: String = ""): List<SearchItem> {
        val near = if (lat.isNaN()) "" else String.format(Locale.US, "&lat=%.3f&lon=%.3f&location_bias_scale=0.2", lat, lon)
        val url = "https://photon.komoot.io/api/?limit=30&lang=default&q=" + URLEncoder.encode(q, "UTF-8") + near + (bbox ?: "") + extra
        http.newCall(Request.Builder().url(url).header("User-Agent", Http.USER_AGENT).build()).execute().use { r ->
            val b = if (r.isSuccessful) r.body?.string() else null
            if (b == null) throw IOException("Photon HTTP ${r.code}")
            val arr = JSONObject(b).optJSONArray("features") ?: return emptyList()
            val out = ArrayList<SearchItem>()
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                val p = f.optJSONObject("properties") ?: continue
                val key = p.optString("osm_key")
                val v = p.optString("osm_value")
                val city = listOf("city", "district", "locality", "county").map { p.optString(it) }.firstOrNull { it.isNotEmpty() } ?: ""
                val name = p.optString("name")
                val rank = if (key == "place") placeRank(v) else 0
                out.add(SearchItem(name, if (name.isEmpty()) "Adres" else MapLabels.osm(key, v), p.optString("street"), p.optString("housenumber"),
                    if (rank > 0) p.optString("county") else city, c.getDouble(1), c.getDouble(0), rank))
            }
            return out
        }
    }

    private fun placeRank(v: String) = when (v) {
        "city" -> 5; "town" -> 4; "village", "suburb" -> 3; "hamlet" -> 2; "neighbourhood", "quarter", "isolated_dwelling" -> 1; else -> 0
    }

    private fun parseOverpass(json: String): List<SearchItem> {
        val arr = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<SearchItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.optJSONObject("tags") ?: continue
            val c = if (o.has("lat")) o else o.optJSONObject("center") ?: continue
            fun first(vararg k: String) = k.map { t.optString(it) }.firstOrNull { it.isNotEmpty() } ?: ""
            val key = KEYS.firstOrNull { t.has(it) } ?: "building"
            val v = t.optString(key)
            // skrzynki, znaki i wyłączone obiekty tylko zaśmiecają listę
            if (key == "amenity" && v in setOf("parking", "atm", "vending_machine", "parcel_locker", "charging_station")) continue
            out.add(SearchItem(first("name:pl", "name", "brand", "operator"), MapLabels.osm(key, v), first("addr:street", "addr:place"),
                first("addr:housenumber"), first("addr:city"), c.getDouble("lat"), c.getDouble("lon"),
                if (key == "place") placeRank(v) else 0, t.optString("height").replace(",", ".").removeSuffix("m").trim().toDoubleOrNull() ?: Double.NaN))
        }
        return out
    }

    /** Wiele obiektów w OSM nie ma adresu – wtedy najbliższa nazwana ulica w promieniu 80 m. */
    private fun withStreets(items: List<SearchItem>, place: Place?): List<SearchItem> {
        val city = place?.name ?: ""
        val miss = items.filter { it.street.isEmpty() && it.placeRank == 0 }.take(20)
        val roads = ArrayList<Pair<String, DoubleArray>>()
        if (miss.isNotEmpty()) try {
            val q = "[out:json][timeout:20];(" + miss.joinToString("") {
                String.format(Locale.US, "way(around:80,%.5f,%.5f)[\"highway\"][\"name\"];", it.lat, it.lon)
            } + ");out geom;"
            val arr = JSONObject(Overpass.fetch(q, slow)).optJSONArray("elements")
            if (arr != null) for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val g = o.optJSONArray("geometry") ?: continue
                val xy = DoubleArray(g.length() * 2)
                for (k in 0 until g.length()) { val n = g.getJSONObject(k); xy[2 * k] = n.getDouble("lat"); xy[2 * k + 1] = n.getDouble("lon") }
                roads.add((o.optJSONObject("tags")?.optString("name") ?: "") to xy)
            }
        } catch (_: Exception) { /* bez ulicy też jest użyteczne */ }
        return items.map { it0 ->
            var it = it0
            if (it.street.isEmpty() && it.placeRank == 0) {
                var best = 100.0
                for ((n, g) in roads) for (k in 2 until g.size step 2) {
                    val d = StructureClassifier.distToSegment(it0.lat, it0.lon, g[k - 2], g[k - 1], g[k], g[k + 1])
                    if (d < best) { best = d; it = it0.copy(street = n) }
                }
            }
            // miejscowość z zapytania tylko dla obiektów leżących blisko jej środka
            if (it.city.isEmpty() && place != null && StructureClassifier.flatDist(it.lat, it.lon, place.lat, place.lon) < (if (place.rank >= 5) 6000 else 2500))
                it.copy(city = city) else it
        }
    }

    private companion object {
        val KEYS = listOf("place", "amenity", "shop", "tourism", "man_made", "power", "historic", "leisure", "railway", "office", "craft",
            "natural", "waterway", "landuse", "highway", "building")
    }
}
