package pl.terrahud.camera

import pl.terrahud.geo.Geo
import pl.terrahud.geo.Vec3
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * Orientacja aparatu w układzie ENU (x=wschód, y=północ, z=góra, północ geograficzna):
 * fwd – oś optyczna, right – prawa krawędź ekranu, up – górna krawędź ekranu.
 */
data class Pose(val fwd: Vec3, val right: Vec3, val up: Vec3) {
    val heading: Double get() = Geo.normDeg(atan2(fwd.x, fwd.y) * Geo.RAD)
    val pitch: Double get() = asin(fwd.z.coerceIn(-1.0, 1.0)) * Geo.RAD
    /** Przechylenie: dodatnie = obrót zgodnie z ruchem wskazówek zegara (prawa strona w dół). */
    val roll: Double get() = atan2(-right.z, up.z) * Geo.RAD
}

object PoseMath {
    // Surface.ROTATION_* (bez zależności od Androida)
    const val ROT_0 = 0
    const val ROT_90 = 1
    const val ROT_180 = 2
    const val ROT_270 = 3

    private fun mul(r: FloatArray, x: Double, y: Double, z: Double) = Vec3(
        r[0] * x + r[1] * y + r[2] * z,
        r[3] * x + r[4] * y + r[5] * z,
        r[6] * x + r[7] * y + r[8] * z
    )

    /**
     * @param r macierz 3x3 (wierszami) urządzenie -> świat, jak z
     *          SensorManager.getRotationMatrixFromVector
     * @param displayRotation obrót ekranu (Surface.ROTATION_*)
     * @param worldYawDeg obrót świata wokół pionu (deklinacja magnetyczna / wyrównanie żyroskopu)
     */
    fun fromRotationMatrix(r: FloatArray, displayRotation: Int, worldYawDeg: Double): Pose {
        val fwd = mul(r, 0.0, 0.0, -1.0)
        val (right, up) = when (displayRotation) {
            ROT_90 -> mul(r, 0.0, -1.0, 0.0) to mul(r, 1.0, 0.0, 0.0)
            ROT_180 -> mul(r, -1.0, 0.0, 0.0) to mul(r, 0.0, -1.0, 0.0)
            ROT_270 -> mul(r, 0.0, 1.0, 0.0) to mul(r, -1.0, 0.0, 0.0)
            else -> mul(r, 1.0, 0.0, 0.0) to mul(r, 0.0, 1.0, 0.0)
        }
        return yaw(Pose(fwd, right, up), worldYawDeg)
    }

    /** Obrót wektora wokół osi pionowej: azymut rośnie o deg. */
    fun yawVec(v: Vec3, deg: Double): Vec3 {
        val c = cos(deg * Geo.DEG)
        val s = sin(deg * Geo.DEG)
        return Vec3(v.x * c + v.y * s, v.y * c - v.x * s, v.z)
    }

    fun yaw(p: Pose, deg: Double): Pose =
        if (deg == 0.0) p else Pose(yawVec(p.fwd, deg), yawVec(p.right, deg), yawVec(p.up, deg))

    /** Pochylenie wokół osi "right": dodatnie podnosi oś optyczną. */
    fun pitch(p: Pose, deg: Double): Pose {
        if (deg == 0.0) return p
        val c = cos(deg * Geo.DEG)
        val s = sin(deg * Geo.DEG)
        return Pose(p.fwd * c + p.up * s, p.right, p.up * c - p.fwd * s)
    }

    /** Przechylenie wokół osi optycznej: dodatnie = zgodnie z ruchem wskazówek zegara. */
    fun roll(p: Pose, deg: Double): Pose {
        if (deg == 0.0) return p
        val c = cos(deg * Geo.DEG)
        val s = sin(deg * Geo.DEG)
        return Pose(p.fwd, p.right * c - p.up * s, p.up * c + p.right * s)
    }

    /** Korekta kalibracyjna: najpierw azymut (świat), potem pochylenie i przechylenie (aparat). */
    fun applyOffsets(p: Pose, yawDeg: Double, pitchDeg: Double, rollDeg: Double): Pose =
        roll(pitch(yaw(p, yawDeg), pitchDeg), rollDeg)
}

/**
 * Model kamery otworkowej w pikselach widoku (po skalowaniu FILL_CENTER podglądu).
 * fx – ogniskowa w pikselach widoku, (cx, cy) – punkt główny.
 */
class CameraModel(
    val viewW: Int,
    val viewH: Int,
    val f: Double,
    val cx: Double = viewW / 2.0,
    val cy: Double = viewH / 2.0,
    /** Rozmiar bufora podglądu (orientacja ekranu) i skala bufor->widok. */
    val bufW: Double = viewW.toDouble(),
    val bufH: Double = viewH.toDouble(),
    val bufScale: Double = 1.0
) {
    val hfovDeg: Double get() = 2 * atan(viewW / (2 * f)) * Geo.RAD
    val vfovDeg: Double get() = 2 * atan(viewH / (2 * f)) * Geo.RAD
    val diagFovDeg: Double get() = 2 * atan(hypot(viewW.toDouble(), viewH.toDouble()) / (2 * f)) * Geo.RAD

    /** Piksele na stopień w centrum kadru. */
    val pxPerDeg: Double get() = f * tan(Geo.DEG)

    /** Rzut kierunku ENU na ekran. out=[x,y]; false gdy za aparatem. */
    fun project(p: Pose, d: Vec3, out: DoubleArray): Boolean {
        val zc = d.dot(p.fwd)
        if (zc <= 1e-3) return false
        out[0] = cx + f * d.dot(p.right) / zc
        out[1] = cy - f * d.dot(p.up) / zc
        return true
    }

    fun projectAzEl(p: Pose, az: Double, el: Double, out: DoubleArray): Boolean =
        project(p, Geo.dirFromAzEl(az, el), out)

    /** Kierunek ENU dla piksela widoku. */
    fun unproject(p: Pose, sx: Double, sy: Double): Vec3 =
        (p.fwd + p.right * ((sx - cx) / f) - p.up * ((sy - cy) / f)).normalized()

    /** Znormalizowane współrzędne bufora (0..1) -> piksele widoku. */
    fun bufferNormToView(nx: Double, ny: Double, out: DoubleArray) {
        out[0] = (nx * bufW - bufW / 2.0) * bufScale + viewW / 2.0
        out[1] = (ny * bufH - bufH / 2.0) * bufScale + viewH / 2.0
    }

    /** Piksele widoku -> znormalizowane współrzędne bufora (0..1). */
    fun viewToBufferNorm(vx: Double, vy: Double, out: DoubleArray) {
        out[0] = ((vx - viewW / 2.0) / bufScale + bufW / 2.0) / bufW
        out[1] = ((vy - viewH / 2.0) / bufScale + bufH / 2.0) / bufH
    }

    companion object {
        /**
         * Budowa modelu z parametrów fizycznych aparatu.
         *
         * @param focalMm ogniskowa [mm]
         * @param sensorWmm, sensorHmm fizyczny rozmiar matrycy [mm] (orientacja matrycy)
         * @param pixW, pixH rozmiar tablicy pikseli matrycy (orientacja matrycy)
         * @param activeW, activeH aktywny obszar matrycy (orientacja matrycy)
         * @param streamW, streamH rozdzielczość strumienia podglądu (orientacja matrycy)
         * @param rotated true gdy strumień jest obrócony o 90/270° względem ekranu
         * @param zoom współczynnik zoomu
         * @param fovCorrection mnożnik korekcji ogniskowej (np. 1.02)
         */
        fun fromPhysical(
            viewW: Int, viewH: Int,
            focalMm: Double, sensorWmm: Double, sensorHmm: Double,
            pixW: Int, pixH: Int, activeW: Int, activeH: Int,
            streamW: Int, streamH: Int, rotated: Boolean,
            zoom: Double, fovCorrection: Double
        ): CameraModel {
            // ogniskowa w pikselach aktywnej tablicy (piksele kwadratowe)
            val pitchMm = sensorWmm / pixW
            val fActive = focalMm / pitchMm
            // strumień = największy centralny wycinek aktywnej tablicy o proporcjach strumienia
            val streamAspect = streamW.toDouble() / streamH
            val activeAspect = activeW.toDouble() / activeH
            val cropW = if (streamAspect >= activeAspect) activeW.toDouble() else activeH * streamAspect
            val fStream = fActive * streamW / cropW
            val bw = if (rotated) streamH.toDouble() else streamW.toDouble()
            val bh = if (rotated) streamW.toDouble() else streamH.toDouble()
            // PreviewView FILL_CENTER
            val scale = max(viewW / bw, viewH / bh)
            val fView = fStream * scale * zoom * fovCorrection
            return CameraModel(viewW, viewH, fView, bufW = bw, bufH = bh, bufScale = scale)
        }

        /** Model zastępczy z założonym poziomym polem widzenia bufora. */
        fun fromHfov(viewW: Int, viewH: Int, bufHfovDeg: Double, bufAspect: Double, zoom: Double, fovCorrection: Double): CameraModel {
            val bw = 1000.0
            val bh = bw / bufAspect
            val fBuf = (bw / 2) / tan(bufHfovDeg * Geo.DEG / 2)
            val scale = max(viewW / bw, viewH / bh)
            return CameraModel(viewW, viewH, fBuf * scale * zoom * fovCorrection, bufW = bw, bufH = bh, bufScale = scale)
        }
    }
}
