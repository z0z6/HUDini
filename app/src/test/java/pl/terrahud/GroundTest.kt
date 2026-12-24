package pl.terrahud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.terrahud.geo.Geo
import pl.terrahud.geo.ObserverFrame
import pl.terrahud.map.Cover
import pl.terrahud.map.MapModel
import pl.terrahud.map.MapTile
import pl.terrahud.terrain.AimFan
import pl.terrahud.terrain.ElevationSource
import pl.terrahud.terrain.Fix
import pl.terrahud.terrain.FixResult
import pl.terrahud.terrain.GroundAnswer
import pl.terrahud.terrain.GroundIdentifier
import pl.terrahud.terrain.GroundLevel
import pl.terrahud.terrain.Identifier
import pl.terrahud.terrain.Locator
import pl.terrahud.terrain.Peak
import pl.terrahud.terrain.PeakObs
import pl.terrahud.terrain.Place
import pl.terrahud.terrain.PlaceLabels
import pl.terrahud.terrain.Sight
import pl.terrahud.terrain.Sighting
import pl.terrahud.terrain.Structure
import pl.terrahud.terrain.StructureClassifier
import pl.terrahud.terrain.StructureKind
import pl.terrahud.terrain.TargetResolver
import pl.terrahud.terrain.TerrainScene
import pl.terrahud.terrain.Triangulator
import pl.terrahud.terrain.Visibility
import java.io.File
import java.util.Random
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

/**
 * Cele poniżej horyzontu i triangulacja w sztucznym świecie z tools/verification/make_test_tiles.py:
 * obserwator na wzgórzu (850 m), w dolinie (500 m) wieś, jezioro, rzeka, las, za nią grzbiet.
 */
class GroundTest {
    companion object World {
        const val LAT0 = 49.60
        const val LON0 = 19.50
        val KX = 111_320 * cos(LAT0 * Geo.DEG)
        fun lat(n: Double) = LAT0 + n / 111_320
        fun lon(e: Double) = LON0 + e / KX
        val dem = ElevationSource { la, lo ->
            val e = (lo - LON0) * KX
            val n = (la - LAT0) * 111_320
            500 + 350 * exp(-(e * e + n * n) / (2 * 700.0 * 700)) +
                    600 * exp(-((n - 9000) / 1200).let { it * it } / 2) * (1 + 0.25 * exp(-((e - 500) / 900).let { it * it } / 2))
        }
        val map: MapModel by lazy {
            val dir = File(GroundTest::class.java.getResource("/tiles")!!.toURI())
            MapModel().apply {
                for (f in dir.listFiles()!!) {
                    val (z, x, y) = f.name.removeSuffix(".pbf.gz").split("_").map { it.toInt() }
                    put(MapTile.parse(z, x, y, GZIPInputStream(f.inputStream()).readBytes()))
                }
            }
        }
        val places by lazy { map.all().flatMap { it.places }.distinctBy { it.name } }
        /** Taras wieży widokowej 25 m. */
        val frame = ObserverFrame(LAT0, LON0, dem.elevation(LAT0, LON0) + 25)
        val scene = TerrainScene(frame, dem, 30_000.0)
        val peaks: List<PeakObs> by lazy {
            listOfNotNull(scene.observePeak(Peak(7, "Grzbiet Próbny", lat(9000.0), lon(500.0), dem.elevation(lat(9000.0), lon(500.0)))))
        }
        val church = Structure(50, StructureKind.CHURCH, "Kościół św. Jana", "Kościół", lat(2900.0), lon(-1200.0), 30.0, true, 12.0, locality = "Dolna")

        /** Kierunek na punkt (e, n) na wysokości up nad gruntem. */
        fun aim(e: Double, n: Double, up: Double = 0.0, f: ObserverFrame = frame): DoubleArray {
            val inv = f.inverse(lat(n), lon(e))
            return doubleArrayOf(inv[1], f.apparentElevation(inv[0], dem.elevation(lat(n), lon(e)) + up), inv[0])
        }

        fun ask(az: Double, el: Double, sAz: Double, sEl: Double): GroundAnswer? =
            GroundIdentifier.identify(AimFan.cast(frame, dem, map, az, el, sAz, sEl, 30_000.0), frame, dem, map, places, peaks, emptyList())
    }

    @Test
    fun decodesIndependentlyEncodedTiles() {
        assertEquals(setOf("Dolna", "Górna"), places.map { it.name }.toSet())
        fun c(e: Double, n: Double) = map.sampleAt(lat(n), lon(e))
        assertEquals(Cover.WATER, c(1500.0, 3500.0).cover)
        assertEquals(Cover.WOOD, c(-3600.0, 3000.0).cover)
        assertEquals("polana w lesie (dziura w wielokącie)", Cover.FARMLAND, c(-3000.0, 4000.0).cover)
        assertEquals(Cover.BUILTUP, c(-700.0, 3440.0).cover)
        val k = c(-1200.0, 2900.0).obj!!
        assertEquals("Kościół św. Jana", k.name)
        assertEquals(18.0, k.height, 1e-9)
        assertEquals(0.0, StructureClassifier.flatDist(k.lat, k.lon, lat(2900.0), lon(-1200.0)), 1.0)
        val house = c(-1754.0, 2546.0).obj!!
        assertEquals("1", house.number)
        assertEquals("Cmentarz parafialny", c(-400.0, 2300.0).let { it.tile!!.areaAt(it.cell)!!.name })
        assertEquals("52", c(300.0, 2000.0).let { it.tile!!.lineAt(it.cell)!!.name })
        assertEquals("Park Krajobrazowy Próbny", c(-3600.0, 3000.0).let { it.tile!!.parkAt(it.cell) })
    }

    @Test
    fun corruptedTileThrowsInsteadOfHanging() {
        val f = File(GroundTest::class.java.getResource("/tiles")!!.toURI()).listFiles()!!.maxByOrNull { it.length() }!!
        val b = GZIPInputStream(f.inputStream()).readBytes()
        val rnd = Random(1)
        repeat(300) {
            val x = b.copyOf(if (it % 3 == 0) rnd.nextInt(b.size) else b.size)
            repeat(5) { if (x.isNotEmpty()) x[rnd.nextInt(x.size)] = rnd.nextInt().toByte() }
            try { MapTile.parse(14, 9000, 5600, x) } catch (_: IllegalArgumentException) { }
        }
    }

    /** Dokładne celowanie po kalibracji (σ 0,3°): każdy typ celu poniżej horyzontu. */
    @Test
    fun namesTargetsBelowHorizon() {
        fun check(what: String, e: Double, n: Double, up: Double, title: String, sAz: Double = 0.3, sEl: Double = 0.3): GroundAnswer {
            val (az, el, d) = aim(e, n, up)
            assertTrue("$what: poniżej horyzontu", el < 0)
            val r = ask(az, el, sAz, sEl)
            assertNotNull(what, r)
            assertTrue("$what -> ${r!!.title} ${r.confidence}", r.title.startsWith(title))
            assertTrue("$what: $d poza ${r.distMin}..${r.distMax}", d in r.distMin * 0.93..r.distMax * 1.07)
            return r
        }
        check("jezioro", 1500.0, 3500.0, 0.0, "Jezioro Testowe")
        val las = check("las", -3400.0, 2800.0, 14.0, "Las")
        assertEquals("Park Krajobrazowy Próbny", las.region)
        check("wieś", -1000.0, 3100.0, 3.0, "Zabudowa · Dolna")
        val f = check("pole", 2500.0, 2000.0, 0.0, "Pola uprawne")
        assertTrue(f.placeText, f.placeText.contains("od: Dolna"))
        check("kamieniołom", 3500.0, 5000.0, 0.0, "Kamieniołom", 0.1, 0.1)
        // stok grzbietu powyżej poziomu doliny
        val (az, el, _) = aim(600.0, 7000.0)
        assertTrue(ask(az, el, 0.2, 0.2)!!.slopeOf.startsWith("Grzbiet Próbny"))
        // konkretny budynek: potrzebna bardzo dobra kalibracja (cel na zoomie)
        val sch = check("schronisko", 1010.0, 6200.0, 6.0, "Schronisko Próbne", 0.05, 0.05)
        assertEquals(GroundLevel.OBJECT, sch.level)
    }

    /** Bez kalibracji odpowiedź ma być ogólniejsza, nie fałszywie dokładna. */
    @Test
    fun fallsBackToCoarserAnswerWhenUncertain() {
        val (az, el, _) = aim(1010.0, 6200.0, 6.0)
        val r = ask(az, el, 5.0, 1.0)!!
        assertTrue("${r.level} ${r.title}", r.level != GroundLevel.OBJECT)
        assertTrue(r.distMax - r.distMin > 1000)
        assertTrue(r.confidence < 0.9)
        // niebo wysoko nad grzbietem
        assertEquals(null, ask(0.0, 15.0, 0.3, 0.3))
    }

    /** Samotna wieża 4° obok nie może przejąć celu wskazanego na jezioro tylko dlatego, że kompas jest niepewny. */
    @Test
    fun nearbyTowerDoesNotStealGroundTarget() {
        val so = listOfNotNull(Identifier.observeStructure(scene, church, 25_000.0))
        fun run(e: Double, n: Double, up: Double, sAz: Double, sEl: Double): Pair<String, Double> {
            val (az, el, _) = aim(e, n, up)
            val g = ask(az, el, sAz, sEl)
            val id = Identifier.identify(scene, az, el, peaks, so, emptyList(), sAz, sEl, 5.0, 0.05, 25_000.0, g?.samples)
            val r = TargetResolver.resolve(id, g, sAz, sEl)
            return if (r.useGround) g!!.title to g.confidence else r.best!!.title to r.best!!.probability
        }
        assertEquals("Jezioro Testowe", run(1500.0, 3500.0, 0.0, 0.3, 0.3).first)
        assertTrue(run(1500.0, 3500.0, 0.0, 6.0, 1.0).let { it.first != "Kościół św. Jana" || it.second < 0.5 })
        val k = run(-1200.0, 2900.0, 20.0, 0.3, 0.3)
        assertEquals("Kościół św. Jana", k.first)
        assertTrue("${k.second}", k.second > 0.6)
    }

    /** 12 typów celów × losowe błędy czujników: trafność i uczciwość deklarowanej pewności. */
    @Test
    fun accuracyWithSensorNoise() {
        class T(val e: Double, val n: Double, val up: Double, vararg val ok: String)
        val targets = listOf(
            T(1010.0, 6200.0, 6.0, "Schronisko"), T(-1200.0, 2900.0, 9.0, "Kościół"), T(-870.0, 3275.0, 6.0, "Szkoła"),
            T(2800.0, 2597.0, 4.0, "Budynek"), T(1500.0, 3500.0, 0.0, "Jezioro"), T(3500.0, 5000.0, 0.0, "Kamieniołom"),
            T(-400.0, 2300.0, 0.0, "Cmentarz"), T(300.0, 3000.0, 0.0, "Droga krajowa 52"), T(-3500.0, 3000.0, 12.0, "Las"),
            T(2500.0, 2000.0, 0.0, "Pola"), T(-3000.0, 1500.0, 0.0, "Pola"), T(-1500.0, 3300.0, 3.0, "Zabudowa", "Budynek, Dolna")
        )
        val rnd = Random(3)
        var hit = 0
        var listed = 0
        var conf = 0.0
        val n = 40
        for (t in targets) repeat(n) {
            val (az, el, _) = aim(t.e, t.n, t.up)
            val r = ask(az + rnd.nextGaussian() * 0.3, el + rnd.nextGaussian() * 0.3, 0.3, 0.3)!!
            val good = t.ok.any { r.title.startsWith(it) }
            if (good) hit++
            if (good || r.candidates.take(4).any { c -> t.ok.any { c.title.startsWith(it) } }) listed++
            conf += r.confidence
        }
        val m = (targets.size * n).toDouble()
        assertTrue("trafność ${hit / m}", hit / m > 0.8)
        assertTrue("w czołówce ${listed / m}", listed / m > 0.95)
        assertTrue("pewność ${conf / m} nie może przewyższać trafności ${hit / m}", conf / m < hit / m + 0.05)
    }

    /** Punkt wybrany w wyszukiwarce: kierunek i uczciwa informacja, co go zasłania. */
    @Test
    fun locatesSearchedPoint() {
        fun at(e: Double, n: Double, f: ObserverFrame = frame, h: Double = Double.NaN) =
            Locator.locate(f, TerrainScene(f, dem, 30_000.0), dem, map, lat(n), lon(e), h, false)
        val k = at(-1200.0, 2900.0)
        assertEquals(Sight.VISIBLE, k.sight)
        assertEquals("wysokość budynku z mapy", 18.0, k.height, 1e-9)
        assertEquals(aim(-1200.0, 2900.0)[0], k.azimuth, 1e-6)
        // za grzbietem
        val z = at(500.0, 12_000.0)
        assertEquals(Sight.BEHIND_TERRAIN, z.sight)
        assertTrue(z.below > 0.5)
        // z dna doliny przez las 16 m
        val low = ObserverFrame(lat(3000.0), lon(-4600.0), dem.elevation(lat(3000.0), lon(-4600.0)) + 1.6)
        val l = at(-1200.0, 2900.0, low)
        assertEquals("$l", Sight.BEHIND_COVER, l.sight)
        assertEquals("las", l.blocker)
        assertEquals(600.0, l.blockerDistance, 60.0)
        // poza pobranym terenem
        val far = Locator.locate(frame, scene, { _, _ -> Double.NaN }, map, 50.5, 19.5, Double.NaN, false)
        assertEquals(Sight.UNKNOWN, far.sight)
        assertTrue(far.elevation < 0 && kotlin.math.abs(Geo.angleDiff(far.azimuth, 0.0)) < 1)
    }

    /** Na równinie wsie giną za horyzontem – mimo to najbliższe muszą mieć podpis. */
    @Test
    fun nearestPlacesAreLabeledEvenWhenHidden() {
        val flat = ElevationSource { _, _ -> 100.0 }
        val f = ObserverFrame(53.0843, 21.5750, 101.6)
        val t = TerrainScene(f, flat, 30_000.0)
        fun p(n: String, type: String, km: Double, az: Double): Place {
            val ll = DoubleArray(2); f.destination(az, km * 1000, ll); return Place(1, n, type, ll[0], ll[1], 0)
        }
        val list = listOf(p("Duże", "town", 18.0, 2.0), p("Bliska", "village", 4.0, 5.0), p("Dalsza", "village", 9.0, -8.0),
            p("Kolonia", "isolated_dwelling", 7.0, 1.0), p("Boczna", "village", 3.0, 90.0), p("Zaokno", "village", 0.1, 0.0))
        val obs = PlaceLabels.nearest(list, f.lat, f.lon, 30_000.0).mapNotNull { Identifier.observePlace(t, it, 30_000.0) }
        assertEquals(setOf("Duże", "Bliska", "Dalsza", "Boczna"), obs.map { it.p.name }.toSet())
        assertTrue(obs.any { !it.visible })
        assertEquals(listOf("Bliska", "Dalsza", "Duże"), PlaceLabels.select(obs, 0.0, 33.0, true).map { it.p.name }.let { l -> listOf(l[0]) + l.drop(1).sorted() })
        assertTrue(PlaceLabels.select(obs, 0.0, 33.0, false).none { it.p.name == "Duże" })
    }

    // ---------------------------------------------------------------- triangulacja

    private fun sight(oe: Double, on: Double, te: Double, tn: Double, up: Double, sAz: Double, sEl: Double, pos: Double, rnd: Random?): Sighting {
        val f = ObserverFrame(lat(on), lon(oe), dem.elevation(lat(on), lon(oe)) + 25)
        val a = aim(te, tn, up, f)
        fun g(s: Double) = if (rnd == null) 0.0 else rnd.nextGaussian() * s
        return Sighting(lat(on + g(pos)), lon(oe + g(pos)), f.height, max(pos, 0.5), a[0] + g(sAz), a[1] + g(sEl), sAz, sEl, false)
    }

    private fun err(f: Fix, e: Double, n: Double) = hypot((f.lat - lat(n)) * 111_320, (f.lon - lon(e)) * KX)

    @Test
    fun triangulationIsExactWithoutNoise() {
        val s = listOf(sight(0.0, 0.0, 1010.0, 6200.0, 40.0, 0.3, 0.3, 0.0, null), sight(900.0, -200.0, 1010.0, 6200.0, 40.0, 0.3, 0.3, 0.0, null))
        val f = (Triangulator.solve(s, null) as FixResult.Ok).fix
        assertEquals(0.0, err(f, 1010.0, 6200.0), 1.0)
        // wierzchołek 40 m nad gruntem
        assertEquals(dem.elevation(lat(6200.0), lon(1010.0)) + 40, f.height, 1.0)
        assertTrue(f.sigmaMajor in 100.0..600.0)
        // dłuższa oś elipsy leży wzdłuż kierunku patrzenia
        assertTrue(kotlin.math.abs(kotlin.math.sin((f.axisAz - s[0].azimuth) * Geo.DEG)) < 0.2)
    }

    /** Deklarowana elipsa błędu musi zgadzać się z rzeczywistym rozrzutem. */
    @Test
    fun errorEllipseIsHonest() {
        val rnd = Random(42)
        var inside = 0
        val n = 2000
        repeat(n) {
            val s = listOf(sight(-300.0, 0.0, 1500.0, 3500.0, 0.0, 0.5, 0.3, 5.0, rnd), sight(300.0, 0.0, 1500.0, 3500.0, 0.0, 0.5, 0.3, 5.0, rnd),
                sight(700.0, 300.0, 1500.0, 3500.0, 0.0, 0.5, 0.3, 5.0, rnd))
            val f = (Triangulator.solve(s, null) as FixResult.Ok).fix
            val dn = (f.lat - lat(3500.0)) * 111_320; val de = (f.lon - lon(1500.0)) * KX
            val c = cos(f.axisAz * Geo.DEG); val q = kotlin.math.sin(f.axisAz * Geo.DEG)
            val k = max(1.0, f.misfit)
            val a = (dn * c + de * q) / (f.sigmaMajor / k); val b = (-dn * q + de * c) / (f.sigmaMinor / k)
            if (a * a + b * b < 5.99) inside++ // 95% dla 2 stopni swobody
        }
        assertEquals(0.95, inside / n.toDouble(), 0.02)
    }

    @Test
    fun rejectsBadGeometry() {
        fun fail(a: Sighting, b: Sighting) = (Triangulator.solve(listOf(a, b), null) as FixResult.Fail).reason
        val a = sight(0.0, 0.0, 1010.0, 6200.0, 0.0, 0.3, 0.3, 1.0, null)
        assertTrue(fail(a, sight(50.0, 0.0, 1010.0, 6200.0, 0.0, 0.3, 0.3, 1.0, null)).contains("równoległe"))
        assertTrue(fail(a, a.copy(lon = lon(600.0), azimuth = a.azimuth + 20)).contains("rozchodzą"))
        assertTrue(fail(a.copy(sigmaAz = 10.0), sight(900.0, 0.0, 1010.0, 6200.0, 0.0, 10.0, 1.0, 1.0, null)).contains("kompasu"))
    }

    @Test
    fun triangulatedPointIsNamed() {
        val s = listOf(sight(-400.0, 0.0, -1200.0, 2900.0, 25.0, 0.2, 0.2, 2.0, null), sight(900.0, 0.0, -1200.0, 2900.0, 25.0, 0.2, 0.2, 2.0, null))
        val f = (Triangulator.solve(s, dem) as FixResult.Ok).fix
        val g = GroundIdentifier.identify(AimFan.around(frame, dem, f.lat, f.lon, f.sigmaMajor, f.sigmaMinor, f.axisAz), frame, dem, map, places, peaks, emptyList())!!
        val so = listOfNotNull(Identifier.observeStructure(scene, church, 25_000.0))
        val r = TargetResolver.resolveFix(f, g, so, peaks, dem.elevation(f.lat, f.lon))
        assertEquals("Kościół św. Jana", r.best?.title ?: g.title)
        assertEquals(Visibility.VISIBLE, so[0].visibility)
    }
}
