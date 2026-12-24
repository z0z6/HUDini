package pl.terrahud.map

/** Pokrycie terenu: opis i typowa wysokość nad gruntem (do zasłaniania i dalmierza) [m]. */
enum class Cover(val label: String, val height: Double, val salience: Double) {
    NONE("teren otwarty", 0.0, 0.3),
    FARMLAND("pola uprawne", 0.3, 0.3),
    GRASS("łąka / trawa", 0.2, 0.3),
    SCRUB("zarośla", 2.0, 0.6),
    WOOD("las", 16.0, 0.8),
    WETLAND("mokradło", 0.5, 0.8),
    ROCK("skały / piarg", 0.0, 0.9),
    SAND("piasek", 0.0, 0.9),
    ICE("lodowiec / śnieg", 0.0, 1.0),
    WATER("woda", 0.0, 1.6),
    BUILTUP("zabudowa", 4.0, 1.0),
    INDUSTRY("teren przemysłowy", 5.0, 1.1);

    /** Tło, które samo w sobie nic nie mówi o tym, gdzie jest cel. */
    val isBackground get() = this == NONE || this == FARMLAND || this == GRASS

    companion object { val all = values() }
}

/** Polskie nazwy klas schematu OpenMapTiles. */
object MapLabels {
    fun cover(cls: String, sub: String): Cover = when (cls) {
        "farmland", "farm" -> Cover.FARMLAND
        "wood", "forest" -> Cover.WOOD
        "grass" -> if (sub == "scrub" || sub == "shrubbery" || sub == "heath") Cover.SCRUB else Cover.GRASS
        "wetland" -> Cover.WETLAND
        "rock" -> Cover.ROCK
        "sand" -> Cover.SAND
        "ice" -> Cover.ICE
        else -> Cover.NONE
    }

    /** Podklasy landcover, które same w sobie są rozpoznawalnym miejscem. */
    fun coverArea(sub: String): String? = when (sub) {
        "orchard" -> "Sad"
        "vineyard" -> "Winnica"
        "golf_course" -> "Pole golfowe"
        "allotments" -> "Ogrody działkowe"
        "glacier" -> "Lodowiec"
        "park" -> "Park"
        "beach" -> "Plaża"
        "plant_nursery" -> "Szkółka roślin"
        "recreation_ground" -> "Teren rekreacyjny"
        else -> null
    }

    /** landuse: etykieta miejsca i pokrycie; null = zwykła zabudowa lub klasa bez znaczenia. */
    fun landuse(cls: String): Pair<String?, Cover?> = when (cls) {
        "residential", "suburb", "quarter", "neighbourhood" -> null to Cover.BUILTUP
        "commercial" -> "Teren usługowy" to Cover.BUILTUP
        "retail" -> "Teren handlowy" to Cover.BUILTUP
        "industrial" -> "Teren przemysłowy" to Cover.INDUSTRY
        "garages" -> "Garaże" to Cover.BUILTUP
        "railway" -> "Teren kolejowy" to null
        "cemetery" -> "Cmentarz" to null
        "military" -> "Teren wojskowy" to null
        "bus_station" -> "Dworzec autobusowy" to null
        "school" -> "Szkoła" to null
        "kindergarten" -> "Przedszkole" to null
        "university", "college" -> "Uczelnia" to null
        "library" -> "Biblioteka" to null
        "hospital" -> "Szpital" to null
        "stadium" -> "Stadion" to null
        "pitch" -> "Boisko" to null
        "playground" -> "Plac zabaw" to null
        "track" -> "Bieżnia / tor" to null
        "theme_park" -> "Park rozrywki" to null
        "zoo" -> "Zoo" to null
        "dam" -> "Zapora" to null
        "quarry" -> "Kamieniołom / kopalnia odkrywkowa" to Cover.ROCK
        else -> null to null
    }

    fun water(cls: String): String = when (cls) {
        "river" -> "Rzeka"
        "lake" -> "Jezioro / zbiornik"
        "pond" -> "Staw"
        "dock" -> "Basen portowy"
        "swimming_pool" -> "Basen"
        "ocean", "sea" -> "Morze"
        else -> "Woda"
    }

    fun waterway(cls: String): String = when (cls) {
        "river" -> "Rzeka"
        "canal" -> "Kanał"
        "ditch", "drain" -> "Rów"
        else -> "Potok"
    }

    /** transportation: etykieta, połowa szerokości [m], waga; null = pomijamy. */
    fun transport(cls: String, sub: String, service: String): Triple<String, Double, Double>? = when (cls) {
        "motorway" -> Triple("Autostrada", 14.0, 1.6)
        "trunk" -> Triple("Droga ekspresowa / krajowa", 11.0, 1.5)
        "primary" -> Triple("Droga krajowa", 8.0, 1.4)
        "secondary" -> Triple("Droga wojewódzka", 7.0, 1.3)
        "tertiary" -> Triple("Droga powiatowa", 6.0, 1.2)
        "minor" -> Triple("Droga lokalna", 5.0, 1.0)
        "service" -> if (service.isEmpty()) Triple("Droga dojazdowa", 4.0, 0.7) else null
        "track" -> Triple("Droga gruntowa", 3.0, 0.7)
        "path" -> if (sub == "path" || sub == "cycleway" || sub == "pedestrian") Triple("Ścieżka / szlak", 2.0, 0.5) else null
        "rail" -> Triple(if (sub == "funicular") "Kolej linowo-terenowa" else "Linia kolejowa", 5.0, 1.4)
        "transit" -> if (sub == "tram") Triple("Linia tramwajowa", 4.0, 0.9) else Triple("Linia kolejowa", 5.0, 1.0)
        "aerialway" -> Triple("Wyciąg / kolej linowa", 8.0, 1.5)
        "raceway" -> Triple("Tor wyścigowy", 8.0, 1.4)
        "ferry", "busway", "bus_guideway" -> null
        else -> null
    }

    private val poiSub = mapOf(
        "alpine_hut" to "Schronisko", "wilderness_hut" to "Schron turystyczny", "hotel" to "Hotel",
        "motel" to "Motel", "hostel" to "Hostel", "guest_house" to "Pensjonat", "chalet" to "Domek",
        "camp_site" to "Kemping", "caravan_site" to "Kemping", "viewpoint" to "Punkt widokowy",
        "museum" to "Muzeum", "gallery" to "Galeria", "castle" to "Zamek", "ruins" to "Ruiny",
        "monument" to "Pomnik", "place_of_worship" to "Kościół / świątynia", "monastery" to "Klasztor",
        "school" to "Szkoła", "kindergarten" to "Przedszkole", "university" to "Uczelnia", "college" to "Szkoła wyższa",
        "hospital" to "Szpital", "clinic" to "Przychodnia", "doctors" to "Przychodnia", "pharmacy" to "Apteka",
        "fire_station" to "Straż pożarna", "police" to "Policja", "townhall" to "Urząd", "courthouse" to "Sąd",
        "post_office" to "Poczta", "bank" to "Bank", "restaurant" to "Restauracja", "fast_food" to "Bar",
        "cafe" to "Kawiarnia", "bar" to "Bar", "pub" to "Pub", "fuel" to "Stacja paliw", "supermarket" to "Supermarket",
        "convenience" to "Sklep", "mall" to "Galeria handlowa", "cinema" to "Kino", "theatre" to "Teatr",
        "library" to "Biblioteka", "stadium" to "Stadion", "sports_centre" to "Ośrodek sportowy",
        "swimming_pool" to "Basen", "water_park" to "Aquapark", "golf_course" to "Pole golfowe", "ice_rink" to "Lodowisko",
        "station" to "Stacja kolejowa", "halt" to "Przystanek kolejowy", "bus_station" to "Dworzec autobusowy",
        "cemetery" to "Cmentarz", "grave_yard" to "Cmentarz", "zoo" to "Zoo", "theme_park" to "Park rozrywki",
        "attraction" to "Atrakcja", "ferry_terminal" to "Przystań promowa", "marina" to "Marina",
        "park" to "Park", "garden" to "Ogród", "community_centre" to "Dom kultury", "prison" to "Więzienie",
        "aerialway_station" to "Stacja kolejki linowej", "archaeological_site" to "Stanowisko archeologiczne"
    )
    private val poiClass = mapOf(
        "lodging" to "Nocleg", "campsite" to "Kemping", "town_hall" to "Urząd", "railway" to "Stacja kolejowa",
        "castle" to "Zamek", "hospital" to "Szpital", "school" to "Szkoła", "stadium" to "Stadion",
        "cemetery" to "Cmentarz", "fuel" to "Stacja paliw", "attraction" to "Atrakcja", "harbor" to "Port",
        "office" to "Biuro / firma", "shop" to "Sklep", "grocery" to "Sklep spożywczy",
        "aerialway" to "Stacja kolejki linowej", "swimming" to "Basen", "golf" to "Pole golfowe",
        "art_gallery" to "Galeria", "college" to "Szkoła wyższa", "library" to "Biblioteka", "park" to "Park",
        "car" to "Obsługa samochodów"
    )
    /** Drobiazgi, których z daleka nie widać i nikt w nie nie celuje. */
    private val poiSkip = setOf(
        "atm", "bus_stop", "entrance", "subway_entrance", "tram_stop", "bicycle_parking", "bicycle_rental", "bollard",
        "gate", "lift_gate", "cycle_barrier", "stile", "toll_booth", "border_control", "waste_basket", "recycling",
        "post_box", "telephone", "toilets", "parking", "motorcycle_parking", "charging_station", "drinking_water",
        "information", "picnic_site", "hairdresser", "artwork", "parcel_locker", "vending_machine", "sally_port"
    )
    private val poiMajor = setOf(
        "alpine_hut", "wilderness_hut", "castle", "ruins", "museum", "viewpoint", "place_of_worship", "monastery",
        "hospital", "stadium", "station", "zoo", "theme_park", "attraction", "monument", "mall", "hotel", "townhall",
        "water_park", "school", "aerialway_station", "camp_site", "marina", "fire_station"
    )

    /** Etykieta i waga punktu POI; null = pomijamy. */
    fun poi(cls: String, sub: String, name: String): Pair<String, Double>? {
        if (sub in poiSkip || cls == "atm" || cls == "entrance" || cls == "bus") return null
        val key = if (cls == "aerialway") "aerialway_station" else sub
        val label = poiSub[key] ?: poiClass[cls]
        if (label == null && name.isEmpty()) return null
        return (label ?: "Obiekt") to (if (key in poiMajor) 4.0 else if (name.isNotEmpty()) 2.2 else 1.6)
    }

    /** Polska nazwa typu dla pary klucz=wartość z OSM (wyniki wyszukiwania). */
    fun osm(key: String, value: String): String = when (key) {
        "place" -> when (value) {
            "city", "town" -> "Miasto"; "village" -> "Wieś"; "hamlet", "isolated_dwelling", "farm" -> "Przysiółek"
            "suburb", "quarter", "neighbourhood" -> "Dzielnica / osiedle"; "house" -> "Adres"; else -> "Miejsce"
        }
        "highway" -> if (value == "bus_stop") "Przystanek" else "Ulica / droga"
        "natural" -> when (value) { "peak" -> "Szczyt"; "saddle" -> "Przełęcz"; "water" -> "Jezioro / staw"; else -> "Miejsce" }
        "waterway" -> waterway(value)
        "amenity", "tourism", "historic", "leisure", "railway" -> poiSub[value] ?: "Miejsce"
        "shop" -> poiSub[value] ?: "Sklep"
        "office", "craft" -> "Firma"
        "man_made" -> when (value) {
            "chimney" -> "Komin"; "water_tower" -> "Wieża ciśnień"; "mast" -> "Maszt"; "tower", "communications_tower" -> "Wieża"
            "works" -> "Zakład przemysłowy"; "bridge" -> "Most"; else -> "Obiekt"
        }
        "power" -> if (value == "plant") "Elektrownia" else "Obiekt energetyczny"
        "landuse" -> landuse(value).first ?: "Teren"
        "boundary" -> "Obszar"
        "building" -> "Budynek"
        else -> "Miejsce"
    }

    /** Czy POI danego typu nazywa cały obszar landuse (np. cmentarz, szkoła). */
    fun poiNamesArea(poiLabel: String, areaLabel: String): Boolean = poiLabel == areaLabel ||
            (areaLabel == "Uczelnia" && poiLabel == "Szkoła wyższa") ||
            (areaLabel == "Stadion" && poiLabel == "Ośrodek sportowy") ||
            (areaLabel == "Dworzec autobusowy" && poiLabel.startsWith("Dworzec")) ||
            (areaLabel == "Park" && poiLabel == "Ogród")

    fun peak(cls: String): String = when (cls) {
        "saddle" -> "Przełęcz"
        "ridge", "arete" -> "Grań"
        "cliff" -> "Ściana skalna"
        "volcano" -> "Wulkan"
        else -> "Szczyt"
    }
}
