package pl.terrahud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.geo.Sun
import pl.terrahud.terrain.ElevationSource
import pl.terrahud.terrain.Identifier
import pl.terrahud.terrain.Place
import pl.terrahud.terrain.Structure
import pl.terrahud.terrain.StructureClassifier
import pl.terrahud.terrain.StructureKind
import pl.terrahud.terrain.TerrainScene
import pl.terrahud.terrain.Visibility
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Klasyfikacja obiektów OSM, identyfikacja w płaskim terenie, pozycja Słońca. */
class StructuresTest {

    @Test
    fun classifiesOsmTags() {
        fun k(vararg kv: Pair<String, String>) = StructureClassifier.classify(mapOf(*kv))
        assertEquals(StructureKind.OBSERVATION_TOWER, k("man_made" to "tower", "tower:type" to "observation"))
        assertEquals(StructureKind.COMM_TOWER, k("man_made" to "tower", "tower:type" to "communication"))
        assertEquals(StructureKind.BELL_TOWER, k("man_made" to "bell_tower"))
        assertEquals(StructureKind.CHURCH, k("amenity" to "place_of_worship", "religion" to "christian", "building" to "church"))
        assertEquals(StructureKind.ORTHODOX_CHURCH, k("amenity" to "place_of_worship", "religion" to "christian", "denomination" to "orthodox"))
        assertEquals(StructureKind.WATER_TOWER, k("man_made" to "water_tower"))
        assertEquals(StructureKind.WIND_TURBINE, k("power" to "generator", "generator:source" to "wind"))
        assertEquals(StructureKind.BRIDGE, k("bridge" to "yes", "highway" to "primary"))
        assertEquals(StructureKind.CHIMNEY, k("man_made" to "chimney"))
        assertEquals(StructureKind.CASTLE, k("historic" to "castle"))
        assertEquals(null, k("building" to "house"))
        assertEquals("Synagoga", StructureClassifier.label(StructureKind.TEMPLE, mapOf("building" to "synagogue")))
        assertEquals(42.0 to false, StructureClassifier.height(StructureKind.TOWER, mapOf("height" to "42 m")))
        // turbina: piasta + pół średnicy wirnika = wysokość końca łopaty
        assertEquals(155.0, StructureClassifier.height(StructureKind.WIND_TURBINE,
            mapOf("height:hub" to "105", "rotor:diameter" to "100")).first, 1e-9)
    }

    @Test
    fun sunPositionMatchesAstropy() {
        val refs = listOf(
            Triple(1782036000000L, doubleArrayOf(52.98, 21.3), doubleArrayOf(163.2169, 59.6594)),
            Triple(1796121000000L, doubleArrayOf(52.98, 21.3), doubleArrayOf(181.4941, 15.2299)),
            Triple(1805552100000L, doubleArrayOf(49.23, 19.98), doubleArrayOf(239.1930, 23.7381))
        )
        for ((t, ll, ref) in refs) {
            val p = Sun.position(t, ll[0], ll[1])
            assertEquals(0.0, Geo.angleDiff(p[0], ref[0]), 0.02)
            assertEquals(ref[1], p[1], 0.02)
        }
    }

    /** Płaski teren nad rzeką: kościół, wieża ciśnień, turbina, most; kaplica schowana za kościołem. */
    @Test
    fun identifiesStructuresOnFlatHorizon() {
        val obsLat = 52.98
        val obsLon = 21.30
        val f0 = ObserverFrame(obsLat, obsLon, 0.0)
        val ll = DoubleArray(2)
        fun at(az: Double, d: Double): DoubleArray { f0.destination(az, d, ll); return ll.copyOf() }
        val dem = ElevationSource { lat, lon ->
            108 + 4 * sin(lat * 400) + 3 * cos(lon * 300) - 8 * exp(-((lon - 21.33) * 70) * ((lon - 21.33) * 70))
        }
        var id = 1L
        fun st(kind: StructureKind, name: String, az: Double, d: Double, h: Double, est: Boolean): Structure {
            val p = at(az, d)
            return Structure(id++, kind, name, kind.label, p[0], p[1], h, est, kind.halfWidth, locality = "Szelków")
        }
        val b1 = at(60.0, 5000.0); val b2 = at(63.0, 5050.0)
        val list = listOf(
            st(StructureKind.CHURCH, "Kościół", 45.0, 3400.0, 35.0, true),
            st(StructureKind.WATER_TOWER, "Wieża ciśnień", 46.6, 3700.0, 30.0, true),
            st(StructureKind.WIND_TURBINE, "Turbina", 44.2, 9000.0, 150.0, false),
            st(StructureKind.CHAPEL, "Kaplica", 45.1, 8000.0, 12.0, true),
            Structure(id++, StructureKind.BRIDGE, "", "Most na rzece Narew", (b1[0] + b2[0]) / 2, (b1[1] + b2[1]) / 2,
                6.0, true, 130.0, b1[0], b1[1], b2[0], b2[1], river = "Narew")
        )
        val places = listOf(
            Place(1, "Szelków", "village", at(45.5, 3600.0)[0], at(45.5, 3600.0)[1], 0),
            Place(2, "Orłowo", "village", at(44.5, 6300.0)[0], at(44.5, 6300.0)[1], 0),
            Place(3, "Sypniewo", "village", at(45.7, 11200.0)[0], at(45.7, 11200.0)[1], 0)
        )
        val frame = ObserverFrame(obsLat, obsLon, dem.elevation(obsLat, obsLon) + 1.6)
        val ts = TerrainScene(frame, dem, 40_000.0)
        val so = Identifier.applyOcclusion(list.mapNotNull { Identifier.observeStructure(ts, it, 30_000.0) })
        val po = places.mapNotNull { Identifier.observePlace(ts, it, 40_000.0) }
        val by = so.associateBy { it.s.name.ifEmpty { it.s.label } }
        assertEquals(Visibility.HIDDEN, by.getValue("Kaplica").visibility)

        fun aim(name: String, frac: Double = 0.8): Pair<Double, Double> {
            val o = by.getValue(name)
            return o.azimuth to (o.elVisLow + frac * (o.elTop - o.elVisLow))
        }
        for ((name, expected) in listOf("Kościół" to "Kościół", "Wieża ciśnień" to "Wieża ciśnień", "Turbina" to "Turbina")) {
            val (az, el) = aim(name, if (name == "Turbina") 0.6 else 0.8)
            val r = Identifier.identify(ts, az, el, emptyList(), so, po, 0.3, 0.3, 5.0, 0.1, 30_000.0)
            assertEquals(name, expected, r.best?.title)
            assertTrue(name, r.best!!.probability > 0.5)
            assertEquals("OBIEKT", r.estSource)
        }
        val bridge = by.getValue("Most na rzece Narew")
        val rb = Identifier.identify(ts, bridge.azimuth, bridge.elTop - 0.01, emptyList(), so, po, 0.3, 0.3, 5.0, 0.1, 30_000.0)
        assertEquals("Most na rzece Narew", rb.best?.title)

        // kierunek na kościół: miejscowości w korytarzu, Szelków jako najbardziej prawdopodobna
        val (az, el) = aim("Kościół")
        val rc = Identifier.identify(ts, az, el, emptyList(), so, po, 0.3, 0.3, 5.0, 0.1, 30_000.0)
        assertEquals(listOf("Szelków", "Orłowo", "Sypniewo"), rc.corridor.map { it.place.name })
        assertTrue(rc.corridor.first().likely)
    }
}
