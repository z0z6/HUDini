package pl.terrahud.search

import pl.terrahud.terrain.Place
import pl.terrahud.terrain.StructureClassifier
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Pozycja na liście wyników wyszukiwania. */
data class SearchItem(
    val name: String,
    /** Typ po polsku, np. "Stacja paliw". */
    val kind: String,
    val street: String,
    val number: String,
    val city: String,
    val lat: Double,
    val lon: Double,
    /** Waga miejscowości (0 = to nie miejscowość). */
    val placeRank: Int = 0,
    /** Wysokość nad gruntem [m], NaN = nieznana. */
    val height: Double = Double.NaN
) {
    val title: String get() = name.ifEmpty { address.ifEmpty { kind } }
    /** Zapis do historii wyszukiwania. */
    fun encode(): String = listOf(name, kind, street, number, city, "$lat", "$lon", "$placeRank", "$height")
        .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }

    companion object {
        fun decode(s: String): SearchItem? {
            val p = s.split('\t')
            if (p.size != 9) return null
            return SearchItem(p[0], p[1], p[2], p[3], p[4], p[5].toDoubleOrNull() ?: return null, p[6].toDoubleOrNull() ?: return null,
                p[7].toIntOrNull() ?: 0, p[8].toDoubleOrNull() ?: Double.NaN)
        }
    }

    val address: String get() = listOf(street, number).filter { it.isNotEmpty() }.joinToString(" ")
}

/** Uporządkowane wyniki; complete = najlepsze pasują do wszystkich wpisanych słów. */
class Ranked(val items: List<SearchItem>, val complete: Boolean)

/** Rodzaj obiektu, który można wpisać zamiast nazwy („stacja paliw w Ostrołęce”). */
class Category(val label: String, val words: List<String>, val overpass: List<String>)

data class Query(
    val raw: String,
    val tokens: List<String>,
    /** Rozpoznana miejscowość z okolicy – środek poszukiwań. */
    val place: Place?,
    /** Miejscowość po „w …”, której nie ma w pobranych danych – kandydaci w mianowniku. */
    val placeGuess: List<String>,
    /** Słowa bez miejscowości i przyimków, z rozwiniętymi skrótami. */
    val core: List<String>,
    val category: Category?
) {
    val isUseful get() = tokens.any { it.length >= 2 }
}

/**
 * Wyszukiwanie odporne na polską odmianę („w Ostrołęce” = Ostrołęka), brak ogonków, skróty
 * („al. WP” = Aleja Wojska Polskiego) i literówki. Czysty Kotlin – testowalny na JVM.
 */
object SearchText {
    private val FOLD = mapOf('ą' to 'a', 'ć' to 'c', 'ę' to 'e', 'ł' to 'l', 'ń' to 'n', 'ó' to 'o', 'ś' to 's', 'ź' to 'z', 'ż' to 'z')
    private val PREP = setOf("w", "we", "na", "przy", "obok", "kolo", "k", "pod", "nad", "z", "ze", "do", "i")
    /** Przyimki, po których zwykle stoi miejscowość. */
    private val PLACE_PREP = setOf("w", "we", "kolo", "k", "pod", "nad", "do")
    /** Rodzaj ulicy nie zawęża wyników: „aleja” i „ulica” bywają podawane zamiennie. */
    private val STREET_TYPE = setOf(
        "ul", "ulica", "ulicy", "al", "aleja", "alei", "aleje", "alejach", "pl", "plac", "placu", "os", "osiedle", "osiedlu",
        "rondo", "rondzie", "skwer", "ta", "ten", "to", "nr", "numer"
    )
    private val ABBR = mapOf(
        "wp" to listOf("wojska", "polskiego"), "jp2" to listOf("jana", "pawla"), "jpii" to listOf("jana", "pawla"),
        "ak" to listOf("armii", "krajowej"), "gen" to listOf("generala"), "ks" to listOf("ksiedza"), "sw" to listOf("swietego"),
        "marsz" to listOf("marszalka"), "pck" to listOf("pck"), "sp" to listOf("szkola", "podstawowa"), "lo" to listOf("liceum")
    )

    fun fold(s: String): String {
        val b = StringBuilder(s.length)
        for (c in s.lowercase(Locale.ROOT)) b.append(FOLD[c] ?: c)
        return b.toString()
    }

    fun words(s: String): List<String> = fold(s).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** Słowa opisu obiektu (ze skrótami rozwiniętymi obok oryginału). */
    fun docWords(s: String): List<String> = words(s).flatMap { w -> ABBR[w]?.let { it + w } ?: listOf(w) }

    val categories = listOf(
        cat("Stacja paliw", "stacja paliw|stacja benzynowa|benzynowa|cpn|tankowanie", "\"amenity\"=\"fuel\""),
        cat("Apteka", "apteka", "\"amenity\"=\"pharmacy\""),
        cat("Szpital", "szpital", "\"amenity\"=\"hospital\""),
        cat("Przychodnia", "przychodnia", "\"amenity\"~\"^(clinic|doctors)$\""),
        cat("Kościół / świątynia", "kosciol|kaplica|cerkiew", "\"amenity\"=\"place_of_worship\""),
        cat("Szkoła", "szkola|liceum|technikum", "\"amenity\"=\"school\""),
        cat("Urząd", "urzad|ratusz", "\"amenity\"=\"townhall\""),
        cat("Poczta", "poczta", "\"amenity\"=\"post_office\""),
        cat("Policja", "policja|komisariat|komenda policji", "\"amenity\"=\"police\""),
        cat("Straż pożarna", "straz|straz pozarna|osp|remiza", "\"amenity\"=\"fire_station\""),
        cat("Bank", "bank", "\"amenity\"=\"bank\""),
        cat("Restauracja", "restauracja|pizzeria", "\"amenity\"=\"restaurant\""),
        cat("Hotel", "hotel|nocleg", "\"tourism\"~\"^(hotel|motel|guest_house|hostel)$\""),
        cat("Schronisko", "schronisko", "\"tourism\"~\"^(alpine_hut|wilderness_hut)$\""),
        cat("Muzeum", "muzeum", "\"tourism\"=\"museum\""),
        cat("Supermarket", "supermarket|market|sklep", "\"shop\"~\"^(supermarket|convenience|mall)$\""),
        cat("Stacja kolejowa", "dworzec|stacja kolejowa|dworzec pkp|pkp", "\"railway\"~\"^(station|halt)$\""),
        cat("Dworzec autobusowy", "dworzec autobusowy|pks", "\"amenity\"=\"bus_station\""),
        cat("Cmentarz", "cmentarz", "\"landuse\"=\"cemetery\"", "\"amenity\"=\"grave_yard\""),
        cat("Stadion", "stadion", "\"leisure\"=\"stadium\""),
        cat("Zamek", "zamek|palac|dwor", "\"historic\"~\"^(castle|manor|palace)$\""),
        cat("Komin", "komin", "\"man_made\"=\"chimney\""),
        cat("Wieża ciśnień", "wieza cisnien", "\"man_made\"=\"water_tower\""),
        cat("Maszt / wieża", "maszt|przekaznik|bts|wieza", "\"man_made\"~\"^(mast|tower|communications_tower)$\""),
        cat("Elektrownia", "elektrownia|elektrocieplownia", "\"power\"=\"plant\""),
        cat("Zakład przemysłowy", "fabryka|zaklad|huta|papiernia", "\"man_made\"=\"works\"")
    )

    private fun cat(label: String, words: String, vararg op: String) = Category(label, words.split('|'), op.toList())

    /** Jak dobrze słowo zapytania pasuje do słowa opisu: 0…1. */
    fun match(q: String, d: String): Double {
        if (q == d) return 1.0
        if (q.isEmpty() || d.isEmpty()) return 0.0
        if (q == "1" && d == "i" || q == "i" && d == "1") return 0.9
        if (d.startsWith(q)) return 0.7 + 0.25 * q.length / d.length
        if (q.any { it.isDigit() } || d.any { it.isDigit() }) return 0.0
        return if (inflected(q, d)) 0.75 else if (q.length >= 5 && abs(q.length - d.length) <= 1 && oneEdit(q, d)) 0.65 else 0.0
    }

    /** Czy to ten sam wyraz w innym przypadku: wspólny rdzeń i krótkie, różne końcówki. */
    fun inflected(a: String, b: String): Boolean {
        val n = min(a.length, b.length)
        var c = 0
        while (c < n && a[c] == b[c]) c++
        val ra = a.length - c
        val rb = b.length - c
        return c >= 3 && ra <= 3 && rb <= 3 && c >= 0.55 * max(a.length, b.length)
    }

    private fun oneEdit(a: String, b: String): Boolean {
        var i = 0
        while (i < min(a.length, b.length) && a[i] == b[i]) i++
        val ta = a.substring(i)
        val tb = b.substring(i)
        return when {
            ta.length == tb.length -> ta.drop(1) == tb.drop(1) || (ta.length >= 2 && ta[0] == tb[1] && ta[1] == tb[0] && ta.drop(2) == tb.drop(2))
            ta.length > tb.length -> ta.drop(1) == tb
            else -> ta == tb.drop(1)
        }
    }

    /** Ile słów nazwy miejscowości zaczyna się w zapytaniu od pozycji i (0 = to nie ta nazwa). */
    private fun placeAt(t: List<String>, i: Int, name: List<String>): Int {
        if (name.isEmpty() || i + name.size > t.size) return 0
        for (k in name.indices) {
            val q = t[i + k]
            val same = q == name[k] || (q.length >= 4 && name[k].length >= 3 && inflected(q, name[k]))
            if (!same) return 0
        }
        return name.size
    }

    fun parse(raw: String, places: List<Place>, lat: Double, lon: Double): Query {
        val t = words(raw)
        val cat = categories.flatMap { c -> c.words.map { w -> c to w.split(' ') } }
            .filter { (_, w) -> t.indices.any { i -> i + w.size <= t.size && w.indices.all { k -> t[i + k] == w[k] || (w[k].length >= 4 && inflected(t[i + k], w[k])) } } }
            .maxByOrNull { it.second.size }

        var best: Place? = null
        var bestAt = -1
        var bestLen = 0
        var bestScore = -1.0
        if (t.isNotEmpty()) for (p in places) {
            val nm = words(p.name)
            if (nm.isEmpty()) continue
            for (i in t.indices) {
                val prep = i > 0 && t[i - 1] in PLACE_PREP
                // bez przyimka pierwsze słowo to raczej nazwa obiektu niż miejscowość
                if (i == 0 && t.size > nm.size) continue
                val n = placeAt(t, i, nm)
                if (n == 0) continue
                val exact = nm.indices.all { t[i + it] == nm[it] }
                val common = nm.indices.sumOf { k -> t[i + k].commonPrefixWith(nm[k]).length }
                val d = if (lat.isNaN()) 0.0 else StructureClassifier.flatDist(lat, lon, p.lat, p.lon) / 1000
                val sc = (if (prep) 6.0 else 0.0) + common + (if (exact) 2.0 else 0.0) + p.rank * 0.8 - 0.05 * d
                if (sc > bestScore) { bestScore = sc; best = p; bestAt = i; bestLen = n }
            }
        }
        // „w Czymś”, czego nie ma w pobranych miejscowościach
        val guess = ArrayList<String>()
        if (best == null) {
            val i = t.indexOfFirst { it == "w" || it == "we" }
            if (i >= 0 && i + 1 < t.size && t[i + 1].length >= 4) guess.addAll(nominative(rawWord(raw, i + 1)))
        }
        val skip = HashSet<Int>()
        if (best != null) for (k in 0 until bestLen) skip.add(bestAt + k)
        if (guess.isNotEmpty()) skip.add(t.indexOfFirst { it == "w" || it == "we" } + 1)
        val core = ArrayList<String>()
        for (i in t.indices) if (i !in skip && !isFiller(t, i)) core.addAll(ABBR[t[i]] ?: listOf(t[i]))
        return Query(raw, t.filterIndexed { i, _ -> !isFiller(t, i) }.flatMap { ABBR[it] ?: listOf(it) }, best, guess, core, cat?.first)
    }

    private fun isFiller(t: List<String>, i: Int) = (t[i] in PREP && t.size > 1) || (t[i] in STREET_TYPE && t.size > 1)

    private fun rawWord(raw: String, i: Int) =
        raw.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.getOrElse(i) { "" }

    /** Miejscownik -> możliwe mianowniki: "warszawie" -> warszawa, warszaw… Pierwsze są najczęstsze. */
    fun nominative(w: String): List<String> {
        val out = LinkedHashSet<String>()
        fun r(end: String, vararg to: String) { if (w.endsWith(end) && w.length > end.length) for (x in to) out.add(w.dropLast(end.length) + x) }
        r("ce", "ka", "ca", "ce"); r("dze", "ga"); r("rze", "ra", "r"); r("owie", "ów", "owo", "owa"); r("awie", "awa", "aw")
        r("wie", "wa", "w"); r("nie", "na", "no", "n"); r("cie", "ta", "to", "t"); r("dzie", "da", "d"); r("ździe", "zd", "azd")
        r("le", "ła", "ło", "ł", "l"); r("odzi", "ódź"); r("mie", "ma", "m"); r("bie", "ba", "b"); r("sku", "sk"); r("cku", "ck")
        r("ymstoku", "ystok"); r("ży", "ża"); r("szy", "sza"); r("czy", "cza"); r("ach", "y", "i", "e"); r("inie", "in"); r("ynie", "yn"); r("iu", ""); r("u", "", "o"); r("ej", "a"); r("i", "a", "")
        out.add(w)
        return out.filter { it.length >= 3 }.take(4)
    }

    /**
     * Zawężanie: każde wpisane słowo musi pasować do nazwy, typu, adresu albo miejscowości.
     * Dopiero gdy nic nie spełnia wszystkich, pokazywane są dopasowania częściowe.
     */
    fun rank(q: Query, items: List<SearchItem>, lat: Double, lon: Double, limit: Int = 30): Ranked {
        if (q.tokens.isEmpty()) return Ranked(emptyList(), false)
        class R(val it: SearchItem, val hits: Int, val score: Double, val dist: Double)
        val catWords = q.category?.words?.flatMap { it.split(' ') } ?: emptyList()
        val full = q.tokens.joinToString(" ")
        val res = ArrayList<R>()
        for (it in items) {
            val nm = docWords(it.name)
            val kd = words(it.kind)
            val st = docWords(it.street)
            val ct = words(it.city)
            val no = fold(it.number)
            var hits = 0
            var sc = 0.0
            var named = false
            for (t in q.tokens) {
                val a = nm.maxOfOrNull { d -> match(t, d) } ?: 0.0
                var b = (kd.maxOfOrNull { d -> match(t, d) } ?: 0.0) * 0.6
                if (b == 0.0 && q.category != null && it.kind == q.category.label && catWords.any { w -> match(t, w) > 0.6 }) b = 0.6
                val c = (st.maxOfOrNull { d -> match(t, d) } ?: 0.0) * 0.8
                val e = if (no.isEmpty()) 0.0 else if (no == t) 0.8 else if (t[0].isDigit() && no.startsWith(t)) 0.5 else 0.0
                val f = (ct.maxOfOrNull { d -> match(t, d) } ?: 0.0) * 0.5
                val m = max(max(a, b), max(c, max(e, f)))
                if (a > 0.6 || b > 0.35 || (it.name.isEmpty() && c > 0.4)) named = true
                if (m > 0) { hits++; sc += m }
            }
            if (hits == 0) continue
            // samo trafienie w miejscowość („Ostrołęka”) nie może zalać listy każdym obiektem z tego miasta
            if (!named) { if (it.placeRank == 0 && q.core.isNotEmpty()) continue; if (hits < q.tokens.size) continue }
            val d = if (lat.isNaN()) 0.0 else StructureClassifier.flatDist(lat, lon, it.lat, it.lon) / 1000
            val dp = q.place?.let { p -> StructureClassifier.flatDist(p.lat, p.lon, it.lat, it.lon) / 1000 }
            var s = sc / q.tokens.size
            if (fold(it.name) == full) s += 0.3
            s += 0.06 * it.placeRank - 0.05 * ln(1 + d)
            if (dp != null) s -= 0.04 * ln(1 + max(0.0, dp - 5))
            res.add(R(it, hits, s, d))
        }
        val need = q.tokens.size
        val all = res.filter { it.hits == need }
        val pick = if (all.isNotEmpty()) all else { val h = res.maxOfOrNull { it.hits } ?: 0; if (h * 2 >= need) res.filter { it.hits == h } else emptyList() }
        // podobnie trafne – od najbliższego
        return Ranked(pick.sortedWith(compareByDescending<R> { Math.round(it.score * 8) }.thenBy { it.dist }).take(limit).map { it.it }, all.isNotEmpty())
    }

    /** Ten sam obiekt z kilku źródeł: jeden wpis z najpełniejszym adresem. */
    fun merge(items: List<SearchItem>): List<SearchItem> {
        val by = HashMap<String, ArrayList<SearchItem>>()
        for (n in items) {
            val l = by.getOrPut(fold(n.title)) { ArrayList() }
            val i = l.indexOfFirst {
                StructureClassifier.flatDist(it.lat, it.lon, n.lat, n.lon) < if (it.placeRank > 0 && n.placeRank > 0) 2000.0 else 90.0
            }
            if (i < 0) { l.add(n); continue }
            val o = l[i]
            l[i] = o.copy(
                street = o.street.ifEmpty { n.street }, number = if (o.street.isEmpty() || fold(o.street) == fold(n.street)) o.number.ifEmpty { n.number } else o.number,
                city = o.city.ifEmpty { n.city }, kind = if (o.kind == "Miejsce" || o.kind.isEmpty()) n.kind else o.kind,
                placeRank = max(o.placeRank, n.placeRank), height = if (o.height.isNaN()) n.height else o.height)
        }
        return by.values.flatten()
    }

    /** Słowo, po którym warto pytać Overpass: najdłuższe spoza nazw rodzajów. */
    fun mainWord(q: Query): String? {
        val cw = q.category?.words?.flatMap { it.split(' ') } ?: emptyList()
        return q.core.firstOrNull { t -> t.length >= 3 && !t[0].isDigit() && cw.none { match(t, it) > 0.7 } }
    }

    /** Wyrażenie regularne niewrażliwe na ogonki; tylko litery i cyfry, więc nic nie wymaga ucieczki. */
    fun overpassRegex(word: String): String = buildString {
        for (c in fold(word)) if (c.isLetterOrDigit()) append(when (c) {
            'a' -> "[aą]"; 'c' -> "[cć]"; 'e' -> "[eę]"; 'l' -> "[lł]"; 'n' -> "[nń]"; 'o' -> "[oó]"; 's' -> "[sś]"; 'z' -> "[zźż]"
            else -> c.toString()
        })
    }

    fun overpassQuery(q: Query, lat: Double, lon: Double, radius: Int): String? {
        val a = String.format(Locale.US, "(around:%d,%.5f,%.5f)", radius, lat, lon)
        val w = mainWord(q)?.let { overpassRegex(it) }
        val parts = when {
            w != null && q.category != null -> q.category.overpass.flatMap { f -> listOf("name", "brand", "operator").map { k -> "nwr[$f][\"$k\"~\"$w\",i]$a;" } }
            w != null -> listOf("name", "brand", "operator").map { k -> "nwr[\"$k\"~\"$w\",i][!\"highway\"]$a;" }
            q.category != null -> q.category.overpass.map { f -> "nwr[$f]$a;" }
            else -> return null
        }
        return "[out:json][timeout:25];(" + parts.joinToString("") + ");out center 120;"
    }
}
