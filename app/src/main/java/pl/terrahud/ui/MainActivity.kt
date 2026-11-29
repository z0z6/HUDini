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
import kotlinx.coroutines.launch
import pl.terrahud.R
import pl.terrahud.app.AppState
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
import pl.terrahud.sensors.OrientationProvider
import pl.terrahud.terrain.Candidate
import pl.terrahud.terrain.Identification2
import pl.terrahud.terrain.Identifier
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

        orientation = OrientationProvider(this) { onSensorUpdate() }
        engine = SceneEngine(this, lifecycleScope)
        fused = LocationServices.getFusedLocationProviderClient(this)

        setupButtons()
        setupTouch()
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
        if (pose != null && sc != null && now - lastLrfAt > 120) {
            lastLrfAt = now
            lrf = sc.terrain.raycast(pose.heading, pose.pitch)
            lrfMgrs = lrf?.let { Mgrs.format(it.lat, it.lon) }
        }
        hud.frame = buildFrame(pose, sc)
        hud.invalidate()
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
            sun = if (obsLat.isNaN()) null else sunCache(now)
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
                if (!manualCalib) identifyAt(e.x.toDouble(), e.y.toDouble(), fromTap = true)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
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
        val gpsAcc = if (obsAcc.isNaN()) 10.0 else obsAcc
        val id = Identifier.identify(
            sc.terrain, ae[0], ae[1], sc.peaks, sc.structures, sc.places,
            sigmaDeg(), sigmaElDeg(), gpsAcc, tolDeg, sc.structRadius * 1.2
        )
        AppState.lastIdent = id
        val t = buildTarget(id, sc)
        target = t
        AppState.target = t
        btnZero.isEnabled = t.isPeak || t.isStructure
        if (!t.hasPosition) showMessage("BRAK OBIEKTU I TERENU W OSI – POKAZUJĘ KIERUNEK I MIEJSCOWOŚCI")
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
        if (t == null || !(t.isPeak || t.isStructure) || pose == null) {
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
}
