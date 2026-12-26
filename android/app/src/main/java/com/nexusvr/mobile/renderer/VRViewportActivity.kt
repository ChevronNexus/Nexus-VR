package com.nexusvr.mobile.renderer

import android.content.pm.ActivityInfo
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.device.VrDisplayOrientation
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.neuRaised
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusVRTheme

class VRViewportActivity : ComponentActivity() {

    companion object {
        const val EXTRA_FORCE_3D_TEST_ENV = "extra_force_3d_test_env"
        const val EXTRA_PC_FIRST_PERSON_ENV = "extra_pc_first_person_env"
    }

    private lateinit var glSurfaceView: GLSurfaceView
    private var vrRenderer: VRStereoRenderer? = null
    private var launchedPcFirstPerson = false
    private val currentFps = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as NexusVrApplication
        val config = app.deviceProfileManager.config.value
        val startLocal3dEnv = intent?.getBooleanExtra(EXTRA_FORCE_3D_TEST_ENV, false) == true
        val startPcFirstPerson = intent?.getBooleanExtra(EXTRA_PC_FIRST_PERSON_ENV, false) == true
        launchedPcFirstPerson = startPcFirstPerson
        if (startPcFirstPerson) {
            app.connectionEngine.setPcTestEnvironment(true)
        }

        if (config.keepScreenAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        requestedOrientation = when (config.vrDisplayOrientation) {
            VrDisplayOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            VrDisplayOrientation.REVERSE_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            VrDisplayOrientation.SENSOR_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (config.maxBrightnessInVr) {
            val lp = window.attributes
            lp.screenBrightness = 1.0f
            window.attributes = lp
        }
        app.mediaReceiver.lowLatencyDecoderEnabled = config.lowLatencyDecoder
        app.mediaReceiver.dropLateFramesEnabled = config.dropLateFrames
        app.mediaReceiver.receivingFpsCap = config.receivingFpsCap.fps
        val desiredRate = if (config.receivingFpsCap.fps >= 30) config.receivingFpsCap.fps else config.targetRefreshRateHz
        applyPreferredRefreshRate(desiredRate)
        enableImmersiveFullscreen()

        val renderer = VRStereoRenderer(
            trackingEngine = app.trackingEngine,
            configProvider = { app.deviceProfileManager.config.value },
            onFpsMeasured = { fps -> currentFps.intValue = fps },
            onVideoSurfaceReady = { surface ->
                app.mediaReceiver.attachOutputSurface(surface) {
                    app.connectionEngine.requestVideoKeyFrame()
                }
            },
            onVideoSurfaceReleased = {
                app.mediaReceiver.detachOutputSurface()
            },
            controllerStateProvider = { app.controllerEngine.state.value },
            forceLocalTestEnvironment = startLocal3dEnv
        )
        vrRenderer = renderer

        glSurfaceView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                app.trackingEngine.setDisplayRotation(currentWindowRotation())
            }
        }

        setContent {
            NexusVRTheme {
                val pose by app.trackingEngine.pose.collectAsState()
                val connState by app.connectionEngine.state.collectAsState()
                val mediaStats by app.mediaReceiver.stats.collectAsState()
                val liveCfg by app.deviceProfileManager.config.collectAsState()
                var showHud by remember { mutableStateOf(config.showVrHudByDefault) }
                var localEnvMode by remember { mutableStateOf(startLocal3dEnv) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { showHud = !showHud }
                ) {
                    AndroidView(
                        factory = { glSurfaceView },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Center divider line for optical lens alignment
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(vertical = 24.dp)
                    ) {
                        Text(
                            text = "│",
                            color = Color.White.copy(alpha = 0.25f),
                            fontSize = 18.sp
                        )
                    }

                    // Optional Corner VR Touch Pads (Grip on left, Trigger on right)
                    if (liveCfg.controllersEnabled && liveCfg.virtualTouchOverlayEnabled) {
                        val ctrlState by app.controllerEngine.state.collectAsState()
                        NeumorphicButton(
                            onClick = { app.controllerEngine.setTouchGrip(!ctrlState.touchGripPressed) },
                            accentGlow = ctrlState.touchGripPressed,
                            accentColor = NexusBlue,
                            height = 42.dp,
                            cornerRadius = 14.dp,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(16.dp)
                        ) {
                            Text(
                                text = if (ctrlState.touchGripPressed) "GRIP ON" else "GRIP",
                                color = if (ctrlState.touchGripPressed) NexusTextPrimary else NexusCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        NeumorphicButton(
                            onClick = { app.controllerEngine.setTouchTrigger(!ctrlState.touchTriggerPressed) },
                            accentGlow = ctrlState.touchTriggerPressed,
                            accentColor = NexusBlue,
                            height = 42.dp,
                            cornerRadius = 14.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp)
                        ) {
                            Text(
                                text = if (ctrlState.touchTriggerPressed) "TRIGGER ON" else "TRIGGER",
                                color = if (ctrlState.touchTriggerPressed) NexusTextPrimary else NexusCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = showHud,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.TopCenter)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                                .neuRaised(cornerRadius = 18.dp, shadowElevation = 5.dp)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val linkLabel = if (localEnvMode) {
                                "3D TEST ENV (1st-PERSON)"
                            } else if (connState.phase == com.nexusvr.mobile.network.ConnectionPhase.CONNECTED) {
                                val svr = if (connState.steamVrReady) " • SteamVR" else ""
                                val vid = if (mediaStats.receivingVideo) {
                                    " • ${mediaStats.codecLabel} ${mediaStats.videoFps}fps"
                                } else {
                                    ""
                                }
                                "LINK ${connState.rttMs}ms$svr$vid"
                            } else {
                                "LOCAL SBS"
                            }
                            Text(
                                text = "NVR $linkLabel • ${currentFps.intValue} FPS • ${pose.samplingRateHz} Hz IMU • IPD ${String.format("%.1f", liveCfg.ipdMm)}mm",
                                color = NexusCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (connState.phase == com.nexusvr.mobile.network.ConnectionPhase.CONNECTED) {
                                    NeumorphicButton(
                                        onClick = {
                                            localEnvMode = !localEnvMode
                                            renderer.forceLocalTestEnvironment = localEnvMode
                                        },
                                        accentGlow = localEnvMode,
                                        accentColor = NexusBlue,
                                        height = 40.dp,
                                        cornerRadius = 12.dp
                                    ) {
                                        Text(
                                            if (localEnvMode) "PC Stream" else "3D Room",
                                            color = NexusTextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                NeumorphicButton(
                                    onClick = {
                                        app.trackingEngine.recenter()
                                        app.controllerEngine.recenterGamepadGyro()
                                        app.connectionEngine.notifyRecenterToHost()
                                    },
                                    height = 40.dp,
                                    cornerRadius = 12.dp
                                ) {
                                    Icon(
                                        Icons.Default.CenterFocusStrong,
                                        contentDescription = "Recenter",
                                        tint = NexusTextPrimary
                                    )
                                    Text("  Recenter", color = NexusTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }

                                NeumorphicButton(
                                    onClick = { finish() },
                                    accentGlow = true,
                                    accentColor = NexusError,
                                    height = 40.dp,
                                    cornerRadius = 12.dp
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Exit VR", tint = NexusTextPrimary)
                                    Text("  Exit VR", color = NexusTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val app = application as NexusVrApplication
        app.trackingEngine.setDisplayRotation(currentWindowRotation())
        app.trackingEngine.requestRecenterOnNextSample(settleSamples = 5)
        glSurfaceView.onResume()
    }

    private fun currentWindowRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: android.view.Surface.ROTATION_90
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
    }

    override fun onPause() {
        glSurfaceView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (launchedPcFirstPerson) {
            (application as NexusVrApplication).connectionEngine.setPcTestEnvironment(false)
        }
        vrRenderer?.releaseVideoSurface()
        vrRenderer = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val app = application as NexusVrApplication
        if (app.controllerEngine.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val app = application as NexusVrApplication
        if (app.controllerEngine.handleMotionEvent(ev)) {
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun applyPreferredRefreshRate(targetHz: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val currentDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            }
            val matchingMode = currentDisplay?.supportedModes?.minByOrNull { mode ->
                kotlin.math.abs(mode.refreshRate - targetHz)
            }
            if (matchingMode != null) {
                val lp = window.attributes
                lp.preferredDisplayModeId = matchingMode.modeId
                window.attributes = lp
            }
        }
    }
}
