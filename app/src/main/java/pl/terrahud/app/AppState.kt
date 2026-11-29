package pl.terrahud.app

import pl.terrahud.terrain.Visibility

/** Opis namierzonego celu. */
data class TargetInfo(
    val name: String,
    val isPeak: Boolean,
    val peakId: Long,
    val lat: Double,
    val lon: Double,
    val height: Double,
    val distance: Double,
    val azimuth: Double,
    val elevation: Double,
    val confidence: Double,
    val rangeMin: Double,
    val rangeMax: Double,
    val margin: Double,
    val visibility: Visibility?,
    val separation: Double,
    val runnerUp: String?,
    val mgrs: String,
    /** Różnica wysokości cel – obserwator [m]. */
    val deltaH: Double
)

/** Stan współdzielony pomiędzy ekranami (HUD <-> mapa). */
object AppState {
    @Volatile var scene: SceneData? = null
    @Volatile var observerLat: Double = Double.NaN
    @Volatile var observerLon: Double = Double.NaN
    @Volatile var gpsAccuracy: Double = Double.NaN
    @Volatile var heading: Double = Double.NaN
    @Volatile var hfov: Double = 60.0
    @Volatile var target: TargetInfo? = null

    /** Ręcznie ustawiona pozycja obserwatora (z mapy) – [lat, lon] lub null = GPS. */
    @Volatile var manualLocation: DoubleArray? = null
    @Volatile var manualLocationVersion: Int = 0
}
