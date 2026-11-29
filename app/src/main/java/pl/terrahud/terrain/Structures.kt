package pl.terrahud.terrain

import pl.terrahud.geo.Geo
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Typy obiektów architektonicznych / punktów orientacyjnych.
 * defHeight – typowa wysokość [m] gdy brak tagu height,
 * halfWidth – połowa szerokości widocznej bryły [m],
 * prior – jak często taki obiekt jest celem i jak dobrze go widać (0..1).
 */
enum class StructureKind(
    val label: String,
    val defHeight: Double,
    val halfWidth: Double,
    val prior: Double,
    val glyph: Glyph
) {
    OBSERVATION_TOWER("Wieża widokowa", 25.0, 4.0, 1.0, Glyph.TOWER),
    COMM_TOWER("Wieża telekomunikacyjna", 60.0, 5.0, 1.0, Glyph.MAST),
    TOWER("Wieża", 25.0, 4.0, 0.8, Glyph.TOWER),
    BELL_TOWER("Dzwonnica", 20.0, 4.0, 0.9, Glyph.CHURCH),
    CHURCH("Kościół", 35.0, 12.0, 1.0, Glyph.CHURCH),
    CATHEDRAL("Katedra / bazylika", 60.0, 20.0, 1.0, Glyph.CHURCH),
    ORTHODOX_CHURCH("Cerkiew", 25.0, 10.0, 1.0, Glyph.CHURCH),
    CHAPEL("Kaplica", 10.0, 4.0, 0.35, Glyph.CHURCH),
    TEMPLE("Świątynia", 20.0, 10.0, 0.8, Glyph.CHURCH),
    MONASTERY("Klasztor", 30.0, 25.0, 0.9, Glyph.CHURCH),
    MAST("Maszt", 100.0, 2.0, 0.9, Glyph.MAST),
    CHIMNEY("Komin", 60.0, 3.0, 0.9, Glyph.TOWER),
    WATER_TOWER("Wieża ciśnień", 30.0, 6.0, 1.0, Glyph.TOWER),
    LIGHTHOUSE("Latarnia morska", 30.0, 4.0, 1.0, Glyph.TOWER),
    WINDMILL("Wiatrak", 15.0, 6.0, 0.8, Glyph.TURBINE),
    WIND_TURBINE("Turbina wiatrowa", 150.0, 60.0, 0.8, Glyph.TURBINE),
    SILO("Silos / elewator", 30.0, 8.0, 0.7, Glyph.BLOCK),
    COOLING_TOWER("Chłodnia kominowa", 100.0, 40.0, 1.0, Glyph.BLOCK),
    STORAGE("Zbiornik", 20.0, 15.0, 0.4, Glyph.BLOCK),
    CASTLE("Zamek", 25.0, 30.0, 1.0, Glyph.BLOCK),
    PALACE("Pałac", 15.0, 25.0, 0.6, Glyph.BLOCK),
    MANOR("Dwór", 10.0, 15.0, 0.4, Glyph.BLOCK),
    FORT("Fort", 10.0, 40.0, 0.5, Glyph.BLOCK),
    MONUMENT("Pomnik / obelisk", 10.0, 3.0, 0.4, Glyph.TOWER),
    CROSS("Krzyż", 12.0, 2.0, 0.4, Glyph.CROSS),
    BRIDGE("Most", 6.0, 0.0, 0.8, Glyph.BRIDGE);

    val isReligious: Boolean
        get() = this == CHURCH || this == CATHEDRAL || this == ORTHODOX_CHURCH || this == CHAPEL ||
                this == TEMPLE || this == MONASTERY
}

enum class Glyph { TOWER, MAST, CHURCH, TURBINE, BLOCK, CROSS, BRIDGE }

/** Obiekt z OpenStreetMap. Dla mostów: końce (lat1,lon1)–(lat2,lon2). */
data class Structure(
    val id: Long,
    val kind: StructureKind,
    /** Własna nazwa z OSM (może być pusta). */
    val name: String,
    /** Etykieta typu, np. "Kościół", "Synagoga", "Most na rzece Narew". */
    val label: String,
    val lat: Double,
    val lon: Double,
    /** Wysokość konstrukcji nad gruntem [m]. */
    val height: Double,
    val heightEstimated: Boolean,
    val halfWidth: Double,
    val lat1: Double = Double.NaN,
    val lon1: Double = Double.NaN,
    val lat2: Double = Double.NaN,
    val lon2: Double = Double.NaN,
    val river: String = "",
    val locality: String = ""
) {
    val isBridge get() = kind == StructureKind.BRIDGE

    /** Nazwa do wyświetlenia: własna nazwa albo typ. */
    val displayName: String get() = name.ifEmpty { label }
}

/** Miejscowość z OSM (place=*). */
data class Place(
    val id: Long,
    val name: String,
    val type: String,
    val lat: Double,
    val lon: Double,
    val population: Int
) {
    /** Waga miejscowości (miasto > wieś > przysiółek). */
    val rank: Int
        get() = when (type) {
            "city" -> 5; "town" -> 4; "village" -> 3; "suburb" -> 3
            "hamlet" -> 2; "neighbourhood" -> 1; else -> 1
        }
}

/**
 * Klasyfikacja obiektu na podstawie tagów OSM (czysty Kotlin – testowalny).
 */
object StructureClassifier {

    fun classify(t: Map<String, String>): StructureKind? {
        val mm = t["man_made"]
        val b = t["building"]
        val tt = t["tower:type"]
        val am = t["amenity"]
        val hist = t["historic"]
        val name = (t["name"] ?: "").lowercase()

        if (t["bridge"] != null && t["bridge"] != "no" && (t["highway"] != null || t["railway"] != null)) return StructureKind.BRIDGE
        if (t["power"] == "generator" && t["generator:source"] == "wind") return StructureKind.WIND_TURBINE
        if (mm == "lighthouse") return StructureKind.LIGHTHOUSE
        if (mm == "windmill") return StructureKind.WINDMILL
        if (mm == "water_tower" || b == "water_tower") return StructureKind.WATER_TOWER
        if (mm == "chimney") return StructureKind.CHIMNEY
        if (mm == "mast") return StructureKind.MAST
        if (mm == "cooling_tower" || tt == "cooling") return StructureKind.COOLING_TOWER
        if (mm == "silo") return StructureKind.SILO
        if (mm == "storage_tank" || mm == "gasometer") return StructureKind.STORAGE
        if (mm == "bell_tower" || b == "bell_tower" || tt == "bell_tower") return StructureKind.BELL_TOWER
        if (mm == "tower" || mm == "communications_tower" || b == "tower") {
            if (mm == "communications_tower") return StructureKind.COMM_TOWER
            return when (tt) {
                "observation" -> StructureKind.OBSERVATION_TOWER
                "communication", "telecommunication", "radar" -> StructureKind.COMM_TOWER
                "church", "belfry" -> StructureKind.BELL_TOWER
                else -> StructureKind.TOWER
            }
        }
        if (b == "cathedral" || b == "basilica") return StructureKind.CATHEDRAL
        if (b == "chapel" || name.startsWith("kaplica")) return StructureKind.CHAPEL
        if (b == "monastery" || hist == "monastery" || am == "monastery") return StructureKind.MONASTERY
        if (am == "place_of_worship" || b == "church" || b == "mosque" || b == "synagogue" ||
            b == "temple" || hist == "church") {
            val rel = t["religion"]
            val den = t["denomination"] ?: ""
            return when {
                b == "mosque" || rel == "muslim" -> StructureKind.TEMPLE
                b == "synagogue" || rel == "jewish" -> StructureKind.TEMPLE
                den.contains("orthodox") -> StructureKind.ORTHODOX_CHURCH
                rel == null || rel == "christian" -> {
                    // samo amenity bez budynku często oznacza małą kaplicę/krzyż
                    if (b == null && t["place_of_worship"] == "cross") null
                    else StructureKind.CHURCH
                }
                else -> StructureKind.TEMPLE
            }
        }
        if (hist == "castle" || b == "castle") {
            return when (t["castle_type"]) {
                "manor" -> StructureKind.MANOR
                "palace", "stately" -> StructureKind.PALACE
                else -> StructureKind.CASTLE
            }
        }
        if (b == "palace" || hist == "palace") return StructureKind.PALACE
        if (hist == "manor" || b == "manor") return StructureKind.MANOR
        if (hist == "fort" || mm == "fort") return StructureKind.FORT
        if (hist == "city_gate" || hist == "tower") return StructureKind.TOWER
        if (hist == "monument" || mm == "obelisk") return StructureKind.MONUMENT
        if (mm == "cross" || t["summit:cross"] == "yes") return StructureKind.CROSS
        return null
    }

    /** Etykieta typu (np. rozróżnia synagogę i meczet). */
    fun label(kind: StructureKind, t: Map<String, String>): String {
        if (kind == StructureKind.TEMPLE) {
            return when {
                t["building"] == "mosque" || t["religion"] == "muslim" -> "Meczet"
                t["building"] == "synagogue" || t["religion"] == "jewish" -> "Synagoga"
                else -> "Świątynia"
            }
        }
        if (kind == StructureKind.BRIDGE && t["railway"] != null) return "Most kolejowy"
        return kind.label
    }

    /** Wysokość konstrukcji [m] i czy jest szacowana. */
    fun height(kind: StructureKind, t: Map<String, String>): Pair<Double, Boolean> {
        val h = num(t["height"]) ?: num(t["building:height"]) ?: num(t["est_height"])
        if (kind == StructureKind.WIND_TURBINE) {
            val hub = num(t["height:hub"]) ?: num(t["generator:height:hub"])
            val rotor = num(t["rotor:diameter"]) ?: num(t["generator:rotor:diameter"])
            if (hub != null && rotor != null) return (hub + rotor / 2) to false
            if (h != null) return (if (hub == null && h < 110) h + 45 else h) to false
            if (hub != null) return (hub + 50) to true
        }
        if (kind == StructureKind.BRIDGE) {
            val s = t["bridge:structure"] ?: t["bridge"] ?: ""
            val tall = s in setOf("arch", "truss", "suspension", "cable-stayed", "cantilever")
            return (if (tall) 20.0 else kind.defHeight) to true
        }
        if (h != null && h > 1.0) return h to false
        val levels = num(t["building:levels"])
        if (levels != null) {
            val lh = levels * 3.2 + 2
            // wieża kościoła jest zwykle wyższa niż korpus opisany kondygnacjami
            return (if (kind.isReligious) maxOf(lh, kind.defHeight * 0.8) else lh) to true
        }
        return kind.defHeight to true
    }

    fun num(s: String?): Double? {
        if (s.isNullOrBlank()) return null
        val m = Regex("-?\\d+([.,]\\d+)?").find(s) ?: return null
        val v = m.value.replace(',', '.').toDoubleOrNull() ?: return null
        return if (s.contains("ft")) v * 0.3048 else v
    }

    /** Przybliżona odległość [m] (lokalnie płasko) – do szybkich dopasowań w promieniu kilku km. */
    fun flatDist(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * 111_320.0
        val dx = (lon2 - lon1) * 111_320.0 * cos((lat1 + lat2) * 0.5 * Geo.DEG)
        return sqrt(dx * dx + dy * dy)
    }

    /** Odległość punktu od odcinka (lokalnie płasko) [m]. */
    fun distToSegment(lat: Double, lon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = cos(lat * Geo.DEG) * 111_320.0
        val px = (lon - aLon) * k; val py = (lat - aLat) * 111_320.0
        val bx = (bLon - aLon) * k; val by = (bLat - aLat) * 111_320.0
        val l2 = bx * bx + by * by
        val tt = if (l2 > 0) ((px * bx + py * by) / l2).coerceIn(0.0, 1.0) else 0.0
        val dx = px - tt * bx; val dy = py - tt * by
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Scalanie duplikatów (np. węzeł amenity=place_of_worship wewnątrz budynku kościoła,
     * dwie jezdnie tego samego mostu).
     */
    fun dedupe(list: List<Structure>): List<Structure> {
        val sorted = list.sortedWith(compareByDescending<Structure> { it.name.isNotEmpty() }
            .thenByDescending { !it.heightEstimated }.thenByDescending { it.height })
        val out = ArrayList<Structure>()
        for (s in sorted) {
            val dup = out.any { o ->
                val d = flatDist(s.lat, s.lon, o.lat, o.lon)
                when {
                    s.isBridge && o.isBridge -> d < 60 && s.river == o.river
                    s.kind.isReligious && o.kind.isReligious -> d < 50
                    else -> s.kind == o.kind && d < 30
                }
            }
            if (!dup) out.add(s)
        }
        return out
    }
}
