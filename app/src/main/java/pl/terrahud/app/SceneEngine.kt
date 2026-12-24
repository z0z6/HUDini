package pl.terrahud.app

import android.content.Context
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.terrahud.data.LandmarkRepository
import pl.terrahud.data.MapRepository
import pl.terrahud.data.PeakRepository
import pl.terrahud.data.StructureData
import pl.terrahud.data.StructureRepository
import pl.terrahud.terrain.Identifier
import pl.terrahud.terrain.PlaceObs
import pl.terrahud.terrain.StructObs
import pl.terrahud.data.TerrainRepository
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.map.Landmark
import pl.terrahud.map.MapLabels
import pl.terrahud.map.MapModel
import pl.terrahud.search.SearchItem
import pl.terrahud.search.SearchText
import pl.terrahud.terrain.ElevationSource
import pl.terrahud.terrain.GroundSamples
import pl.terrahud.terrain.Place
import pl.terrahud.terrain.StructureClassifier
import pl.terrahud.terrain.Peak
import pl.terrahud.terrain.PeakObs
import pl.terrahud.terrain.Skyline
import pl.terrahud.terrain.TerrainLayer
import pl.terrahud.terrain.TerrainModel
import pl.terrahud.terrain.TerrainScene
import kotlin.coroutines.cancellation.CancellationException

/** Ustawienia użytkownika (preferencje). */
data class Settings(
    val radiusKm: Int,
    val eyeHeight: Double,
    val refractionK: Double,
    val useGpsAltitude: Boolean,
    val showHidden: Boolean,
    val showUnnamed: Boolean,
    val fovCorrectionPct: Double,
    val hudColor: String,
    val recalcDistanceM: Double,
    val maxLabels: Int,
    val structRadiusKm: Int,
    val showStructures: Boolean,
    val showPlaces: Boolean,
    val includeTurbines: Boolean,
    /** Mapa OSM pod celownikiem: wszystko, co leży na i poniżej horyzontu. */
    val useMap: Boolean,
    val liveIdent: Boolean,
    val placesHidden: Boolean = true,
    val maxPlaces: Int = 10
) {
    /** Klucz parametrów wpływających na obliczenia sceny. */
    val sceneKey: String get() = "$radiusKm|$eyeHeight|$refractionK|$useGpsAltitude|$structRadiusKm|$includeTurbines"

    companion object {
        fun load(ctx: Context): Settings {
            val p = PreferenceManager.getDefaultSharedPreferences(ctx)
            fun d(key: String, def: Double) = p.getString(key, null)?.replace(',', '.')?.toDoubleOrNull() ?: def
            return Settings(
                radiusKm = p.getString("radius_km", "60")?.toIntOrNull() ?: 60,
                eyeHeight = d("eye_height", 1.6),
                refractionK = d("refraction_k", 0.13).coerceIn(-0.5, 0.5),
                useGpsAltitude = p.getString("altitude_source", "dem") == "gps",
                showHidden = p.getBoolean("show_hidden", false),
                showUnnamed = p.getBoolean("show_unnamed", false),
                fovCorrectionPct = d("fov_correction", 0.0).coerceIn(-20.0, 20.0),
                hudColor = p.getString("hud_color", "green") ?: "green",
                recalcDistanceM = d("recalc_distance", 150.0).coerceIn(20.0, 5000.0),
                maxLabels = p.getString("max_labels", "30")?.toIntOrNull() ?: 30,
                structRadiusKm = p.getString("struct_radius_km", "25")?.toIntOrNull() ?: 25,
                showStructures = p.getBoolean("show_structures", true),
                showPlaces = p.getBoolean("show_places", true),
                includeTurbines = p.getBoolean("include_turbines", true),
                useMap = p.getBoolean("use_map", true),
                liveIdent = p.getBoolean("live_ident", true),
                placesHidden = p.getBoolean("places_hidden", true),
                maxPlaces = p.getString("max_places", "10")?.toIntOrNull() ?: 10
            )
        }
    }
}

/** Kompletna, niemutowalna scena dla bieżącej pozycji. */
class SceneData(
    val frame: ObserverFrame,
    val terrain: TerrainScene,
    val elev: ElevationSource,
    val skyline: Skyline,
    val peaks: List<PeakObs>,
    val structures: List<StructObs>,
    val places: List<PlaceObs>,
    val structRadius: Double,
    val groundElevation: Double,
    val altitudeSource: String
)

sealed class SceneStatus {
    object Idle : SceneStatus()
    data class Loading(val text: String, val progress: Float) : SceneStatus()
    data class Ready(val scene: SceneData) : SceneStatus()
    data class Error(val message: String) : SceneStatus()
}

/**
 * Budowa sceny: kafle terenu (dwie rozdzielczości), szczyty OSM,
 * linia horyzontu i widoczność szczytów. Wszystko w tle.
 */
class SceneEngine(context: Context, private val scope: CoroutineScope) {
    private val terrainRepo = TerrainRepository(context.applicationContext)
    private val peakRepo = PeakRepository(context.applicationContext)
    private val structRepo = StructureRepository(context.applicationContext)

    private val _status = MutableStateFlow<SceneStatus>(SceneStatus.Idle)
    val status: StateFlow<SceneStatus> = _status

    @Volatile var scene: SceneData? = null
        private set

    private val mapRepo = MapRepository(context.applicationContext)
    private val landmarkRepo = LandmarkRepository(context.applicationContext)
    private var mapJob: Job? = null
    private var mapCenter: DoubleArray? = null
    private var mapKey = ""
    private var mapErrorAt = 0L

    /** Mapa pokrycia terenu; kafle dochodzą w tle, także po gotowości sceny. */
    val map: MapModel get() = mapRepo.model
    @Volatile var landmarks: List<Landmark> = emptyList()
        private set
    /** Postęp pobierania mapy, np. "MAPA 40/120"; null = gotowa. */
    @Volatile var mapStatus: String? = null
        private set
    private var placeCache: List<Place> = emptyList()
    private var placeCacheKey = -1L

    private var job: Job? = null
    private var builtLat = Double.NaN
    private var builtLon = Double.NaN
    private var builtKey = ""
    private var lastErrorAt = 0L

    private var fine: TerrainLayer? = null
    private var fineCenter: DoubleArray? = null
    private var coarse: TerrainLayer? = null
    private var coarseCenter: DoubleArray? = null
    private var coarseRadius = 0.0
    private var peaks: List<Peak> = emptyList()
    private var peaksCenter: DoubleArray? = null
    private var peaksRadius = 0.0
    private var structData: StructureData? = null
    private var structCenter: DoubleArray? = null
    private var structKey = ""

    val isBusy: Boolean get() = job?.isActive == true

    /**
     * Zgłoszenie nowej pozycji. Scena jest przebudowywana, gdy obserwator przesunął się
     * dalej niż recalcDistance lub zmieniły się istotne ustawienia.
     * @param gpsAltMsl wysokość n.p.m. z GPS (lub NaN)
     */
    fun update(lat: Double, lon: Double, gpsAltMsl: Double, s: Settings, force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastErrorAt < 15_000) return
        val moved = if (builtLat.isNaN()) Double.MAX_VALUE else distance(lat, lon, builtLat, builtLon)
        if (!force && moved < s.recalcDistanceM && s.sceneKey == builtKey && scene != null) return
        if (isBusy && !force && moved < s.recalcDistanceM * 3 && s.sceneKey == builtKey) return
        job?.cancel()
        builtLat = lat
        builtLon = lon
        builtKey = s.sceneKey
        job = scope.launch {
            try {
                build(lat, lon, gpsAltMsl, s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                builtLat = Double.NaN
                lastErrorAt = System.currentTimeMillis()
                _status.value = SceneStatus.Error(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * Pobieranie mapy nie blokuje sceny: szczyty i wieże działają od razu,
     * a identyfikacja poniżej horyzontu poprawia się z każdym kaflem.
     */
    fun updateMap(lat: Double, lon: Double, s: Settings) {
        if (!s.useMap || System.currentTimeMillis() - mapErrorAt < 30_000) return
        val c = mapCenter
        val key = "${s.structRadiusKm}"
        if (c != null && key == mapKey && distance(lat, lon, c[0], c[1]) < 1000) return
        mapCenter = doubleArrayOf(lat, lon)
        mapKey = key
        mapJob?.cancel()
        mapJob = scope.launch {
            mapStatus = "MAPA…"
            try {
                val mid = minOf(s.structRadiusKm, 25) * 1000.0
                mapRepo.loadAround(lat, lon, 3500.0, mid) { d, t -> mapStatus = "MAPA $d/$t" }
                if (map.isEmpty) {
                    mapStatus = "MAPA: BRAK DANYCH (SPRAWDŹ INTERNET)"
                    mapCenter = null
                    mapErrorAt = System.currentTimeMillis()
                } else mapStatus = "NAZWY MIEJSC…"
                try {
                    landmarks = landmarkRepo.load(lat, lon, mid)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { /* dodatek – bez niego identyfikacja działa dalej */ }
                if (!map.isEmpty) mapStatus = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mapCenter = null
                mapErrorAt = System.currentTimeMillis()
                mapStatus = "MAPA: ${e.message}"
            }
        }
    }

    /** Dociąga dokładną mapę miejsca, w które celuje użytkownik. */
    suspend fun focusMap(g: GroundSamples): Boolean = mapRepo.loadFocus(g)

    suspend fun focusPoint(lat: Double, lon: Double): Boolean = mapRepo.loadPoint(lat, lon)

    /** Zmienia się, gdy dochodzą nowe miejscowości (kolejne kafle albo dane Overpass). */
    val placesKey: Long get() = (structData?.places?.size ?: 0) * 100_000L + map.keys().size

    /** Wszystko nazwane, co już pobrano – wyszukiwanie natychmiastowe i offline. */
    fun searchItems(): List<SearchItem> {
        val out = ArrayList<SearchItem>()
        val places = allPlaces()
        val cell = HashMap<Long, String>()
        fun near(lat: Double, lon: Double): String = cell.getOrPut(((lat * 200).toLong() shl 32) xor (lon * 130).toLong()) {
            places.minByOrNull { StructureClassifier.flatDist(lat, lon, it.lat, it.lon) / (1 + 0.25 * it.rank) }
                ?.takeIf { StructureClassifier.flatDist(lat, lon, it.lat, it.lon) < 7000 }?.name ?: ""
        }
        for (p in places) out.add(SearchItem(p.name, MapLabels.osm("place", p.type), "", "", "", p.lat, p.lon, p.rank))
        scene?.let { sc ->
            for (o in sc.structures) if (o.s.name.isNotEmpty())
                out.add(SearchItem(o.s.name, o.s.label, "", "", o.s.locality.ifEmpty { near(o.s.lat, o.s.lon) }, o.s.lat, o.s.lon, 0, o.s.height))
            for (p in sc.peaks) if (p.peak.name.isNotEmpty()) out.add(SearchItem(p.peak.name, "Szczyt", "", "", "", p.peak.lat, p.peak.lon))
        }
        for (l in landmarks) out.add(SearchItem(l.name, l.label, "", "", near(l.lat, l.lon), l.lat, l.lon))
        for (t in map.all()) {
            for (o in t.objects) if (o.name.isNotEmpty())
                out.add(SearchItem(o.name, o.label, o.street, o.number, near(o.lat, o.lon), o.lat, o.lon, 0, if (o.isBuilding) o.height else Double.NaN))
            for (l in t.landmarks) out.add(SearchItem(l.name, l.label, "", "", near(l.lat, l.lon), l.lat, l.lon))
            for (w in t.waterNames) if (!w.river) { val m = w.lat.size / 2; out.add(SearchItem(w.name, "Jezioro / zbiornik", "", "", near(w.lat[m], w.lon[m]), w.lat[m], w.lon[m])) }
        }
        return SearchText.merge(out)
    }

    /** Miejscowości z Overpass i z kafli mapy razem. */
    @Synchronized
    fun allPlaces(): List<Place> {
        val key = placesKey
        if (key != placeCacheKey) {
            val out = ArrayList(structData?.places ?: emptyList())
            val byName = out.groupByTo(HashMap()) { it.name }
            for (t in map.all()) for (p in t.places) {
                val same = byName.getOrPut(p.name) { ArrayList() }
                if (same.none { StructureClassifier.flatDist(it.lat, it.lon, p.lat, p.lon) < 2000 }) { same.add(p); out.add(p) }
            }
            placeCache = out
            placeCacheKey = key
        }
        return placeCache
    }

    private suspend fun build(lat: Double, lon: Double, gpsAltMsl: Double, s: Settings) {
        val radius = s.radiusKm * 1000.0
        val fineRadius = minOf(12_000.0, radius)

        // 1. Teren – warstwa dokładna (z12, ~25–38 m/piksel)
        val fc = fineCenter
        if (fine == null || fc == null || distance(lat, lon, fc[0], fc[1]) > fineRadius * 0.3) {
            fine = terrainRepo.loadLayer(12, lat, lon, fineRadius * 1.15) { d, t ->
                _status.value = SceneStatus.Loading("TEREN BLISKI $d/$t", d.toFloat() / t * 0.3f)
            }
            fineCenter = doubleArrayOf(lat, lon)
        }
        // 2. Teren – warstwa zgrubna (z10, ~100–150 m/piksel)
        val cc = coarseCenter
        if (coarse == null || cc == null || coarseRadius < radius ||
            distance(lat, lon, cc[0], cc[1]) > coarseRadius * 0.15) {
            coarse = terrainRepo.loadLayer(10, lat, lon, radius * 1.1) { d, t ->
                _status.value = SceneStatus.Loading("TEREN DALEKI $d/$t", 0.3f + d.toFloat() / t * 0.3f)
            }
            coarseCenter = doubleArrayOf(lat, lon)
            coarseRadius = radius
        }
        val model = TerrainModel(fine, coarse)

        // 3. Szczyty OSM
        val pc = peaksCenter
        if (peaksCenter == null || pc == null || peaksRadius < radius ||
            distance(lat, lon, pc[0], pc[1]) > radius * 0.1) {
            _status.value = SceneStatus.Loading("POBIERANIE SZCZYTÓW (OSM)", 0.62f)
            peaks = try {
                peakRepo.load(lat, lon, radius * 1.05)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (peaks.isEmpty()) {
                    _status.value = SceneStatus.Loading("BRAK SZCZYTÓW: ${e.message}", 0.62f)
                }
                peaks
            }
            peaksCenter = doubleArrayOf(lat, lon)
            peaksRadius = radius
        }

        // 3b. Obiekty architektoniczne i miejscowości (OSM)
        val sRadius = minOf(s.structRadiusKm * 1000.0, radius)
        val sKey = "${s.structRadiusKm}|${s.includeTurbines}"
        val sc0 = structCenter
        if (structData == null || sc0 == null || structKey != sKey ||
            distance(lat, lon, sc0[0], sc0[1]) > sRadius * 0.15) {
            _status.value = SceneStatus.Loading("POBIERANIE OBIEKTÓW I MIEJSCOWOŚCI (OSM)", 0.63f)
            try {
                structData = structRepo.load(lat, lon, sRadius * 1.05, s.includeTurbines)
                structCenter = doubleArrayOf(lat, lon)
                structKey = sKey
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _status.value = SceneStatus.Loading("BRAK OBIEKTÓW: ${e.message}", 0.63f)
            }
        }
        val sd = structData

        // 4. Wysokość obserwatora
        val ground = model.elevation(lat, lon)
        val (obsH, src) = when {
            s.useGpsAltitude && !gpsAltMsl.isNaN() -> gpsAltMsl to "GPS"
            !ground.isNaN() -> (ground + s.eyeHeight) to "DEM"
            !gpsAltMsl.isNaN() -> gpsAltMsl to "GPS"
            else -> s.eyeHeight to "BRAK"
        }

        // 5. Linia horyzontu i widoczność (obliczenia CPU)
        val result = withContext(Dispatchers.Default) {
            val frame = ObserverFrame(lat, lon, obsH, s.refractionK)
            val ts = TerrainScene(frame, model, radius)
            val sky = ts.computeSkyline(0.2, { p ->
                _status.value = SceneStatus.Loading("OBLICZANIE HORYZONTU", 0.65f + p * 0.25f)
            }, { !isActive })
            _status.value = SceneStatus.Loading("ANALIZA WIDOCZNOŚCI SZCZYTÓW", 0.92f)
            val obs = ArrayList<PeakObs>()
            for (p in peaks) {
                if (!isActive) break
                ts.observePeak(p)?.let { obs.add(it) }
            }
            obs.sortBy { it.distance }
            _status.value = SceneStatus.Loading("ANALIZA OBIEKTÓW I ZASŁANIANIA", 0.96f)
            val so = ArrayList<StructObs>()
            val po = ArrayList<PlaceObs>()
            if (sd != null) {
                for (st in sd.structures) {
                    if (!isActive) break
                    Identifier.observeStructure(ts, st, sRadius)?.let { so.add(it) }
                }
                for (place in sd.places) {
                    if (!isActive) break
                    Identifier.observePlace(ts, place, sRadius * 1.2)?.let { po.add(it) }
                }
            }
            SceneData(frame, ts, model, sky, obs, Identifier.applyOcclusion(so), po, sRadius, ground, src)
        }
        scene = result
        _status.value = SceneStatus.Ready(result)
    }

    fun clearCache() {
        mapRepo.clearCache(); mapCenter = null
        terrainRepo.clearCache()
        fine = null; coarse = null; fineCenter = null; coarseCenter = null
        peaksCenter = null
    }

    fun cacheSizeMb(): Double = terrainRepo.cacheSizeBytes() / 1_048_576.0

    companion object {
        fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val f = ObserverFrame(lat1, lon1, 0.0)
            return f.inverse(lat2, lon2)[0]
        }
    }
}
