# TerraHUD – identyfikacja obiektów na horyzoncie i poniżej, w widoku z aparatu (HUD)

**Nowe w 1.2:** lupka **szukaj** – wpisz np. „Orlen w Ostrołęce”, dopisz ulicę, wybierz obiekt, a podgląd
pokaże, gdzie jest (pkt 3c). Nazwy najbliższych miejscowości widać teraz zawsze, także tych za horyzontem.

**Nowe w 1.1:** celuj też *poniżej* horyzontu – w dolinę, wieś, jezioro, las, drogę, pojedynczy
budynek. Aplikacja sprawdza na mapie OpenStreetMap, co leży w miejscu, w które pada celownik.
Gdy odległość jest niepewna, przycisk **TRIANG** wyznacza punkt z dwóch lub więcej stanowisk (pkt 3b).

Aplikacja identyfikuje to, co wskażesz celownikiem. Na horyzoncie:
**obiekty architektoniczne** (kościoły, dzwonnice, wieże widokowe i telekomunikacyjne,
maszty, kominy, wieże ciśnień, turbiny wiatrowe, mosty z nazwą rzeki, zamki, pałace,
klasztory, latarnie, silosy…), **szczyty** i **teren**. Gdy obiektu nie da się
rozpoznać, podaje najbardziej prawdopodobne współrzędne i **miejscowości leżące na linii
celowania** (np. „Szelków 3,6 km · Orłowo 6,3 km · Sypniewo 11,2 km”).

Na obraz z aparatu nakładany jest wojskowy HUD:
taśmę kursu, drabinkę pochylenia, celownik, **linię terenu wyliczoną z modelu wysokości**,
znaczniki szczytów z nazwami, wysokością i odległością, ramkę namierzonego celu,
**dalmierz** (odległość, wysokość i współrzędne MGRS punktu w osi celownika)
oraz panel danych celu z szacowaną **pewnością identyfikacji**.

## 1. Wymagania

* Android Studio (Ladybug lub nowsze), JDK 17 (jest w Android Studio).
* Telefon z Androidem 8.0+ (API 26), z żyroskopem, magnetometrem, GPS i aparatem.
* Internet przy pierwszym uruchomieniu w danym rejonie (kafle terenu i szczyty
  zapisują się w pamięci telefonu, później działa offline).
* Klucz Google Maps SDK for Android – **tylko** do ekranu „MAPA”. HUD działa bez niego.

## 2. Uruchomienie

1. Rozpakuj ZIP i otwórz folder `terrahud` w Android Studio (*File → Open*).
2. (Opcjonalnie, dla mapy) utwórz w katalogu głównym plik `local.properties` lub dopisz do
   istniejącego:
   ```
   MAPS_API_KEY=AIza...twój_klucz...
   ```
   Klucz tworzysz w Google Cloud Console: *APIs & Services → Credentials → Create API key*,
   a następnie włączasz **Maps SDK for Android**. Warto ograniczyć klucz do pakietu
   `pl.terrahud` i odcisku SHA-1 swojego certyfikatu.
3. Podłącz telefon (tryb debugowania USB) i kliknij **Run ▶**.
   Albo z terminala: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.
4. Testy obliczeń (bez telefonu): `./gradlew test`.

> Zmiany sprawdzane są kompilatorem Kotlin z atrapami bibliotek Androida; pełną budowę robi GitHub
> Actions po wgraniu na GitHub. Jeśli Android
> Studio zaproponuje aktualizację wtyczki Gradle/AGP, możesz ją przyjąć.

## 3. Jak używać – procedura dla najwyższej dokładności

1. **Uruchom na otwartym terenie** i poczekaj, aż GPS pokaże dokładność ±5–15 m.
   Aplikacja pobierze teren (≈ 60 kafli, kilka MB) i szczyty z OpenStreetMap, potem
   policzy linię horyzontu – postęp widać na dole ekranu.
2. **Kalibracja** – bez niej kompas telefonu myli się zwykle o 3–10°. Do wyboru:
   * **AUTO KAL** – wyceluj w góry z wyraźną linią grzbietów i trzymaj telefon nieruchomo
     1–3 s. Aplikacja wykrywa w obrazie granicę niebo/teren i dopasowuje ją do linii z modelu
     terenu (azymut, pochylenie, przechylenie). Wynik: dopasowanie i σ kursu, typowo 0,1–0,3°.
   * **ZERUJ** (na znany szczyt) – stuknij szczyt, który na pewno rozpoznajesz, nałóż
     krzyż celownika dokładnie na jego wierzchołek i naciśnij **ZERUJ**.
   * **KAL RĘCZ** – przeciągaj palcem, aż zielona linia terenu pokryje się z górami;
     ponowne naciśnięcie kończy kalibrację.
3. Po kalibracji aplikacja (domyślnie) przełącza się w tryb **GYRO**: kurs liczony jest
   z żyroskopu, stabilnie i bez zakłóceń magnetycznych. Żyroskop powoli dryfuje
   (zwykle < 1°/min), więc **co kilka minut powtórz AUTO KAL albo ZERUJ**. Rosnąca σ
   w pasku stanu pokazuje, kiedy to zrobić.
4. **Identyfikacja**: stuknij obiekt na ekranie albo nakieruj krzyż i naciśnij **CEL**.
   Panel pokaże nazwę, wysokość, odległość (dla terenu z przedziałem niepewności),
   azymut, elewację, ΔH, MGRS, współrzędne, widoczność i **pewność**.
   Przytrzymanie palca zwalnia cel. Szczypanie = zoom aparatu (FOV liczony na bieżąco).
5. **MAPA** – mapa Google z pozycją, klinem pola widzenia, szczytami (zielone: widoczne,
   żółte: graniczne, fioletowe: zasłonięte) i linią do celu. Przytrzymanie palca na mapie
   ustawia ręcznie pozycję obserwatora (np. gdy GPS jest słaby, a znasz miejsce).

## 3a. Identyfikacja obiektów architektonicznych (np. dolina Narwi, Mazowsze)

1. W płaskim terenie AUTO KAL nie ma grzbietów do dopasowania. Kalibruj więc:
   * **SŁOŃCE**: nałóż krzyż na środek tarczy słonecznej (symbol ☉ w HUD pokazuje, gdzie
     szukać) i naciśnij **SŁOŃCE**. Słońce musi być ≥ 8° nad horyzontem. Dokładność ~0,1–0,2°.
     Nie patrz na Słońce bezpośrednio, tylko na ekran.
   * albo **ZERUJ** na znany, smukły obiekt: wieżę, komin, maszt, dzwonnicę. Szeroki korpus
     kościoła daje mniej dokładne zerowanie (aplikacja to uwzględnia w σ).
2. Nakieruj krzyż na obiekt i naciśnij **CEL** (albo stuknij obiekt na ekranie).
3. Panel pokaże: nazwę, typ, miejscowość, wysokość konstrukcji (z OSM lub szacowaną),
   odległość, współrzędne/MGRS, widoczność, **pewność** i **alternatywy** z prawdopodobieństwem.
   Poniżej znajdziesz miejscowości na linii celowania („*” oznacza najbardziej prawdopodobną).
4. **MAPA** pokazuje korytarz celowania (kierunek ±2σ), cel na czerwono, alternatywy
   na różowo, miejscowości w korytarzu na żółto/pomarańczowo i widoczne obiekty na turkusowo.

**Jak liczona jest identyfikacja.** Każdy obiekt to obszar kątowy: szerokość bryły (dla mostu
cała długość przęsła) × wysokość od widocznej podstawy do wierzchołka. Odchylenie celownika
od tego obszaru ocenia rozkład normalny z osobną niepewnością w poziomie (kurs, GPS, wskazanie)
i w pionie (pochylenie, niepewność wysokości obiektu). Wynik mnożą:
* widoczność: linia wzroku nad terenem **i zasłanianie przez bliższe bryły**;
* zgodność z dalmierzem: jeśli promień trafia w teren przed obiektem, obiekt nie jest widoczny;
* „bliższa bryła w punkcie celowania”: dalsze obiekty za nią są mało prawdopodobne;
* typ obiektu i jego rozmiar kątowy.

Pewność jest **uczciwa**. Bez kalibracji dwa obiekty w tym samym kierunku dostaną np. 37% i 35%,
a po kalibracji 80–95%.

**Najbardziej prawdopodobne współrzędne:** obiekt (gdy pewność ≥ 50%), punkt trafienia w teren
(gdy przedział odległości jest wąski), najbardziej prawdopodobny kandydat albo sam kierunek.

## 3b. Cele poniżej horyzontu i triangulacja

**Pod krzyżem na żywo** widać, co tam jest i jak daleko, np. „Jezioro Żywieckie · 3,2 km–3,9 km”.
**CEL** (albo stuknięcie w ekran) daje pełny panel: nazwę, typ, pewność, położenie względem
miejscowości („1,2 km na płd. od: …”), pokrycie terenu, zbocze którego szczytu, park lub rezerwat
i inne możliwości. Po chwili aplikacja dociąga dokładną mapę wskazanego miejsca i poprawia wynik
(budynki, POI). Dotknięcie panelu otwiera punkt w Google Maps.

**Jak to działa.** Zamiast jednego promienia liczony jest wachlarz ~1900 możliwych kierunków, ważony
błędami kursu, pochylenia, GPS i wysokości. Każdy przecina model terenu z naniesionym lasem
i budynkami. Trafione miejsca są sumowane na mapie. Jeśli jeden obiekt wyraźnie wygrywa, dostajesz jego
nazwę; jeśli nie – ogólniejszą, ale prawdziwą odpowiedź (zabudowa wsi, las, okolica miejscowości).

**Kalibracja decyduje o szczegółowości.** Symulacja na 12 typach celów (2–6 km, obserwator
370 m nad doliną, sztuczny teren):

| Błąd kursu / pochylenia | Właściwa nazwa jako pierwsza |
|---|---|
| 0,3° / 0,3° (po AUTO KAL, SŁOŃCE, ZERUJ) | 91% |
| 1° / 0,5° | 62% |
| 4° / 1° (sam kompas) | 29% – zwykle ogólna okolica |

**TRIANG – triangulacja.** Potrzebna głównie na równinach, gdzie celownik przechodzi tuż nad ziemią
i odległości nie da się odczytać z jednego miejsca.
1. Nałóż krzyż na cel, naciśnij **TRIANG**.
2. Odejdź w bok (prostopadle do kierunku patrzenia). HUD pokazuje, ile już przeszedłeś i ile warto.
3. Nałóż krzyż na **ten sam punkt**, naciśnij **TRIANG**. Kolejne namiary zwiększają dokładność.
   Przytrzymanie przycisku zaczyna od nowa.

Mapa pokazuje namiary i elipsę błędu 95%. Symulacja na równinie, cel 3 km, GPS ±4 m, kurs ±0,3°:

| Odejście w bok | Błąd położenia (mediana / 90%) |
|---|---|
| 150 m | 313 / 745 m |
| 300 m | 141 / 372 m |
| 750 m | 70 / 167 m |

## 3c. Szukanie i nazwy miejscowości

**Lupka** (prawy górny róg) otwiera wyszukiwarkę. Kolejne słowa zawężają listę: „Orlen” → „Orlen w Ostrołęce” →
„Orlen w Ostrołęce al. WP”. Rozumie odmianę („w Ostrołęce”), brak polskich liter, literówki, skróty (al., ul., WP, JP2)
i rodzaje obiektów („stacja paliw”, „apteka”, „komin”). Po wyborze na podglądzie pojawia się pomarańczowy znacznik:

* w kadrze – kółko w miejscu obiektu (z kropką, gdy powinno go być widać) i dymek z adresem i odległością,
* poza kadrem – strzałka i kąt, np. „62° W PRAWO”,
* zawsze z informacją, co zasłania: zabudowa, las albo horyzont. Zasłonięty terenem obiekt jest zaznaczony na linii horyzontu.

Dotknięcie dymka otwiera Google Maps. Znacznik usuwa się w wyszukiwarce albo długim przytrzymaniem podglądu.
Widoczny obiekt z wyszukiwarki nadaje się też do **ZERUJ** (nałóż na niego krzyż) – przydatne tam, gdzie nie ma szczytów.

Wyniki z pobranej mapy działają offline; w sieci pyta Photon (podpowiedzi) i Overpass (komplet w okolicy). Bazą jest
OpenStreetMap: adres może różnić się od potocznego, a brakującą ulicę aplikacja uzupełnia nazwą najbliższej.

**Miejscowości:** pełna kropka = powinna być widoczna, pusta i przygaszony napis = za horyzontem. Liczbę podpisów
i ukrywanie niewidocznych ustawia się w ustawieniach.

## 4. Skąd bierze się dokładność

| Element | Rozwiązanie |
|---|---|
| Orientacja | Fuzja czujników (`ROTATION_VECTOR`), adaptacyjne wygładzanie kwaternionu, tryb żyroskopowy po kalibracji |
| Północ geograficzna | Deklinacja magnetyczna z modelu WMM (`GeomagneticField`) |
| Korekta błędu kompasu | Dopasowanie linii nieba z kamery do linii z DEM (odporne dopasowanie z przechyleniem), zerowanie na szczyt |
| Pole widzenia | Z fizycznych parametrów matrycy i obiektywu (Camera2) + kadrowanie strumienia i podglądu + zoom |
| Geometria | Elipsoida WGS84 (ECEF/ENU), krzywizna Ziemi, refrakcja atmosferyczna (k = 0,13) |
| Widoczność | Test linii wzroku po profilu terenu (DEM 2-rozdzielczościowy: ~25–38 m blisko, ~100–150 m daleko) |
| Wysokość obserwatora | DEM + wysokość aparatu (GPS daje błędy 10–30 m w pionie) |
| Pozycja | Uśrednianie fixów GPS ważone dokładnością, gdy stoisz |
| Identyfikacja | Model probabilistyczny: separacja kątowa / σ (orientacja + GPS + wskazanie), widoczność, zgodność z dalmierzem → pewność % |

**Czego się spodziewać w praktyce:**
* bez kalibracji: błąd kursu 3–10° → identyfikacja pewna tylko dla wyraźnie odosobnionych szczytów;
* po AUTO KAL / ZERUJ: 0,2–0,5° → rozróżnienie sąsiednich wierzchołków na odległościach
  kilkunastu–kilkudziesięciu km;
* dalmierz: dokładny dla zboczy nachylonych w stronę obserwatora; na płaskim terenie
  i pod bardzo małym kątem przedział odległości jest szeroki i aplikacja go pokazuje.

## 5. Ograniczenia

* Dane terenu (SRTM/EU-DEM) wygładzają ostre granie i nie zawierają lasów ani budynków.
  Drzewa na pierwszym planie mogą zasłaniać to, co model uznaje za widoczne.
* Autokalibracja potrzebuje kontrastu niebo/teren: nie działa w gęstej mgle, w nocy ani
  przy niebie zlewającym się ze śniegiem. Przy płaskim horyzoncie koryguje tylko pion.
* Tag `ele` w OSM bywa nieobecny lub błędny. Wtedy używana jest wysokość z DEM.
* Ekran zablokowany w poziomie (aparat po lewej stronie).
* Obiekt musi być w OpenStreetMap. Brak tagu `height` oznacza wysokość szacowaną z typu,
  co obniża pewność w pionie, ale nie wpływa na kierunek. Lasy i zwykła zabudowa nie są w modelu,
  więc obiekt „widoczny” wg modelu może być w rzeczywistości zasłonięty drzewami.
* Wyjątek: cele poniżej horyzontu korzystają z mapy z lasem (przyjęte 16 m) i budynkami.
* Aplikacja nie rozpoznaje obrazu z kamery: mówi, co jest na mapie w danym kierunku. Nowy lub
  nienaniesiony w OSM obiekt dostanie opis miejsca, a nie nazwę.
* Stojąc na wieży lub balkonie, ustaw w ustawieniach wysokość aparatu nad gruntem – bez tego cele
  poniżej horyzontu wypadną zbyt blisko.
* Pierwsze pobranie obiektów i miejscowości (Overpass) dla 25 km trwa kilka–kilkanaście sekund.

## 6. Weryfikacja (wykonana przy tworzeniu)

Algorytmy przeniesiono 1:1 do Pythona i sprawdzono z niezależnymi bibliotekami:
* azymut i odległość vs geodezyjne WGS84 (pyproj), 300 losowych par 5–150 km: błąd azymutu
  < 0,0001°, elewacji < 0,0021°;
* MGRS vs biblioteka `mgrs` (NGA GeoTrans): 1007/1007 zgodnych (także strefy Norwegii i Svalbardu);
* indeksy kafli vs `mercantile`: 500/500;
* linia wzroku vs niezależny test prostej w ECEF: zgodna klasyfikacja wszystkich szczytów;
* autokalibracja na syntetycznych obrazach (szum, chmury, ciemny pierwszy plan), 14 losowych
  scen z błędem startowym do 9°: mediana błędu kursu po kalibracji **0,075°**, maks. 0,22°,
  100% wyników w granicy 2σ raportowanej niepewności.

* pozycja Słońca vs astropy: azymut < 0,011°, elewacja z refrakcją < 0,009° (Słońce ≥ 10°);
* identyfikacja w płaskim terenie (scena typu dolina Narwi): kościół 79%, wieża ciśnień 95%,
  turbina 78%, „Most na rzece Narew” 93%, kaplica schowana za kościołem uznana za zasłoniętą,
  pusty horyzont bez fałszywego obiektu.

* dekoder kafli mapy vs niezależny koder `mapbox-vector-tile` (Python), także 300 uszkodzonych kafli;
* elipsa błędu triangulacji: w 2000 prób punkt leżał w elipsie 95% w 95 ± 2% przypadków.

Testy jednostkowe JVM: `GeometryTest.kt`, `StructuresTest.kt`, `GroundTest.kt`, `SearchTest.kt` (`app/src/test/...`).

## 7. Struktura kodu

```
geo/      Geo.kt (WGS84, ECEF/ENU, refrakcja), Mgrs.kt (UTM/MGRS)
terrain/  Terrain.kt (kafle Terrarium), TerrainScene.kt (horyzont, widoczność, dalmierz),
          Structures.kt (typy obiektów, klasyfikacja tagów OSM), Identifier.kt (identyfikacja wielohipotezowa)
          AimFan.kt (wachlarz celowania), GroundIdentifier.kt (co leży pod celownikiem),
          Locator.kt (kierunek i widoczność znanego punktu, wybór miejscowości),
          TargetResolver.kt (szczyt/wieża czy miejsce na ziemi), Triangulation.kt
search/   Search.kt (odmiana, skróty, zawężanie, zapytania Overpass)
map/      Mvt.kt (dekoder kafli), MapTile.kt (siatka „co tu leży”), MapLabels.kt (polskie nazwy typów)
geo/Sun.kt  pozycja Słońca (NOAA) + refrakcja
camera/   CameraMath.kt (orientacja, model kamery otworkowej, FOV z Camera2)
sensors/  OrientationProvider.kt (fuzja czujników, tryb MAG/GYRO)
vision/   SkylineCalibration.kt (detekcja linii nieba DP + dopasowanie), FrameGrabber.kt (CameraX)
data/     Repositories.kt (pobieranie kafli i szczytów OSM, cache), MapRepository.kt (kafle mapy, nazwy miejsc), SearchRepository.kt
app/      SceneEngine.kt (budowa sceny w tle), AppState.kt
ui/       MainActivity (HUD + aparat), HudView (rysowanie), MapActivity (Google Maps), SettingsActivity
```

## 8. Źródła danych i licencje

* Szczyty, obiekty, mosty, rzeki, miejscowości: © współtwórcy OpenStreetMap, licencja ODbL (Overpass API).
* Mapa pod celownikiem: OpenFreeMap © OpenMapTiles, dane © współtwórcy OpenStreetMap (bez klucza).
* Wyszukiwanie: Photon (komoot) i Overpass API, dane © współtwórcy OpenStreetMap.
* Teren: Terrain Tiles (Mapzen, AWS Open Data). Źródła: SRTM, EU-DEM, ETOPO1 i inne;
  wymagana atrybucja.
* Mapa: Google Maps SDK for Android (warunki Google Maps Platform).
