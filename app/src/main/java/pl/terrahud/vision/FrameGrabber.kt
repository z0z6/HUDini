package pl.terrahud.vision

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlin.math.roundToInt

/**
 * Analizator CameraX: na żądanie pobiera jedną klatkę i zamienia ją na
 * pomniejszony obraz cech (Y, U, V) w orientacji ekranu.
 * Gdy nikt nie czeka na klatkę, natychmiast ją zwalnia (zero kosztu).
 */
class FrameGrabber : ImageAnalysis.Analyzer {
    @Volatile private var pending: ((FeatureImage) -> Unit)? = null

    /** Zamówienie jednej klatki; callback wywoływany w wątku analizy. */
    fun requestFrame(cb: (FeatureImage) -> Unit) {
        pending = cb
    }

    fun cancel() {
        pending = null
    }

    override fun analyze(image: ImageProxy) {
        val cb = pending
        if (cb == null) {
            image.close()
            return
        }
        try {
            val fi = extract(image, 160)
            pending = null
            cb(fi)
        } catch (e: Exception) {
            // pomijamy uszkodzoną klatkę – kolejna przyjdzie za chwilę
        } finally {
            image.close()
        }
    }

    private fun extract(image: ImageProxy, targetW: Int): FeatureImage {
        val rot = image.imageInfo.rotationDegrees
        val bw = image.width
        val bh = image.height
        val dispW = if (rot % 180 == 0) bw else bh
        val dispH = if (rot % 180 == 0) bh else bw
        val w = targetW
        val h = (targetW * dispH.toFloat() / dispW).roundToInt()

        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yBuf = yP.buffer
        val uBuf = uP.buffer
        val vBuf = vP.buffer
        val yRow = yP.rowStride
        val yPix = yP.pixelStride
        val uRow = uP.rowStride
        val uPix = uP.pixelStride
        val vRow = vP.rowStride
        val vPix = vP.pixelStride
        val yLim = yBuf.limit()
        val uLim = uBuf.limit()
        val vLim = vBuf.limit()

        val outY = FloatArray(w * h)
        val outU = FloatArray(w * h)
        val outV = FloatArray(w * h)
        val cellW = dispW.toFloat() / w
        val cellH = dispH.toFloat() / h
        val offs = floatArrayOf(0.25f, 0.75f)

        for (yd in 0 until h) {
            for (xd in 0 until w) {
                var sy = 0
                var su = 0
                var sv = 0
                for (oy in offs) for (ox in offs) {
                    val dx = ((xd + ox) * cellW).toInt().coerceIn(0, dispW - 1)
                    val dy = ((yd + oy) * cellH).toInt().coerceIn(0, dispH - 1)
                    val xb: Int
                    val yb: Int
                    when (rot) {
                        90 -> { xb = dy; yb = bh - 1 - dx }
                        180 -> { xb = bw - 1 - dx; yb = bh - 1 - dy }
                        270 -> { xb = bw - 1 - dy; yb = dx }
                        else -> { xb = dx; yb = dy }
                    }
                    val iy = yb * yRow + xb * yPix
                    val iu = (yb / 2) * uRow + (xb / 2) * uPix
                    val iv = (yb / 2) * vRow + (xb / 2) * vPix
                    if (iy < yLim) sy += yBuf.get(iy).toInt() and 0xff
                    if (iu < uLim) su += uBuf.get(iu).toInt() and 0xff
                    if (iv < vLim) sv += vBuf.get(iv).toInt() and 0xff
                }
                val i = yd * w + xd
                outY[i] = sy / 4f
                outU[i] = su / 4f
                outV[i] = sv / 4f
            }
        }
        return FeatureImage(w, h, outY, outU, outV)
    }
}
