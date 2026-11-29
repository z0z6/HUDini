package pl.terrahud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.terrahud.camera.CameraModel
import pl.terrahud.camera.Pose
import pl.terrahud.camera.PoseMath
import pl.terrahud.geo.Geo
import pl.terrahud.geo.Mgrs
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.geo.Vec3
import pl.terrahud.terrain.ElevationSource
import pl.terrahud.terrain.Peak
import pl.terrahud.terrain.TerrainScene
import pl.terrahud.terrain.Visibility
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp

/**
 * Testy rdzenia obliczeniowego. Wartości referencyjne: pyproj (geodezyjna WGS84)
 * i biblioteka mgrs (NGA GeoTrans). Uruchom: ./gradlew test
 */
class GeometryTest {

    private data class Ref(val name: String, val lat: Double, val lon: Double, val az: Double, val dist: Double, val mgrs: String)

    private val kasprowy = ObserverFrame(49.2320, 19.9818, 1987.0)
    private val refs = listOf(
        Ref("Rysy", 49.1795, 20.0881, 126.9675, 9700.1, "34U DV 33541 47810"),
        Ref("Gerlach", 49.164, 20.1336, 124.2976, 13401.1, "34U DV 36837 46048"),
        Ref("Babia Góra", 49.5732, 19.5294, 319.3025, 50181.1, "34U CV 93678 92217"),
        Ref("Śnieżka", 50.736, 15.7399, 300.4185, 347111.9, "33U WS 52212 20728")
    )

    @Test
    fun azimuthAndDistanceMatchEllipsoid() {
        for (r in refs) {
            val inv = kasprowy.inverse(r.lat, r.lon)
            assertEquals("azymut ${r.name}", r.az, inv[1], 0.01)
            assertEquals("odległość ${r.name}", r.dist, inv[0], r.dist * 2e-4)
        }
    }

    @Test
    fun mgrsMatchesReference() {
        for (r in refs) assertEquals(r.name, r.mgrs, Mgrs.format(r.lat, r.lon))
    }

    @Test
    fun destinationInverseRoundTrip() {
        val out = DoubleArray(2)
        for (az in 0 until 360 step 15) for (d in listOf(500.0, 20_000.0, 120_000.0)) {
            kasprowy.destination(az.toDouble(), d, out)
            val inv = kasprowy.inverse(out[0], out[1])
            assertEquals(d, inv[0], 0.5)
            assertEquals(0.0, Geo.angleDiff(inv[1], az.toDouble()), 1e-4)
        }
    }

    @Test
    fun projectionRoundTrip() {
        val north = Pose(Vec3(0.0, 1.0, 0.0), Vec3(1.0, 0.0, 0.0), Vec3(0.0, 0.0, 1.0))
        val pose = PoseMath.roll(PoseMath.pitch(PoseMath.yaw(north, 123.0), 2.5), 1.5)
        assertEquals(123.0, pose.heading, 1e-9)
        assertEquals(2.5, pose.pitch, 1e-9)
        assertEquals(1.5, pose.roll, 1e-9)
        val cam = CameraModel(2400, 1080, 2078.0)
        val px = DoubleArray(2)
        assertTrue(cam.projectAzEl(pose, 130.0, 4.0, px))
        val ae = Geo.azElFromDir(cam.unproject(pose, px[0], px[1]))
        assertEquals(130.0, ae[0], 1e-6)
        assertEquals(4.0, ae[1], 1e-6)
    }

    /** Syntetyczny teren: góra A z przodu zasłania niższą górę C za nią. */
    @Test
    fun lineOfSightAndRangefinder() {
        val base = ObserverFrame(49.5, 20.0, 0.0)
        val ll = DoubleArray(2)
        base.destination(90.0, 20_000.0, ll); val a = ll.copyOf()
        base.destination(91.5, 45_000.0, ll); val c = ll.copyOf()
        val mounts = listOf(doubleArrayOf(a[0], a[1], 1500.0, 1500.0), doubleArrayOf(c[0], c[1], 1300.0, 2000.0))
        val dem = ElevationSource { lat, lon ->
            var h = 200.0
            for (m in mounts) {
                val dy = (lat - m[0]) * 111_320
                val dx = (lon - m[1]) * 111_320 * cos(m[0] * Geo.DEG)
                h += (m[2] - 200) * exp(-(dx * dx + dy * dy) / (2 * m[3] * m[3]))
            }
            h
        }
        val frame = ObserverFrame(49.5, 20.0, dem.elevation(49.5, 20.0) + 1.6)
        val ts = TerrainScene(frame, dem, 80_000.0)
        val pa = ts.observePeak(Peak(1, "A", a[0], a[1], dem.elevation(a[0], a[1])))!!
        val pc = ts.observePeak(Peak(2, "C", c[0], c[1], dem.elevation(c[0], c[1])))!!
        assertEquals(Visibility.VISIBLE, pa.visibility)
        assertEquals(Visibility.HIDDEN, pc.visibility)

        // dalmierz: 1° poniżej wierzchołka A trafia w zbocze A (~18.7 km)
        val hit = ts.raycast(pa.azimuth, pa.elevation - 1.0)
        assertNotNull(hit)
        assertEquals(18_683.0, hit!!.distance, 60.0)
        assertTrue(abs(hit.height - dem.elevation(hit.lat, hit.lon)) < 0.5)
        // nad wierzchołkiem – niebo
        assertNull(ts.raycast(pa.azimuth, pa.elevation + 2.0))

        // identyfikacja: celownik na A przy σ = 0.3°
        val id = ts.identify(pa.azimuth, pa.elevation, listOf(pa, pc), 0.3, 5.0, 0.1)
        assertEquals("A", id.peak?.peak?.name)
        assertTrue(id.confidence > 0.8)
    }
}
