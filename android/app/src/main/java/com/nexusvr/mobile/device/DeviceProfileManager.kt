package com.nexusvr.mobile.device

import android.content.Context
import android.os.Build
import com.nexusvr.mobile.protocol.NexusProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LensPreset(
    val displayName: String,
    val defaultIpdMm: Float,
    val defaultK1: Float,
    val defaultK2: Float,
    val defaultScale: Float
) {
    CARDBOARD_STANDARD("Cardboard Standard", 63.5f, 0.22f, 0.24f, 0.92f),
    WIDE_FOV("Wide-FOV Headset (BOBOVR)", 64.0f, 0.34f, 0.18f, 0.88f),
    LOW_DISTORTION("Aspheric / Low Distortion", 63.0f, 0.10f, 0.06f, 0.96f),
    CUSTOM("Custom Profile", 63.5f, 0.22f, 0.24f, 0.92f)
}

enum class TrackingMode(val displayName: String, val description: String) {
    GAME_ROTATION_3DOF(
        "3DoF Game Rotation",
        "Gyro + Accel fusion without magnetometer interference"
    ),
    FULL_FUSION_3DOF(
        "3DoF + Compass Heading",
        "Includes magnetometer for absolute north reference"
    ),
    FUTURE_6DOF(
        "6DoF Optical (Future)",
        "Reserved for ARCore / Camera positional tracking"
    )
}

enum class VideoCodecPreference(val mimeType: String, val label: String) {
    H264("video/avc", "H.264 (AVC)"),
    HEVC("video/hevc", "H.265 (HEVC)"),
    AV1("video/av01", "AV1")
}

enum class TargetResolution(val label: String, val width: Int, val height: Int) {
    RES_1080P("1920 x 1080 (Fast)", 1920, 1080),
    RES_1440P("2560 x 1440 (Crisp)", 2560, 1440),
    RES_NATIVE("Native Panel", 0, 0)
}

enum class BufferStrategy(val label: String) {
    ZERO_FRAME("Ultra-Low Latency (0-Frame)"),
    BALANCED("Balanced Smoothness (1-Frame)")
}

enum class ControllerMapping(val label: String) {
    TOUCH_VIRTUAL("Touch Virtual + Pointer"),
    OCULUS_TOUCH_SIM("Dual Oculus Touch Emulation"),
    GAMEPAD_PASSTHROUGH("Standard Gamepad Passthrough")
}

enum class PointerHand(val code: Int, val label: String) {
    RIGHT(0, "Right Controller"),
    LEFT(1, "Left Controller"),
    GAZE(2, "HMD Gaze")
}

enum class VrDisplayOrientation(val label: String) {
    SENSOR_LANDSCAPE("Auto Sensor"),
    LANDSCAPE("Standard Landscape"),
    REVERSE_LANDSCAPE("Reverse Landscape")
}

enum class VrRenderScale(val label: String, val factor: Float) {
    PERF_075("0.75x Perf", 0.75f),
    NATIVE_100("1.0x Balanced", 1.0f),
    SUPER_125("1.25x Crisp", 1.25f)
}

enum class ReceivingFpsCap(val fps: Int, val label: String) {
    AUTO(0, "Auto (Match Display)"),
    FPS_60(60, "60 FPS"),
    FPS_90(90, "90 FPS"),
    FPS_120(120, "120 FPS")
}

enum class GamepadInputKey(val shortLabel: String, val fullLabel: String, val rawBit: Int) {
    BTN_A("A", "Button A", NexusProtocol.BTN_A),
    BTN_B("B", "Button B", NexusProtocol.BTN_B),
    BTN_X("X", "Button X", NexusProtocol.BTN_X),
    BTN_Y("Y", "Button Y", NexusProtocol.BTN_Y),
    BTN_RT("R1/ZR", "Right Trigger / R1", NexusProtocol.BTN_TRIGGER),
    BTN_LT("L1/ZL", "Left Grip / L1", NexusProtocol.BTN_GRIP),
    BTN_MENU("Menu", "Start / Menu", NexusProtocol.BTN_MENU),
    BTN_L3("L3", "Left Stick Click", NexusProtocol.BTN_THUMB_L),
    BTN_R3("R3", "Right Stick Click", NexusProtocol.BTN_THUMB_R)
}

enum class GamepadVrAction(val label: String, val vrBit: Int, val shortTag: String) {
    TRIGGER("VR Trigger", NexusProtocol.BTN_TRIGGER, "TRG"),
    GRIP("VR Grip", NexusProtocol.BTN_GRIP, "GRP"),
    VR_A("VR A", NexusProtocol.BTN_A, "VR A"),
    VR_B("VR B", NexusProtocol.BTN_B, "VR B"),
    VR_X("VR X", NexusProtocol.BTN_X, "VR X"),
    VR_Y("VR Y", NexusProtocol.BTN_Y, "VR Y"),
    MENU("VR Menu", NexusProtocol.BTN_MENU, "MENU"),
    THUMB_L("VR L3", NexusProtocol.BTN_THUMB_L, "L3"),
    THUMB_R("VR R3", NexusProtocol.BTN_THUMB_R, "R3"),
    RECENTER("Recenter VR", -1, "REC"),
    NONE("None", 0, "OFF")
}

enum class GamepadKeyMappingPreset(val label: String) {
    STANDARD("Standard VR"),
    SWAP_TRIGGER_GRIP("Swap Trigger / Grip"),
    SWAP_AB_XY("Swap A/B <-> X/Y"),
    ONE_HAND_RIGHT("One-Hand (Y=Recenter)")
}

object GamepadKeyMappings {
    fun defaultMap(): Map<GamepadInputKey, GamepadVrAction> = mapOf(
        GamepadInputKey.BTN_A to GamepadVrAction.VR_A,
        GamepadInputKey.BTN_B to GamepadVrAction.VR_B,
        GamepadInputKey.BTN_X to GamepadVrAction.VR_X,
        GamepadInputKey.BTN_Y to GamepadVrAction.VR_Y,
        GamepadInputKey.BTN_RT to GamepadVrAction.TRIGGER,
        GamepadInputKey.BTN_LT to GamepadVrAction.GRIP,
        GamepadInputKey.BTN_MENU to GamepadVrAction.MENU,
        GamepadInputKey.BTN_L3 to GamepadVrAction.THUMB_L,
        GamepadInputKey.BTN_R3 to GamepadVrAction.THUMB_R
    )

    fun preset(preset: GamepadKeyMappingPreset): Map<GamepadInputKey, GamepadVrAction> {
        val base = defaultMap().toMutableMap()
        when (preset) {
            GamepadKeyMappingPreset.STANDARD -> Unit
            GamepadKeyMappingPreset.SWAP_TRIGGER_GRIP -> {
                base[GamepadInputKey.BTN_RT] = GamepadVrAction.GRIP
                base[GamepadInputKey.BTN_LT] = GamepadVrAction.TRIGGER
            }
            GamepadKeyMappingPreset.SWAP_AB_XY -> {
                base[GamepadInputKey.BTN_A] = GamepadVrAction.VR_X
                base[GamepadInputKey.BTN_B] = GamepadVrAction.VR_Y
                base[GamepadInputKey.BTN_X] = GamepadVrAction.VR_A
                base[GamepadInputKey.BTN_Y] = GamepadVrAction.VR_B
            }
            GamepadKeyMappingPreset.ONE_HAND_RIGHT -> {
                base[GamepadInputKey.BTN_Y] = GamepadVrAction.RECENTER
            }
        }
        return base
    }

    fun encode(map: Map<GamepadInputKey, GamepadVrAction>): String =
        GamepadInputKey.entries.joinToString(",") { key ->
            val act = map[key] ?: defaultMap()[key]!!
            "${key.name}=${act.name}"
        }

    fun decode(raw: String?): Map<GamepadInputKey, GamepadVrAction> {
        val out = defaultMap().toMutableMap()
        if (raw.isNullOrBlank()) return out
        raw.split(",").forEach { entry ->
            val parts = entry.split("=")
            if (parts.size == 2) {
                val k = GamepadInputKey.entries.find { it.name == parts[0].trim() }
                val v = GamepadVrAction.entries.find { it.name == parts[1].trim() }
                if (k != null && v != null) out[k] = v
            }
        }
        return out
    }
}

data class NexusConfig(
    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val pcHostIp: String = "192.168.42.129",
    val controlPort: Int = NexusProtocol.DEFAULT_CONTROL_PORT,
    val trackingPort: Int = NexusProtocol.DEFAULT_TRACKING_PORT,
    val videoPort: Int = NexusProtocol.DEFAULT_VIDEO_PORT,
    val lensPreset: LensPreset = LensPreset.CARDBOARD_STANDARD,
    val ipdMm: Float = 63.5f,
    val distortionK1: Float = 0.22f,
    val distortionK2: Float = 0.24f,
    val viewportScale: Float = 0.92f,
    val trackingMode: TrackingMode = TrackingMode.GAME_ROTATION_3DOF,
    val trackingSmoothing: Float = 0.15f,
    val gyroBiasX: Float = 0f,
    val gyroBiasY: Float = 0f,
    val gyroBiasZ: Float = 0f,
    val codecPreference: VideoCodecPreference = VideoCodecPreference.HEVC,
    val targetResolution: TargetResolution = TargetResolution.RES_1440P,
    val targetBitrateMbps: Int = 65,
    val bufferStrategy: BufferStrategy = BufferStrategy.ZERO_FRAME,
    val virtualTouchOverlayEnabled: Boolean = true,
    val controllersEnabled: Boolean = true,
    val stickPointerFallbackEnabled: Boolean = true,
    val controllerMapping: ControllerMapping = ControllerMapping.OCULUS_TOUCH_SIM,
    val defaultPointerHand: PointerHand = PointerHand.RIGHT,
    val gamepadKeyMap: Map<GamepadInputKey, GamepadVrAction> = GamepadKeyMappings.defaultMap(),
    val targetRefreshRateHz: Int = 90,
    val receivingFpsCap: ReceivingFpsCap = ReceivingFpsCap.AUTO,
    val vrDisplayOrientation: VrDisplayOrientation = VrDisplayOrientation.SENSOR_LANDSCAPE,
    val vrRenderScale: VrRenderScale = VrRenderScale.NATIVE_100,
    val maxBrightnessInVr: Boolean = false,
    val showVrHudByDefault: Boolean = true,
    val dropLateFrames: Boolean = true,
    val lowLatencyDecoder: Boolean = true,
    val keepScreenAwake: Boolean = true,
    val trueBlackAmoledMode: Boolean = true
)

class DeviceProfileManager(context: Context) {
    private val prefs = context.getSharedPreferences("nexus_vr_profile", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<NexusConfig> = _config.asStateFlow()

    private fun loadConfig(): NexusConfig {
        val presetName = prefs.getString("lens_preset", LensPreset.CARDBOARD_STANDARD.name)
        val preset = LensPreset.entries.find { it.name == presetName } ?: LensPreset.CARDBOARD_STANDARD
        val trackingName = prefs.getString("tracking_mode", TrackingMode.GAME_ROTATION_3DOF.name)
        val tracking = TrackingMode.entries.find { it.name == trackingName } ?: TrackingMode.GAME_ROTATION_3DOF
        val codecName = prefs.getString("codec_pref", VideoCodecPreference.HEVC.name)
        val codec = VideoCodecPreference.entries.find { it.name == codecName } ?: VideoCodecPreference.HEVC
        val resName = prefs.getString("target_res", TargetResolution.RES_1440P.name)
        val res = TargetResolution.entries.find { it.name == resName } ?: TargetResolution.RES_1440P
        val bufName = prefs.getString("buffer_strategy", BufferStrategy.ZERO_FRAME.name)
        val buf = BufferStrategy.entries.find { it.name == bufName } ?: BufferStrategy.ZERO_FRAME
        val mapName = prefs.getString("controller_mapping", ControllerMapping.OCULUS_TOUCH_SIM.name)
        val map = ControllerMapping.entries.find { it.name == mapName } ?: ControllerMapping.OCULUS_TOUCH_SIM
        val ptrName = prefs.getString("default_pointer_hand", PointerHand.RIGHT.name)
        val ptr = PointerHand.entries.find { it.name == ptrName } ?: PointerHand.RIGHT
        val orientName = prefs.getString("vr_orient", VrDisplayOrientation.SENSOR_LANDSCAPE.name)
        val orient = VrDisplayOrientation.entries.find { it.name == orientName } ?: VrDisplayOrientation.SENSOR_LANDSCAPE
        val scaleName = prefs.getString("vr_render_scale", VrRenderScale.NATIVE_100.name)
        val rScale = VrRenderScale.entries.find { it.name == scaleName } ?: VrRenderScale.NATIVE_100
        val fpsCapName = prefs.getString("rx_fps_cap", ReceivingFpsCap.AUTO.name)
        val fpsCap = ReceivingFpsCap.entries.find { it.name == fpsCapName } ?: ReceivingFpsCap.AUTO
        val keyMap = GamepadKeyMappings.decode(prefs.getString("gamepad_key_map", null))

        return NexusConfig(
            pcHostIp = prefs.getString("pc_host_ip", "192.168.42.129") ?: "192.168.42.129",
            controlPort = prefs.getInt("control_port", NexusProtocol.DEFAULT_CONTROL_PORT),
            trackingPort = prefs.getInt("tracking_port", NexusProtocol.DEFAULT_TRACKING_PORT),
            videoPort = prefs.getInt("video_port", NexusProtocol.DEFAULT_VIDEO_PORT),
            lensPreset = preset,
            ipdMm = prefs.getFloat("ipd_mm", preset.defaultIpdMm),
            distortionK1 = prefs.getFloat("k1", preset.defaultK1),
            distortionK2 = prefs.getFloat("k2", preset.defaultK2),
            viewportScale = prefs.getFloat("viewport_scale", preset.defaultScale),
            trackingMode = tracking,
            trackingSmoothing = prefs.getFloat("tracking_smoothing", 0.15f),
            gyroBiasX = prefs.getFloat("gyro_bias_x", 0f),
            gyroBiasY = prefs.getFloat("gyro_bias_y", 0f),
            gyroBiasZ = prefs.getFloat("gyro_bias_z", 0f),
            codecPreference = codec,
            targetResolution = res,
            targetBitrateMbps = prefs.getInt("bitrate_mbps", 65),
            bufferStrategy = buf,
            virtualTouchOverlayEnabled = prefs.getBoolean("touch_overlay", true),
            controllersEnabled = prefs.getBoolean("controllers_enabled", true),
            stickPointerFallbackEnabled = prefs.getBoolean("stick_pointer_aim", true),
            controllerMapping = map,
            defaultPointerHand = ptr,
            gamepadKeyMap = keyMap,
            targetRefreshRateHz = prefs.getInt("refresh_hz", 90),
            receivingFpsCap = fpsCap,
            vrDisplayOrientation = orient,
            vrRenderScale = rScale,
            maxBrightnessInVr = prefs.getBoolean("vr_max_brightness", false),
            showVrHudByDefault = prefs.getBoolean("vr_show_hud", true),
            dropLateFrames = prefs.getBoolean("drop_late_frames", true),
            lowLatencyDecoder = prefs.getBoolean("low_latency_decoder", true),
            keepScreenAwake = prefs.getBoolean("keep_awake", true),
            trueBlackAmoledMode = prefs.getBoolean("true_black", true)
        )
    }

    fun update(transform: (NexusConfig) -> NexusConfig) {
        _config.update { current ->
            val next = transform(current)
            saveConfig(next)
            next
        }
    }

    fun applyLensPreset(preset: LensPreset) {
        update {
            if (preset == LensPreset.CUSTOM) {
                it.copy(lensPreset = preset)
            } else {
                it.copy(
                    lensPreset = preset,
                    ipdMm = preset.defaultIpdMm,
                    distortionK1 = preset.defaultK1,
                    distortionK2 = preset.defaultK2,
                    viewportScale = preset.defaultScale
                )
            }
        }
    }

    fun resetDefaults() {
        prefs.edit().clear().apply()
        _config.value = NexusConfig()
    }

    private fun saveConfig(cfg: NexusConfig) {
        prefs.edit()
            .putString("pc_host_ip", cfg.pcHostIp)
            .putInt("control_port", cfg.controlPort)
            .putInt("tracking_port", cfg.trackingPort)
            .putInt("video_port", cfg.videoPort)
            .putString("lens_preset", cfg.lensPreset.name)
            .putFloat("ipd_mm", cfg.ipdMm)
            .putFloat("k1", cfg.distortionK1)
            .putFloat("k2", cfg.distortionK2)
            .putFloat("viewport_scale", cfg.viewportScale)
            .putString("tracking_mode", cfg.trackingMode.name)
            .putFloat("tracking_smoothing", cfg.trackingSmoothing)
            .putFloat("gyro_bias_x", cfg.gyroBiasX)
            .putFloat("gyro_bias_y", cfg.gyroBiasY)
            .putFloat("gyro_bias_z", cfg.gyroBiasZ)
            .putString("codec_pref", cfg.codecPreference.name)
            .putString("target_res", cfg.targetResolution.name)
            .putInt("bitrate_mbps", cfg.targetBitrateMbps)
            .putString("buffer_strategy", cfg.bufferStrategy.name)
            .putBoolean("touch_overlay", cfg.virtualTouchOverlayEnabled)
            .putBoolean("controllers_enabled", cfg.controllersEnabled)
            .putBoolean("stick_pointer_aim", cfg.stickPointerFallbackEnabled)
            .putString("controller_mapping", cfg.controllerMapping.name)
            .putString("default_pointer_hand", cfg.defaultPointerHand.name)
            .putString("gamepad_key_map", GamepadKeyMappings.encode(cfg.gamepadKeyMap))
            .putInt("refresh_hz", cfg.targetRefreshRateHz)
            .putString("rx_fps_cap", cfg.receivingFpsCap.name)
            .putString("vr_orient", cfg.vrDisplayOrientation.name)
            .putString("vr_render_scale", cfg.vrRenderScale.name)
            .putBoolean("vr_max_brightness", cfg.maxBrightnessInVr)
            .putBoolean("vr_show_hud", cfg.showVrHudByDefault)
            .putBoolean("drop_late_frames", cfg.dropLateFrames)
            .putBoolean("low_latency_decoder", cfg.lowLatencyDecoder)
            .putBoolean("keep_awake", cfg.keepScreenAwake)
            .putBoolean("true_black", cfg.trueBlackAmoledMode)
            .apply()
    }
}
