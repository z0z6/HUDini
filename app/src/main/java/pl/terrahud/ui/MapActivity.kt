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
import com.google.android.gms.maps.model.LatLngBounds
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
        findViewById<Button>(R.id.btnGoogle).setOnClickListener {
            val t = AppState.target
            if (t != null && t.hasPosition) MainActivity.openInGoogleMaps(this, t.lat, t.lon)
            else info.text = getString(R.string.map_no_target)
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

        // obiekty architektoniczne widoczne z pozycji obserwatora
        if (sc != null) {
            val objs = sc.structures.filter { it.visibility != Visibility.HIDDEN }
                .sortedByDescending { it.visibleSpan * it.s.kind.prior }.take(250)
            for (o in objs) {
                m.addMarker(
                    MarkerOptions().position(LatLng(o.s.lat, o.s.lon))
                        .title(o.s.displayName)
                        .snippet(String.format(Locale.US, "%s%s • %.0f m%s • %s", o.s.label,
                            if (o.s.locality.isNotEmpty()) " • " + o.s.locality else "",
                            o.s.height, if (o.s.heightEstimated) " (szac.)" else "", HudView.fmtDist(o.distance)))
                        .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_CYAN))
                        .alpha(0.8f)
                )
            }
        }

        // korytarz celowania, kandydaci, miejscowości, szacowany punkt
        val bounds = LatLngBounds.Builder().include(obs)
        var hasBounds = false
        AppState.lastIdent?.let { id ->
            val half = (2.0 * id.sigmaAz).coerceIn(0.3, 12.0)
            val len = id.corridorLength.coerceAtMost(60_000.0)
            val ll = DoubleArray(2)
            val poly = ArrayList<LatLng>()
            poly.add(obs)
            var a = -half
            while (a <= half + 1e-6) {
                frame.destination(id.azimuth + a, len, ll); poly.add(LatLng(ll[0], ll[1])); a += half / 4
            }
            m.addPolygon(PolygonOptions().addAll(poly).strokeColor(Color.argb(220, 255, 140, 0))
                .strokeWidth(3f).fillColor(Color.argb(45, 255, 140, 0)))
            frame.destination(id.azimuth, len, ll)
            m.addPolyline(PolylineOptions().add(obs, LatLng(ll[0], ll[1])).color(Color.argb(200, 255, 140, 0)).width(2f))
            bounds.include(LatLng(ll[0], ll[1])); hasBounds = true
            for (cp in id.corridor) {
                m.addMarker(MarkerOptions().position(LatLng(cp.place.lat, cp.place.lon))
                    .title(cp.place.name)
                    .snippet(String.format(Locale.US, "%s • %s wzdłuż kierunku%s", cp.place.type,
                        HudView.fmtDist(cp.along), if (cp.likely) " • NAJBARDZIEJ PRAWDOPODOBNA" else ""))
                    .icon(BitmapDescriptorFactory.defaultMarker(
                        if (cp.likely) BitmapDescriptorFactory.HUE_ORANGE else BitmapDescriptorFactory.HUE_YELLOW))
                    .alpha(if (cp.likely) 1f else 0.7f))
            }
            for (c in id.candidates.take(5)) {
                if (c === id.best) continue
                m.addMarker(MarkerOptions().position(LatLng(c.lat, c.lon))
                    .title(String.format(Locale.US, "%s (%d%%)", c.title, (c.probability * 100).toInt()))
                    .snippet(c.kindLabel + (if (c.locality.isNotEmpty()) " • " + c.locality else "") + " • " + HudView.fmtDist(c.distance))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_ROSE)).alpha(0.75f))
            }
        }

        AppState.pin?.let { p ->
            m.addMarker(MarkerOptions().position(LatLng(p.item.lat, p.item.lon)).title(p.item.title).snippet(getString(R.string.map_search))
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_ORANGE)))
        }

        // triangulacja: stanowiska, namiary i elipsa błędu 95%
        for (s in AppState.sightings) {
            val from = LatLng(s.lat, s.lon)
            val fr = ObserverFrame(s.lat, s.lon, 0.0)
            val ll = DoubleArray(2)
            val fx = AppState.target?.fix
            fr.destination(s.azimuth, if (fx != null) fr.inverse(fx.lat, fx.lon)[0] * 1.15 else 15_000.0, ll)
            m.addPolyline(PolylineOptions().add(from, LatLng(ll[0], ll[1])).color(Color.argb(230, 255, 230, 0)).width(5f))
            m.addMarker(MarkerOptions().position(from).title(getString(R.string.map_sighting))
                .snippet(String.format(Locale.US, "az %.1f° ± %.1f°", s.azimuth, s.sigmaAz))
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_BLUE)))
        }
        AppState.target?.fix?.let { fx ->
            val c = LatLng(fx.lat, fx.lon)
            val fr = ObserverFrame(fx.lat, fx.lon, 0.0)
            val ll = DoubleArray(2)
            val pts = (0 until 48).map { i ->
                val a = i * Math.PI / 24
                val u = 2.45 * fx.sigmaMajor * kotlin.math.cos(a)
                val v = 2.45 * fx.sigmaMinor * kotlin.math.sin(a)
                fr.destination(fx.axisAz + Math.toDegrees(kotlin.math.atan2(v, u)), kotlin.math.hypot(u, v).coerceAtLeast(0.5), ll)
                LatLng(ll[0], ll[1])
            }
            m.addPolygon(PolygonOptions().addAll(pts).strokeColor(Color.argb(230, 255, 230, 0)).strokeWidth(3f).fillColor(Color.argb(60, 255, 230, 0)))
            bounds.include(c)
        }

        // cel / najbardziej prawdopodobny punkt
        AppState.target?.let { t ->
            if (!t.hasPosition) return@let
            val tl = LatLng(t.lat, t.lon)
            val loc = if (t.locality.isNotEmpty()) " • " + t.locality else ""
            m.addMarker(
                MarkerOptions().position(tl)
                    .title(String.format(Locale.US, "CEL: %s (%d%%)", t.name, (t.confidence * 100).toInt()))
                    .snippet(String.format(Locale.US, "%s%s • %s • %s • %s", t.kindLabel, loc,
                        HudView.fmtDist(t.distance), t.mgrs, t.source))
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
            )?.showInfoWindow()
            m.addPolyline(PolylineOptions().add(obs, tl).color(Color.RED).width(4f))
            // przedział odległości dla celu terenowego
            if (!t.isPeak && !t.isStructure && !t.rangeMin.isNaN()) {
                val ll = DoubleArray(2)
                frame.destination(t.azimuth, t.rangeMin, ll); val p1 = LatLng(ll[0], ll[1])
                frame.destination(t.azimuth, if (t.rangeMax.isFinite()) t.rangeMax else t.distance * 2, ll)
                m.addPolyline(PolylineOptions().add(p1, LatLng(ll[0], ll[1])).color(Color.argb(255, 255, 60, 60)).width(10f))
            }
            bounds.include(tl); hasBounds = true
            info.text = String.format(Locale.US, "CEL: %s · %s%s · %s", t.name, t.kindLabel, loc, HudView.fmtDist(t.distance))
        }

        if (hasBounds && (AppState.target != null) && !centered) {
            m.setOnMapLoadedCallback {
                try { m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), 120)) } catch (e: Exception) { m.moveCamera(CameraUpdateFactory.newLatLngZoom(obs, 12f)) }
            }
            centered = true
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
