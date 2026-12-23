package pl.terrahud.terrain

import kotlin.math.PI
import kotlin.math.min

/** Jedna pozycja na wspólnej liście: szczyt / wieża / kościół albo cel na ziemi. */
class Option(
    val title: String, val kindLabel: String, val probability: Double,
    val tall: Candidate?, val ground: GroundCandidate?
)

class Resolution(
    val best: Option?,
    val options: List<Option>,
    val ground: GroundAnswer?,
    /** true = odpowiedź pochodzi z mapy pod celownikiem, a nie z listy szczytów/wież. */
    val useGround: Boolean,
    /** Prawdopodobieństwo, że celem jest miejsce na ziemi. */
    val groundShare: Double = 0.0
)

/**
 * Łączy dwie hipotezy: „celuję w coś wystającego” (szczyty, wieże, kościoły) i „celuję w miejsce
 * na ziemi” (wszystko z mapy). Waga drugiej rośnie z niepewnością kierunku: przy błędzie kilku
 * stopni jakaś wieża prawie zawsze wypada blisko krzyża, więc sama bliskość niczego nie dowodzi.
 */
object TargetResolver {
    /** Typowy obszar kadru, w którym ktoś szuka celu [deg²]. */
    private const val FIELD = 60.0

    fun groundWeight(sigmaAz: Double, sigmaEl: Double): Double =
        0.1 + min(0.9, 2 * PI * sigmaAz * sigmaEl / FIELD)

    fun resolve(id: Identification2, ground: GroundAnswer?, sigmaAz: Double, sigmaEl: Double): Resolution {
        if (ground == null) {
            val o = id.candidates.map { Option(it.title, it.kindLabel, it.probability, it, null) }
            return Resolution(o.firstOrNull()?.takeIf { id.best != null }, o, null, false)
        }
        return merge(id.candidates.map { it to it.probability * id.likelihoodSum },
            groundWeight(sigmaAz, sigmaEl) * (1 - ground.sky) + 0.044 * ground.sky, ground)
    }

    /** @param tall kandydaci z wiarygodnościami, @param gw waga hipotezy „miejsce na ziemi” */
    fun merge(tall: List<Pair<Candidate, Double>>, gw: Double, ground: GroundAnswer): Resolution {
        val left = ground.candidates.toMutableList()
        val sum = tall.sumOf { it.second } + gw
        val opts = ArrayList<Option>()
        for ((c, l) in tall) {
            var p = l / sum
            // ten sam kościół / wieża jako budynek na mapie: połącz
            val same = left.firstOrNull { g ->
                g.isObject && c.struct != null && !c.struct.s.isBridge && StructureClassifier.flatDist(c.lat, c.lon, g.lat, g.lon) <
                        (if (g.title == c.title) 120.0 else 35.0)
            }
            if (same != null) { p += gw / sum * same.probability; left.remove(same) }
            opts.add(Option(c.title, c.kindLabel, p, c, same))
        }
        for (g in left) opts.add(Option(g.title, g.kindLabel, gw / sum * g.probability, null, g))
        opts.sortByDescending { it.probability }
        val top = opts.firstOrNull()
        val pGround = gw / sum
        val tallWins = top?.tall != null && top.probability >= 0.4 && top.probability >= pGround * ground.confidence
        return Resolution(if (tallWins) top else null, opts, ground, !tallWins, pGround)
    }

    /**
     * Po triangulacji znamy punkt, nie kierunek: wysokie obiekty oceniamy odległością od elipsy błędu,
     * a wysokość nad gruntem mówi, czy celem było coś wystającego.
     */
    fun resolveFix(
        fix: Fix, ground: GroundAnswer, structs: List<StructObs>, peaks: List<PeakObs>, groundH: Double
    ): Resolution {
        val above = fix.height - groundH
        val s1 = kotlin.math.hypot(fix.sigmaMajor, 15.0)
        val s2 = kotlin.math.hypot(fix.sigmaMinor, 15.0)
        val ax = fix.axisAz * pl.terrahud.geo.Geo.DEG
        val kx = 111_320.0 * kotlin.math.cos(fix.lat * pl.terrahud.geo.Geo.DEG)
        fun like(lat: Double, lon: Double, extra: Double): Double {
            val n = (lat - fix.lat) * 111_320.0
            val e = (lon - fix.lon) * kx
            val a = n * kotlin.math.cos(ax) + e * kotlin.math.sin(ax)
            val b = -n * kotlin.math.sin(ax) + e * kotlin.math.cos(ax)
            return kotlin.math.exp(-0.5 * (a * a / (s1 * s1 + extra * extra) + b * b / (s2 * s2 + extra * extra)))
        }
        val tall = ArrayList<Pair<Candidate, Double>>()
        for (o in structs) {
            var l = like(o.s.lat, o.s.lon, o.s.halfWidth) * o.s.kind.prior
            // namiar wskazuje punkt wyraźnie wyżej niż wierzchołek obiektu
            val over = above - o.s.height
            if (over > 0) l *= kotlin.math.exp(-0.5 * (over / (fix.heightSigma + 0.35 * o.s.height + 5)).let { it * it })
            if (l > 1e-4) tall.add(Candidate(
                o.s.displayName, o.s.label, o.s.locality, null, o, 0.0, 0.0, o.s.lat, o.s.lon, o.distance, o.azimuth,
                o.elTop, o.topH, o.s.height, o.s.heightEstimated) to l)
        }
        for (p in peaks) {
            val l = like(p.peak.lat, p.peak.lon, 60.0) * 0.8
            if (l > 1e-4) tall.add(Candidate(
                p.peak.name.ifEmpty { "Szczyt bez nazwy" }, "Szczyt", "", p, null, 0.0, 0.0, p.peak.lat, p.peak.lon,
                p.distance, p.azimuth, p.elevation, p.height, Double.NaN, p.peak.ele.isNaN()) to l)
        }
        var gw = 0.1 + min(0.9, 2 * PI * s1 * s2 / (PI * 600.0 * 600.0))
        if (above > 8 + 2 * fix.heightSigma) gw *= 0.3
        return merge(tall.sortedByDescending { it.second }.take(6), gw, ground)
    }
}
