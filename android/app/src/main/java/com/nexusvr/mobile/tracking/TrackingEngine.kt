package com.nexusvr.mobile.tracking

import android.content.Context
import android.view.Surface
import com.nexusvr.mobile.controller.ControllerEngine
import com.nexusvr.mobile.device.TrackingMode
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.protocol.TrackingTelemetryPacket
import com.nexusvr.mobile.sensor.SensorEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

data class TrackingPose(
    val quatX: Float = 0f,
    val quatY: Float = 0f,
    val quatZ: Float = 0f,
    val quatW: Float = 1f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val samplingRateHz: Int = 0,
    val displayRotation: Int = Surface.ROTATION_0,
    val mode: TrackingMode = TrackingMode.GAME_ROTATION_3DOF,
    val isCalibrated: Boolean = true
)

/**
 * 3DoF Tracking Engine with Display-Rotation-Aware Coordinate Remapping,
 * SLERP Smoothing, Quaternion Recentering, and NexusVR Protocol Telemetry builder.
 */
class TrackingEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val sensorEngine: SensorEngine
) {

    private val _pose = MutableStateFlow(TrackingPose())
    val pose: StateFlow<TrackingPose> = _pose.asStateFlow()

    @Volatile private var refInvX = 0f
    @Volatile private var refInvY = 0f
    @Volatile private var refInvZ = 0f
    @Volatile private var refInvW = 1f

    @Volatile private var headX = 0f
    @Volatile private var headY = 0f
    @Volatile private var headZ = 0f
    @Volatile private var headW = 1f

    @Volatile private var hasFilteredSample = false
    @Volatile private var smoothingStrength = 0.15f // 0 = raw, 0.85 = max smoothing
    @Volatile private var currentDisplayRotation: Int = Surface.ROTATION_0
    @Volatile private var recenterCountdownSamples: Int = 8
    @Volatile private var recenterPulsePending: Boolean = false

    private var activeMode = TrackingMode.GAME_ROTATION_3DOF
    private var lastUiUpdateMs = 0L

    init {
        sensorEngine.onHighRateOrientation = { qx, qy, qz, qw, _, _, _, _ ->
            updateOrientation(qx, qy, qz, qw)
        }
    }

    fun setDisplayRotation(rotation: Int) {
        if (rotation != currentDisplayRotation) {
            currentDisplayRotation = rotation
            hasFilteredSample = false
            recenterCountdownSamples = 8
        }
    }

    fun setMode(mode: TrackingMode) {
        activeMode = mode
        sensorEngine.setPreferCompassFusion(mode == TrackingMode.FULL_FUSION_3DOF)
        _pose.value = _pose.value.copy(mode = mode)
    }

    fun setSmoothing(strength: Float) {
        smoothingStrength = strength.coerceIn(0f, 0.85f)
    }

    fun requestRecenterOnNextSample(settleSamples: Int = 8) {
        recenterCountdownSamples = settleSamples.coerceAtLeast(1)
    }

    fun recenter() {
        val rawX = sensorEngine.latestQuatX
        val rawY = sensorEngine.latestQuatY
        val rawZ = sensorEngine.latestQuatZ
        val rawW = sensorEngine.latestQuatW

        val camQuat = TrackingMath.deviceToCameraSpace(rawX, rawY, rawZ, rawW, currentDisplayRotation)
        setReferenceFromCameraQuat(camQuat[0], camQuat[1], camQuat[2], camQuat[3])
        recenterCountdownSamples = 0
        hasFilteredSample = false
        recenterPulsePending = true
        updateOrientation(rawX, rawY, rawZ, rawW)
    }

    fun resetCalibration() {
        recenterCountdownSamples = 0
        hasFilteredSample = false
        refInvX = 0f
        refInvY = 0f
        refInvZ = 0f
        refInvW = 1f
    }

    private fun setReferenceFromCameraQuat(cx: Float, cy: Float, cz: Float, cw: Float) {
        val norm = sqrt(cx * cx + cy * cy + cz * cz + cw * cw).coerceAtLeast(1e-6f)
        refInvX = -cx / norm
        refInvY = -cy / norm
        refInvZ = -cz / norm
        refInvW = cw / norm
    }

    private fun updateOrientation(rawX: Float, rawY: Float, rawZ: Float, rawW: Float) {
        val camQuat = TrackingMath.deviceToCameraSpace(rawX, rawY, rawZ, rawW, currentDisplayRotation)
        val cx = camQuat[0]
        val cy = camQuat[1]
        val cz = camQuat[2]
        val cw = camQuat[3]

        val countdown = recenterCountdownSamples
        if (countdown > 0) {
            val nextCount = countdown - 1
            recenterCountdownSamples = nextCount
            if (nextCount == 0) {
                setReferenceFromCameraQuat(cx, cy, cz, cw)
                hasFilteredSample = false
                recenterPulsePending = true
            }
        }

        val rel = TrackingMath.multiplyNormalized(
            refInvX, refInvY, refInvZ, refInvW,
            cx, cy, cz, cw
        )

        val alpha = 1f - smoothingStrength
        val filtered = if (!hasFilteredSample || alpha >= 0.99f) {
            hasFilteredSample = true
            rel
        } else {
            TrackingMath.slerp(
                headX, headY, headZ, headW,
                rel[0], rel[1], rel[2], rel[3],
                alpha
            )
        }

        headX = filtered[0]
        headY = filtered[1]
        headZ = filtered[2]
        headW = filtered[3]

        val now = System.currentTimeMillis()
        if (now - lastUiUpdateMs >= 33L) {
            lastUiUpdateMs = now
            val euler = TrackingMath.extractCameraEulerDegrees(headX, headY, headZ, headW)

            _pose.value = TrackingPose(
                quatX = headX,
                quatY = headY,
                quatZ = headZ,
                quatW = headW,
                yawDeg = euler[0],
                pitchDeg = euler[1],
                rollDeg = euler[2],
                samplingRateHz = sensorEngine.snapshot.value.samplingRateHz,
                displayRotation = currentDisplayRotation,
                mode = activeMode,
                isCalibrated = true
            )
        }
    }

    fun getGlViewRotationMatrix(outMatrix: FloatArray) {
        TrackingMath.quaternionToGlViewMatrix(headX, headY, headZ, headW, outMatrix)
    }

    /**
     * Packages the calibrated 3DoF head pose and live controller inputs into a 64-byte (or 88-byte with
     * external gamepad gyro) NexusVR Protocol telemetry packet ready for UDP transmission.
     */
    fun buildTelemetryPacket(sequence: Int, controllerEngine: ControllerEngine): TrackingTelemetryPacket {
        val ctrl = controllerEngine.state.value
        val active = ctrl.controllersEnabled
        val ctrlGyroLive = active && controllerEngine.isCtrlGyroStreaming
        val hasRightStick = active && (kotlin.math.abs(ctrl.hardwareRightStickX) > 0.01f ||
            kotlin.math.abs(ctrl.hardwareRightStickY) > 0.01f)
        var flags = NexusProtocol.FLAG_3DOF_VALID
        if (recenterPulsePending) {
            flags = flags or NexusProtocol.FLAG_RECENTER_PULSE
            recenterPulsePending = false
        }
        if (ctrlGyroLive) {
            flags = flags or NexusProtocol.FLAG_CTRL_GYRO_VALID
        }
        return TrackingTelemetryPacket(
            sequence = sequence,
            timestampNs = sensorEngine.latestTimestampNs,
            trackingFlags = flags,
            quatX = headX,
            quatY = headY,
            quatZ = headZ,
            quatW = headW,
            gyroX = sensorEngine.latestGyroX,
            gyroY = sensorEngine.latestGyroY,
            gyroZ = sensorEngine.latestGyroZ,
            buttonMask = if (active) ctrl.buttonMask else 0,
            leftStickX = if (active) (ctrl.effectiveLeftStickX * 32767f).toInt().coerceIn(-32767, 32767).toShort() else 0,
            leftStickY = if (active) (ctrl.effectiveLeftStickY * 32767f).toInt().coerceIn(-32767, 32767).toShort() else 0,
            ctrlQuatX = if (ctrlGyroLive) controllerEngine.liveCtrlQuatX else 0f,
            ctrlQuatY = if (ctrlGyroLive) controllerEngine.liveCtrlQuatY else 0f,
            ctrlQuatZ = if (ctrlGyroLive) controllerEngine.liveCtrlQuatZ else 0f,
            ctrlQuatW = if (ctrlGyroLive) controllerEngine.liveCtrlQuatW else 1f,
            rightStickX = if (active) (ctrl.hardwareRightStickX * 32767f).toInt().coerceIn(-32767, 32767).toShort() else 0,
            rightStickY = if (active) (ctrl.hardwareRightStickY * 32767f).toInt().coerceIn(-32767, 32767).toShort() else 0,
            includeExtendedCtrlPose = ctrlGyroLive || hasRightStick
        )
    }
}

/**
 * Pure JVM-testable 3D quaternion, SLERP, and display-rotation coordinate math for Nexus VR.
 */
object TrackingMath {
    private const val INV_SQRT2 = 0.70710677f

    fun deviceToCameraSpace(
        rawX: Float,
        rawY: Float,
        rawZ: Float,
        rawW: Float,
        displayRotation: Int
    ): FloatArray {
        return when (displayRotation) {
            Surface.ROTATION_90 -> multiplyNormalized(rawX, rawY, rawZ, rawW, 0f, 0f, -INV_SQRT2, INV_SQRT2)
            Surface.ROTATION_180 -> multiplyNormalized(rawX, rawY, rawZ, rawW, 0f, 0f, 1f, 0f)
            Surface.ROTATION_270 -> multiplyNormalized(rawX, rawY, rawZ, rawW, 0f, 0f, INV_SQRT2, INV_SQRT2)
            else -> {
                val n = sqrt(rawX * rawX + rawY * rawY + rawZ * rawZ + rawW * rawW).coerceAtLeast(1e-6f)
                floatArrayOf(rawX / n, rawY / n, rawZ / n, rawW / n)
            }
        }
    }

    fun multiplyNormalized(
        ax: Float, ay: Float, az: Float, aw: Float,
        bx: Float, by: Float, bz: Float, bw: Float
    ): FloatArray {
        val rx = aw * bx + ax * bw + ay * bz - az * by
        val ry = aw * by - ax * bz + ay * bw + az * bx
        val rz = aw * bz + ax * by - ay * bx + az * bw
        val rw = aw * bw - ax * bx - ay * by - az * bz
        val norm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw).coerceAtLeast(1e-6f)
        return floatArrayOf(rx / norm, ry / norm, rz / norm, rw / norm)
    }

    fun slerp(
        ax: Float, ay: Float, az: Float, aw: Float,
        bx: Float, by: Float, bz: Float, bw: Float,
        t: Float
    ): FloatArray {
        var tx = bx
        var ty = by
        var tz = bz
        var tw = bw
        var dot = ax * tx + ay * ty + az * tz + aw * tw

        // Take shortest path across quaternion hypersphere
        if (dot < 0f) {
            dot = -dot
            tx = -tx
            ty = -ty
            tz = -tz
            tw = -tw
        }

        if (dot > 0.9995f) {
            val rx = ax + t * (tx - ax)
            val ry = ay + t * (ty - ay)
            val rz = az + t * (tz - az)
            val rw = aw + t * (tw - aw)
            val norm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw).coerceAtLeast(1e-6f)
            return floatArrayOf(rx / norm, ry / norm, rz / norm, rw / norm)
        }

        val theta0 = acos(dot.coerceIn(-1f, 1f))
        val theta = theta0 * t
        val sinTheta = sin(theta)
        val sinTheta0 = sin(theta0)

        val s0 = kotlin.math.cos(theta) - dot * sinTheta / sinTheta0
        val s1 = sinTheta / sinTheta0

        val rx = s0 * ax + s1 * tx
        val ry = s0 * ay + s1 * ty
        val rz = s0 * az + s1 * tz
        val rw = s0 * aw + s1 * tw
        val norm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw).coerceAtLeast(1e-6f)
        return floatArrayOf(rx / norm, ry / norm, rz / norm, rw / norm)
    }

    fun extractCameraEulerDegrees(x: Float, y: Float, z: Float, w: Float): FloatArray {
        val fx = -2f * (x * z + w * y)
        val fy = -2f * (y * z - w * x)
        val fz = -(1f - 2f * (x * x + y * y))

        val ry = 2f * (x * y + w * z)
        val uy = 1f - 2f * (x * x + z * z)

        val pitchDeg = Math.toDegrees(asin(fy.coerceIn(-1f, 1f)).toDouble()).toFloat()
        val yawDeg = Math.toDegrees(atan2(fx, -fz).toDouble()).toFloat()
        val rollDeg = -Math.toDegrees(atan2(ry, uy).toDouble()).toFloat()

        return floatArrayOf(yawDeg, pitchDeg, rollDeg)
    }

    fun quaternionToGlViewMatrix(x: Float, y: Float, z: Float, w: Float, outMatrix: FloatArray) {
        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val yz = y * z
        val wx = w * x
        val wy = w * y
        val wz = w * z

        outMatrix[0] = 1f - 2f * (yy + zz)
        outMatrix[1] = 2f * (xy - wz)
        outMatrix[2] = 2f * (xz + wy)
        outMatrix[3] = 0f

        outMatrix[4] = 2f * (xy + wz)
        outMatrix[5] = 1f - 2f * (xx + zz)
        outMatrix[6] = 2f * (yz - wx)
        outMatrix[7] = 0f

        outMatrix[8] = 2f * (xz - wy)
        outMatrix[9] = 2f * (yz + wx)
        outMatrix[10] = 1f - 2f * (xx + yy)
        outMatrix[11] = 0f

        outMatrix[12] = 0f
        outMatrix[13] = 0f
        outMatrix[14] = 0f
        outMatrix[15] = 1f
    }
}
