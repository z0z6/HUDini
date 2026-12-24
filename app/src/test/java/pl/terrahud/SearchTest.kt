package pl.terrahud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.terrahud.search.SearchItem
import pl.terrahud.search.SearchText
import pl.terrahud.terrain.Place

/** Wyszukiwarka na układzie stacji wzorowanym na Ostrołęce (część współrzędnych przybliżona). */
class SearchTest {
    private val places = listOf(
        Place(1, "Ostrołęka", "city", 53.0843, 21.5750, 50000), Place(2, "Ostrów Mazowiecka", "town", 52.8026, 21.8950, 22000),
        Place(3, "Rzekuń", "village", 53.0520, 21.6270, 2000), Place(4, "Lelis", "village", 53.1420, 21.5480, 1200),
        Place(5, "Olszewo-Borki", "village", 53.0730, 21.5390, 3000), Place(6, "Łęg Przedmiejski", "village", 53.1300, 21.6000, 500)
    )
    private val lat = 53.1420
    private val lon = 21.5480 // obserwator w Lelisie

    private fun fuel(n: String, st: String, no: String, la: Double, lo: Double, c: String = "Ostrołęka") = SearchItem(n, "Stacja paliw", st, no, c, la, lo)
    private val items = listOf(
        fuel("Orlen", "I Armii Wojska Polskiego", "7", 53.09463, 21.59482),
        fuel("Orlen", "Goworowska", "39", 53.074869, 21.575668),
        fuel("Orlen", "Szpitalna", "24", 53.0790, 21.5960),
        fuel("Orlen", "Stacha Konwy", "3", 53.0880, 21.5480),
        fuel("MOL", "Witosa", "5", 53.0849, 21.5877),
        fuel("Circle K", "Żebrowskiego", "12", 53.0790, 21.5850),
        fuel("BP", "Aleja Solidarności", "", 53.0800, 21.6000),
        fuel("Orlen", "Warszawska", "60", 52.8000, 21.8900, "Ostrów Mazowiecka"),
        SearchItem("Kościół św. Antoniego", "Kościół / świątynia", "Gorbatowa", "", "Ostrołęka", 53.0830, 21.5700),
        SearchItem("Bank Orlenek", "Bank", "Bogusławskiego", "2", "Ostrołęka", 53.0850, 21.5710)
    ) + places.map { SearchItem(it.name, "Miejscowość", "", "", "", it.lat, it.lon, it.rank) }

    private fun find(s: String) = SearchText.rank(SearchText.parse(s, places, lat, lon), items, lat, lon).items

    @Test
    fun narrowsDownLikeInTheUsersExample() {
        val a = find("Orlen w Ostrołęce")
        assertEquals(4, a.count { it.name == "Orlen" })
        assertTrue(a.take(4).all { it.name == "Orlen" && it.city == "Ostrołęka" })
        for (s in listOf("Orlen w Ostrołęce aleja WP", "orlen ostroleka wojska polskiego", "Orlen al. Wojska Polskiego", "orlen aleja wp", "orlen w ostrołęce na alei woj",
            "Orlen 1 Armii WP 7", "stacja orlen w Ostrołęce przy al. WP")) {
            val r = find(s)
            assertEquals("$s -> ${r.map { it.address }}", listOf("I Armii Wojska Polskiego 7"), r.map { it.address })
        }
    }

    @Test
    fun everyKeystrokeKeepsTheRightAnswer() {
        val full = "Orlen w Ostrołęce aleja WP"
        for (n in 2..full.length) {
            val r = find(full.take(n))
            assertTrue("„${full.take(n)}” -> ${r.map { it.title + " " + it.address }}", r.any { it.street.contains("Wojska") })
        }
    }

    @Test
    fun findsCategoriesPlacesAndTypos() {
        val f = find("stacja paliw w Ostrołęce")
        assertEquals(7, f.count { it.kind == "Stacja paliw" && it.city == "Ostrołęka" })
        assertEquals("Ostrołęka", find("ostrołęka").first().name)
        assertEquals("Ostrołęka", find("ostroleka").first().name)
        assertEquals("Kościół św. Antoniego", find("kosciol antoniego").first().name)
        assertEquals("Orlen", find("orlne goworowska").first().name)
        assertEquals("Goworowska", find("orlen goworowskiej").first().street)
        assertEquals("Ostrów Mazowiecka", find("Orlen w Ostrowi Mazowieckiej").first().city)
        assertTrue(find("xyzqw").isEmpty())
    }

    @Test
    fun recognizesPlaceAsSearchArea() {
        fun p(s: String) = SearchText.parse(s, places, lat, lon)
        assertEquals("Ostrołęka", p("Orlen w Ostrołęce").place?.name)
        assertEquals(listOf("orlen"), p("Orlen w Ostrołęce").core)
        assertEquals("Ostrów Mazowiecka", p("apteka w Ostrowi Mazowieckiej").place?.name)
        assertEquals("Rzekuń", p("szkoła w Rzekuniu").place?.name)
        assertEquals("Olszewo-Borki", p("bp olszewo borki").place?.name)
        assertNull(p("Orlen w Warszawie").place)
        assertEquals("warszawa", p("Orlen w Warszawie").placeGuess.first())
        assertEquals("kraków", p("zamek w Krakowie").placeGuess.first())
        for ((s, m) in listOf("dworzec w Łodzi" to "łódź", "orlen w Łomży" to "łomża", "orlen w Białymstoku" to "białystok",
            "bp w Gdańsku" to "gdańsk", "zamek w Lublinie" to "lublin", "apteka w Pułtusku" to "pułtusk"))
            assertTrue("$s -> ${p(s).placeGuess}", m in p(s).placeGuess)
    }

    @Test
    fun overpassQueryIsSafeAndSpecific() {
        val q = SearchText.overpassQuery(SearchText.parse("Orlen\"];node(1);[\" w Ostrołęce", places, lat, lon), 53.08, 21.57, 10000)!!
        assertTrue(q, q.contains("\"brand\"~\"[oó]r[lł][eę][nń]\",i"))
        assertFalse(q, q.contains("node(1)"))
        // „out tags” pomija współrzędne węzłów – punkty zniknęłyby z wyników
        assertTrue(q, q.endsWith("out center 120;"))
        val c = SearchText.overpassQuery(SearchText.parse("stacja paliw w Ostrołęce", places, lat, lon), 53.08, 21.57, 10000)!!
        assertTrue(c, c.contains("nwr[\"amenity\"=\"fuel\"](around:10000,53.08000,21.57000)"))
        assertNull(SearchText.overpassQuery(SearchText.parse("w", places, lat, lon), 53.08, 21.57, 10000))
    }

    @Test
    fun mergesTheSameObjectFromTwoSources() {
        val m = SearchText.merge(listOf(
            SearchItem("Orlen", "Stacja paliw", "", "", "", 53.09463, 21.59482),
            SearchItem("ORLEN", "Stacja paliw", "I Armii Wojska Polskiego", "7", "Ostrołęka", 53.09470, 21.59500),
            SearchItem("Orlen", "Stacja paliw", "Goworowska", "39", "Ostrołęka", 53.074869, 21.575668)))
        assertEquals(2, m.size)
        assertTrue(m.any { it.address == "I Armii Wojska Polskiego 7" })
    }
}
