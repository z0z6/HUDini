package pl.terrahud.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import pl.terrahud.app.SceneData
import pl.terrahud.app.TargetInfo
import pl.terrahud.camera.CameraModel
import pl.terrahud.camera.Pose
import pl.terrahud.geo.Geo
import pl.terrahud.terrain.PeakObs
import pl.terrahud.terrain.TerrainHit
import pl.terrahud.terrain.Visibility
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Wszystko, co HUD rysuje w jednej klatce. */
class HudFrame(
    val pose: Pose?,
    val camera: CameraModel?,
    val scene: SceneData?,
    val target: TargetInfo?,
    val lrf: TerrainHit?,
    val lrfMgrs: String?,
    val statusLines: List<String>,
    val warnings: List<String>,
    val loadingText: String?,
    val loadingProgress: Float,
    val manualCalib: Boolean,
    val autoCalibRunning: Boolean,
    val sigmaDeg: Double,
    val showHidden: Boolean,
    val showUnnamed: Boolean,
    val maxLabels: Int,
    val message: String?
)

/**
 * Nakładka HUD w stylu wyświetlaczy wojskowych: taśma kursu, drabinka pochylenia,
 * celownik, maska terenu (linia horyzontu z DEM), znaczniki szczytów,
 * ramka namierzonego celu, dalmierz i panel danych celu.
 */
class HudView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var frame: HudFrame? = null
    /** Szerokość zajęta przez przyciski po prawej stronie [px]. */
    var rightInset: Float = 0f

    private val dp = resources.displayMetrics.density
    private var color = Color.rgb(57, 255, 20)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * dp
        strokeCap = Paint.Cap.SQUARE
        setShadowLayer(2f * dp, 0f, 0f, Color.BLACK)
    }
    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
    }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * dp
        pathEffect = DashPathEffect(floatArrayOf(8f * dp, 6f * dp), 0f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val panelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(110, 0, 0, 0)
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 12f * dp
        setShadowLayer(2.5f * dp, 0f, 0f, Color.BLACK)
    }
    private val small = Paint(text).apply { textSize = 10f * dp }
    private val big = Paint(text).apply { textSize = 15f * dp }
    private val warn = Paint(text).apply { textSize = 13f * dp; color = Color.rgb(255, 176, 0) }

    private val tmp = DoubleArray(2)
    private val tmp2 = DoubleArray(2)
    private val path = Path()

    fun setHudColor(name: String) {
        color = when (name) {
            "amber" -> Color.rgb(255, 176, 0)
            "cyan" -> Color.rgb(0, 230, 255)
            "white" -> Color.rgb(235, 235, 235)
            else -> Color.rgb(57, 255, 20)
        }
    }

    private fun applyColor(alpha: Int = 255) {
        val c = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        line.color = c; thin.color = c; dashed.color = c; fill.color = c
        text.color = c; small.color = c; big.color = c
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val f = frame ?: return
        applyColor()
        val pose = f.pose
        val cam = f.camera
        if (pose == null || cam == null) {
            drawCentered(canvas, "OCZEKIWANIE NA CZUJNIKI / KAMERĘ", height / 2f, big)
            drawStatus(canvas, f)
            return
        }
        drawPitchLadder(canvas, pose, cam)
        f.scene?.let { drawSkyline(canvas, pose, cam, it, f.manualCalib || f.autoCalibRunning) }
        f.scene?.let { drawPeaks(canvas, pose, cam, it, f) }
        drawTarget(canvas, pose, cam, f.target)
        drawReticle(canvas, pose)
        drawHeadingTape(canvas, pose)
        drawLrf(canvas, f)
        drawTargetPanel(canvas, f.target)
        drawStatus(canvas, f)
        drawWarnings(canvas, f)
        drawLoading(canvas, f)
    }

    // ------------------------------------------------------------------ elementy

    private fun drawPitchLadder(c: Canvas, pose: Pose, cam: CameraModel) {
        val hd = pose.heading
        // Horyzont geometryczny (0°) – długa linia przerywana
        path.reset()
        var started = false
        var a = -40.0
        while (a <= 40.0) {
            if (cam.projectAzEl(pose, hd + a, 0.0, tmp)) {
                if (!started) { path.moveTo(tmp[0].toFloat(), tmp[1].toFloat()); started = true }
                else path.lineTo(tmp[0].toFloat(), tmp[1].toFloat())
            }
            a += 2.0
        }
        applyColor(150)
        c.drawPath(path, dashed)
        applyColor()
        // szczeble co 5°
        val span = 3.5
        for (k in -12..12) {
            if (k == 0) continue
            val el = k * 5.0
            if (!cam.projectAzEl(pose, hd - span, el, tmp)) continue
            if (!cam.projectAzEl(pose, hd + span, el, tmp2)) continue
            val x1 = tmp[0].toFloat(); val y1 = tmp[1].toFloat()
            val x2 = tmp2[0].toFloat(); val y2 = tmp2[1].toFloat()
            if (max(y1, y2) < -20 || min(y1, y2) > height + 20) continue
            val mx = (x1 + x2) / 2; val my = (y1 + y2) / 2
            // przerwa w środku szczebla
            val gx = (x2 - x1) * 0.18f; val gy = (y2 - y1) * 0.18f
            val p = if (k > 0) line else dashed
            c.drawLine(x1, y1, mx - gx, my - gy, p)
            c.drawLine(mx + gx, my + gy, x2, y2, p)
            // zaczepy końcowe w stronę horyzontu
            val nx = -(y2 - y1); val ny = (x2 - x1)
            val nl = kotlin.math.hypot(nx, ny).coerceAtLeast(1f)
            val tick = 6f * dp * (if (k > 0) 1 else -1)
            c.drawLine(x1, y1, x1 + nx / nl * tick, y1 + ny / nl * tick, thin)
            c.drawLine(x2, y2, x2 + nx / nl * tick, y2 + ny / nl * tick, thin)
            val lbl = String.format(Locale.US, "%+d", k * 5)
            c.drawText(lbl, x2 + 4 * dp, y2 + 4 * dp, small)
            c.drawText(lbl, x1 - small.measureText(lbl) - 4 * dp, y1 + 4 * dp, small)
        }
    }

    private fun drawSkyline(c: Canvas, pose: Pose, cam: CameraModel, s: SceneData, emphasize: Boolean) {
        val sky = s.skyline
        val half = cam.diagFovDeg / 2 + 2
        val hd = pose.heading
        val step = sky.azStepDeg
        path.reset()
        var started = false
        var a = -half
        while (a <= half) {
            val az = hd + a
            val el = sky.angleAt(az)
            if (cam.projectAzEl(pose, az, el, tmp)) {
                val x = tmp[0].toFloat(); val y = tmp[1].toFloat()
                if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
            } else started = false
            a += step
        }
        applyColor(if (emphasize) 255 else 120)
        line.strokeWidth = (if (emphasize) 2.4f else 1.4f) * dp
        c.drawPath(path, line)
        line.strokeWidth = 1.6f * dp
        applyColor()
    }

    private class Label(val p: PeakObs, val x: Float, val y: Float, val priority: Double)

    private fun drawPeaks(c: Canvas, pose: Pose, cam: CameraModel, s: SceneData, f: HudFrame) {
        val half = cam.diagFovDeg / 2 + 1
        val hd = pose.heading
        val cand = ArrayList<Label>()
        for (p in s.peaks) {
            if (abs(Geo.angleDiff(p.azimuth, hd)) > half) continue
            if (p.visibility == Visibility.HIDDEN && !f.showHidden) continue
            if (p.peak.name.isEmpty() && !f.showUnnamed) continue
            if (!cam.projectAzEl(pose, p.azimuth, p.elevation, tmp)) continue
            val x = tmp[0].toFloat(); val y = tmp[1].toFloat()
            if (x < -10 || x > width - rightInset + 10 || y < -10 || y > height + 10) continue
            // priorytet: widoczność, wysokość względna, bliskość
            var pr = p.height + 2000.0 * p.margin.coerceIn(-1.0, 2.0) - p.distance * 0.005
            if (p.peak.name.isNotEmpty()) pr += 500
            if (p.visibility == Visibility.VISIBLE) pr += 1500
            if (f.target?.peakId == p.peak.id) pr += 1e6
            cand.add(Label(p, x, y, pr))
        }
        cand.sortByDescending { it.priority }
        val placed = ArrayList<RectF>()
        val lineH = small.textSize * 1.15f
        var count = 0
        for (l in cand) {
            if (count >= f.maxLabels) break
            val hidden = l.p.visibility == Visibility.HIDDEN
            val marginal = l.p.visibility == Visibility.MARGINAL
            applyColor(if (hidden) 110 else if (marginal) 190 else 255)
            // znacznik: odwrócony trójkąt na wierzchołku
            val r = 5f * dp
            path.reset()
            path.moveTo(l.x - r, l.y - r * 1.6f)
            path.lineTo(l.x + r, l.y - r * 1.6f)
            path.lineTo(l.x, l.y)
            path.close()
            c.drawPath(path, if (hidden) dashed else line)

            val name = if (l.p.peak.name.isEmpty()) "SZCZYT" else l.p.peak.name.uppercase(Locale.forLanguageTag("pl"))
            val info = String.format(Locale.US, "%.0f m  %s", l.p.height, fmtDist(l.p.distance))
            val tw = max(small.measureText(name), small.measureText(info))
            var placedRect: RectF? = null
            for (lvl in 0..6) {
                val top = l.y - r * 1.6f - 6 * dp - lineH * 2 - lvl * lineH * 2.1f
                val rect = RectF(l.x - tw / 2 - 2 * dp, top, l.x + tw / 2 + 2 * dp, top + lineH * 2)
                if (rect.top < 34 * dp) break
                if (placed.none { RectF.intersects(it, rect) }) { placedRect = rect; break }
            }
            val pr = placedRect ?: continue
            placed.add(pr)
            c.drawLine(l.x, l.y - r * 1.6f, l.x, pr.bottom + 1 * dp, thin)
            c.drawText(name, pr.left + 2 * dp, pr.top + lineH * 0.85f, small)
            c.drawText(info, pr.left + 2 * dp, pr.top + lineH * 1.85f, small)
            count++
        }
        applyColor()
    }

    private fun drawTarget(c: Canvas, pose: Pose, cam: CameraModel, t: TargetInfo?) {
        t ?: return
        val onScreen = cam.projectAzEl(pose, t.azimuth, t.elevation, tmp) &&
                tmp[0] in 0.0..(width - rightInset).toDouble() && tmp[1] in 0.0..height.toDouble()
        if (onScreen) {
            val x = tmp[0].toFloat(); val y = tmp[1].toFloat()
            val s = 22f * dp
            val k = 8f * dp
            // narożniki ramki celu
            line.strokeWidth = 2.2f * dp
            c.drawLine(x - s, y - s, x - s + k, y - s, line); c.drawLine(x - s, y - s, x - s, y - s + k, line)
            c.drawLine(x + s, y - s, x + s - k, y - s, line); c.drawLine(x + s, y - s, x + s, y - s + k, line)
            c.drawLine(x - s, y + s, x - s + k, y + s, line); c.drawLine(x - s, y + s, x - s, y + s - k, line)
            c.drawLine(x + s, y + s, x + s - k, y + s, line); c.drawLine(x + s, y + s, x + s, y + s - k, line)
            line.strokeWidth = 1.6f * dp
            // romb w centrum
            path.reset()
            path.moveTo(x, y - 4 * dp); path.lineTo(x + 4 * dp, y); path.lineTo(x, y + 4 * dp); path.lineTo(x - 4 * dp, y); path.close()
            c.drawPath(path, fill)
            val blink = (System.currentTimeMillis() / 500) % 2 == 0L
            val lock = if (t.confidence >= 0.7) "LOCK" else "TGT?"
            if (blink || t.confidence >= 0.7) c.drawText(lock, x + s + 4 * dp, y - s + small.textSize, small)
            c.drawText(t.name.uppercase(Locale.forLanguageTag("pl")), x - s, y + s + small.textSize + 3 * dp, small)
        } else {
            // strzałka na krawędzi wskazująca kierunek do celu
            val d = Geo.dirFromAzEl(t.azimuth, t.elevation)
            val xc = d.dot(pose.right)
            val yc = d.dot(pose.up)
            val ang = atan2(-yc, xc)
            val cx = (width - rightInset) / 2f
            val cy = height / 2f
            val rx = cx - 40 * dp
            val ry = cy - 50 * dp
            val ex = cx + (cos(ang) * rx).toFloat()
            val ey = cy + (sin(ang) * ry).toFloat()
            val a = 12f * dp
            path.reset()
            path.moveTo(ex + (cos(ang) * a).toFloat(), ey + (sin(ang) * a).toFloat())
            path.lineTo(ex + (cos(ang + 2.5) * a).toFloat(), ey + (sin(ang + 2.5) * a).toFloat())
            path.lineTo(ex + (cos(ang - 2.5) * a).toFloat(), ey + (sin(ang - 2.5) * a).toFloat())
            path.close()
            c.drawPath(path, fill)
            val off = abs(Geo.angleDiff(t.azimuth, pose.heading))
            val lbl = String.format(Locale.US, "TGT %.0f°", off)
            c.drawText(lbl, ex - small.measureText(lbl) / 2, ey - 14 * dp, small)
        }
    }

    private fun drawReticle(c: Canvas, pose: Pose) {
        val cx = width / 2f
        val cy = height / 2f
        val r = 16f * dp
        val g = 5f * dp
        val l = 22f * dp
        c.drawCircle(cx, cy, r, thin)
        c.drawLine(cx - r - l, cy, cx - g, cy, line)
        c.drawLine(cx + g, cy, cx + r + l, cy, line)
        c.drawLine(cx, cy - r - l * 0.6f, cx, cy - g, line)
        c.drawLine(cx, cy + g, cx, cy + r + l * 0.6f, line)
        c.drawCircle(cx, cy, 1.6f * dp, fill)
        // odczyty przy celowniku
        val el = String.format(Locale.US, "EL %+.2f°", pose.pitch)
        val rl = String.format(Locale.US, "PRZ %+.1f°", pose.roll)
        c.drawText(el, cx - r - l - text.measureText(el) - 6 * dp, cy - 4 * dp, text)
        c.drawText(rl, cx - r - l - small.measureText(rl) - 6 * dp, cy + small.textSize + 2 * dp, small)
    }

    private fun drawHeadingTape(c: Canvas, pose: Pose) {
        val usable = width - rightInset
        val cx = width / 2f
        val tapeW = min(usable * 0.62f, 520 * dp)
        val top = 8f * dp
        val baseY = top + 24 * dp
        val pxPerDeg = 7f * dp
        val hd = pose.heading
        val halfDeg = tapeW / 2 / pxPerDeg
        c.drawRect(cx - tapeW / 2, top - 2 * dp, cx + tapeW / 2, baseY + 4 * dp, panelBg)
        c.drawLine(cx - tapeW / 2, baseY, cx + tapeW / 2, baseY, thin)
        val start = floor(hd - halfDeg).toInt()
        val end = (hd + halfDeg).toInt() + 1
        for (dI in start..end) {
            val x = cx + ((dI - hd) * pxPerDeg).toFloat()
            if (x < cx - tapeW / 2 || x > cx + tapeW / 2) continue
            val deg = ((dI % 360) + 360) % 360
            val len = when {
                deg % 10 == 0 -> 9f * dp
                deg % 5 == 0 -> 6f * dp
                else -> 3f * dp
            }
            c.drawLine(x, baseY, x, baseY - len, thin)
            if (deg % 10 == 0) {
                val lbl = when (deg) {
                    0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"
                    else -> String.format(Locale.US, "%03d", deg)
                }
                val p = if (deg % 90 == 0) text else small
                c.drawText(lbl, x - p.measureText(lbl) / 2, baseY - 11 * dp, p)
            }
        }
        // wskaźnik i okno odczytu kursu
        val hdTxt = String.format(Locale.US, "%05.1f", hd)
        val bw = big.measureText(hdTxt) + 10 * dp
        val boxTop = baseY + 6 * dp
        c.drawRect(cx - bw / 2, boxTop, cx + bw / 2, boxTop + big.textSize + 8 * dp, panelBg)
        c.drawRect(cx - bw / 2, boxTop, cx + bw / 2, boxTop + big.textSize + 8 * dp, thin)
        c.drawText(hdTxt, cx - big.measureText(hdTxt) / 2, boxTop + big.textSize + 2 * dp, big)
        path.reset()
        path.moveTo(cx, baseY + 1 * dp)
        path.lineTo(cx - 5 * dp, baseY + 6 * dp)
        path.lineTo(cx + 5 * dp, baseY + 6 * dp)
        path.close()
        c.drawPath(path, fill)
    }

    private fun drawLrf(c: Canvas, f: HudFrame) {
        val hit = f.lrf
        val txt = if (hit != null) {
            String.format(
                Locale.US, "LRF %s  H %.0f m  %s",
                fmtDist(hit.distance), hit.height, f.lrfMgrs ?: ""
            )
        } else "LRF ----  (BRAK TERENU W OSI)"
        val x = width / 2f - text.measureText(txt) / 2
        val y = height - 12f * dp
        c.drawRect(x - 6 * dp, y - text.textSize - 4 * dp, x + text.measureText(txt) + 6 * dp, y + 6 * dp, panelBg)
        c.drawText(txt, x, y, text)
    }

    private fun drawTargetPanel(c: Canvas, t: TargetInfo?) {
        t ?: return
        val lines = ArrayList<String>()
        lines.add("TGT ▸ " + t.name.uppercase(Locale.forLanguageTag("pl")))
        lines.add(String.format(Locale.US, "WYS   %.0f m n.p.m.", t.height))
        val range = if (!t.rangeMin.isNaN() && t.isPeak.not()) {
            val hi = if (t.rangeMax.isInfinite()) "∞" else fmtDist(t.rangeMax)
            String.format(Locale.US, "ODL   %s (%s–%s)", fmtDist(t.distance), fmtDist(t.rangeMin), hi)
        } else String.format(Locale.US, "ODL   %s", fmtDist(t.distance))
        lines.add(range)
        lines.add(String.format(Locale.US, "AZ    %.1f°  EL %+.2f°", t.azimuth, t.elevation))
        if (!t.deltaH.isNaN()) lines.add(String.format(Locale.US, "ΔH    %+.0f m", t.deltaH))
        lines.add("MGRS  " + t.mgrs)
        lines.add("      " + Geo.formatLat(t.lat))
        lines.add("      " + Geo.formatLon(t.lon))
        if (t.isPeak) {
            val v = when (t.visibility) {
                Visibility.VISIBLE -> String.format(Locale.US, "TAK (+%.2f°)", t.margin)
                Visibility.MARGINAL -> String.format(Locale.US, "GRANICZNA (%.2f°)", t.margin)
                Visibility.HIDDEN -> "ZASŁONIĘTY"
                null -> "?"
            }
            lines.add("WIDOCZN. $v")
            lines.add(String.format(Locale.US, "ODCH.  %.2f°", t.separation))
        }
        lines.add(String.format(Locale.US, "PEWNOŚĆ %d %%", (t.confidence * 100).roundToInt()))
        t.runnerUp?.let { lines.add("ALT.  $it") }

        val lh = small.textSize * 1.3f
        val w = lines.maxOf { small.measureText(it) } + 12 * dp
        val right = width - rightInset - 8 * dp
        val top = 70f * dp
        c.drawRect(right - w, top, right, top + lh * lines.size + 8 * dp, panelBg)
        c.drawRect(right - w, top, right, top + lh * lines.size + 8 * dp, thin)
        var y = top + lh
        for ((i, s) in lines.withIndex()) {
            c.drawText(s, right - w + 6 * dp, y, if (i == 0) text else small)
            y += lh
        }
    }

    private fun drawStatus(c: Canvas, f: HudFrame) {
        val lh = small.textSize * 1.3f
        var y = height - 12f * dp - lh * (f.statusLines.size - 1) - 28 * dp
        for (s in f.statusLines) {
            c.drawText(s, 10 * dp, y, small)
            y += lh
        }
        f.message?.let {
            val x = width / 2f - text.measureText(it) / 2
            val yy = height - 48f * dp
            c.drawRect(x - 6 * dp, yy - text.textSize - 4 * dp, x + text.measureText(it) + 6 * dp, yy + 6 * dp, panelBg)
            c.drawText(it, x, yy, text)
        }
    }

    private fun drawWarnings(c: Canvas, f: HudFrame) {
        if (f.manualCalib) {
            drawCentered(c, "KALIBRACJA RĘCZNA: PRZECIĄGNIJ LINIĘ TERENU NA GÓRY", 78 * dp, warn)
        }
        if (f.autoCalibRunning) {
            drawCentered(c, "AUTO-KALIBRACJA… TRZYMAJ NIERUCHOMO, CELUJ W GÓRY", 78 * dp, warn)
        }
        if (f.warnings.isEmpty()) return
        if ((System.currentTimeMillis() / 600) % 2 == 1L) return
        var y = 98f * dp
        for (w in f.warnings) {
            drawCentered(c, "⚠ $w", y, warn)
            y += warn.textSize * 1.3f
        }
    }

    private fun drawLoading(c: Canvas, f: HudFrame) {
        val t = f.loadingText ?: return
        val w = min(width * 0.5f, 360 * dp)
        val x = width / 2f - w / 2
        val y = height * 0.70f
        c.drawRect(x - 4 * dp, y - text.textSize - 6 * dp, x + w + 4 * dp, y + 14 * dp, panelBg)
        c.drawText(t, x, y - 4 * dp, small)
        c.drawRect(x, y + 2 * dp, x + w, y + 8 * dp, thin)
        c.drawRect(x, y + 2 * dp, x + w * f.loadingProgress.coerceIn(0f, 1f), y + 8 * dp, fill)
    }

    private fun drawCentered(c: Canvas, s: String, y: Float, p: Paint) {
        val x = (width - rightInset) / 2f - p.measureText(s) / 2
        c.drawText(s, x, y, p)
    }

    companion object {
        fun fmtDist(m: Double): String = when {
            m.isNaN() -> "---"
            m < 1000 -> String.format(Locale.US, "%.0f m", m)
            m < 10000 -> String.format(Locale.US, "%.2f km", m / 1000)
            else -> String.format(Locale.US, "%.1f km", m / 1000)
        }
    }
}
