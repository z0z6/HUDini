package pl.terrahud.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import pl.terrahud.camera.Pose
import pl.terrahud.camera.PoseMath
import pl.terrahud.geo.Geo
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Orientacja urządzenia z fuzji czujników.
 *
 * Tryb MAG: TYPE_ROTATION_VECTOR (żyroskop + akcelerometr + magnetometr) – bez dryfu,
 *           ale z szumem i podatnością na zakłócenia magnetyczne.
 * Tryb GYRO: TYPE_GAME_ROTATION_VECTOR (bez magnetometru) – bardzo stabilny,
 *           azymut wyrównywany do kompasu/kalibracji w chwili przełączenia,
 *           mały dryf (zwykle < 1°/min) korygowany ponownym zerowaniem.
 *
 * Kwaterniony są wygładzane adaptacyjnie: silnie gdy telefon jest nieruchomy,
 * słabo podczas szybkiego ruchu (mniejsze opóźnienie).
 */
class OrientationProvider(context: Context, private val onUpdate: () -> Unit) : SensorEventListener {

    enum class Mode { MAG, GYRO }

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rvSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val grvSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val magSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    val hasRotationVector get() = rvSensor != null
    val hasGyroMode get() = grvSensor != null

    @Volatile var mode: Mode = Mode.MAG
        private set

    /** Dokładność magnetometru (SensorManager.SENSOR_STATUS_*). */
    @Volatile var magAccuracy: Int = SensorManager.SENSOR_STATUS_UNRELIABLE
        private set

    /** Szacowana dokładność azymutu z czujnika [deg] lub NaN. */
    @Volatile var headingAccuracyDeg: Double = Double.NaN
        private set

    /** Natężenie pola magnetycznego [µT] (Ziemia: ~25–65 µT). */
    @Volatile var magFieldUT: Double = Double.NaN
        private set

    /** Prędkość kątowa (wygładzona) [deg/s] – do wykrywania stabilnego trzymania. */
    @Volatile var angularSpeed: Double = 0.0
        private set

    /** Deklinacja magnetyczna [deg] (ustawiana z pozycji GPS). */
    @Volatile var declinationDeg: Double = 0.0

    private val qRv = DoubleArray(4)
    private var hasRv = false
    private val qGrv = DoubleArray(4)
    private var hasGrv = false
    private var gyroYawAlign = 0.0
    private var lastTs = 0L
    private val lock = Any()

    fun start() {
        rvSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        grvSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        sm.unregisterListener(this)
    }

    /**
     * Przełączenie trybu. Przy przejściu na GYRO azymut zostaje dopasowany do bieżącego
     * azymutu z trybu MAG, więc wcześniejsza kalibracja pozostaje ważna.
     */
    fun setMode(m: Mode, displayRotation: Int) {
        synchronized(lock) {
            if (m == Mode.GYRO && hasGrv && hasRv) {
                val pRv = PoseMath.fromRotationMatrix(matrixOf(qRv), displayRotation, declinationDeg)
                val pG = PoseMath.fromRotationMatrix(matrixOf(qGrv), displayRotation, 0.0)
                gyroYawAlign = Geo.angleDiff(pRv.heading, pG.heading)
            }
            mode = if (m == Mode.GYRO && !hasGrv) Mode.MAG else m
        }
    }

    /** Orientacja aparatu bez korekt kalibracyjnych (północ geograficzna). */
    fun basePose(displayRotation: Int): Pose? = synchronized(lock) {
        when (mode) {
            Mode.MAG -> if (hasRv) PoseMath.fromRotationMatrix(matrixOf(qRv), displayRotation, declinationDeg) else null
            Mode.GYRO -> if (hasGrv) PoseMath.fromRotationMatrix(matrixOf(qGrv), displayRotation, gyroYawAlign) else null
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                if (event.values.size > 4 && event.values[4] >= 0f) {
                    headingAccuracyDeg = Math.toDegrees(event.values[4].toDouble())
                }
                synchronized(lock) {
                    val moved = filter(qRv, event.values, hasRv)
                    hasRv = true
                    if (mode == Mode.MAG) updateSpeed(moved, event.timestamp)
                }
                if (mode == Mode.MAG) onUpdate()
            }
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                synchronized(lock) {
                    val moved = filter(qGrv, event.values, hasGrv)
                    hasGrv = true
                    if (mode == Mode.GYRO) updateSpeed(moved, event.timestamp)
                }
                if (mode == Mode.GYRO) onUpdate()
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                val x = event.values[0].toDouble()
                val y = event.values[1].toDouble()
                val z = event.values[2].toDouble()
                magFieldUT = sqrt(x * x + y * y + z * z)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_MAGNETIC_FIELD || sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            magAccuracy = accuracy
        }
    }

    private fun updateSpeed(movedDeg: Double, ts: Long) {
        if (lastTs != 0L) {
            val dt = (ts - lastTs) / 1e9
            if (dt > 0 && dt < 0.5) {
                val s = movedDeg / dt
                angularSpeed = angularSpeed * 0.85 + s * 0.15
            }
        }
        lastTs = ts
    }

    /**
     * Adaptacyjny filtr kwaternionu (nlerp). Zwraca kąt pomiędzy nowym pomiarem
     * a poprzednim stanem [deg].
     */
    private fun filter(state: DoubleArray, v: FloatArray, initialized: Boolean): Double {
        val x = v[0].toDouble()
        val y = v[1].toDouble()
        val z = v[2].toDouble()
        val w = if (v.size > 3) v[3].toDouble() else sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
        if (!initialized) {
            state[0] = x; state[1] = y; state[2] = z; state[3] = w
            return 0.0
        }
        var dot = state[0] * x + state[1] * y + state[2] * z + state[3] * w
        var sx = x; var sy = y; var sz = z; var sw = w
        if (dot < 0) { sx = -sx; sy = -sy; sz = -sz; sw = -sw; dot = -dot }
        val angle = Math.toDegrees(2.0 * acos(dot.coerceAtMost(1.0)))
        val alpha = when {
            angle > 3.0 -> 0.6
            angle > 1.0 -> 0.25
            angle > 0.3 -> 0.12
            else -> 0.06
        }
        val nx = state[0] + (sx - state[0]) * alpha
        val ny = state[1] + (sy - state[1]) * alpha
        val nz = state[2] + (sz - state[2]) * alpha
        val nw = state[3] + (sw - state[3]) * alpha
        val n = sqrt(nx * nx + ny * ny + nz * nz + nw * nw)
        state[0] = nx / n; state[1] = ny / n; state[2] = nz / n; state[3] = nw / n
        return angle
    }

    /** Macierz obrotu (wierszami) urządzenie->świat z kwaternionu [x,y,z,w]. */
    private fun matrixOf(q: DoubleArray): FloatArray {
        val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
        return floatArrayOf(
            (1 - 2 * (y * y + z * z)).toFloat(), (2 * (x * y - z * w)).toFloat(), (2 * (x * z + y * w)).toFloat(),
            (2 * (x * y + z * w)).toFloat(), (1 - 2 * (x * x + z * z)).toFloat(), (2 * (y * z - x * w)).toFloat(),
            (2 * (x * z - y * w)).toFloat(), (2 * (y * z + x * w)).toFloat(), (1 - 2 * (x * x + y * y)).toFloat()
        )
    }

    /** Czy telefon jest trzymany stabilnie (do autokalibracji). */
    fun isSteady(): Boolean = angularSpeed < 4.0

    companion object {
        fun accuracyLabel(acc: Int): String = when (acc) {
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "WYS"
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "ŚR"
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "NISKA"
            else -> "BRAK"
        }

        /** Domyślna niepewność azymutu (1σ) dla stanu magnetometru [deg]. */
        fun sigmaForAccuracy(acc: Int): Double = when (acc) {
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> 3.0
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> 6.0
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> 10.0
            else -> 15.0
        }
    }
}
