# TerraHUD – identyfikacja szczytów w widoku z aparatu (HUD)

Aplikacja na Androida, która nakłada na obraz z aparatu wojskowy HUD:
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

> Projekt nie był kompilowany w środowisku, w którym powstał (brak dostępu do repozytoriów
> Google/Maven). Matematyka została zweryfikowana niezależnie (patrz pkt 6). Jeśli Android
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

Test jednostkowy JVM z tymi wartościami referencyjnymi: `app/src/test/.../GeometryTest.kt`.

## 7. Struktura kodu

```
geo/      Geo.kt (WGS84, ECEF/ENU, refrakcja), Mgrs.kt (UTM/MGRS)
terrain/  Terrain.kt (kafle Terrarium, interpolacja), TerrainScene.kt (horyzont, widoczność, dalmierz, identyfikacja)
camera/   CameraMath.kt (orientacja, model kamery otworkowej, FOV z Camera2)
sensors/  OrientationProvider.kt (fuzja czujników, tryb MAG/GYRO)
vision/   SkylineCalibration.kt (detekcja linii nieba DP + dopasowanie), FrameGrabber.kt (CameraX)
data/     Repositories.kt (pobieranie kafli i szczytów OSM, cache)
app/      SceneEngine.kt (budowa sceny w tle), AppState.kt
ui/       MainActivity (HUD + aparat), HudView (rysowanie), MapActivity (Google Maps), SettingsActivity
```

## 8. Źródła danych i licencje

* Szczyty: © współtwórcy OpenStreetMap, licencja ODbL (Overpass API).
* Teren: Terrain Tiles (Mapzen, AWS Open Data). Źródła: SRTM, EU-DEM, ETOPO1 i inne;
  wymagana atrybucja.
* Mapa: Google Maps SDK for Android (warunki Google Maps Platform).
