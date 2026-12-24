package pl.terrahud.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.camera2.CameraCharacteristics
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.WindowManager
import android.widget.Button
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pl.terrahud.R
import pl.terrahud.app.AppState
import pl.terrahud.app.PinInfo
import pl.terrahud.search.SearchItem
import pl.terrahud.terrain.Locator
import pl.terrahud.terrain.PlaceLabels
import pl.terrahud.terrain.PlaceObs
import pl.terrahud.terrain.Sight
import pl.terrahud.app.SceneData
import pl.terrahud.app.SceneEngine
import pl.terrahud.app.SceneStatus
import pl.terrahud.app.Settings
import pl.terrahud.app.TargetInfo
import pl.terrahud.camera.CameraModel
import pl.terrahud.camera.Pose
import pl.terrahud.camera.PoseMath
import pl.terrahud.geo.Geo
import pl.terrahud.geo.Mgrs
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.sensors.OrientationProvider
import pl.terrahud.terrain.AimFan
import pl.terrahud.terrain.Candidate
import pl.terrahud.terrain.Fix
import pl.terrahud.terrain.FixResult
import pl.terrahud.terrain.GroundAnswer
import pl.terrahud.terrain.GroundIdentifier
import pl.terrahud.terrain.GroundSamples
import pl.terrahud.terrain.Identification2
import pl.terrahud.terrain.Identifier
import pl.terrahud.terrain.PeakObs
import pl.terrahud.terrain.Resolution
import pl.terrahud.terrain.Sighting
import pl.terrahud.terrain.StructObs
import pl.terrahud.terrain.TargetResolver
import pl.terrahud.terrain.TerrainScene
import pl.terrahud.terrain.Triangulator
import pl.terrahud.geo.Sun
import kotlin.math.roundToInt
import pl.terrahud.terrain.TerrainHit
import pl.terrahud.vision.AutoCalibrator
import pl.terrahud.vision.CalibrationResult
import pl.terrahud.vision.FeatureImage
import pl.terrahud.vision.FrameGrabber
import pl.terrahud.vision.SkylineDetector
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    private enum class CalibKind { NONE, MANUAL, TARGET, AUTO, SUN }

    private lateinit var previewView: PreviewView
    private lateinit var hud: HudView
    private lateinit var btnTarget: Button
    private lateinit var btnAuto: Button
    private lateinit var btnManual: Button
    private lateinit var btnZero: Button
    private lateinit var btnMode: Button
    private lateinit var btnMap: Button
    private lateinit var btnSettings: Button
    private lateinit var btnReset: Button
    private lateinit var btnSun: Button
    private lateinit var btnTri: Button

    private lateinit var orientation: OrientationProvider
    private lateinit var engine: SceneEngine
    private lateinit var fused: FusedLocationProviderClient
    private val grabber = FrameGrabber()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private var camera: Camera? = null
    private var preview: Preview? = null
    @Volatile private var camModel: CameraModel? = null
    private var zoomRatio = 1.0
    private var settings: Settings? = null
    @Volatile private var displayRot = Surface.ROTATION_90

    // --- kalibracja (korekty orientacji) ---
    @Volatile private var yawOff = 0.0
    @Volatile private var pitchOff = 0.0
    @Volatile private var rollOff = 0.0
    private var calibKind = CalibKind.NONE
    private var calibResidual = Double.NaN
    private var calibYawSigma = Double.NaN
    private var calibAt = 0L
    private var manualCalib = false
    private var autoCalibRunning = false
    private val autoResults = ArrayList<CalibrationResult>()
    private var autoDeadline = 0L
    private var lastAutoMessage = ""

    // --- cel i dalmierz ---
    private var target: TargetInfo? = null
    private var lrf: TerrainHit? = null
    private var lrfMgrs: String? = null
    private var lastLrfAt = 0L
    private var identJob: Job? = null

    // --- podgląd na żywo: co jest teraz pod krzyżem ---
    private var liveJob: Job? = null
    private var liveText: String? = null
    private var liveAt = 0L

    // --- wyszukiwarka i nazwy miejscowości ---
    private lateinit var searchPanel: SearchPanel
    private var pinItem: SearchItem? = null
    private var pin: PinInfo? = null
    private var pinJob: Job? = null
    private var pinAt = 0L
    private var placeObs: List<PlaceObs> = emptyList()
    private var placeJob: Job? = null
    private var placeScene: SceneData? = null
    private var placeKey = -1L
    private var placePos: DoubleArray? = null
    private var placeAt = 0L

    // --- triangulacja ---
    private val sightings = ArrayList<Sighting>()
    /** Szacowana odległość celu z pierwszego namiaru [m] – do podpowiedzi, ile odejść. */
    private var triRange = Double.NaN

    // --- lokalizacja ---
    private val locFilter = LocationFilter()
    private var obsLat = Double.NaN
    private var obsLon = Double.NaN
    private var obsAcc = Double.NaN
    private var gpsAltMsl = Double.NaN
    private var lastFixAt = 0L
    private var firstFixAt = 0L
    private var manualVersionSeen = -1

    private var statusText: String? = null
    private var statusProgress = 0f
    private var sceneError: String? = null
    private var message: String? = null
    private var messageUntil = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onLocation(it) }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.CAMERA] == true) startCamera()
        if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true) startLocation()
        if (grants[Manifest.permission.CAMERA] != true) showMessage("BRAK UPRAWNIENIA DO APARATU")
    }

    // ================================================================ cykl życia

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        previewView = findViewById(R.id.preview)
        hud = findViewById(R.id.hud)
        btnTarget = findViewById(R.id.btnTarget)
        btnAuto = findViewById(R.id.btnAuto)
        btnManual = findViewById(R.id.btnManual)
        btnZero = findViewById(R.id.btnZero)
        btnMode = findViewById(R.id.btnMode)
        btnMap = findViewById(R.id.btnMap)
        btnSettings = findViewById(R.id.btnSettings)
        btnReset = findViewById(R.id.btnReset)
        btnSun = findViewById(R.id.btnSun)
        btnTri = findViewById(R.id.btnTri)

        orientation = OrientationProvider(this) { onSensorUpdate() }
        engine = SceneEngine(this, lifecycleScope)
        fused = LocationServices.getFusedLocationProviderClient(this)

        setupButtons()
        setupTouch()
        searchPanel = SearchPanel(this, engine, { doubleArrayOf(obsLat, obsLon) }, { pinItem != null }, { setPin(it) }, { clearPin() })
        findViewById<android.view.View>(R.id.btnSearch).setOnClickListener { searchPanel.open() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (searchPanel.isOpen) searchPanel.close() else finish()
            }
        })
        findViewById<android.view.View>(R.id.buttons).addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            hud.rightInset = v.width.toFloat() + 6 * resources.displayMetrics.density
        }
        previewView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> rebuildCameraModel() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.status.collect { onSceneStatus(it) }
            }
        }

        if (!orientation.hasRotationVector) {
            showMessage("BRAK CZUJNIKA ORIENTACJI (ROTATION VECTOR)")
        }
        requestPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        val s = Settings.load(this)
        val fovChanged = settings?.fovCorrectionPct != s.fovCorrectionPct
        settings = s
        hud.setHudColor(s.hudColor)
        displayRot = currentDisplayRotation()
        orientation.start()
        if (hasLocationPermission()) startLocation()
        if (fovChanged) rebuildCameraModel()
        // pozycja ustawiona ręcznie na mapie
        if (AppState.manualLocationVersion != manualVersionSeen) {
            manualVersionSeen = AppState.manualLocationVersion
            val m = AppState.manualLocation
            if (m != null) {
                setObserver(m[0], m[1], 1.0, force = true)
                showMessage("POZYCJA RĘCZNA Z MAPY")
            } else {
                locFilter.clear()
                if (!obsLat.isNaN()) engine.update(obsLat, obsLon, gpsAltMsl, s, force = true)
            }
        } else if (!obsLat.isNaN()) {
            engine.update(obsLat, obsLon, gpsAltMsl, s)
        }
        if (!obsLat.isNaN()) engine.updateMap(obsLat, obsLon, s)
    }

    override fun onPause() {
        super.onPause()
        orientation.stop()
        fused.removeLocationUpdates(locationCallback)
        if (autoCalibRunning) {
            autoCalibRunning = false
            grabber.cancel()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
    }

    // ================================================================ uprawnienia

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val camOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) startCamera()
        if (camOk && hasLocationPermission()) return
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    // ================================================================ aparat

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val rot = currentDisplayRotation()
            val rs = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val pv = Preview.Builder()
                .setResolutionSelector(rs)
                .setTargetRotation(rot)
                .build()
            pv.setSurfaceProvider(previewView.surfaceProvider)
            val rsA = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        android.util.Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(rsA)
                .setTargetRotation(rot)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor, grabber)
            try {
                provider.unbindAll()
                val cam = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, analysis)
                camera = cam
                preview = pv
                cam.cameraInfo.zoomState.observe(this) { zs ->
                    zoomRatio = zs.zoomRatio.toDouble()
                    rebuildCameraModel()
                }
                rebuildCameraModel()
            } catch (e: Exception) {
                showMessage("BŁĄD APARATU: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Model kamery z fizycznych parametrów matrycy i obiektywu (Camera2). */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun rebuildCameraModel() {
        val vw = previewView.width
        val vh = previewView.height
        if (vw == 0 || vh == 0) return
        val corr = 1.0 + (settings?.fovCorrectionPct ?: 0.0) / 100.0
        val cam = camera
        val info = preview?.resolutionInfo
        var model: CameraModel? = null
        if (cam != null && info != null) {
            try {
                val c2 = Camera2CameraInfo.from(cam.cameraInfo)
                val focal = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val phys = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val pix = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val act = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                if (focal != null && phys != null && pix != null && act != null) {
                    val res = info.resolution
                    val sw = max(res.width, res.height)
                    val sh = min(res.width, res.height)
                    // aktywna tablica matrycy jest pozioma; strumień liczymy w tej samej orientacji
                    val aw = max(act.width(), act.height())
                    val ah = min(act.width(), act.height())
                    val pw = max(pix.width, pix.height)
                    val ph = min(pix.width, pix.height)
                    val physW = max(phys.width, phys.height).toDouble()
                    val physH = min(phys.width, phys.height).toDouble()
                    model = CameraModel.fromPhysical(
                        vw, vh, focal.toDouble(), physW, physH, pw, ph, aw, ah,
                        sw, sh, rotated = vh > vw, zoom = zoomRatio, fovCorrection = corr
                    )
                }
            } catch (e: Exception) {
                model = null
            }
        }
        if (model == null) {
            model = CameraModel.fromHfov(vw, vh, 63.0, 4.0 / 3.0, zoomRatio, corr)
            if (info == null) hud.postDelayed({ rebuildCameraModel() }, 500)
        }
        camModel = model
        AppState.hfov = model.hfovDeg
    }

    @Suppress("DEPRECATION")
    private fun currentDisplayRotation(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.rotation ?: Surface.ROTATION_90
        else windowManager.defaultDisplay.rotation

    // ================================================================ lokalizacja

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (!hasLocationPermission()) return
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        fused.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
        fused.lastLocation.addOnSuccessListener { l -> if (l != null && obsLat.isNaN()) onLocation(l) }
    }

    private fun onLocation(l: Location) {
        lastFixAt = System.currentTimeMillis()
        if (firstFixAt == 0L) firstFixAt = lastFixAt
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && l.hasMslAltitude()) {
            gpsAltMsl = l.mslAltitudeMeters
        }
        if (AppState.manualLocation != null) return
        val f = locFilter.add(l)
        setObserver(f[0], f[1], f[2], force = false)
    }

    private fun setObserver(lat: Double, lon: Double, acc: Double, force: Boolean) {
        obsLat = lat
        obsLon = lon
        obsAcc = acc
        AppState.observerLat = lat
        AppState.observerLon = lon
        AppState.gpsAccuracy = acc
        val decl = GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination
        orientation.declinationDeg = decl.toDouble()
        val s = settings ?: Settings.load(this).also { settings = it }
        // Pierwsze obliczenie dopiero przy rozsądnej dokładności (lub ręcznej pozycji)
        if (!force && engine.scene == null && !engine.isBusy && acc > 60 &&
            System.currentTimeMillis() - firstFixAt < 15_000) {
            statusText = String.format(Locale.US, "OCZEKIWANIE NA DOKŁADNY GPS (±%.0f m)", acc)
            return
        }
        engine.update(lat, lon, gpsAltMsl, s, force)
        engine.updateMap(lat, lon, s)
    }

    private fun onSceneStatus(st: SceneStatus) {
        when (st) {
            is SceneStatus.Idle -> { statusText = "OCZEKIWANIE NA POZYCJĘ GPS"; statusProgress = 0f }
            is SceneStatus.Loading -> { statusText = st.text; statusProgress = st.progress; sceneError = null }
            is SceneStatus.Ready -> {
                statusText = null
                sceneError = null
                AppState.scene = st.scene
                refreshTarget(st.scene)
                showMessage("SCENA GOTOWA: ${st.scene.peaks.size} SZCZYTÓW W ZASIĘGU")
            }
            is SceneStatus.Error -> {
                statusText = null
                sceneError = st.message
                showMessage("BŁĄD DANYCH: ${st.message}")
            }
        }
        hud.invalidate()
    }

    // ================================================================ orientacja i HUD

    private fun currentPose(): Pose? {
        val base = orientation.basePose(displayRot) ?: return null
        return PoseMath.applyOffsets(base, yawOff, pitchOff, rollOff)
    }

    /** Szacowana niepewność orientacji (1σ) [deg]. */
    private fun sigmaDeg(): Double {
        val gyro = orientation.mode == OrientationProvider.Mode.GYRO
        val minutes = (System.currentTimeMillis() - calibAt) / 60_000.0
        var s = when (calibKind) {
            CalibKind.AUTO -> {
                val ys = if (calibYawSigma.isFinite()) calibYawSigma else 0.3
                max(0.2, sqrt(ys * ys + 0.1 * 0.1))
            }
            CalibKind.TARGET -> max(0.3, calibResidual)
            CalibKind.SUN -> 0.25
            CalibKind.MANUAL -> 0.6
            CalibKind.NONE -> {
                val h = orientation.headingAccuracyDeg
                if (!h.isNaN() && h > 0) max(2.0, h) else OrientationProvider.sigmaForAccuracy(orientation.magAccuracy)
            }
        }
        if (calibKind != CalibKind.NONE) {
            s = if (gyro) sqrt(s * s + (0.3 + 0.4 * minutes).let { it * it })
            else sqrt(s * s + 1.0)
        }
        val field = orientation.magFieldUT
        if (!gyro && !field.isNaN() && (field < 20 || field > 75)) s *= 2
        return s
    }

    /** Niepewność pochylenia (1σ) [deg]: akcelerometr ~1°, po kalibracji ~0.3°. */
    private fun sigmaElDeg(): Double = when (calibKind) {
        CalibKind.NONE -> 1.0
        CalibKind.MANUAL -> 0.5
        else -> 0.3
    }

    private fun onSensorUpdate() {
        val pose = currentPose()
        val sc = engine.scene
        val now = System.currentTimeMillis()
        if (pose != null) AppState.heading = pose.heading
        if (pose != null && sc != null && now - lastLrfAt > 250 && liveJob?.isActive != true) {
            lastLrfAt = now
            updateLive(pose, sc, now)
        }
        if (sc != null) {
            if (now - placeAt > 1500 && placeJob?.isActive != true) { placeAt = now; updatePlaces(sc) }
            if (pinItem != null && now - pinAt > 1500 && pinJob?.isActive != true) refreshPin(sc, select = false)
        }
        hud.frame = buildFrame(pose, sc)
        hud.invalidate()
    }

    // ================================================================ miejscowości i znacznik

    /** Kierunki do najbliższych miejscowości – liczone w tle, gdy zmieni się miejsce albo dojdą dane. */
    private fun updatePlaces(sc: SceneData) {
        if (settings?.showPlaces == false || obsLat.isNaN()) return
        val p = placePos
        val key = engine.placesKey
        if (sc === placeScene && key == placeKey && p != null && SceneEngine.distance(p[0], p[1], obsLat, obsLon) < 40) return
        placeScene = sc
        placeKey = key
        placePos = doubleArrayOf(obsLat, obsLon)
        val v = viewpoint(sc)
        placeJob = lifecycleScope.launch {
            placeObs = withContext(Dispatchers.Default) {
                val r = sc.structRadius * 1.2
                PlaceLabels.nearest(engine.allPlaces(), v.frame.lat, v.frame.lon, r).mapNotNull { Identifier.observePlace(v.terrain, it, r) }
            }
        }
    }

    private fun setPin(item: SearchItem) {
        pinItem = item
        pin = null
        AppState.pin = null
        val sc = engine.scene
        if (sc == null || obsLat.isNaN()) {
            showMessage("ZNACZNIK POJAWI SIĘ PO USTALENIU POZYCJI I TERENU", 5000)
            return
        }
        pinJob?.cancel()
        refreshPin(sc, select = true)
        // dokładna mapa celu: wysokość budynku
        if (settings?.useMap != false) lifecycleScope.launch { engine.focusPoint(item.lat, item.lon) }
    }

    private fun clearPin() {
        pinJob?.cancel()
        pinItem = null
        pin = null
        AppState.pin = null
        if (target?.searched == true) { target = null; AppState.target = null; btnZero.isEnabled = false }
        showMessage("ZNACZNIK USUNIĘTY")
    }

    /** Kierunek i widoczność wybranego miejsca z bieżącej pozycji. */
    private fun refreshPin(sc: SceneData, select: Boolean) {
        val item = pinItem ?: return
        val first = select || pin == null
        pinAt = System.currentTimeMillis()
        val v = viewpoint(sc)
        val map = if (settings?.useMap != false) engine.map else null
        pinJob = lifecycleScope.launch {
            val l = withContext(Dispatchers.Default) {
                Locator.locate(v.frame, v.terrain, sc.elev, map, item.lat, item.lon, item.height, item.placeRank > 0)
            }
            if (pinItem !== item) return@launch
            val p = PinInfo(item, l)
            pin = p
            AppState.pin = p
            if (first || target?.searched == true) {
                if (first) identJob?.cancel()
                val t = pinTarget(p, v.frame)
                target = t
                AppState.target = t
                btnZero.isEnabled = l.sight == Sight.VISIBLE
            }
            if (first) showMessage(item.title.uppercase(PL) + ": " + HudView.fmtDist(l.distance) + ", " + HudView.sightText(l).uppercase(PL), 6000)
        }
    }

    private fun pinTarget(p: PinInfo, f: ObserverFrame): TargetInfo {
        val i = p.item
        val l = p.loc
        val top = if (l.groundH.isNaN()) Double.NaN else l.groundH + l.height
        val details = ArrayList<String>()
        if (i.address.isNotEmpty() && i.name.isNotEmpty()) details.add("ADRES " + i.address)
        details.add("WIDOK " + HudView.sightText(l))
        return TargetInfo(
            name = i.title, kindLabel = i.kind, locality = i.city, isPeak = false, isStructure = false, objectId = -1,
            lat = i.lat, lon = i.lon, height = top, structHeight = Double.NaN, heightEstimated = true,
            distance = l.distance, azimuth = l.azimuth, elevation = l.elevation, elTop = l.elevation, azHalf = 0.0,
            confidence = 1.0, rangeMin = Double.NaN, rangeMax = Double.NaN, margin = Double.NaN, visibility = null, separation = Double.NaN,
            alternatives = emptyList(), corridor = emptyList(), source = "WYSZUKIWARKA (OSM)", mgrs = Mgrs.format(i.lat, i.lon),
            deltaH = top - f.height, details = details, searched = true)
    }

    private fun buildFrame(pose: Pose?, sc: SceneData?): HudFrame {
        val s = settings
        val now = System.currentTimeMillis()
        val lines = ArrayList<String>()
        val warnings = ArrayList<String>()
        val manual = AppState.manualLocation != null
        if (obsLat.isNaN()) {
            lines.add("GPS  BRAK POZYCJI")
            warnings.add("BRAK POZYCJI GPS")
        } else {
            lines.add(String.format(Locale.US, "%s ±%.0f m  %s %s",
                if (manual) "POZ.RĘCZ" else "GPS",
                obsAcc, Geo.formatLat(obsLat), Geo.formatLon(obsLon)))
            if (!manual && now - lastFixAt > 10_000) warnings.add("UTRATA SYGNAŁU GPS")
            if (!manual && obsAcc > 25) warnings.add(String.format(Locale.US, "SŁABY GPS ±%.0f m", obsAcc))
        }
        if (sc != null) {
            lines.add(String.format(Locale.US, "ALT %.0f m (%s)  TEREN %.0f m", sc.frame.height, sc.altitudeSource, sc.groundElevation))
            engine.mapStatus?.let { lines.add(it) }
        }
        val gyro = orientation.mode == OrientationProvider.Mode.GYRO
        val field = orientation.magFieldUT
        lines.add(String.format(Locale.US, "KOMPAS %s  POLE %s  TRYB %s",
            OrientationProvider.accuracyLabel(orientation.magAccuracy),
            if (field.isNaN()) "--" else String.format(Locale.US, "%.0f µT", field),
            if (gyro) "GYRO" else "MAG"))
        val sigma = sigmaDeg()
        val calTxt = when (calibKind) {
            CalibKind.NONE -> "BRAK"
            CalibKind.AUTO -> String.format(Locale.US, "AUTO (%.2f°)", calibResidual)
            CalibKind.TARGET -> "NA CEL"
            CalibKind.SUN -> "SŁOŃCE"
            CalibKind.MANUAL -> "RĘCZNA"
        }
        lines.add(String.format(Locale.US, "KAL %s  σ ±%.1f°  KOR %+.1f/%+.1f/%+.1f", calTxt, sigma, yawOff, pitchOff, rollOff))
        camModel?.let {
            val vis = sc?.peaks?.count { p -> p.visibility != pl.terrahud.terrain.Visibility.HIDDEN } ?: 0
            lines.add(String.format(Locale.US, "FOV %.1f°×%.1f°  ZOOM %.1f×  SZCZYTY %d/%d",
                it.hfovDeg, it.vfovDeg, zoomRatio, vis, sc?.peaks?.size ?: 0))
        }
        if (!gyro && orientation.magAccuracy <= android.hardware.SensorManager.SENSOR_STATUS_ACCURACY_LOW &&
            calibKind == CalibKind.NONE) warnings.add("KALIBRUJ KOMPAS: RUCH ÓSEMKOWY")
        if (!gyro && !field.isNaN() && (field < 20 || field > 75)) warnings.add("ZAKŁÓCENIA MAGNETYCZNE")
        if (calibKind == CalibKind.NONE && sc != null) warnings.add("BRAK KALIBRACJI – AUTO KAL, SŁOŃCE LUB ZERUJ NA WIEŻĘ")
        sceneError?.let { warnings.add("DANE: $it") }

        val msg = if (now < messageUntil) message else null
        return HudFrame(
            pose = pose, camera = camModel, scene = sc, target = target,
            lrf = lrf, lrfMgrs = lrfMgrs,
            statusLines = lines, warnings = warnings,
            loadingText = statusText, loadingProgress = statusProgress,
            manualCalib = manualCalib, autoCalibRunning = autoCalibRunning,
            sigmaDeg = sigma,
            showHidden = s?.showHidden ?: false,
            showUnnamed = s?.showUnnamed ?: false,
            maxLabels = s?.maxLabels ?: 30,
            message = msg,
            showStructures = s?.showStructures ?: true,
            showPlaces = s?.showPlaces ?: true,
            sun = if (obsLat.isNaN()) null else sunCache(now),
            live = if (now - liveAt < 2500) liveText else null,
            triangulation = triStatus(),
            pin = pin,
            places = placeObs,
            placesHidden = s?.placesHidden ?: true,
            maxPlaces = s?.maxPlaces ?: 10
        )
    }

    private var sunAt = 0L
    private var sunPos: DoubleArray? = null

    /** Pozycja Słońca odświeżana co 5 s (do symbolu ☉ w HUD). */
    private fun sunCache(now: Long): DoubleArray? {
        if (sunPos == null || now - sunAt > 5000) {
            sunPos = Sun.position(now, obsLat, obsLon)
            sunAt = now
        }
        return sunPos
    }

    private fun showMessage(m: String, ms: Long = 4000) {
        message = m
        messageUntil = System.currentTimeMillis() + ms
        if (::hud.isInitialized) hud.invalidate()
    }

    // ================================================================ sterowanie

    private fun setupButtons() {
        btnTarget.setOnClickListener {
            identifyAt(hud.width / 2.0, hud.height / 2.0, fromTap = false)
        }
        btnAuto.setOnClickListener { startAutoCalib() }
        btnManual.setOnClickListener {
            manualCalib = !manualCalib
            btnManual.isSelected = manualCalib
            if (!manualCalib && calibKind == CalibKind.MANUAL) {
                calibAt = System.currentTimeMillis()
                maybeSwitchToGyro()
                showMessage("KALIBRACJA RĘCZNA ZAPISANA")
            }
        }
        btnZero.setOnClickListener { zeroOnTarget() }
        btnSun.setOnClickListener { sunCalibrate() }
        btnTri.setOnClickListener { addSighting() }
        btnTri.setOnLongClickListener {
            clearSightings()
            showMessage("NAMIARY TRIANGULACJI USUNIĘTE")
            true
        }
        btnMode.setOnClickListener {
            val next = if (orientation.mode == OrientationProvider.Mode.MAG) OrientationProvider.Mode.GYRO else OrientationProvider.Mode.MAG
            orientation.setMode(next, displayRot)
            updateModeButton()
            showMessage(if (orientation.mode == OrientationProvider.Mode.GYRO)
                "TRYB ŻYROSKOPOWY: STABILNY KURS, ZERUJ CO KILKA MINUT" else "TRYB MAGNETYCZNY (KOMPAS)")
        }
        btnMap.setOnClickListener { startActivity(Intent(this, MapActivity::class.java)) }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnReset.setOnClickListener {
            yawOff = 0.0; pitchOff = 0.0; rollOff = 0.0
            calibKind = CalibKind.NONE
            calibResidual = Double.NaN
            orientation.setMode(OrientationProvider.Mode.MAG, displayRot)
            updateModeButton()
            showMessage("KALIBRACJA WYZEROWANA")
        }
        btnReset.setOnLongClickListener {
            identJob?.cancel()
            target = null
            AppState.target = null
            showMessage("CEL ZWOLNIONY")
            true
        }
        updateModeButton()
    }

    private fun updateModeButton() {
        btnMode.text = if (orientation.mode == OrientationProvider.Mode.GYRO) "GYRO" else "MAG"
        btnMode.isSelected = orientation.mode == OrientationProvider.Mode.GYRO
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouch() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val zs = cam.cameraInfo.zoomState.value ?: return true
                val z = (zoomRatio * detector.scaleFactor).toFloat().coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                cam.cameraControl.setZoomRatio(z)
                return true
            }
        })
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val t = target
                val p = pinItem
                if (p != null && hud.pinRect.contains(e.x, e.y)) openInGoogleMaps(this@MainActivity, p.lat, p.lon)
                else if (t != null && t.hasPosition && hud.panelRect.contains(e.x, e.y)) openInGoogleMaps(this@MainActivity, t.lat, t.lon)
                else if (!manualCalib) identifyAt(e.x.toDouble(), e.y.toDouble(), fromTap = true)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (pinItem != null) clearPin()
                identJob?.cancel()
                target = null
                AppState.target = null
                showMessage("CEL ZWOLNIONY")
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!manualCalib || scale.isInProgress || e2.pointerCount > 1) return false
                val cam = camModel ?: return false
                val ppd = cam.pxPerDeg
                // przeciąganie nakładki: w prawo => mniejszy azymut aparatu, w dół => większe pochylenie
                yawOff += distanceX / ppd
                pitchOff -= distanceY / ppd
                calibKind = CalibKind.MANUAL
                calibAt = System.currentTimeMillis()
                onSensorUpdate()
                return true
            }
        })
        hud.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) gestures.onTouchEvent(ev)
            true
        }
    }

    // ================================================================ identyfikacja

    private fun identifyAt(x: Double, y: Double, fromTap: Boolean) {
        val sc = engine.scene
        val pose = currentPose()
        val cam = camModel
        if (sc == null || pose == null || cam == null) {
            showMessage("SCENA NIEGOTOWA – CZEKAJ NA DANE TERENU")
            return
        }
        val ae = Geo.azElFromDir(cam.unproject(pose, x, y))
        val tolDeg = if (fromTap) Math.toDegrees(atan(22.0 * resources.displayMetrics.density / cam.f)) else 0.05
        val v = viewpoint(sc)
        val sAz = sigmaDeg()
        val sEl = sigmaElDeg()
        val useMap = settings?.useMap ?: true
        identJob?.cancel()
        identJob = lifecycleScope.launch {
            val first = withContext(Dispatchers.Default) { analyze(sc, v, ae[0], ae[1], sAz, sEl, tolDeg) }
            showTarget(first)
            if (!first.t.hasPosition) showMessage("BRAK OBIEKTU I TERENU W OSI – POKAZUJĘ KIERUNEK I MIEJSCOWOŚCI")
            // dociągnij dokładną mapę wskazanego miejsca (budynki, POI) i policz jeszcze raz
            val fan = first.fan
            if (useMap && fan != null && fan.n > 0) {
                if (refine(fan)) showTarget(withContext(Dispatchers.Default) { analyze(sc, v, ae[0], ae[1], sAz, sEl, tolDeg) })
            }
        }
    }

    /** Dociąga dokładną mapę miejsca; true, gdy doszły nowe kafle (także przy przerwaniu po czasie). */
    private suspend fun refine(g: GroundSamples): Boolean {
        val before = engine.map.keys().size
        return withTimeoutOrNull(12_000) { engine.focusMap(g) } ?: (engine.map.keys().size != before)
    }

    /** Stanowisko w chwili pomiaru: dla bliskich celów liczy się każdy metr, nie pozycja sprzed 100 m. */
    private class Viewpoint(val frame: ObserverFrame, val terrain: TerrainScene, val moved: Boolean, val gpsAcc: Double)

    private fun viewpoint(sc: SceneData): Viewpoint {
        val acc = if (obsAcc.isNaN()) 10.0 else obsAcc
        if (obsLat.isNaN() || SceneEngine.distance(obsLat, obsLon, sc.frame.lat, sc.frame.lon) < 5)
            return Viewpoint(sc.frame, sc.terrain, false, acc)
        val g = sc.elev.elevation(obsLat, obsLon)
        // ta sama wysokość nad gruntem co w scenie (oczy, wieża widokowa, wysokość z GPS)
        val above = if (sc.groundElevation.isNaN()) 1.6 else sc.frame.height - sc.groundElevation
        val h = if (g.isNaN()) sc.frame.height else g + above
        val f = ObserverFrame(obsLat, obsLon, h, sc.frame.refractionK)
        return Viewpoint(f, TerrainScene(f, sc.elev, sc.terrain.maxDist), true, acc)
    }

    private class Analysis(val t: TargetInfo, val id: Identification2?, val fan: GroundSamples?)

    private fun showTarget(a: Analysis) {
        a.id?.let { AppState.lastIdent = it }
        target = a.t
        AppState.target = a.t
        btnZero.isEnabled = a.t.isPeak || a.t.isStructure
        hud.invalidate()
    }

    /** Pełna identyfikacja (wątek w tle): szczyty i wieże + mapa pod celownikiem. */
    private fun analyze(sc: SceneData, v: Viewpoint, az: Double, el: Double, sAz: Double, sEl: Double, tol: Double): Analysis {
        val useMap = settings?.useMap ?: true
        var peaks: List<PeakObs> = sc.peaks
        var structs: List<StructObs> = sc.structures
        if (v.moved) {
            // po przejściu kilkudziesięciu metrów bliskie obiekty są w innym kierunku
            val lim = 25.0 + 2 * sAz
            peaks = sc.peaks.filter { kotlin.math.abs(Geo.angleDiff(it.azimuth, az)) < lim }.mapNotNull { v.terrain.observePeak(it.peak) }
            structs = Identifier.applyOcclusion(sc.structures.filter { kotlin.math.abs(Geo.angleDiff(it.azimuth, az)) < lim || it.distance < 1000 }
                .mapNotNull { Identifier.observeStructure(v.terrain, it.s, sc.structRadius) })
        }
        fun fan(d: Double): GroundSamples {
            val gps = if (d.isNaN()) 0.0 else Math.toDegrees(atan(v.gpsAcc / max(d, 50.0)))
            return AimFan.cast(v.frame, sc.elev, if (useMap) engine.map else null, az, el,
                sqrt(sAz * sAz + tol * tol + gps * gps), sqrt(sEl * sEl + tol * tol), v.terrain.maxDist)
        }
        // błąd GPS w stopniach zależy od odległości, więc druga runda zna już odległość
        var g = fan(Double.NaN)
        val d0 = g.distQuantile(0.5)
        if (!d0.isNaN() && Math.toDegrees(atan(v.gpsAcc / max(d0, 50.0))) > 0.3 * sAz) g = fan(d0)
        val ground = GroundIdentifier.identify(g, v.frame, sc.elev, if (useMap) engine.map else null, engine.allPlaces(), sc.peaks, engine.landmarks)
        val id = Identifier.identify(
            v.terrain, az, el, peaks, structs, sc.places, sAz, sEl, v.gpsAcc, tol, sc.structRadius * 1.2, g
        )
        val r = TargetResolver.resolve(id, ground, sqrt(sAz * sAz + tol * tol), sqrt(sEl * sEl + tol * tol))
        return Analysis(targetFrom(r, id, sc, v.frame), id, g)
    }

    private fun targetFrom(r: Resolution, id: Identification2, sc: SceneData, f: ObserverFrame): TargetInfo {
        val g = r.ground
        val details = ArrayList(if (g == null) emptyList() else groundDetails(g))
        val unsure = id.hit != null && (id.rangeMax.isInfinite() || id.rangeMax - id.rangeMin > 0.6 * id.hit.distance)
        // celownik częściej mija ziemię, niż w nią trafia (np. las na płaskim horyzoncie): uczciwiej podać kierunek
        if (g == null || !r.useGround || g.sky >= 0.5) {
            val c = r.best?.tall
            val base = buildTarget(if (c == null) id.copy(best = null) else id.copy(best = c.copy(probability = r.best!!.probability)), sc)
            if (c == null) details.add(TRI_HINT)
            return base.copy(details = details, alternatives = optionTexts(r, c?.title))
        }
        if (unsure) details.add(TRI_HINT)
        return groundTarget(g, r, f, g.confidence * r.groundShare, "MAPA OSM + TEREN", id.azimuth, id.elevation)
            .copy(details = details, corridor = id.corridor.map { cp -> (if (cp.likely) "*" else "") + cp.place.name + " " + HudView.fmtDist(cp.along) })
    }

    private fun groundTarget(g: GroundAnswer, r: Resolution, f: ObserverFrame, conf: Double, source: String, az: Double, el: Double): TargetInfo {
        val isObj = g.level == pl.terrahud.terrain.GroundLevel.OBJECT
        val top = g.candidates.firstOrNull()
        val hObj = if (isObj && top != null) top.height else Double.NaN
        val o = f.observe(g.lat, g.lon, if (g.h.isNaN()) f.height else g.h + (if (hObj.isNaN()) 0.0 else hObj / 2))
        return TargetInfo(
            name = g.title, kindLabel = g.kindLabel, locality = if (g.title.contains(g.place)) "" else g.place,
            isPeak = false, isStructure = false, objectId = -1,
            lat = g.lat, lon = g.lon, height = g.h, structHeight = Double.NaN, heightEstimated = true,
            distance = g.distance,
            // ramka zostaje tam, gdzie wskazał użytkownik; na obiekt przeskakuje tylko przy pewnym trafieniu
            azimuth = if (isObj) o.azimuth else az, elevation = if (isObj) o.elevation else el,
            elTop = if (isObj) o.elevation else el, azHalf = 0.0, confidence = conf,
            rangeMin = g.distMin, rangeMax = if (g.sky > 0.1) Double.POSITIVE_INFINITY else g.distMax,
            margin = Double.NaN, visibility = null, separation = Double.NaN,
            alternatives = optionTexts(r, g.title), corridor = emptyList(), source = source,
            mgrs = Mgrs.format(g.lat, g.lon), deltaH = g.h - f.height, details = groundDetails(g)
        )
    }

    private fun optionTexts(r: Resolution, skip: String?): List<String> = r.options
        .filter { it.title != skip && it.probability >= 0.03 }.take(4)
        .map { o ->
            val d = o.tall?.distance ?: o.ground?.distance ?: Double.NaN
            val t = if (o.title.startsWith(o.kindLabel) || o.kindLabel == "Pokrycie terenu") o.title else "${o.kindLabel}: ${o.title}"
            String.format(Locale.US, "%s %s %d%%", t, HudView.fmtDist(d), (o.probability * 100).roundToInt())
        }

    private fun groundDetails(g: GroundAnswer): List<String> {
        val l = ArrayList<String>()
        if (g.placeText.isNotEmpty()) l.add("GDZIE " + g.placeText)
        if (g.coverText.isNotEmpty()) l.add("TEREN " + g.coverText)
        if (g.slopeOf.isNotEmpty()) l.add("STOK  " + g.slopeOf)
        if (g.region.isNotEmpty()) l.add("OBSZAR " + g.region)
        return l
    }

    /** Podgląd na żywo pod krzyżem i dalmierz – mały wachlarz, w tle. */
    private fun updateLive(pose: Pose, sc: SceneData, now: Long) {
        val v = viewpoint(sc)
        val az = pose.heading
        val el = pose.pitch
        val sAz = sigmaDeg()
        val sEl = sigmaElDeg()
        val s = settings
        val map = if (s?.useMap != false) engine.map else null
        // dalmierz działa zawsze; nazwa tylko, gdy obraz nie ucieka
        val named = s?.liveIdent != false && orientation.angularSpeed < 20
        liveJob = lifecycleScope.launch {
            val r = withContext(Dispatchers.Default) {
                val g = if (named) AimFan.cast(v.frame, sc.elev, map, az, el, sAz, sEl, v.terrain.maxDist, 9, 13)
                else AimFan.cast(v.frame, sc.elev, map, az, el, sAz, sEl, v.terrain.maxDist, 1, 1, 0.0)
                val a = if (named) GroundIdentifier.identify(g, v.frame, sc.elev, map, engine.allPlaces(), sc.peaks, engine.landmarks) else null
                g.center to a
            }
            lrf = r.first
            lrfMgrs = r.first?.let { Mgrs.format(it.lat, it.lon) }
            val a = r.second
            if (a != null && a.sky < 0.5) {
                val where = if (a.placeText.isEmpty() || a.title.contains(a.placeText)) "" else " · " + a.placeText
                val far = if (a.sky > 0.1) " lub dalej" else "–" + HudView.fmtDist(a.distMax)
                liveText = a.title + where + " · " + HudView.fmtDist(a.distMin) + far
                liveAt = System.currentTimeMillis()
            } else if (named) liveText = null
        }
    }

    // ================================================================ triangulacja

    /** Zapisz namiar na cel pod krzyżem. Od drugiego namiaru liczony jest punkt przecięcia. */
    private fun addSighting() {
        val sc = engine.scene
        val pose = currentPose()
        if (sc == null || pose == null || obsLat.isNaN()) {
            showMessage("TRIANGULACJA WYMAGA POZYCJI GPS I GOTOWEJ SCENY")
            return
        }
        val v = viewpoint(sc)
        val last = sightings.lastOrNull()
        val moved = if (last == null) 0.0 else SceneEngine.distance(last.lat, last.lon, obsLat, obsLon)
        if (last != null && moved < max(8.0, 1.5 * v.gpsAcc)) {
            showMessage(String.format(Locale.US, "TO SAMO MIEJSCE (%.0f m) – ODEJDŹ W BOK I NAMIERZ TEN SAM CEL. PRZYTRZYMAJ TRIANG, ABY ZACZĄĆ OD NOWA", moved), 6000)
            return
        }
        val sEl = sigmaElDeg()
        val onGround = pose.pitch < sc.skyline.angleAt(pose.heading) - 2 * sEl && lrf != null
        sightings.add(Sighting(obsLat, obsLon, v.frame.height, v.gpsAcc, pose.heading, pose.pitch, sigmaDeg(), sEl, onGround))
        if (sightings.size > 8) sightings.removeAt(0)
        AppState.sightings = sightings.toList()
        btnTri.text = getString(R.string.btn_tri_n, sightings.size)
        btnTri.isSelected = true
        if (sightings.size == 1) {
            triRange = lrf?.distance ?: target?.distance ?: Double.NaN
            showMessage("NAMIAR 1 ZAPISANY. ODEJDŹ W BOK, NAŁÓŻ KRZYŻ NA TEN SAM CEL I NACIŚNIJ TRIANG", 7000)
            return
        }
        when (val r = Triangulator.solveRobust(sightings, sc.elev)) {
            is FixResult.Fail -> showMessage("TRIANGULACJA: " + r.reason.uppercase(PL), 7000)
            is FixResult.Ok -> showFix(r.fix, sc, v)
        }
    }

    private fun showFix(fix: Fix, sc: SceneData, v: Viewpoint) {
        triRange = v.frame.inverse(fix.lat, fix.lon)[0]
        val useMap = settings?.useMap ?: true
        identJob?.cancel()
        identJob = lifecycleScope.launch {
            val g = withContext(Dispatchers.Default) {
                AimFan.around(v.frame, sc.elev, fix.lat, fix.lon, max(fix.sigmaMajor, 5.0), max(fix.sigmaMinor, 5.0), fix.axisAz)
            }
            val t = withContext(Dispatchers.Default) { fixTarget(fix, g, sc, v) }
            showTarget(Analysis(t, null, null))
            showMessage(
                if (fix.misfit > 2.5) "NAMIARY DO SIEBIE NIE PASUJĄ – CZY WSZYSTKIE SĄ NA TEN SAM CEL?"
                else String.format(Locale.US, "TRIANGULACJA: %s ± %.0f m (KĄT %.0f°)", HudView.fmtDist(t.distance), fix.sigmaMajor, fix.crossing), 7000)
            if (useMap && refine(g)) showTarget(Analysis(withContext(Dispatchers.Default) { fixTarget(fix, g, sc, v) }, null, null))
        }
    }

    private fun fixTarget(fix: Fix, g: GroundSamples, sc: SceneData, v: Viewpoint): TargetInfo {
        val f = v.frame
        val inv = f.inverse(fix.lat, fix.lon)
        val gh = sc.elev.elevation(fix.lat, fix.lon)
        val el = f.apparentElevation(inv[0], fix.height)
        val src = "TRIANGULACJA ${fix.count}×"
        val rMin = max(0.0, inv[0] - 1.28 * fix.sigmaMajor)
        val rMax = inv[0] + 1.28 * fix.sigmaMajor
        val extra = ArrayList<String>()
        extra.add(String.format(Locale.US, "BŁĄD  ±%.0f m wzdłuż, ±%.0f m w poprzek", fix.sigmaMajor, fix.sigmaMinor))
        if (!gh.isNaN()) {
            val above = fix.height - gh
            if (above > 2 * fix.heightSigma + 5) extra.add(String.format(Locale.US, "WSKAZANY PUNKT %.0f m nad gruntem (±%.0f)", above, fix.heightSigma))
        }
        val ans = GroundIdentifier.identify(g, f, sc.elev, if (settings?.useMap != false) engine.map else null, engine.allPlaces(), sc.peaks, engine.landmarks)
        if (ans == null) return TargetInfo(
            name = "PUNKT Z TRIANGULACJI", kindLabel = "Punkt", locality = "", isPeak = false, isStructure = false, objectId = -1,
            lat = fix.lat, lon = fix.lon, height = fix.height, structHeight = Double.NaN, heightEstimated = true,
            distance = inv[0], azimuth = inv[1], elevation = el, elTop = el, azHalf = 0.0, confidence = 0.0,
            rangeMin = rMin, rangeMax = rMax, margin = Double.NaN, visibility = null, separation = Double.NaN,
            alternatives = emptyList(), corridor = emptyList(), source = src, mgrs = Mgrs.format(fix.lat, fix.lon),
            deltaH = fix.height - f.height, details = extra, fix = fix)
        val r = TargetResolver.resolveFix(fix, ans, sc.structures, sc.peaks, if (gh.isNaN()) fix.height else gh)
        val c = r.best?.tall
        if (c == null) return groundTarget(ans, r, f, ans.confidence * r.groundShare, src, inv[1], el)
            .copy(rangeMin = rMin, rangeMax = rMax, details = extra + groundDetails(ans), fix = fix)
        val o = f.observe(c.lat, c.lon, c.topH)
        return TargetInfo(
            name = c.title, kindLabel = c.kindLabel, locality = c.locality.ifEmpty { ans.place },
            isPeak = c.peak != null, isStructure = c.struct != null, objectId = c.struct?.s?.id ?: c.peak?.peak?.id ?: -1L,
            lat = c.lat, lon = c.lon, height = c.topH, structHeight = c.structHeight, heightEstimated = c.heightEstimated,
            distance = o.distance, azimuth = o.azimuth, elevation = o.elevation, elTop = o.elevation, azHalf = c.struct?.azHalf ?: 0.0,
            confidence = r.best!!.probability, rangeMin = rMin, rangeMax = rMax,
            margin = c.struct?.margin ?: c.peak?.margin ?: Double.NaN, visibility = c.struct?.visibility ?: c.peak?.visibility,
            separation = Double.NaN, alternatives = optionTexts(r, c.title), corridor = emptyList(), source = src,
            mgrs = Mgrs.format(c.lat, c.lon), deltaH = c.topH - f.height, details = extra + groundDetails(ans), fix = fix)
    }

    private fun clearSightings() {
        sightings.clear()
        triRange = Double.NaN
        AppState.sightings = emptyList()
        btnTri.text = getString(R.string.btn_tri)
        btnTri.isSelected = false
    }

    /** Podpowiedź na ekranie: ile już odszedłeś w bok i ile potrzeba. */
    private fun triStatus(): String? {
        val s = sightings.lastOrNull() ?: return null
        if (obsLat.isNaN()) return null
        val inv = ObserverFrame(s.lat, s.lon, 0.0).inverse(obsLat, obsLon)
        val side = kotlin.math.abs(inv[0] * kotlin.math.sin((inv[1] - s.azimuth) * Geo.DEG))
        val d = if (triRange.isNaN()) 2000.0 else triRange
        val need = Triangulator.baselineFor(d, max(s.sigmaAz, sigmaDeg()), 0.15)
        return String.format(Locale.US, "TRIANG: NAMIARY %d · W BOK %.0f m / ZALECANE %.0f m%s", sightings.size, side, need,
            if (side >= need) " – NAMIERZ CEL I NACIŚNIJ TRIANG" else "")
    }

    private fun buildTarget(id: Identification2, sc: SceneData): TargetInfo {
        val obsH = sc.frame.height
        val chosen = id.best
        val alternatives = id.candidates.filter { it !== chosen }.take(3).map { c ->
            val loc = if (c.locality.isNotEmpty()) " · ${c.locality}" else ""
            String.format(Locale.US, "%s%s %d%%", shortTitle(c), loc, (c.probability * 100).roundToInt())
        }
        val corridor = id.corridor.map { cp ->
            (if (cp.likely) "*" else "") + cp.place.name + " " + HudView.fmtDist(cp.along)
        }
        if (chosen != null) {
            val st = chosen.struct
            val pk = chosen.peak
            return TargetInfo(
                name = chosen.title, kindLabel = chosen.kindLabel,
                locality = chosen.locality.ifEmpty { id.nearestPlace },
                isPeak = pk != null, isStructure = st != null,
                objectId = st?.s?.id ?: pk?.peak?.id ?: -1L,
                lat = chosen.lat, lon = chosen.lon, height = chosen.topH,
                structHeight = chosen.structHeight, heightEstimated = chosen.heightEstimated,
                distance = chosen.distance, azimuth = chosen.azimuth,
                elevation = chosen.elevation, elTop = st?.elTop ?: pk?.elevation ?: chosen.elevation,
                azHalf = st?.azHalf ?: 0.0,
                confidence = chosen.probability, rangeMin = Double.NaN, rangeMax = Double.NaN,
                margin = st?.margin ?: pk?.margin ?: Double.NaN,
                visibility = st?.visibility ?: pk?.visibility,
                separation = chosen.separation, alternatives = alternatives, corridor = corridor,
                source = "OBIEKT", mgrs = Mgrs.format(chosen.lat, chosen.lon), deltaH = chosen.topH - obsH
            )
        }
        val hit = id.hit
        if (!id.estLat.isNaN()) {
            // brak pewnego obiektu: najbardziej prawdopodobny punkt (teren lub kandydat)
            val top = id.candidates.firstOrNull()
            val fromCandidate = id.estSource == "PRAWDOPODOBNY OBIEKT" && top != null
            val h = when {
                fromCandidate -> top!!.topH
                hit != null -> hit.height
                else -> sc.terrain.elevationAt(id.estLat, id.estLon)
            }
            val title = when {
                fromCandidate -> "? " + top!!.title
                id.nearestPlace.isNotEmpty() -> "TEREN · okolice: ${id.nearestPlace}"
                else -> "TEREN"
            }
            return TargetInfo(
                name = title, kindLabel = if (fromCandidate) top!!.kindLabel else "Teren",
                locality = if (fromCandidate) top!!.locality.ifEmpty { id.nearestPlace } else id.nearestPlace,
                isPeak = false, isStructure = false, objectId = -1,
                lat = id.estLat, lon = id.estLon, height = h,
                structHeight = Double.NaN, heightEstimated = true,
                distance = id.estDistance, azimuth = id.azimuth, elevation = id.elevation,
                elTop = id.elevation, azHalf = 0.0,
                confidence = if (fromCandidate) top!!.probability else terrainConfidence(id),
                rangeMin = id.rangeMin, rangeMax = id.rangeMax,
                margin = Double.NaN, visibility = null, separation = Double.NaN,
                alternatives = alternatives, corridor = corridor, source = id.estSource,
                mgrs = Mgrs.format(id.estLat, id.estLon), deltaH = h - obsH
            )
        }
        // tylko kierunek (np. obiekt spoza bazy ponad horyzontem)
        return TargetInfo(
            name = "KIERUNEK " + String.format(Locale.US, "%.1f°", id.azimuth), kindLabel = "Kierunek",
            locality = "", isPeak = false, isStructure = false, objectId = -1,
            lat = Double.NaN, lon = Double.NaN, height = Double.NaN, structHeight = Double.NaN,
            heightEstimated = true, distance = Double.NaN, azimuth = id.azimuth, elevation = id.elevation,
            elTop = id.elevation, azHalf = 0.0, confidence = 0.0, rangeMin = Double.NaN, rangeMax = Double.NaN,
            margin = Double.NaN, visibility = null, separation = Double.NaN,
            alternatives = alternatives, corridor = corridor, source = "KIERUNEK", mgrs = "---", deltaH = Double.NaN
        )
    }

    private fun shortTitle(c: Candidate): String =
        if (c.title == c.kindLabel || c.title.startsWith(c.kindLabel)) c.title else "${c.kindLabel}: ${c.title}"

    private fun terrainConfidence(id: Identification2): Double {
        val h = id.hit ?: return 0.0
        if (!id.rangeMax.isFinite()) return 0.1
        return (1.0 - (id.rangeMax - id.rangeMin) / (2.0 * h.distance)).coerceIn(0.0, 1.0)
    }

    /** Po przebudowie sceny (zmiana pozycji) przelicz kierunek do celu. */
    private fun refreshTarget(sc: SceneData) {
        val t = target ?: return
        if (t.searched) return // odświeża je refreshPin
        val nt = when {
            t.isPeak -> sc.peaks.firstOrNull { it.peak.id == t.objectId }?.let { p ->
                t.copy(distance = p.distance, azimuth = p.azimuth, elevation = p.elevation, elTop = p.elevation,
                    margin = p.margin, visibility = p.visibility, deltaH = p.height - sc.frame.height)
            } ?: t
            t.isStructure -> sc.structures.firstOrNull { it.s.id == t.objectId }?.let { o ->
                t.copy(distance = o.distance, azimuth = o.azimuth, elevation = o.elTop, elTop = o.elTop,
                    azHalf = o.azHalf, margin = o.margin, visibility = o.visibility, deltaH = o.topH - sc.frame.height)
            } ?: t
            t.hasPosition -> {
                val o = sc.frame.observe(t.lat, t.lon, t.height)
                t.copy(distance = o.distance, azimuth = o.azimuth, elevation = o.elevation, elTop = o.elevation,
                    deltaH = t.height - sc.frame.height)
            }
            else -> t
        }
        target = nt
        AppState.target = nt
    }

    // ================================================================ kalibracja

    /**
     * Wyrównanie do namierzonego obiektu: użytkownik nakłada krzyż dokładnie na wierzchołek
     * (szczytu, wieży, komina, masztu, dzwonnicy…) i naciska ZERUJ.
     */
    private fun zeroOnTarget() {
        val t = target
        val pose = currentPose()
        val byPin = t?.searched == true && pin?.loc?.sight == Sight.VISIBLE
        if (t == null || !(t.isPeak || t.isStructure || byPin) || pose == null) {
            showMessage("NAMIERZ SZCZYT LUB WIEŻĘ, NAŁÓŻ KRZYŻ NA WIERZCHOŁEK I NACIŚNIJ ZERUJ")
            return
        }
        if (t.kindLabel.startsWith("Most")) {
            showMessage("MOST NIE NADAJE SIĘ DO ZEROWANIA – WYBIERZ WIEŻĘ, KOMIN LUB SZCZYT")
            return
        }
        val dYaw = Geo.angleDiff(t.azimuth, pose.heading)
        val dPitch = t.elTop - pose.pitch
        if (kotlin.math.abs(dYaw) > 25 || kotlin.math.abs(dPitch) > 10) {
            showMessage("ZA DUŻA KOREKTA – CZY KRZYŻ JEST NA WŁAŚCIWYM OBIEKCIE?")
            return
        }
        yawOff += dYaw
        // wysokość szacowana (brak tagu height) – pochylenia nie korygujemy
        val pitchOk = !t.heightEstimated
        if (pitchOk) pitchOff += dPitch
        calibKind = CalibKind.TARGET
        // obiekt szeroki kątowo (np. korpus kościoła) daje mniej dokładne zerowanie
        calibResidual = max(0.15, t.azHalf * 0.7)
        calibAt = System.currentTimeMillis()
        maybeSwitchToGyro()
        showMessage(String.format(Locale.US, "ZEROWANIE NA %s: ΔAZ %+.2f°%s", t.name.uppercase(Locale.forLanguageTag("pl")), dYaw,
            if (pitchOk) String.format(Locale.US, " ΔEL %+.2f°", dPitch) else " (TYLKO KURS – WYSOKOŚĆ SZACOWANA)"), 6000)
    }

    /** Kalibracja na Słońce: krzyż na środek tarczy słonecznej, przycisk SŁOŃCE. */
    private fun sunCalibrate() {
        val pose = currentPose()
        if (pose == null || obsLat.isNaN()) {
            showMessage("KALIBRACJA NA SŁOŃCE WYMAGA POZYCJI GPS")
            return
        }
        val sun = Sun.position(System.currentTimeMillis(), obsLat, obsLon)
        if (sun[1] < 8.0) {
            showMessage(String.format(Locale.US, "SŁOŃCE ZA NISKO (%.1f°) – POTRZEBA ≥ 8°", sun[1]))
            return
        }
        val dYaw = Geo.angleDiff(sun[0], pose.heading)
        val dPitch = sun[1] - pose.pitch
        if (kotlin.math.abs(dYaw) > 30 || kotlin.math.abs(dPitch) > 12) {
            showMessage("ZA DUŻA KOREKTA – NAŁÓŻ KRZYŻ NA ŚRODEK TARCZY SŁOŃCA (SYMBOL ☉ POKAZUJE PRZYBLIŻENIE)", 6000)
            return
        }
        yawOff += dYaw
        pitchOff += dPitch
        calibKind = CalibKind.SUN
        calibResidual = 0.15
        calibAt = System.currentTimeMillis()
        maybeSwitchToGyro()
        showMessage(String.format(Locale.US, "KALIBRACJA NA SŁOŃCE: ΔAZ %+.2f° ΔEL %+.2f°", dYaw, dPitch), 6000)
    }

    private fun maybeSwitchToGyro() {
        val auto = PreferenceManager.getDefaultSharedPreferences(this).getBoolean("auto_gyro", true)
        if (auto && orientation.mode == OrientationProvider.Mode.MAG && orientation.hasGyroMode) {
            orientation.setMode(OrientationProvider.Mode.GYRO, displayRot)
            updateModeButton()
        }
    }

    private fun startAutoCalib() {
        if (engine.scene == null || camModel == null) {
            showMessage("AUTO-KALIBRACJA WYMAGA GOTOWEJ SCENY")
            return
        }
        if (autoCalibRunning) {
            autoCalibRunning = false
            grabber.cancel()
            showMessage("AUTO-KALIBRACJA PRZERWANA")
            return
        }
        manualCalib = false
        btnManual.isSelected = false
        autoCalibRunning = true
        autoResults.clear()
        lastAutoMessage = ""
        autoDeadline = System.currentTimeMillis() + 12_000
        requestCalibFrame()
    }

    private fun requestCalibFrame() {
        val rot = displayRot
        grabber.requestFrame { img ->
            // wątek analizy obrazu
            val base = orientation.basePose(rot)
            val steady = orientation.isSteady()
            val cam = camModel
            val sc = engine.scene
            val res = if (base != null && cam != null && sc != null && steady) {
                runCalibration(img, base, cam, sc, yawOff, pitchOff, rollOff)
            } else null
            runOnUiThread { onCalibFrame(res, steady) }
        }
    }

    private fun runCalibration(
        img: FeatureImage, base: Pose, cam: CameraModel, sc: SceneData,
        y0: Double, p0: Double, r0: Double
    ): CalibrationResult {
        val w = img.w
        val h = img.h
        val sky = sc.skyline
        val pose = PoseMath.applyOffsets(base, y0, p0, r0)
        val rowLo = IntArray(w)
        val rowHi = IntArray(w)
        val v = DoubleArray(2)
        val nb = DoubleArray(2)
        val search = 12.0
        for (c in 0 until w) {
            rowLo[c] = 1; rowHi[c] = 0
            cam.bufferNormToView((c + 0.5) / w, 0.5, v)
            val ae = Geo.azElFromDir(cam.unproject(pose, v[0], v[1]))
            var sMin = Double.MAX_VALUE
            var sMax = -Double.MAX_VALUE
            var a = -search
            while (a <= search) {
                val s = sky.angleAt(ae[0] + a)
                if (s < sMin) sMin = s
                if (s > sMax) sMax = s
                a += 0.5
            }
            if (!cam.projectAzEl(pose, ae[0], sMax + 3.0, v)) continue
            cam.viewToBufferNorm(v[0], v[1], nb)
            val top = floor(nb[1] * h).toInt()
            if (!cam.projectAzEl(pose, ae[0], sMin - 3.0, v)) continue
            cam.viewToBufferNorm(v[0], v[1], nb)
            val bottom = floor(nb[1] * h).toInt()
            rowLo[c] = max(0, top)
            rowHi[c] = min(h - 1, bottom)
        }
        val rows = SkylineDetector.detect(img, rowLo, rowHi)
        val pts = ArrayList<DoubleArray>()
        for (c in 0 until w) {
            if (!rows[c].isNaN()) pts.add(doubleArrayOf((c + 0.5) / w, rows[c].toDouble() / h))
        }
        val buf = DoubleArray(2)
        val toAzEl = { nx: Double, ny: Double, yy: Double, pp: Double, rr: Double ->
            val p = PoseMath.applyOffsets(base, yy, pp, rr)
            cam.bufferNormToView(nx, ny, buf)
            Geo.azElFromDir(cam.unproject(p, buf[0], buf[1]))
        }
        return AutoCalibrator.solve(pts, { az -> sky.angleAt(az) }, toAzEl, y0, p0, r0)
    }

    private fun onCalibFrame(res: CalibrationResult?, steady: Boolean) {
        if (!autoCalibRunning) return
        if (res != null) {
            lastAutoMessage = res.message
            if (res.accepted) autoResults.add(res)
        } else if (!steady) {
            lastAutoMessage = "Telefon w ruchu – trzymaj nieruchomo"
        }
        val enough = autoResults.size >= 3
        if (enough || System.currentTimeMillis() > autoDeadline) {
            finishAutoCalib()
        } else {
            hud.postDelayed({ if (autoCalibRunning) requestCalibFrame() }, 150)
        }
    }

    private fun finishAutoCalib() {
        autoCalibRunning = false
        if (autoResults.isEmpty()) {
            showMessage("AUTO-KALIBRACJA NIEUDANA: ${lastAutoMessage.uppercase(Locale.forLanguageTag("pl"))}", 6000)
            return
        }
        val yaws = autoResults.filter { it.yawObservable }.map { it.yaw }.toDoubleArray()
        val pitches = autoResults.map { it.pitch }.toDoubleArray()
        val rolls = autoResults.map { it.roll }.toDoubleArray()
        val resid = autoResults.map { it.residualDeg }.toDoubleArray()
        val yawObs = autoResults.count { it.yawObservable } * 2 >= autoResults.size
        // mediana kilku niezależnych klatek
        if (yawObs) yawOff = AutoCalibrator.median(yaws)
        pitchOff = AutoCalibrator.median(pitches)
        rollOff = AutoCalibrator.median(rolls)
        calibResidual = AutoCalibrator.median(resid)
        val ys = autoResults.filter { it.yawObservable }.map { it.yawSigma }.filter { it.isFinite() }
        calibYawSigma = if (ys.isEmpty()) Double.NaN else AutoCalibrator.median(ys.toDoubleArray())
        calibKind = if (yawObs) CalibKind.AUTO else if (calibKind == CalibKind.NONE) CalibKind.MANUAL else calibKind
        calibAt = System.currentTimeMillis()
        if (yawObs) maybeSwitchToGyro()
        showMessage(
            if (yawObs) String.format(Locale.US, "AUTO-KALIBRACJA OK: DOPASOWANIE %.2f°, σ KURSU %.2f°, %d KLATKI",
                calibResidual, calibYawSigma, autoResults.size)
            else "PŁASKI HORYZONT: SKORYGOWANO TYLKO PION. UŻYJ ZERUJ NA CEL", 6000
        )
    }

    companion object {
        private val PL: Locale = Locale.forLanguageTag("pl")
        private const val TRI_HINT = "▸ ODLEGŁOŚĆ NIEPEWNA: UŻYJ TRIANG"

        /** Pinezka w Google Maps (aplikacja albo przeglądarka) – bez klucza API. */
        fun openInGoogleMaps(ctx: android.content.Context, lat: Double, lon: Double) {
            val url = String.format(Locale.US, "https://www.google.com/maps/search/?api=1&query=%.6f,%.6f", lat, lon)
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            } catch (_: android.content.ActivityNotFoundException) {
                android.widget.Toast.makeText(ctx, R.string.no_maps_app, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
