package pl.terrahud.app

import pl.terrahud.search.SearchItem
import pl.terrahud.terrain.Fix
import pl.terrahud.terrain.Identification2
import pl.terrahud.terrain.Located
import pl.terrahud.terrain.Sighting
import pl.terrahud.terrain.Visibility

/** Opis namierzonego celu (obiekt, szczyt, teren albo sam kierunek). */
data class TargetInfo(
    /** Tytuł, np. "Kościół św. Anny", "Most na rzece Narew", "TEREN". */
    val name: String,
    /** Typ obiektu, np. "Dzwonnica", "Szczyt", "Teren". */
    val kindLabel: String,
    /** Miejscowość, w której/przy której leży cel. */
    val locality: String,
    val isPeak: Boolean,
    val isStructure: Boolean,
    /** id szczytu/obiektu OSM, -1 = teren/kierunek. */
    val objectId: Long,
    /** Współrzędne (NaN = znany tylko kierunek). */
    val lat: Double,
    val lon: Double,
    /** Wysokość wierzchołka / punktu [m n.p.m.]. */
    val height: Double,
    /** Wysokość konstrukcji nad gruntem [m] (NaN gdy nie dotyczy). */
    val structHeight: Double,
    val heightEstimated: Boolean,
    val distance: Double,
    val azimuth: Double,
    /** Elewacja punktu celowania na obiekcie [deg]. */
    val elevation: Double,
    /** Elewacja wierzchołka [deg] – do zerowania. */
    val elTop: Double,
    /** Połowa szerokości kątowej obiektu [deg]. */
    val azHalf: Double,
    val confidence: Double,
    val rangeMin: Double,
    val rangeMax: Double,
    val margin: Double,
    val visibility: Visibility?,
    val separation: Double,
    /** Inne możliwe obiekty z prawdopodobieństwem. */
    val alternatives: List<String>,
    /** Miejscowości wzdłuż kierunku celowania ("*" = najbardziej prawdopodobne). */
    val corridor: List<String>,
    /** Skąd pochodzą współrzędne: OBIEKT / TEREN / PRAWDOPODOBNY OBIEKT / KIERUNEK. */
    val source: String,
    val mgrs: String,
    /** Różnica wysokości cel – obserwator [m]. */
    val deltaH: Double,
    /** Dodatkowe wiersze panelu: pokrycie, położenie względem miejscowości, stok, park… */
    val details: List<String> = emptyList(),
    /** Elipsa błędu z triangulacji. */
    val fix: Fix? = null,
    /** Miejsce wybrane w wyszukiwarce (położenie znane, nie rozpoznane z kierunku). */
    val searched: Boolean = false
) {
    val hasPosition: Boolean get() = !lat.isNaN() && !lon.isNaN()
}

/** Znacznik miejsca z wyszukiwarki, przypięty do podglądu. */
class PinInfo(val item: SearchItem, val loc: Located)

/** Stan współdzielony pomiędzy ekranami (HUD <-> mapa). */
object AppState {
    @Volatile var scene: SceneData? = null
    @Volatile var observerLat: Double = Double.NaN
    @Volatile var observerLon: Double = Double.NaN
    @Volatile var gpsAccuracy: Double = Double.NaN
    @Volatile var heading: Double = Double.NaN
    @Volatile var hfov: Double = 60.0
    @Volatile var target: TargetInfo? = null
    @Volatile var pin: PinInfo? = null
    /** Ostatnie pełne wskazanie celownikiem (korytarz, kandydaci) – dla mapy. */
    @Volatile var lastIdent: Identification2? = null
    /** Zapisane namiary triangulacji – dla mapy. */
    @Volatile var sightings: List<Sighting> = emptyList()

    /** Ręcznie ustawiona pozycja obserwatora (z mapy) – [lat, lon] lub null = GPS. */
    @Volatile var manualLocation: DoubleArray? = null
    @Volatile var manualLocationVersion: Int = 0
}
