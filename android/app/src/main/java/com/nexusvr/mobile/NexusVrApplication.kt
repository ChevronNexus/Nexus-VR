package com.nexusvr.mobile

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.nexusvr.mobile.controller.ControllerEngine
import com.nexusvr.mobile.device.DeviceProfileManager
import com.nexusvr.mobile.device.TrackingMode
import com.nexusvr.mobile.media.MediaCapabilityEngine
import com.nexusvr.mobile.media.NexusMediaReceiver
import com.nexusvr.mobile.network.NexusConnectionEngine
import com.nexusvr.mobile.network.NetworkPolicyManager
import com.nexusvr.mobile.sensor.SensorEngine
import com.nexusvr.mobile.tracking.TrackingEngine

class NexusVrApplication : Application() {

    lateinit var deviceProfileManager: DeviceProfileManager
        private set
    lateinit var sensorEngine: SensorEngine
        private set
    lateinit var trackingEngine: TrackingEngine
        private set
    lateinit var networkPolicyManager: NetworkPolicyManager
        private set
    lateinit var controllerEngine: ControllerEngine
        private set
    lateinit var mediaCapabilityEngine: MediaCapabilityEngine
        private set
    lateinit var mediaReceiver: NexusMediaReceiver
        private set
    lateinit var connectionEngine: NexusConnectionEngine
        private set

    private var startedActivityCount = 0

    override fun onCreate() {
        super.onCreate()
        deviceProfileManager = DeviceProfileManager(this)
        sensorEngine = SensorEngine(this)
        trackingEngine = TrackingEngine(this, sensorEngine)
        networkPolicyManager = NetworkPolicyManager(this)
        controllerEngine = ControllerEngine()
        mediaCapabilityEngine = MediaCapabilityEngine()
        mediaReceiver = NexusMediaReceiver()
        connectionEngine = NexusConnectionEngine(
            context = this,
            deviceProfileManager = deviceProfileManager,
            networkPolicyManager = networkPolicyManager,
            trackingEngine = trackingEngine,
            controllerEngine = controllerEngine,
            mediaCapabilityEngine = mediaCapabilityEngine,
            mediaReceiver = mediaReceiver
        )

        // Apply initial tracking & calibration parameters from stored user preferences
        val initialCfg = deviceProfileManager.config.value
        sensorEngine.setGyroBias(initialCfg.gyroBiasX, initialCfg.gyroBiasY, initialCfg.gyroBiasZ)
        trackingEngine.setMode(initialCfg.trackingMode)
        trackingEngine.setSmoothing(initialCfg.trackingSmoothing)
        networkPolicyManager.startMonitoring()
        controllerEngine.setControllersEnabled(initialCfg.controllersEnabled)
        controllerEngine.setKeyMapping(initialCfg.gamepadKeyMap)
        controllerEngine.onRecenterAction = {
            trackingEngine.recenter()
            controllerEngine.recenterGamepadGyro()
            connectionEngine.notifyRecenterToHost()
        }
        controllerEngine.attachInputManager(this)
        mediaReceiver.lowLatencyDecoderEnabled = initialCfg.lowLatencyDecoder
        mediaReceiver.dropLateFramesEnabled = initialCfg.dropLateFrames
        mediaReceiver.receivingFpsCap = initialCfg.receivingFpsCap.fps

        // Keep SensorEngine active seamlessly across MainActivity <-> VRViewportActivity transitions
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                if (startedActivityCount++ == 0) {
                    val preferCompass = deviceProfileManager.config.value.trackingMode ==
                        TrackingMode.FULL_FUSION_3DOF
                    trackingEngine.requestRecenterOnNextSample(settleSamples = 60)
                    sensorEngine.start(preferCompass)
                }
            }
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                if (startedActivityCount == 0) {
                    sensorEngine.stop()
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
