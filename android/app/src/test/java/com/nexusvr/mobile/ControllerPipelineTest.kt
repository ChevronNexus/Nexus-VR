package com.nexusvr.mobile

import com.nexusvr.mobile.controller.ControllerEngine
import com.nexusvr.mobile.controller.ControllerState
import com.nexusvr.mobile.controller.GamepadImuIntegrator
import com.nexusvr.mobile.device.GamepadInputKey
import com.nexusvr.mobile.device.GamepadKeyMappingPreset
import com.nexusvr.mobile.device.GamepadKeyMappings
import com.nexusvr.mobile.device.GamepadVrAction
import com.nexusvr.mobile.protocol.NexusProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ControllerPipelineTest {

    @Test
    fun controllerState_combinesTouchAndHardwareFlags() {
        val state = ControllerState(
            touchTriggerPressed = true,
            touchGripPressed = false,
            hardwareButtonMask = NexusProtocol.BTN_A or NexusProtocol.BTN_MENU,
            hardwareLeftTrigger = 0.8f,
            hardwareLeftStickX = 0.5f,
            hardwareLeftStickY = -0.25f
        )

        val expectedMask = NexusProtocol.BTN_TRIGGER or
            NexusProtocol.BTN_GRIP or
            NexusProtocol.BTN_A or
            NexusProtocol.BTN_MENU

        assertEquals(expectedMask, state.buttonMask)
        val labels = state.formatActiveButtons()
        assertTrue(labels.contains("Trigger"))
        assertTrue(labels.contains("Grip"))
        assertTrue(labels.contains("A"))
        assertTrue(labels.contains("Menu"))
        assertEquals(0.5f, state.effectiveLeftStickX, 1e-5f)
        assertEquals(-0.25f, state.effectiveLeftStickY, 1e-5f)
    }

    @Test
    fun gamepadImuIntegrator_integratesYawAndRecentersCleanly() {
        val imu = GamepadImuIntegrator()
        // First sample establishes baseline timestamp and auto-recenters
        imu.integrateGyro(0f, 0f, 0f, 1_000_000_000L)
        imu.integrateGyro(0f, 0f, 1.0f, 1_010_000_000L)
        // Rotate around gamepad Z (+Y VR yaw) at 1 rad/s for 0.5s (~28.6 deg)
        for (i in 2..51) {
            imu.integrateGyro(0f, 0f, 1.0f, 1_000_000_000L + i * 10_000_000L)
        }
        assertTrue(abs(imu.quatY) > 0.20f)
        assertTrue(imu.quatW < 0.99f)

        imu.recenter()
        assertEquals(0f, imu.quatX, 1e-4f)
        assertEquals(0f, imu.quatY, 1e-4f)
        assertEquals(0f, imu.quatZ, 1e-4f)
        assertEquals(1f, imu.quatW, 1e-4f)
    }

    @Test
    fun controllerEngine_disablingControllersClearsState() {
        val engine = ControllerEngine()
        engine.setTouchTrigger(true)
        engine.setTouchGrip(true)
        engine.setTouchStick(0.8f, -0.4f)
        assertTrue(engine.state.value.buttonMask != 0)

        engine.setControllersEnabled(false)
        assertEquals(false, engine.state.value.controllersEnabled)
        assertEquals(0, engine.state.value.buttonMask)
        assertEquals(0f, engine.state.value.effectiveLeftStickX, 1e-5f)

        engine.setControllersEnabled(true)
        assertEquals(true, engine.state.value.controllersEnabled)
    }

    @Test
    fun gamepadImuIntegrator_calibratesRestingBiasAndRemovesDrift() {
        val imu = GamepadImuIntegrator()
        imu.startCalibration(targetSamples = 20)
        assertTrue(imu.isCalibrating)

        // Feed resting samples with 0.08 rad/s drift on Z
        var ts = 1_000_000_000L
        for (i in 0..21) {
            ts += 10_000_000L
            imu.integrateGyro(0f, 0f, 0.08f, ts)
        }
        assertTrue(!imu.isCalibrating)
        assertTrue(imu.biasCalibrated)
        assertEquals(0.08f, imu.biasZ, 1e-3f)

        // Further stationary noisy samples at 0.08 rad/s must remain near identity quaternion
        for (i in 0..20) {
            ts += 10_000_000L
            imu.integrateGyro(0f, 0f, 0.08f, ts)
        }
        assertTrue(abs(imu.quatY) < 0.01f)
    }

    @Test
    fun gamepadKeyMappings_encodeDecodeAndSwapPresetWork() {
        val swap = GamepadKeyMappings.preset(GamepadKeyMappingPreset.SWAP_TRIGGER_GRIP).toMutableMap()
        swap[GamepadInputKey.BTN_Y] = GamepadVrAction.RECENTER
        val decoded = GamepadKeyMappings.decode(GamepadKeyMappings.encode(swap))
        assertEquals(GamepadVrAction.GRIP, decoded[GamepadInputKey.BTN_RT])
        assertEquals(GamepadVrAction.TRIGGER, decoded[GamepadInputKey.BTN_LT])
        assertEquals(GamepadVrAction.RECENTER, decoded[GamepadInputKey.BTN_Y])
    }
}
