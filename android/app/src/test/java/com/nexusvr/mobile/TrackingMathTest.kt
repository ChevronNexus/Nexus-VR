package com.nexusvr.mobile

import android.view.Surface
import com.nexusvr.mobile.tracking.TrackingMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TrackingMathTest {

    private fun axisAngleQuat(ax: Float, ay: Float, az: Float, deg: Float): FloatArray {
        val halfRad = Math.toRadians(deg.toDouble()) * 0.5
        val s = sin(halfRad).toFloat()
        val c = cos(halfRad).toFloat()
        return floatArrayOf(ax * s, ay * s, az * s, c)
    }

    private fun transformPointByViewMatrix(m: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        // Column-major 4x4 * (x, y, z, 1)
        val ox = m[0] * x + m[4] * y + m[8] * z + m[12]
        val oy = m[1] * x + m[5] * y + m[9] * z + m[13]
        val oz = m[2] * x + m[6] * y + m[10] * z + m[14]
        return floatArrayOf(ox, oy, oz)
    }

    @Test
    fun portrait_pitchUp_movesWorldDownAndZeroYaw() {
        // Portrait ROTATION_0: pitching head UP is +30 deg around +X_dev
        val raw = axisAngleQuat(1f, 0f, 0f, 30f)
        val cam = TrackingMath.deviceToCameraSpace(raw[0], raw[1], raw[2], raw[3], Surface.ROTATION_0)
        val euler = TrackingMath.extractCameraEulerDegrees(cam[0], cam[1], cam[2], cam[3])

        assertEquals(0f, euler[0], 0.1f)   // Yaw
        assertEquals(30f, euler[1], 0.1f)  // Pitch (+30 Up)
        assertEquals(0f, euler[2], 0.1f)   // Roll

        val mat = FloatArray(16)
        TrackingMath.quaternionToGlViewMatrix(cam[0], cam[1], cam[2], cam[3], mat)
        val p = transformPointByViewMatrix(mat, 0f, 0f, -3f)
        assertEquals(0f, p[0], 0.01f)
        assertTrue("World cube must move down on screen when looking up", p[1] < -1.4f)
    }

    @Test
    fun landscape90_pitchUp_movesWorldDownAndDoesNotYaw() {
        // Landscape ROTATION_90 (top of phone on left):
        // Screen Right is -Y_dev, so pitching head UP (+30 deg) rotates -30 deg around +Y_dev
        val rawPitchUp = axisAngleQuat(0f, -1f, 0f, 30f)
        val refCam = TrackingMath.deviceToCameraSpace(0f, 0f, 0f, 1f, Surface.ROTATION_90)
        val curCam = TrackingMath.deviceToCameraSpace(
            rawPitchUp[0], rawPitchUp[1], rawPitchUp[2], rawPitchUp[3], Surface.ROTATION_90
        )

        val rel = TrackingMath.multiplyNormalized(
            -refCam[0], -refCam[1], -refCam[2], refCam[3],
            curCam[0], curCam[1], curCam[2], curCam[3]
        )
        val euler = TrackingMath.extractCameraEulerDegrees(rel[0], rel[1], rel[2], rel[3])

        assertEquals(0f, euler[0], 0.1f)   // Yaw MUST be 0 (not turning left/right!)
        assertEquals(30f, euler[1], 0.1f)  // Pitch MUST be +30 Up
        assertEquals(0f, euler[2], 0.1f)

        val mat = FloatArray(16)
        TrackingMath.quaternionToGlViewMatrix(rel[0], rel[1], rel[2], rel[3], mat)
        val p = transformPointByViewMatrix(mat, 0f, 0f, -3f)
        assertEquals(0f, p[0], 0.01f)
        assertTrue("World cube must move down on screen when looking up in landscape", p[1] < -1.4f)
    }

    @Test
    fun landscape90_turnRight_yawsRightAndMovesWorldLeft() {
        // Landscape ROTATION_90: Screen Up is +X_dev, so turning head RIGHT rotates -30 deg around +X_dev
        val rawTurnRight = axisAngleQuat(1f, 0f, 0f, -30f)
        val refCam = TrackingMath.deviceToCameraSpace(0f, 0f, 0f, 1f, Surface.ROTATION_90)
        val curCam = TrackingMath.deviceToCameraSpace(
            rawTurnRight[0], rawTurnRight[1], rawTurnRight[2], rawTurnRight[3], Surface.ROTATION_90
        )

        val rel = TrackingMath.multiplyNormalized(
            -refCam[0], -refCam[1], -refCam[2], refCam[3],
            curCam[0], curCam[1], curCam[2], curCam[3]
        )
        val euler = TrackingMath.extractCameraEulerDegrees(rel[0], rel[1], rel[2], rel[3])

        assertEquals(30f, euler[0], 0.1f)  // Yaw +30 Right
        assertEquals(0f, euler[1], 0.1f)   // Pitch 0
        assertEquals(0f, euler[2], 0.1f)

        val mat = FloatArray(16)
        TrackingMath.quaternionToGlViewMatrix(rel[0], rel[1], rel[2], rel[3], mat)
        val p = transformPointByViewMatrix(mat, 0f, 0f, -3f)
        assertTrue("World cube must move left on screen when turning head right", p[0] < -1.4f)
        assertEquals(0f, p[1], 0.01f)
    }

    @Test
    fun reverseLandscape270_pitchUp_movesWorldDownAndZeroYaw() {
        // Reverse Landscape ROTATION_270 (top of phone on right):
        // Screen Right is +Y_dev, so pitching head UP rotates +30 deg around +Y_dev
        val rawPitchUp = axisAngleQuat(0f, 1f, 0f, 30f)
        val refCam = TrackingMath.deviceToCameraSpace(0f, 0f, 0f, 1f, Surface.ROTATION_270)
        val curCam = TrackingMath.deviceToCameraSpace(
            rawPitchUp[0], rawPitchUp[1], rawPitchUp[2], rawPitchUp[3], Surface.ROTATION_270
        )

        val rel = TrackingMath.multiplyNormalized(
            -refCam[0], -refCam[1], -refCam[2], refCam[3],
            curCam[0], curCam[1], curCam[2], curCam[3]
        )
        val euler = TrackingMath.extractCameraEulerDegrees(rel[0], rel[1], rel[2], rel[3])

        assertEquals(0f, euler[0], 0.1f)
        assertEquals(30f, euler[1], 0.1f)
        assertEquals(0f, euler[2], 0.1f)
    }

    @Test
    fun recenterFromArbitraryUprightHeadsetPose_preservesCleanPitchAndYaw() {
        // Simulate phone held upright in VR headset (pitched +90 around X, yawed +45 around world Z)
        val qYawWorld = axisAngleQuat(0f, 0f, 1f, 45f)
        val qUpright = axisAngleQuat(1f, 0f, 0f, 90f)
        val qRefRaw = TrackingMath.multiplyNormalized(
            qYawWorld[0], qYawWorld[1], qYawWorld[2], qYawWorld[3],
            qUpright[0], qUpright[1], qUpright[2], qUpright[3]
        )
        val refCam = TrackingMath.deviceToCameraSpace(
            qRefRaw[0], qRefRaw[1], qRefRaw[2], qRefRaw[3], Surface.ROTATION_90
        )

        // Now user pitches head UP by +25 deg in Landscape (around -Y_dev)
        val localPitchUp = axisAngleQuat(0f, -1f, 0f, 25f)
        val qCurRaw = TrackingMath.multiplyNormalized(
            qRefRaw[0], qRefRaw[1], qRefRaw[2], qRefRaw[3],
            localPitchUp[0], localPitchUp[1], localPitchUp[2], localPitchUp[3]
        )
        val curCam = TrackingMath.deviceToCameraSpace(
            qCurRaw[0], qCurRaw[1], qCurRaw[2], qCurRaw[3], Surface.ROTATION_90
        )

        val rel = TrackingMath.multiplyNormalized(
            -refCam[0], -refCam[1], -refCam[2], refCam[3],
            curCam[0], curCam[1], curCam[2], curCam[3]
        )
        val euler = TrackingMath.extractCameraEulerDegrees(rel[0], rel[1], rel[2], rel[3])

        assertEquals(0f, euler[0], 0.1f)
        assertEquals(25f, euler[1], 0.1f)
        assertEquals(0f, euler[2], 0.1f)
    }

    @Test
    fun slerp_interpolatesMidpointAlongShortestPath() {
        val q0 = axisAngleQuat(0f, 1f, 0f, 0f)
        val q1 = axisAngleQuat(0f, 1f, 0f, 60f)
        // Negated q1 represents the identical 3D rotation in the antipodal hemisphere
        val mid = TrackingMath.slerp(
            q0[0], q0[1], q0[2], q0[3],
            -q1[0], -q1[1], -q1[2], -q1[3],
            0.5f
        )
        val euler = TrackingMath.extractCameraEulerDegrees(mid[0], mid[1], mid[2], mid[3])
        assertEquals(-30f, euler[0], 0.2f)
        assertEquals(0f, euler[1], 0.1f)
    }
}
