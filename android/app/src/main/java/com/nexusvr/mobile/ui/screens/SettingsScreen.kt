package com.nexusvr.mobile.ui.screens

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.BuildConfig
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.R
import com.nexusvr.mobile.device.ReceivingFpsCap
import com.nexusvr.mobile.device.VrDisplayOrientation
import com.nexusvr.mobile.device.VrRenderScale
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicChip
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.neuDebossed
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    app: NexusVrApplication,
    onOpenAbout: () -> Unit
) {
    val context = LocalContext.current
    val config by app.deviceProfileManager.config.collectAsState()
    val mediaStats by app.mediaReceiver.stats.collectAsState()

    val supportedRates = remember {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            (context as? Activity)?.display
        } else {
            @Suppress("DEPRECATION")
            (context as? Activity)?.windowManager?.defaultDisplay
        }
        val rates = display?.supportedModes?.map { it.refreshRate.roundToInt() }?.distinct()?.sorted()
        if (rates.isNullOrEmpty()) listOf(60, 90, 120) else rates
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // About Nexus VR & Chevron Nexus Entry Card
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 88.dp, height = 58.dp)
                        .neuDebossed(cornerRadius = 12.dp, depth = 3.dp, fillColor = Color.Black)
                        .padding(4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.nexus_vr_logo),
                        contentDescription = "NVR Logo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("Nexus VR • Chevron Nexus", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = NexusTextPrimary)
                    Text(
                        "Local-first VR ecosystem & company info",
                        fontSize = 12.sp,
                        color = NexusTextSecondary
                    )
                }
            }

            NeumorphicButton(
                onClick = onOpenAbout,
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusBlue
            ) {
                Icon(Icons.Default.Info, contentDescription = null, tint = NexusTextPrimary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("About Nexus VR & Chevron Nexus", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
            }
        }

        // Display Refresh Rate, Orientation Lock & Scale
        NexusCard {
            Text("Display & VR Panel", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            Text(
                text = "Display Refresh Rate Target (higher Hz reduces motion-to-photon latency)",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                supportedRates.forEach { hz ->
                    NeumorphicChip(
                        selected = config.targetRefreshRateHz == hz,
                        onClick = { app.deviceProfileManager.update { it.copy(targetRefreshRateHz = hz) } },
                        label = "$hz Hz"
                    )
                }
            }

            Text(
                text = "VR Orientation Lock",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                VrDisplayOrientation.entries.forEach { orient ->
                    NeumorphicChip(
                        selected = config.vrDisplayOrientation == orient,
                        onClick = { app.deviceProfileManager.update { it.copy(vrDisplayOrientation = orient) } },
                        label = orient.label
                    )
                }
            }

            Text(
                text = "3D Environment Eye Render Scale",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                VrRenderScale.entries.forEach { scale ->
                    NeumorphicChip(
                        selected = config.vrRenderScale == scale,
                        onClick = { app.deviceProfileManager.update { it.copy(vrRenderScale = scale) } },
                        label = scale.label
                    )
                }
            }

            NeumorphicWell {
                SettingsToggleRow(
                    title = "Keep Screen Awake in VR",
                    subtitle = "Prevents screen sleep during seated or standing sessions.",
                    checked = config.keepScreenAwake,
                    onCheckedChange = { v -> app.deviceProfileManager.update { it.copy(keepScreenAwake = v) } }
                )
                SettingsToggleRow(
                    title = "AMOLED True-Black Background",
                    subtitle = "Turns off outer OLED pixels around lens masks.",
                    checked = config.trueBlackAmoledMode,
                    onCheckedChange = { v -> app.deviceProfileManager.update { it.copy(trueBlackAmoledMode = v) } }
                )
                SettingsToggleRow(
                    title = "Boost Screen Brightness in VR",
                    subtitle = "Locks VR panel brightness to 100% while inside headset.",
                    checked = config.maxBrightnessInVr,
                    onCheckedChange = { v -> app.deviceProfileManager.update { it.copy(maxBrightnessInVr = v) } }
                )
                SettingsToggleRow(
                    title = "Show VR Top HUD on Launch",
                    subtitle = "Displays live link RTT, RX FPS, and Recenter pill automatically.",
                    checked = config.showVrHudByDefault,
                    onCheckedChange = { v -> app.deviceProfileManager.update { it.copy(showVrHudByDefault = v) } }
                )
            }
        }

        // Receiving FPS & Video Decoder Pacing
        NexusCard {
            Text("Receiving FPS & Stream Pacing", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell {
                MetricRow(
                    label = "Live Receiving Rate",
                    value = if (mediaStats.receivingVideo) {
                        "${mediaStats.videoFps} FPS • ${mediaStats.codecLabel} (${mediaStats.videoWidth}x${mediaStats.videoHeight})"
                    } else {
                        "Standby (0 FPS)"
                    }
                )
                MetricRow(
                    label = "Frames Decoded / Dropped",
                    value = "${mediaStats.decodedFrames} / ${mediaStats.droppedFrames}"
                )
            }

            Text(
                text = "Target Receiving FPS Cap (synced with Windows PC encoder)",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReceivingFpsCap.entries.forEach { cap ->
                    NeumorphicChip(
                        selected = config.receivingFpsCap == cap,
                        onClick = {
                            app.deviceProfileManager.update { it.copy(receivingFpsCap = cap) }
                            app.mediaReceiver.receivingFpsCap = cap.fps
                            app.connectionEngine.updateStreamProfile(cap.fps)
                        },
                        label = cap.label
                    )
                }
            }

            NeumorphicWell {
                SettingsToggleRow(
                    title = "Drop Late Queued Frames",
                    subtitle = "Skips older buffered frames so lenses always show the newest frame.",
                    checked = config.dropLateFrames,
                    onCheckedChange = { v ->
                        app.deviceProfileManager.update { it.copy(dropLateFrames = v) }
                        app.mediaReceiver.dropLateFramesEnabled = v
                    }
                )
                SettingsToggleRow(
                    title = "Low-Latency MediaCodec Mode",
                    subtitle = "Enables Android KEY_LOW_LATENCY hardware decoder flag (API 30+).",
                    checked = config.lowLatencyDecoder,
                    onCheckedChange = { v ->
                        app.deviceProfileManager.update { it.copy(lowLatencyDecoder = v) }
                        app.mediaReceiver.lowLatencyDecoderEnabled = v
                    }
                )
            }
        }

        // Protocol & Reset
        NexusCard {
            Text("Application & Protocol", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell {
                MetricRow("App Version", "${BuildConfig.VERSION_NAME} (Milestone 3)")
                MetricRow("NexusVR Protocol", "v${NexusProtocol.PROTOCOL_VERSION} (${NexusProtocol.MAGIC_STRING})")
                MetricRow("Android OS", "API ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            }

            NeumorphicButton(
                onClick = {
                    app.deviceProfileManager.resetDefaults()
                    app.sensorEngine.setGyroBias(0f, 0f, 0f)
                    app.trackingEngine.setSmoothing(0.15f)
                    app.trackingEngine.resetCalibration()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Reset All Calibration & Profiles", color = NexusError, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = NexusTextPrimary)
            Text(subtitle, fontSize = 12.sp, color = NexusTextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = NexusCyan,
                checkedTrackColor = NeuDebossedBg
            )
        )
    }
}
