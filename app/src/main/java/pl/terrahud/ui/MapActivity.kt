package pl.terrahud.ui

import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.OnMapReadyCallback
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolygonOptions
import com.google.android.gms.maps.model.PolylineOptions
import pl.terrahud.R
import pl.terrahud.app.AppState
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.terrain.Visibility
import java.util.Locale

/**
 * Mapa Google: pozycja obserwatora, pole widzenia aparatu, szczyty
 * (zielone – widoczne, żółte – graniczne, szare – zasłonięte), namierzony cel.
 * Długie przytrzymanie na mapie ustawia ręcznie pozycję obserwatora.
 */
class MapActivity : AppCompatActivity(), OnMapReadyCallback {

    private var map: GoogleMap? = null
    private lateinit var info: TextView
    private var centered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_map)
        info = findViewById(R.id.mapInfo)
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<Button>(R.id.btnUseGps).setOnClickListener {
            AppState.manualLocation = null
            AppState.manualLocationVersion++
            info.text = getString(R.string.map_gps_restored)
            draw()
        }
        val frag = supportFragmentManager.findFragmentById(R.id.map) as SupportMapFragment
        frag.getMapAsync(this)
    }

    override fun onMapReady(m: GoogleMap) {
        map = m
        m.mapType = GoogleMap.MAP_TYPE_TERRAIN
        m.uiSettings.isZoomControlsEnabled = true
        m.uiSettings.isCompassEnabled = true
        m.setOnMapLongClickListener { ll ->
            AlertDialog.Builder(this)
                .setTitle(R.string.map_set_position_title)
                .setMessage(String.format(Locale.US, "%.5f, %.5f", ll.latitude, ll.longitude))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    AppState.manualLocation = doubleArrayOf(ll.latitude, ll.longitude)
                    AppState.manualLocationVersion++
                    info.text = getString(R.string.map_manual_set)
                    draw(ll)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        draw()
    }

    private fun draw(manualOverride: LatLng? = null) {
        val m = map ?: return
        m.clear()
        val manual = AppState.manualLocation
        val obs = manualOverride
            ?: manual?.let { LatLng(it[0], it[1]) }
            ?: if (!AppState.observerLat.isNaN()) LatLng(AppState.observerLat, AppState.observerLon) else null
        if (obs == null) {
            info.text = getString(R.string.map_no_position)
            return
        }
        m.addMarker(
            MarkerOptions().position(obs).title(getString(R.string.map_observer))
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
        )

        // pole widzenia aparatu (klin)
        val hd = AppState.heading
        val frame = ObserverFrame(obs.latitude, obs.longitude, 0.0)
        if (!hd.isNaN()) {
            val r = 15_000.0
            val half = AppState.hfov / 2
            val pts = ArrayList<LatLng>()
            pts.add(obs)
            val ll = DoubleArray(2)
            var a = -half
            while (a <= half + 1e-6) {
                frame.destination(hd + a, r, ll)
                pts.add(LatLng(ll[0], ll[1]))
                a += half / 6
            }
            m.addPolygon(
                PolygonOptions().addAll(pts)
                    .strokeColor(Color.argb(200, 57, 255, 20)).strokeWidth(3f)
                    .fillColor(Color.argb(40, 57, 255, 20))
            )
        }

        // szczyty
        val sc = AppState.scene
        if (sc != null) {
            val list = sc.peaks.filter { it.peak.name.isNotEmpty() }
                .sortedByDescending { it.height }
                .take(400)
            for (p in list) {
                val hue = when (p.visibility) {
                    Visibility.VISIBLE -> BitmapDescriptorFactory.HUE_GREEN
                    Visibility.MARGINAL -> BitmapDescriptorFactory.HUE_YELLOW
                    Visibility.HIDDEN -> BitmapDescriptorFactory.HUE_VIOLET
                }
                m.addMarker(
                    MarkerOptions().position(LatLng(p.peak.lat, p.peak.lon))
                        .title(p.peak.name)
                        .snippet(String.format(Locale.US, "%.0f m • %s • az %.1f° • %s",
                            p.height, HudView.fmtDist(p.distance), p.azimuth,
                            if (p.visibility == Visibility.HIDDEN) "zasłonięty" else "widoczny"))
                        .icon(BitmapDescriptorFactory.defaultMarker(hue))
                        .alpha(if (p.visibility == Visibility.HIDDEN) 0.45f else 1f)
                )
            }
        }

        // cel
        AppState.target?.let { t ->
            val tl = LatLng(t.lat, t.lon)
            m.addMarker(
                MarkerOptions().position(tl).title("CEL: ${t.name}")
                    .snippet(String.format(Locale.US, "%.0f m • %s • %s", t.height, HudView.fmtDist(t.distance), t.mgrs))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
            )?.showInfoWindow()
            m.addPolyline(PolylineOptions().add(obs, tl).color(Color.RED).width(4f))
        }

        if (!centered || manualOverride != null) {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(obs, 11f))
            centered = true
        }
        if (info.text.isNullOrEmpty()) {
            info.text = if (manual != null) getString(R.string.map_manual_active) else getString(R.string.map_hint)
        }
    }
}
