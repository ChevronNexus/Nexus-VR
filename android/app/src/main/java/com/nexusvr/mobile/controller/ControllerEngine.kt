package com.nexusvr.mobile.controller

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.RequiresApi
import com.nexusvr.mobile.device.GamepadInputKey
import com.nexusvr.mobile.device.GamepadKeyMappings
import com.nexusvr.mobile.device.GamepadVrAction
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.tracking.TrackingMath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class DetectedController(
    val id: Int,
    val name: String,
    val descriptor: String,
    val isBluetoothOrExternal: Boolean,
    val hasGyroSensor: Boolean = false
)

data class ControllerState(
    val controllersEnabled: Boolean = true,
    val connectedControllers: List<DetectedController> = emptyList(),
    val lastActiveDeviceName: String = "None",
    val touchTriggerPressed: Boolean = false,
    val touchGripPressed: Boolean = false,
    val touchStickX: Float = 0f,
    val touchStickY: Float = 0f,
    val hardwareButtonMask: Int = 0,
    val hardwareLeftStickX: Float = 0f,
    val hardwareLeftStickY: Float = 0f,
    val hardwareRightStickX: Float = 0f,
    val hardwareRightStickY: Float = 0f,
    val hardwareLeftTrigger: Float = 0f,
    val hardwareRightTrigger: Float = 0f,
    val ctrlGyroAvailable: Boolean = false,
    val ctrlGyroActive: Boolean = false,
    val ctrlGyroRateHz: Int = 0,
    val ctrlGyroDeviceName: String? = null,
    val ctrlQuatX: Float = 0f,
    val ctrlQuatY: Float = 0f,
    val ctrlQuatZ: Float = 0f,
    val ctrlQuatW: Float = 1f,
    val ctrlYawDeg: Float = 0f,
    val ctrlPitchDeg: Float = 0f,
    val ctrlRollDeg: Float = 0f,
    val ctrlCalibratingGyro: Boolean = false,
    val ctrlCalibrationProgress: Float = 1f,
    val ctrlGyroCalibrated: Boolean = false
) {
    val buttonMask: Int
        get() {
            var mask = hardwareButtonMask
            if (touchTriggerPressed || hardwareRightTrigger > 0.35f) mask = mask or NexusProtocol.BTN_TRIGGER
            if (touchGripPressed || hardwareLeftTrigger > 0.35f) mask = mask or NexusProtocol.BTN_GRIP
            return mask
        }

    val effectiveLeftStickX: Float
        get() = if (abs(hardwareLeftStickX) > 0.01f) hardwareLeftStickX else touchStickX

    val effectiveLeftStickY: Float
        get() = if (abs(hardwareLeftStickY) > 0.01f) hardwareLeftStickY else touchStickY

    fun formatActiveButtons(): String {
        val m = buttonMask
        if (m == 0) return "Idle"
        val names = mutableListOf<String>()
        if ((m and NexusProtocol.BTN_TRIGGER) != 0) names.add("Trigger")
        if ((m and NexusProtocol.BTN_GRIP) != 0) names.add("Grip")
        if ((m and NexusProtocol.BTN_A) != 0) names.add("A")
        if ((m and NexusProtocol.BTN_B) != 0) names.add("B")
        if ((m and NexusProtocol.BTN_X) != 0) names.add("X")
        if ((m and NexusProtocol.BTN_Y) != 0) names.add("Y")
        if ((m and NexusProtocol.BTN_MENU) != 0) names.add("Menu")
        if ((m and NexusProtocol.BTN_THUMB_L) != 0) names.add("L3")
        if ((m and NexusProtocol.BTN_THUMB_R) != 0) names.add("R3")
        if ((m and NexusProtocol.BTN_DPAD_UP) != 0) names.add("Up")
        if ((m and NexusProtocol.BTN_DPAD_DOWN) != 0) names.add("Down")
        if ((m and NexusProtocol.BTN_DPAD_LEFT) != 0) names.add("Left")
        if ((m and NexusProtocol.BTN_DPAD_RIGHT) != 0) names.add("Right")
        return names.joinToString(", ")
    }
}

/**
 * Pure JVM-testable 6-axis complementary IMU integrator for external Bluetooth/USB gamepads.
 * Maps gamepad sensor frame (+X right, +Y forward, +Z up) into OpenVR space (+X right, +Y up, -Z forward).
 */
class GamepadImuIntegrator {
    @Volatile var quatX = 0f; private set
    @Volatile var quatY = 0f; private set
    @Volatile var quatZ = 0f; private set
    @Volatile var quatW = 1f; private set

    private var rawX = 0f
    private var rawY = 0f
    private var rawZ = 0f
    private var rawW = 1f

    private var refInvX = 0f
    private var refInvY = 0f
    private var refInvZ = 0f
    private var refInvW = 1f

    private var lastGyroTsNs = 0L
    private var accelX = 0f
    private var accelY = 0f
    private var accelZ = 9.81f
    private var hasAccel = false
    private var autoRecentered = false

    @Volatile var biasX = 0f; private set
    @Volatile var biasY = 0f; private set
    @Volatile var biasZ = 0f; private set
    @Volatile var isCalibrating = false; private set
    @Volatile var biasCalibrated = false; private set
    private var calTarget = 60
    private var calCount = 0
    private var calSumX = 0.0
    private var calSumY = 0.0
    private var calSumZ = 0.0

    val calibrationProgress: Float
        get() = if (!isCalibrating) 1f else (calCount.toFloat() / calTarget.coerceAtLeast(1)).coerceIn(0f, 1f)

    fun startCalibration(targetSamples: Int = 60) {
        calTarget = targetSamples.coerceAtLeast(20)
        calCount = 0
        calSumX = 0.0
        calSumY = 0.0
        calSumZ = 0.0
        isCalibrating = true
        biasCalibrated = false
    }

    fun updateAccel(ax: Float, ay: Float, az: Float) {
        accelX = ax
        accelY = ay
        accelZ = az
        hasAccel = true
    }

    fun integrateGyro(gxRad: Float, gyRad: Float, gzRad: Float, timestampNs: Long) {
        if (lastGyroTsNs == 0L) {
            lastGyroTsNs = timestampNs
            return
        }
        val dt = ((timestampNs - lastGyroTsNs) * 1e-9f)
        lastGyroTsNs = timestampNs
        if (dt <= 0f || dt > 0.1f) return

        if (isCalibrating) {
            val mag = sqrt(gxRad * gxRad + gyRad * gyRad + gzRad * gzRad)
            if (mag < 0.35f) {
                calSumX += gxRad
                calSumY += gyRad
                calSumZ += gzRad
                calCount++
                if (calCount >= calTarget) {
                    biasX = (calSumX / calCount).toFloat()
                    biasY = (calSumY / calCount).toFloat()
                    biasZ = (calSumZ / calCount).toFloat()
                    isCalibrating = false
                    biasCalibrated = true
                    recenter()
                }
            }
        }

        // Transform gamepad sensor axes (+X right, +Y forward, +Z up) -> OpenVR (+X right, +Y up, -Z forward)
        val vx = gxRad - biasX
        val vy = gzRad - biasZ
        val vz = -(gyRad - biasY)

        val halfDt = 0.5f * dt
        val qx = rawX
        val qy = rawY
        val qz = rawZ
        val qw = rawW

        var nx = qx + halfDt * (qw * vx + qy * vz - qz * vy)
        var ny = qy + halfDt * (qw * vy - qx * vz + qz * vx)
        var nz = qz + halfDt * (qw * vz + qx * vy - qy * vx)
        var nw = qw + halfDt * (-qx * vx - qy * vy - qz * vz)

        val norm = sqrt(nx * nx + ny * ny + nz * nz + nw * nw).coerceAtLeast(1e-6f)
        nx /= norm; ny /= norm; nz /= norm; nw /= norm

        // Gentle gravity complementary tilt stabilization when accelerometer is near 1g
        if (hasAccel) {
            val avx = accelX
            val avy = accelZ
            val avz = -accelY
            val aMag = sqrt(avx * avx + avy * avy + avz * avz)
            if (aMag in 7.5f..12.2f) {
                val ux = avx / aMag
                val uy = avy / aMag
                val uz = avz / aMag
                // Rotate sensor gravity into current world frame; align smoothly toward world +Y (0, 1, 0)
                val wx = 2f * (nx * nz + nw * ny) * uz + (1f - 2f * (ny * ny + nz * nz)) * ux + 2f * (nx * ny - nw * nz) * uy
                val wy = 2f * (ny * nz - nw * nx) * uz + 2f * (nx * ny + nw * nz) * ux + (1f - 2f * (nx * nx + nz * nz)) * uy
                val wz = (1f - 2f * (nx * nx + ny * ny)) * uz + 2f * (nx * nz - nw * ny) * ux + 2f * (ny * nz + nw * nx) * uy

                // Cross product (worldUp_est x (0,1,0)) = (-wz, 0, wx)
                val dotUp = wy.coerceIn(-1f, 1f)
                val angle = acos(dotUp)
                if (angle > 0.005f) {
                    val cx = -wz
                    val cz = wx
                    val cLen = sqrt(cx * cx + cz * cz)
                    if (cLen > 1e-5f) {
                        val halfCorr = 0.02f * angle * 0.5f
                        val s = sin(halfCorr) / cLen
                        val c = cos(halfCorr)
                        val corr = TrackingMath.multiplyNormalized(
                            cx * s, 0f, cz * s, c,
                            nx, ny, nz, nw
                        )
                        nx = corr[0]; ny = corr[1]; nz = corr[2]; nw = corr[3]
                    }
                }
            }
        }

        rawX = nx; rawY = ny; rawZ = nz; rawW = nw
        if (!autoRecentered) {
            autoRecentered = true
            recenter()
        } else {
            applyRecenter()
        }
    }

    fun setFusedSensorQuaternion(sx: Float, sy: Float, sz: Float, sw: Float) {
        // Rx(-90 deg) transforms Android sensor frame (+Z up) to OpenVR (+Y up, -Z forward)
        val rx = -0.70710677f
        val rw = 0.70710677f
        val vr = TrackingMath.multiplyNormalized(rx, 0f, 0f, rw, sx, sy, sz, sw)
        rawX = vr[0]; rawY = vr[1]; rawZ = vr[2]; rawW = vr[3]
        if (!autoRecentered) {
            autoRecentered = true
            recenter()
        } else {
            applyRecenter()
        }
    }

    fun recenter() {
        val n = sqrt(rawX * rawX + rawY * rawY + rawZ * rawZ + rawW * rawW).coerceAtLeast(1e-6f)
        refInvX = -rawX / n
        refInvY = -rawY / n
        refInvZ = -rawZ / n
        refInvW = rawW / n
        applyRecenter()
    }

    fun reset() {
        lastGyroTsNs = 0L
        autoRecentered = false
        hasAccel = false
        isCalibrating = false
        biasCalibrated = false
        biasX = 0f; biasY = 0f; biasZ = 0f
        rawX = 0f; rawY = 0f; rawZ = 0f; rawW = 1f
        refInvX = 0f; refInvY = 0f; refInvZ = 0f; refInvW = 1f
        quatX = 0f; quatY = 0f; quatZ = 0f; quatW = 1f
    }

    private fun applyRecenter() {
        val out = TrackingMath.multiplyNormalized(refInvX, refInvY, refInvZ, refInvW, rawX, rawY, rawZ, rawW)
        quatX = out[0]; quatY = out[1]; quatZ = out[2]; quatW = out[3]
    }
}

/**
 * Controller Engine managing Bluetooth/USB HID Gamepads, Android 12+ External Gamepad IMUs,
 * and virtual touchscreen controls.
 */
class ControllerEngine {

    private val _state = MutableStateFlow(ControllerState())
    val state: StateFlow<ControllerState> = _state.asStateFlow()

    val imuIntegrator = GamepadImuIntegrator()

    private var activeSensorManager: SensorManager? = null
    private var activeSensorDeviceId: Int = -1
    private var hasFusedGamepadVector: Boolean = false
    private val tempQuat = FloatArray(4)

    private var gyroRateWindowStartMs = 0L
    private var gyroSampleCount = 0
    private var measuredGyroHz = 0
    private var lastGyroUiEmitMs = 0L

    @Volatile private var keyMapping: Map<GamepadInputKey, GamepadVrAction> = GamepadKeyMappings.defaultMap()
    @Volatile private var rawHardwareKeyBits: Int = 0
    @Volatile private var prevMappedRecenterDown: Boolean = false
    var onRecenterAction: (() -> Unit)? = null

    @Volatile var liveCtrlQuatX = 0f; private set
    @Volatile var liveCtrlQuatY = 0f; private set
    @Volatile var liveCtrlQuatZ = 0f; private set
    @Volatile var liveCtrlQuatW = 1f; private set
    @Volatile var isCtrlGyroStreaming = false; private set

    private var inputManager: InputManager? = null
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshConnectedDevices()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshConnectedDevices()
        override fun onInputDeviceChanged(deviceId: Int) = refreshConnectedDevices()
    }

    private val gamepadSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!_state.value.controllersEnabled) return
            val nowMs = SystemClock.elapsedRealtime()
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    imuIntegrator.updateAccel(event.values[0], event.values[1], event.values[2])
                }
                Sensor.TYPE_GAME_ROTATION_VECTOR,
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getQuaternionFromVector(tempQuat, event.values)
                    imuIntegrator.setFusedSensorQuaternion(tempQuat[1], tempQuat[2], tempQuat[3], tempQuat[0])
                    recordGyroSample(nowMs)
                }
                Sensor.TYPE_GYROSCOPE -> {
                    if (!hasFusedGamepadVector) {
                        imuIntegrator.integrateGyro(event.values[0], event.values[1], event.values[2], event.timestamp)
                        recordGyroSample(nowMs)
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun recordGyroSample(nowMs: Long) {
        liveCtrlQuatX = imuIntegrator.quatX
        liveCtrlQuatY = imuIntegrator.quatY
        liveCtrlQuatZ = imuIntegrator.quatZ
        liveCtrlQuatW = imuIntegrator.quatW
        isCtrlGyroStreaming = true

        gyroSampleCount++
        if (gyroRateWindowStartMs == 0L) gyroRateWindowStartMs = nowMs
        val elapsed = nowMs - gyroRateWindowStartMs
        if (elapsed >= 1000L) {
            measuredGyroHz = ((gyroSampleCount * 1000f) / elapsed).roundToInt()
            gyroSampleCount = 0
            gyroRateWindowStartMs = nowMs
        }

        if (nowMs - lastGyroUiEmitMs >= 33L) {
            lastGyroUiEmitMs = nowMs
            val euler = TrackingMath.extractCameraEulerDegrees(liveCtrlQuatX, liveCtrlQuatY, liveCtrlQuatZ, liveCtrlQuatW)
            _state.value = _state.value.copy(
                ctrlGyroActive = true,
                ctrlGyroRateHz = measuredGyroHz,
                ctrlQuatX = liveCtrlQuatX,
                ctrlQuatY = liveCtrlQuatY,
                ctrlQuatZ = liveCtrlQuatZ,
                ctrlQuatW = liveCtrlQuatW,
                ctrlYawDeg = euler[0],
                ctrlPitchDeg = euler[1],
                ctrlRollDeg = euler[2],
                ctrlCalibratingGyro = imuIntegrator.isCalibrating,
                ctrlCalibrationProgress = imuIntegrator.calibrationProgress,
                ctrlGyroCalibrated = imuIntegrator.biasCalibrated
            )
        }
    }

    fun setControllersEnabled(enabled: Boolean) {
        if (!enabled) {
            isCtrlGyroStreaming = false
            _state.value = _state.value.copy(
                controllersEnabled = false,
                touchTriggerPressed = false,
                touchGripPressed = false,
                touchStickX = 0f,
                touchStickY = 0f,
                hardwareButtonMask = 0,
                hardwareLeftStickX = 0f,
                hardwareLeftStickY = 0f,
                hardwareRightStickX = 0f,
                hardwareRightStickY = 0f,
                hardwareLeftTrigger = 0f,
                hardwareRightTrigger = 0f,
                ctrlGyroActive = false
            )
        } else {
            _state.value = _state.value.copy(controllersEnabled = true)
            refreshConnectedDevices()
        }
    }

    fun attachInputManager(context: Context) {
        if (inputManager != null) return
        val im = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return
        inputManager = im
        im.registerInputDeviceListener(deviceListener, null)
        refreshConnectedDevices()
    }

    fun setKeyMapping(mapping: Map<GamepadInputKey, GamepadVrAction>) {
        keyMapping = mapping
        recomputeMappedButtons()
    }

    fun calibrateGamepadGyro(samples: Int = 60) {
        imuIntegrator.startCalibration(samples)
        _state.value = _state.value.copy(
            ctrlCalibratingGyro = true,
            ctrlCalibrationProgress = 0f,
            ctrlGyroCalibrated = false
        )
    }

    fun recenterGamepadGyro() {
        imuIntegrator.recenter()
        liveCtrlQuatX = imuIntegrator.quatX
        liveCtrlQuatY = imuIntegrator.quatY
        liveCtrlQuatZ = imuIntegrator.quatZ
        liveCtrlQuatW = imuIntegrator.quatW
        val euler = TrackingMath.extractCameraEulerDegrees(liveCtrlQuatX, liveCtrlQuatY, liveCtrlQuatZ, liveCtrlQuatW)
        _state.value = _state.value.copy(
            ctrlQuatX = liveCtrlQuatX,
            ctrlQuatY = liveCtrlQuatY,
            ctrlQuatZ = liveCtrlQuatZ,
            ctrlQuatW = liveCtrlQuatW,
            ctrlYawDeg = euler[0],
            ctrlPitchDeg = euler[1],
            ctrlRollDeg = euler[2]
        )
    }

    fun refreshConnectedDevices() {
        val devices = mutableListOf<DetectedController>()
        var gyroDevice: InputDevice? = null

        val deviceIds = runCatching { InputDevice.getDeviceIds() }.getOrDefault(IntArray(0))
        for (id in deviceIds) {
            val dev = InputDevice.getDevice(id) ?: continue
            val src = dev.sources
            val isGamepad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (isGamepad) {
                val devHasGyro = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && deviceExposesImu(dev)
                if (devHasGyro && gyroDevice == null) {
                    gyroDevice = dev
                }
                devices.add(
                    DetectedController(
                        id = dev.id,
                        name = dev.name ?: "Gamepad #$id",
                        descriptor = dev.descriptor ?: "",
                        isBluetoothOrExternal = dev.isExternal,
                        hasGyroSensor = devHasGyro
                    )
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            attachGamepadSensorsApi31(gyroDevice)
        }

        _state.value = _state.value.copy(
            connectedControllers = devices,
            ctrlGyroAvailable = gyroDevice != null,
            ctrlGyroDeviceName = gyroDevice?.name,
            ctrlGyroActive = gyroDevice != null && isCtrlGyroStreaming
        )
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun deviceExposesImu(dev: InputDevice): Boolean {
        return runCatching {
            val sm = dev.sensorManager
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null ||
                sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) != null ||
                sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun attachGamepadSensorsApi31(dev: InputDevice?) {
        if (dev == null) {
            detachGamepadSensors()
            return
        }
        if (dev.id == activeSensorDeviceId && activeSensorManager != null) {
            return
        }
        detachGamepadSensors()

        runCatching {
            val sm = dev.sensorManager
            val gameRot = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
                ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

            hasFusedGamepadVector = (gameRot != null)
            var registered = false
            if (gameRot != null) {
                registered = sm.registerListener(gamepadSensorListener, gameRot, SensorManager.SENSOR_DELAY_FASTEST)
            }
            if (gyro != null) {
                registered = sm.registerListener(gamepadSensorListener, gyro, SensorManager.SENSOR_DELAY_FASTEST) || registered
            }
            if (accel != null) {
                sm.registerListener(gamepadSensorListener, accel, SensorManager.SENSOR_DELAY_GAME)
            }
            if (registered) {
                activeSensorManager = sm
                activeSensorDeviceId = dev.id
                gyroRateWindowStartMs = SystemClock.elapsedRealtime()
                gyroSampleCount = 0
            }
        }
    }

    private fun detachGamepadSensors() {
        runCatching { activeSensorManager?.unregisterListener(gamepadSensorListener) }
        activeSensorManager = null
        activeSensorDeviceId = -1
        hasFusedGamepadVector = false
        isCtrlGyroStreaming = false
        measuredGyroHz = 0
        imuIntegrator.reset()
        liveCtrlQuatX = 0f; liveCtrlQuatY = 0f; liveCtrlQuatZ = 0f; liveCtrlQuatW = 1f
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!_state.value.controllersEnabled) return false
        val src = event.source
        val isGamepadKey = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            KeyEvent.isGamepadButton(event.keyCode)

        if (!isGamepadKey) return false

        val flag = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> NexusProtocol.BTN_A
            KeyEvent.KEYCODE_BUTTON_B -> NexusProtocol.BTN_B
            KeyEvent.KEYCODE_BUTTON_X -> NexusProtocol.BTN_X
            KeyEvent.KEYCODE_BUTTON_Y -> NexusProtocol.BTN_Y
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> NexusProtocol.BTN_TRIGGER
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> NexusProtocol.BTN_GRIP
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT -> NexusProtocol.BTN_MENU
            KeyEvent.KEYCODE_BUTTON_THUMBL -> NexusProtocol.BTN_THUMB_L
            KeyEvent.KEYCODE_BUTTON_THUMBR -> NexusProtocol.BTN_THUMB_R
            KeyEvent.KEYCODE_DPAD_UP -> NexusProtocol.BTN_DPAD_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> NexusProtocol.BTN_DPAD_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> NexusProtocol.BTN_DPAD_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> NexusProtocol.BTN_DPAD_RIGHT
            else -> return false
        }

        val current = _state.value
        val nextRaw = when (event.action) {
            KeyEvent.ACTION_DOWN -> rawHardwareKeyBits or flag
            KeyEvent.ACTION_UP -> rawHardwareKeyBits and flag.inv()
            else -> rawHardwareKeyBits
        }
        rawHardwareKeyBits = nextRaw
        val mapped = applyKeyMapping(nextRaw)

        _state.value = current.copy(
            hardwareButtonMask = mapped,
            lastActiveDeviceName = event.device?.name ?: current.lastActiveDeviceName
        )
        return true
    }

    private fun applyKeyMapping(rawMask: Int): Int {
        var out = 0
        var recenterHeld = false
        val map = keyMapping
        for (input in GamepadInputKey.entries) {
            if ((rawMask and input.rawBit) == 0) continue
            val act = map[input]
            if (act == null) {
                out = out or input.rawBit
            } else if (act == GamepadVrAction.RECENTER) {
                recenterHeld = true
            } else if (act.vrBit > 0) {
                out = out or act.vrBit
            }
        }
        val dpadMask = NexusProtocol.BTN_DPAD_UP or NexusProtocol.BTN_DPAD_DOWN or
            NexusProtocol.BTN_DPAD_LEFT or NexusProtocol.BTN_DPAD_RIGHT
        out = out or (rawMask and dpadMask)

        if (recenterHeld && !prevMappedRecenterDown) {
            onRecenterAction?.invoke()
        }
        prevMappedRecenterDown = recenterHeld
        return out
    }

    private fun recomputeMappedButtons() {
        val current = _state.value
        _state.value = current.copy(hardwareButtonMask = applyKeyMapping(rawHardwareKeyBits))
    }

    fun handleMotionEvent(event: MotionEvent): Boolean {
        if (!_state.value.controllersEnabled) return false
        val isJoystickOrGamepad = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!isJoystickOrGamepad || event.action != MotionEvent.ACTION_MOVE) {
            return false
        }

        val lx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_X))
        val ly = applyDeadzone(-event.getAxisValue(MotionEvent.AXIS_Y)) // Up is +1
        val rx = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Z))
        val ry = applyDeadzone(-event.getAxisValue(MotionEvent.AXIS_RZ))

        val lt = event.getAxisValue(MotionEvent.AXIS_LTRIGGER)
            .coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_BRAKE)).coerceIn(0f, 1f)
        val rt = event.getAxisValue(MotionEvent.AXIS_RTRIGGER)
            .coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_GAS)).coerceIn(0f, 1f)

        val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)

        val dpadFlags = NexusProtocol.BTN_DPAD_UP or NexusProtocol.BTN_DPAD_DOWN or
            NexusProtocol.BTN_DPAD_LEFT or NexusProtocol.BTN_DPAD_RIGHT
        var raw = rawHardwareKeyBits and dpadFlags.inv()
        if (hatY < -0.5f) raw = raw or NexusProtocol.BTN_DPAD_UP
        if (hatY > 0.5f) raw = raw or NexusProtocol.BTN_DPAD_DOWN
        if (hatX < -0.5f) raw = raw or NexusProtocol.BTN_DPAD_LEFT
        if (hatX > 0.5f) raw = raw or NexusProtocol.BTN_DPAD_RIGHT
        rawHardwareKeyBits = raw

        _state.value = _state.value.copy(
            hardwareButtonMask = applyKeyMapping(raw),
            hardwareLeftStickX = lx,
            hardwareLeftStickY = ly,
            hardwareRightStickX = rx,
            hardwareRightStickY = ry,
            hardwareLeftTrigger = lt,
            hardwareRightTrigger = rt,
            lastActiveDeviceName = event.device?.name ?: _state.value.lastActiveDeviceName
        )
        return true
    }

    private fun applyDeadzone(value: Float, threshold: Float = 0.08f): Float {
        return if (abs(value) < threshold) 0f else value.coerceIn(-1f, 1f)
    }

    fun setTouchTrigger(pressed: Boolean) {
        if (!_state.value.controllersEnabled) return
        _state.value = _state.value.copy(touchTriggerPressed = pressed)
    }

    fun setTouchGrip(pressed: Boolean) {
        if (!_state.value.controllersEnabled) return
        _state.value = _state.value.copy(touchGripPressed = pressed)
    }

    fun setTouchStick(x: Float, y: Float) {
        if (!_state.value.controllersEnabled) return
        _state.value = _state.value.copy(
            touchStickX = x.coerceIn(-1f, 1f),
            touchStickY = y.coerceIn(-1f, 1f)
        )
    }
}
