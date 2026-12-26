package com.nexusvr.mobile.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class SensorHardwareAudit(
    val name: String,
    val type: Int,
    val present: Boolean,
    val vendor: String,
    val maxRateHz: Int,
    val resolution: Float
)

data class SensorSnapshot(
    val hasGyroscope: Boolean = false,
    val hasAccelerometer: Boolean = false,
    val hasMagnetometer: Boolean = false,
    val hasGameRotationVector: Boolean = false,
    val hasRotationVector: Boolean = false,
    val gyroX: Float = 0f,
    val gyroY: Float = 0f,
    val gyroZ: Float = 0f,
    val accelX: Float = 0f,
    val accelY: Float = 0f,
    val accelZ: Float = 0f,
    val magX: Float = 0f,
    val magY: Float = 0f,
    val magZ: Float = 0f,
    val rawQuatX: Float = 0f,
    val rawQuatY: Float = 0f,
    val rawQuatZ: Float = 0f,
    val rawQuatW: Float = 1f,
    val samplingRateHz: Int = 0,
    val lastTimestampNs: Long = 0L,
    val isActive: Boolean = false,
    val isCalibratingGyro: Boolean = false,
    val calibrationProgress: Float = 0f,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f
)

/**
 * High-rate IMU Sensor Engine.
 * Captures Gyroscope, Accelerometer, Magnetometer, and Hardware Sensor Fusion vectors,
 * with stationary gyro bias calibration for drift reduction.
 */
class SensorEngine(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val gameRotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val _snapshot = MutableStateFlow(
        SensorSnapshot(
            hasGyroscope = gyroSensor != null,
            hasAccelerometer = accelSensor != null,
            hasMagnetometer = magSensor != null,
            hasGameRotationVector = gameRotSensor != null,
            hasRotationVector = rotSensor != null
        )
    )
    val snapshot: StateFlow<SensorSnapshot> = _snapshot.asStateFlow()

    @Volatile var latestQuatX = 0f; private set
    @Volatile var latestQuatY = 0f; private set
    @Volatile var latestQuatZ = 0f; private set
    @Volatile var latestQuatW = 1f; private set

    @Volatile var latestGyroX = 0f; private set
    @Volatile var latestGyroY = 0f; private set
    @Volatile var latestGyroZ = 0f; private set
    @Volatile var latestTimestampNs = 0L; private set

    @Volatile private var biasX = 0f
    @Volatile private var biasY = 0f
    @Volatile private var biasZ = 0f

    @Volatile private var calibrating = false
    private var calTargetSamples = 120
    private var calCount = 0
    private var calSumX = 0.0
    private var calSumY = 0.0
    private var calSumZ = 0.0
    private var onCalComplete: ((Float, Float, Float) -> Unit)? = null

    private var useCompassFusion = false
    private var isStarted = false

    private var gyro = FloatArray(3)
    private var accel = FloatArray(3)
    private var mag = FloatArray(3)
    private val tempQuat = FloatArray(4)

    private var sampleCount = 0
    private var rateWindowStartMs = SystemClock.elapsedRealtime()
    private var measuredHz = 0
    private var lastUiEmitMs = 0L

    var onHighRateOrientation: ((qx: Float, qy: Float, qz: Float, qw: Float, gx: Float, gy: Float, gz: Float, tsNs: Long) -> Unit)? = null

    fun setGyroBias(bx: Float, by: Float, bz: Float) {
        biasX = bx
        biasY = by
        biasZ = bz
        _snapshot.value = _snapshot.value.copy(
            gyroBiasX = bx,
            gyroBiasY = by,
            gyroBiasZ = bz
        )
    }

    /**
     * Captures stationary gyroscope bias over [sampleTarget] readings (~1.5s) to reduce drift.
     */
    fun startGyroBiasCalibration(
        sampleTarget: Int = 120,
        onComplete: (Float, Float, Float) -> Unit
    ) {
        if (gyroSensor == null) {
            onComplete(0f, 0f, 0f)
            return
        }
        calTargetSamples = sampleTarget.coerceAtLeast(20)
        calCount = 0
        calSumX = 0.0
        calSumY = 0.0
        calSumZ = 0.0
        onCalComplete = onComplete
        calibrating = true
        _snapshot.value = _snapshot.value.copy(
            isCalibratingGyro = true,
            calibrationProgress = 0f
        )
    }

    fun start(preferCompassFusion: Boolean = false) {
        useCompassFusion = preferCompassFusion
        if (isStarted) return
        isStarted = true
        rateWindowStartMs = SystemClock.elapsedRealtime()
        sampleCount = 0

        registerWithFallback(gameRotSensor)
        registerWithFallback(rotSensor)
        registerWithFallback(gyroSensor)
        registerWithFallback(accelSensor)
        registerWithFallback(magSensor)

        _snapshot.value = _snapshot.value.copy(isActive = true)
    }

    private fun registerWithFallback(sensor: Sensor?) {
        sensor ?: return
        try {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
        } catch (_: SecurityException) {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun setPreferCompassFusion(enabled: Boolean) {
        useCompassFusion = enabled
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        sensorManager.unregisterListener(this)
        _snapshot.value = _snapshot.value.copy(isActive = false, samplingRateHz = 0)
    }

    fun auditHardwareSensors(): List<SensorHardwareAudit> {
        val specs = listOf(
            "Gyroscope" to Sensor.TYPE_GYROSCOPE,
            "Accelerometer" to Sensor.TYPE_ACCELEROMETER,
            "Magnetometer" to Sensor.TYPE_MAGNETIC_FIELD,
            "Game Rotation Vector (3DoF)" to Sensor.TYPE_GAME_ROTATION_VECTOR,
            "Rotation Vector (Compass)" to Sensor.TYPE_ROTATION_VECTOR
        )
        return specs.map { (label, type) ->
            val s = sensorManager.getDefaultSensor(type)
            if (s != null) {
                val maxHz = if (s.minDelay > 0) (1_000_000f / s.minDelay).roundToInt() else 0
                SensorHardwareAudit(
                    name = label,
                    type = type,
                    present = true,
                    vendor = "${s.vendor} (${s.name})",
                    maxRateHz = maxHz,
                    resolution = s.resolution
                )
            } else {
                SensorHardwareAudit(
                    name = label,
                    type = type,
                    present = false,
                    vendor = "Not detected on device",
                    maxRateHz = 0,
                    resolution = 0f
                )
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nowMs = SystemClock.elapsedRealtime()

        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val rawGx = event.values[0]
                val rawGy = event.values[1]
                val rawGz = event.values[2]

                if (calibrating) {
                    calSumX += rawGx
                    calSumY += rawGy
                    calSumZ += rawGz
                    calCount++
                    if (calCount >= calTargetSamples) {
                        val bx = (calSumX / calCount).toFloat()
                        val by = (calSumY / calCount).toFloat()
                        val bz = (calSumZ / calCount).toFloat()
                        calibrating = false
                        setGyroBias(bx, by, bz)
                        onCalComplete?.invoke(bx, by, bz)
                        onCalComplete = null
                    }
                }

                gyro[0] = rawGx - biasX
                gyro[1] = rawGy - biasY
                gyro[2] = rawGz - biasZ
                latestGyroX = gyro[0]
                latestGyroY = gyro[1]
                latestGyroZ = gyro[2]
            }

            Sensor.TYPE_ACCELEROMETER -> {
                accel[0] = event.values[0]
                accel[1] = event.values[1]
                accel[2] = event.values[2]
            }

            Sensor.TYPE_MAGNETIC_FIELD -> {
                mag[0] = event.values[0]
                mag[1] = event.values[1]
                mag[2] = event.values[2]
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                val isGame = event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR
                val shouldAccept = if (useCompassFusion) {
                    !isGame || rotSensor == null
                } else {
                    isGame || gameRotSensor == null
                }
                if (!shouldAccept) return

                SensorManager.getQuaternionFromVector(tempQuat, event.values)
                val qw = tempQuat[0]
                val qx = tempQuat[1]
                val qy = tempQuat[2]
                val qz = tempQuat[3]

                latestQuatX = qx
                latestQuatY = qy
                latestQuatZ = qz
                latestQuatW = qw
                latestTimestampNs = event.timestamp

                sampleCount++
                val windowElapsed = nowMs - rateWindowStartMs
                if (windowElapsed >= 1000L) {
                    measuredHz = ((sampleCount * 1000f) / windowElapsed).roundToInt()
                    sampleCount = 0
                    rateWindowStartMs = nowMs
                }

                onHighRateOrientation?.invoke(
                    qx, qy, qz, qw,
                    gyro[0], gyro[1], gyro[2],
                    event.timestamp
                )
            }
        }

        if (nowMs - lastUiEmitMs >= 33L) {
            lastUiEmitMs = nowMs
            val prog = if (calibrating) (calCount.toFloat() / calTargetSamples).coerceIn(0f, 1f) else 0f
            _snapshot.value = _snapshot.value.copy(
                gyroX = gyro[0],
                gyroY = gyro[1],
                gyroZ = gyro[2],
                accelX = accel[0],
                accelY = accel[1],
                accelZ = accel[2],
                magX = mag[0],
                magY = mag[1],
                magZ = mag[2],
                rawQuatX = latestQuatX,
                rawQuatY = latestQuatY,
                rawQuatZ = latestQuatZ,
                rawQuatW = latestQuatW,
                samplingRateHz = measuredHz,
                lastTimestampNs = event.timestamp,
                isActive = true,
                isCalibratingGyro = calibrating,
                calibrationProgress = prog,
                gyroBiasX = biasX,
                gyroBiasY = biasY,
                gyroBiasZ = biasZ
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
