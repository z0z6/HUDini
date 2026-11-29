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
import pl.terrahud.data.PeakRepository
import pl.terrahud.data.TerrainRepository
import pl.terrahud.geo.ObserverFrame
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
    val maxLabels: Int
) {
    /** Klucz parametrów wpływających na obliczenia sceny. */
    val sceneKey: String get() = "$radiusKm|$eyeHeight|$refractionK|$useGpsAltitude"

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
                maxLabels = p.getString("max_labels", "30")?.toIntOrNull() ?: 30
            )
        }
    }
}

/** Kompletna, niemutowalna scena dla bieżącej pozycji. */
class SceneData(
    val frame: ObserverFrame,
    val terrain: TerrainScene,
    val skyline: Skyline,
    val peaks: List<PeakObs>,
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

    private val _status = MutableStateFlow<SceneStatus>(SceneStatus.Idle)
    val status: StateFlow<SceneStatus> = _status

    @Volatile var scene: SceneData? = null
        private set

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
            SceneData(frame, ts, sky, obs, ground, src)
        }
        scene = result
        _status.value = SceneStatus.Ready(result)
    }

    fun clearCache() {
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
