package pl.terrahud.vision

import pl.terrahud.geo.Geo
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Pomniejszony obraz (orientacja ekranu) z kanałami Y, U, V. */
class FeatureImage(val w: Int, val h: Int, val y: FloatArray, val u: FloatArray, val v: FloatArray)

/**
 * Wykrywanie linii nieba (granicy niebo/teren) w obrazie z aparatu.
 *
 * Dla każdej kolumny liczona jest siła krawędzi poziomej (jasność + chrominancja),
 * a ciągła linia wybierana jest programowaniem dynamicznym z karą za skoki.
 * Poszukiwanie ograniczone jest do pasa wokół linii przewidzianej z modelu terenu,
 * co eliminuje większość fałszywych krawędzi (chmury, pierwszy plan).
 */
object SkylineDetector {
    private const val WIN = 3          // wiersze uśredniane nad/pod krawędzią
    private const val MAX_JUMP = 3     // maks. skok wiersza między kolumnami
    private const val JUMP_PENALTY = 2.5f

    fun edgeScore(img: FeatureImage, c: Int, r: Int): Float {
        val w = img.w
        var ya = 0f; var yb = 0f; var ua = 0f; var ub = 0f; var va = 0f; var vb = 0f
        var n = 0
        for (dc in -1..1) {
            val cc = (c + dc).coerceIn(0, w - 1)
            for (k in 1..WIN) {
                val ia = (r - k) * w + cc
                val ib = (r + k - 1) * w + cc
                ya += img.y[ia]; yb += img.y[ib]
                ua += img.u[ia]; ub += img.u[ib]
                va += img.v[ia]; vb += img.v[ib]
                n++
            }
        }
        val dY = (ya - yb) / n
        val dU = (ua - ub) / n
        val dV = (va - vb) / n
        // niebo jest zwykle jaśniejsze – mały bonus za taki kierunek krawędzi
        return abs(dY) + 1.5f * (abs(dU) + abs(dV)) + 0.3f * max(0f, dY)
    }

    /**
     * @param rowLo, rowHi zakres wierszy do przeszukania w każdej kolumnie (rowLo > rowHi = pomiń)
     * @return wiersz linii nieba w każdej kolumnie (NaN = brak pewnej krawędzi)
     */
    fun detect(img: FeatureImage, rowLo: IntArray, rowHi: IntArray, minEdge: Float = 10f): FloatArray {
        val w = img.w
        val h = img.h
        val score = Array(w) { FloatArray(h) }
        val active = BooleanArray(w)
        for (c in 0 until w) {
            val lo = max(WIN, rowLo[c])
            val hi = min(h - WIN, rowHi[c])
            if (lo > hi) continue
            active[c] = true
            for (r in lo..hi) score[c][r] = edgeScore(img, c, r)
        }
        // Programowanie dynamiczne (maksymalizacja sumy krawędzi z karą za skoki)
        val acc = Array(w) { FloatArray(h) }
        val from = Array(w) { IntArray(h) }
        for (r in 0 until h) acc[0][r] = score[0][r]
        for (c in 1 until w) {
            val prev = acc[c - 1]
            for (r in 0 until h) {
                var best = Float.NEGATIVE_INFINITY
                var arg = r
                val a = max(0, r - MAX_JUMP)
                val b = min(h - 1, r + MAX_JUMP)
                for (q in a..b) {
                    val v = prev[q] - JUMP_PENALTY * abs(q - r)
                    if (v > best) { best = v; arg = q }
                }
                acc[c][r] = best + score[c][r]
                from[c][r] = arg
            }
        }
        var r = 0
        var bestV = Float.NEGATIVE_INFINITY
        for (q in 0 until h) if (acc[w - 1][q] > bestV) { bestV = acc[w - 1][q]; r = q }
        val path = IntArray(w)
        for (c in w - 1 downTo 0) {
            path[c] = r
            r = from[c][r]
        }
        val out = FloatArray(w) { Float.NaN }
        for (c in 0 until w) {
            if (!active[c]) continue
            val s = score[c][path[c]]
            var colMax = 0f
            for (q in 0 until h) colMax = max(colMax, score[c][q])
            if (s >= minEdge && s >= 0.6f * colMax) {
                // krawędź leży na granicy wierszy r-1 | r (y = r); doprecyzowanie paraboliczne
                val rr = path[c]
                var off = 0f
                if (rr > 0 && rr < h - 1) {
                    val a = score[c][rr - 1]
                    val b = score[c][rr]
                    val cc = score[c][rr + 1]
                    val den = a - 2f * b + cc
                    if (den < 0f) off = (0.5f * (a - cc) / den).coerceIn(-0.5f, 0.5f)
                }
                out[c] = rr + off
            }
        }
        return out
    }
}

/** Wynik automatycznej kalibracji. */
data class CalibrationResult(
    val accepted: Boolean,
    val yaw: Double,
    val pitch: Double,
    val roll: Double,
    /** Odporny błąd dopasowania (przycięty RMS) [deg]. */
    val residualDeg: Double,
    /** Szacowana niepewność (1σ) wyznaczonego azymutu [deg]. */
    val yawSigma: Double,
    val points: Int,
    val yawObservable: Boolean,
    val message: String
)

/**
 * Dopasowanie wykrytej linii nieba do linii obliczonej z modelu terenu.
 * Szuka poprawek azymutu (δ), pochylenia (ε) i przechylenia (ρ), dla których
 * S(az_i + δ) ≈ el_i + ε − ρ·x_i, gdzie x_i to odległość kątowa od środka kadru.
 */
object AutoCalibrator {

    /**
     * @param points znormalizowane współrzędne bufora (nx, ny) punktów linii nieba
     * @param skyline elewacja linii horyzontu z modelu dla azymutu
     * @param toAzEl (nx, ny, yaw, pitch, roll) -> [az, el] przy zadanych korektach
     * @param yaw0, pitch0, roll0 bieżące korekty
     */
    fun solve(
        points: List<DoubleArray>,
        skyline: (Double) -> Double,
        toAzEl: (Double, Double, Double, Double, Double) -> DoubleArray,
        yaw0: Double, pitch0: Double, roll0: Double,
        searchYawDeg: Double = 12.0,
        minPoints: Int = 25
    ): CalibrationResult {
        if (points.size < minPoints) {
            return CalibrationResult(false, yaw0, pitch0, roll0, Double.NaN, Double.NaN, points.size, false,
                "Za mało punktów linii nieba (${points.size})")
        }
        var yaw = yaw0
        var pitch = pitch0
        var roll = roll0
        val n = points.size
        val az = DoubleArray(n)
        val el = DoubleArray(n)
        val x = DoubleArray(n)
        val r = DoubleArray(n)

        fun refresh() {
            val c = toAzEl(0.5, 0.5, yaw, pitch, roll)
            for (i in 0 until n) {
                val ae = toAzEl(points[i][0], points[i][1], yaw, pitch, roll)
                az[i] = ae[0]; el[i] = ae[1]
                x[i] = Geo.angleDiff(ae[0], c[0]) * Geo.DEG
            }
        }

        refresh()
        // obserwowalność azymutu: czy linia horyzontu ma wyraźną rzeźbę w kadrze
        var mean = 0.0
        for (i in 0 until n) mean += skyline(az[i])
        mean /= n
        var varS = 0.0
        for (i in 0 until n) { val d = skyline(az[i]) - mean; varS += d * d }
        val relief = sqrt(varS / n)
        var yawObservable = relief >= 0.25

        val passes = arrayOf(doubleArrayOf(searchYawDeg, 0.1), doubleArrayOf(1.0, 0.02), doubleArrayOf(0.25, 0.005))
        var finalCost = Double.NaN
        var yawSigma = Double.NaN
        for ((pi, pass) in passes.withIndex()) {
            val range = pass[0]
            val step = pass[1]
            var bestD = 0.0
            var bestCost = Double.MAX_VALUE
            val costs = ArrayList<Double>()
            if (yawObservable) {
                var sx0 = 0.0
                var sxx0 = 0.0
                for (i in 0 until n) { sx0 += x[i]; sxx0 += x[i] * x[i] }
                val steps = (2 * range / step + 1e-9).toInt() + 1
                for (k in 0 until steps) {
                    val d = -range + k * step
                    for (i in 0 until n) r[i] = skyline(az[i] + d) - el[i]
                    val cost = lineCost(r, x, n, sx0, sxx0)
                    costs.add(cost)
                    if (cost < bestCost) { bestCost = cost; bestD = d }
                }
                if (pi == 0) {
                    val medCost = median(costs.toDoubleArray())
                    if (bestCost > 0.6 * medCost) {
                        // brak wyraźnego minimum – azymut niejednoznaczny
                        yawObservable = false
                        bestD = 0.0
                    }
                }
                if (pi == 1 && yawObservable) {
                    // krzywizna minimum: cost² ≈ c0² + a(d−d0)²  =>  σ ≈ 3·c0/√(n·a)
                    // (współczynnik 3 – korelacja błędów sąsiednich kolumn)
                    var i0 = 0
                    for (i in costs.indices) if (costs[i] < costs[i0]) i0 = i
                    val lo = max(0, i0 - 15)
                    val hi = min(costs.size - 1, i0 + 15)
                    var sxy = 0.0
                    var sxx = 0.0
                    for (i in lo..hi) {
                        val dd = (i - i0) * step
                        val xx = dd * dd
                        val yy = costs[i] * costs[i] - costs[i0] * costs[i0]
                        sxy += xx * yy; sxx += xx * xx
                    }
                    val a = if (sxx > 1e-12) sxy / sxx else 0.0
                    yawSigma = if (a > 1e-9) 3.0 * costs[i0] / sqrt(n * a) else Double.POSITIVE_INFINITY
                    if (yawSigma > 0.5) {
                        yawObservable = false
                        bestD = 0.0
                    }
                }
            }
            for (i in 0 until n) r[i] = skyline(az[i] + bestD) - el[i]
            // odporna regresja liniowa r = e - ρ x
            val e0 = median(r)
            val mad = medianAbsDev(r, e0)
            val thr = max(3.0 * 1.4826 * mad, 0.05)
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0; var m = 0
            for (i in 0 until n) {
                if (abs(r[i] - e0) > thr) continue
                sx += x[i]; sy += r[i]; sxx += x[i] * x[i]; sxy += x[i] * r[i]; m++
            }
            var eps = e0
            var slope = 0.0
            val den = m * sxx - sx * sx
            if (m >= minPoints / 2 && abs(den) > 1e-9) {
                slope = (m * sxy - sx * sy) / den
                eps = (sy - slope * sx) / m
            }
            yaw += bestD
            pitch += eps
            // przechylenie tylko gdy kadr jest wystarczająco szeroki
            if (abs(slope) < 10.0) roll += -slope
            refresh()
            for (i in 0 until n) r[i] = skyline(az[i]) - el[i]
            val med = median(r)
            for (i in 0 until n) r[i] -= med
            finalCost = trimmedRms(r, 0.8)
        }

        val accepted = finalCost < 0.3
        val msg = when {
            !accepted -> String.format(java.util.Locale.US, "Słabe dopasowanie (błąd %.2f°) – spróbuj ponownie", finalCost)
            !yawObservable -> "Płaski horyzont: skorygowano tylko pochylenie i przechylenie"
            else -> String.format(java.util.Locale.US, "Dopasowano horyzont: błąd %.2f°", finalCost)
        }
        return CalibrationResult(accepted, yaw, pitch, roll, finalCost, yawSigma, n, yawObservable, msg)
    }

    /** Koszt dopasowania po odjęciu prostej (pochylenie + przechylenie): przycięty RMS. */
    private fun lineCost(r: DoubleArray, x: DoubleArray, n: Int, sx: Double, sxx: Double): Double {
        var sy = 0.0
        var sxy = 0.0
        for (i in 0 until n) { sy += r[i]; sxy += x[i] * r[i] }
        val den = n * sxx - sx * sx
        val sl = if (abs(den) > 1e-12) (n * sxy - sx * sy) / den else 0.0
        val e = (sy - sl * sx) / n
        val res = DoubleArray(n) { r[it] - e - sl * x[it] }
        val med = median(res)
        for (i in 0 until n) res[i] -= med
        return trimmedRms(res, 0.8)
    }

    /** RMS z najmniejszych keep·100% wartości bezwzględnych (odporny na odstające punkty). */
    fun trimmedRms(a: DoubleArray, keep: Double): Double {
        val s = DoubleArray(a.size) { abs(a[it]) }
        s.sort()
        val k = max(1, (s.size * keep).toInt())
        var acc = 0.0
        for (i in 0 until k) acc += s[i] * s[i]
        return sqrt(acc / k)
    }

    fun median(a: DoubleArray): Double {
        if (a.isEmpty()) return Double.NaN
        val s = a.copyOf()
        s.sort()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else 0.5 * (s[m - 1] + s[m])
    }

    fun medianAbsDev(a: DoubleArray, center: Double): Double {
        val d = DoubleArray(a.size) { abs(a[it] - center) }
        return median(d)
    }
}
