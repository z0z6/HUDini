package pl.terrahud.terrain

import pl.terrahud.geo.ObserverFrame
import pl.terrahud.map.Cover
import pl.terrahud.map.MapModel
import kotlin.math.max

/** Czy wskazane miejsce widać z punktu obserwacji i co je zasłania. */
enum class Sight { VISIBLE, BEHIND_COVER, BEHIND_TERRAIN, UNKNOWN }

data class Located(
    val azimuth: Double, val distance: Double,
    /** Kierunek pionowy na wierzch obiektu [deg]. */
    val elevation: Double,
    val groundH: Double, val height: Double,
    val sight: Sight,
    /** Co zasłania i jak daleko od obserwatora. */
    val blocker: String, val blockerDistance: Double,
    /** O ile stopni obiekt jest pod linią terenu (0 = nie jest). */
    val below: Double
)

/** Gdzie na podglądzie leży znany punkt (współrzędne -> kierunek + widoczność). */
object Locator {
    fun locate(
        frame: ObserverFrame, terrain: TerrainScene, elev: ElevationSource, map: MapModel?,
        lat: Double, lon: Double, heightHint: Double, isPlace: Boolean
    ): Located {
        val inv = frame.inverse(lat, lon)
        val d = max(inv[0], 1.0)
        val az = inv[1]
        val g = elev.elevation(lat, lon)
        val obj = map?.sampleAt(lat, lon)?.obj
        val h = when {
            !heightHint.isNaN() && heightHint > 0 -> heightHint
            obj != null && obj.isBuilding -> obj.height
            isPlace -> 8.0
            else -> 5.0
        }
        if (g.isNaN()) {
            // poza pobranym terenem: przyjmij wysokość gruntu obserwatora, sama krzywizna Ziemi wystarcza za kierunek
            return Located(az, d, frame.apparentElevation(d, frame.height), Double.NaN, h, Sight.UNKNOWN, "", Double.NaN, 0.0)
        }
        val el = frame.apparentElevation(d, g + h)
        val mask = terrain.maskAngle(az, d - max(30.0, d * 0.01), if (d > 400) AimFan.NEAR_SKIP else 0.0)
        if (el < mask) return Located(az, d, el, g, h, Sight.BEHIND_TERRAIN, "teren", Double.NaN, mask - el)
        if (map != null && !map.isEmpty) {
            val hit = AimFan.cast(frame, elev, map, az, el, 0.0, 0.0, d, 1, 1, 0.0).center
            if (hit != null && hit.distance < d - max(60.0, d * 0.02)) {
                val s = map.sampleAt(hit.lat, hit.lon)
                val what = when {
                    s.obj?.isBuilding == true || s.cover == Cover.BUILTUP || s.cover == Cover.INDUSTRY -> "zabudowa"
                    s.cover == Cover.WOOD -> "las"
                    s.cover == Cover.SCRUB -> "zarośla"
                    else -> "teren"
                }
                return Located(az, d, el, g, h, Sight.BEHIND_COVER, what, hit.distance, 0.0)
            }
        }
        return Located(az, d, el, g, h, Sight.VISIBLE, "", Double.NaN, 0.0)
    }
}

/** Które miejscowości podpisać: najbliższe, z lekką przewagą większych. */
object PlaceLabels {
    fun relevance(p: Place, distance: Double): Double = distance / (1.0 + 0.45 * (p.rank - 1))

    /** Wstępny wybór przed (droższym) liczeniem widoczności. */
    fun nearest(places: List<Place>, lat: Double, lon: Double, maxDist: Double, limit: Int = 160): List<Place> = places
        .map { it to StructureClassifier.flatDist(lat, lon, it.lat, it.lon) }
        .filter { (p, d) -> d in 200.0..maxDist && !(p.rank <= 1 && d > 4000) && !(p.type == "suburb" && d > 12_000) }
        .sortedBy { (p, d) -> relevance(p, d) }
        .take(limit).map { it.first }

    /** Do pokazania w kadrze: od najważniejszych. */
    fun select(all: List<PlaceObs>, headingDeg: Double, halfFov: Double, showHidden: Boolean): List<PlaceObs> = all
        .filter { (showHidden || it.visible) && kotlin.math.abs(pl.terrahud.geo.Geo.angleDiff(it.azimuth, headingDeg)) < halfFov }
        .sortedBy { relevance(it.p, it.distance) * (if (it.visible) 0.7 else 1.0) }
}
