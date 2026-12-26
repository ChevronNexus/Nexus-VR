package com.nexusvr.mobile.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.device.TrackingMode
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.components.neuDebossed
import com.nexusvr.mobile.ui.components.neuRaised
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NeuObsidianWell
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusIndigo
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary

@Composable
fun TrackingScreen(app: NexusVrApplication) {
    val pose by app.trackingEngine.pose.collectAsState()
    val sensorSnapshot by app.sensorEngine.snapshot.collectAsState()
    val config by app.deviceProfileManager.config.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Live 3DoF Attitude Horizon Visualizer inside Sunken Well
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("3DoF Head Orientation", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(label = "${pose.samplingRateHz} Hz", color = NexusSuccess)
            }

            NeumorphicWell(
                cornerRadius = 18.dp,
                depth = 6.dp,
                fillColor = NeuObsidianWell,
                contentPadding = 6.dp
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(172.dp)
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val radius = size.minDimension * 0.38f

                    drawCircle(
                        color = NexusIndigo.copy(alpha = 0.55f),
                        radius = radius,
                        center = Offset(cx, cy),
                        style = Stroke(width = 3f)
                    )

                    val pitchOffset = (pose.pitchDeg / 90f).coerceIn(-1f, 1f) * (radius * 0.7f)
                    rotate(degrees = -pose.rollDeg, pivot = Offset(cx, cy)) {
                        drawLine(
                            color = NexusCyan,
                            start = Offset(cx - radius * 0.85f, cy + pitchOffset),
                            end = Offset(cx + radius * 0.85f, cy + pitchOffset),
                            strokeWidth = 4f
                        )
                        drawCircle(
                            color = NexusCyan,
                            radius = 6f,
                            center = Offset(cx, cy + pitchOffset)
                        )
                    }

                    rotate(degrees = pose.yawDeg, pivot = Offset(cx, cy)) {
                        drawLine(
                            color = Color(0xFFF59E0B),
                            start = Offset(cx, cy - radius * 0.75f),
                            end = Offset(cx, cy - radius),
                            strokeWidth = 6f
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NeumorphicButton(
                    onClick = { app.trackingEngine.recenter() },
                    modifier = Modifier.weight(1f),
                    accentGlow = true,
                    accentColor = NexusBlue
                ) {
                    Text("Recenter Gaze", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
                }
                NeumorphicButton(
                    onClick = { app.trackingEngine.resetCalibration() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Clear Zero", color = NexusCyan, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Live Quaternion & Euler Readouts
        NexusCard {
            Text("Live Quaternion & Euler Stream", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell {
                MetricRow("Yaw (L/R) • Pitch (D/U) • Roll", "${pose.yawDeg.toInt()}° • ${pose.pitchDeg.toInt()}° • ${pose.rollDeg.toInt()}°")
                MetricRow(
                    "Quaternion (x, y, z, w)",
                    "${fmt(pose.quatX)}, ${fmt(pose.quatY)}, ${fmt(pose.quatZ)}, ${fmt(pose.quatW)}"
                )
            }
        }

        // Drift Calibration & SLERP Smoothing
        NexusCard {
            Text("Drift Calibration & Motion Filter", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            Text(
                text = "Place phone flat & stationary before calibrating gyroscope bias to minimize yaw drift.",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            NeumorphicWell {
                MetricRow(
                    "Saved Gyro Bias (rad/s)",
                    "${fmt(sensorSnapshot.gyroBiasX)}, ${fmt(sensorSnapshot.gyroBiasY)}, ${fmt(sensorSnapshot.gyroBiasZ)}"
                )
                if (sensorSnapshot.isCalibratingGyro) {
                    LinearProgressIndicator(
                        progress = { sensorSnapshot.calibrationProgress },
                        modifier = Modifier.fillMaxWidth(),
                        color = NexusCyan
                    )
                }
                MetricRow("SLERP Smoothing", "${(config.trackingSmoothing * 100).toInt()}% (${if (config.trackingSmoothing < 0.05f) "Raw" else "Filtered"})")
                Slider(
                    value = config.trackingSmoothing,
                    onValueChange = { s ->
                        app.deviceProfileManager.update { it.copy(trackingSmoothing = s) }
                        app.trackingEngine.setSmoothing(s)
                    },
                    valueRange = 0f..0.85f,
                    colors = SliderDefaults.colors(
                        thumbColor = NexusCyan,
                        activeTrackColor = NexusBlue,
                        inactiveTrackColor = NeuDebossedBg
                    )
                )
            }

            NeumorphicButton(
                onClick = {
                    app.sensorEngine.startGyroBiasCalibration { bx, by, bz ->
                        app.deviceProfileManager.update {
                            it.copy(gyroBiasX = bx, gyroBiasY = by, gyroBiasZ = bz)
                        }
                    }
                },
                enabled = !sensorSnapshot.isCalibratingGyro,
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusIndigo
            ) {
                Text(
                    text = if (sensorSnapshot.isCalibratingGyro) "Calibrating Gyro (Keep Still)..." else "Calibrate Stationary Gyro Bias",
                    color = NexusTextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Tracking Mode Selector
        NexusCard {
            Text("Sensor Fusion Pipeline", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TrackingMode.entries.forEach { mode ->
                    val selected = config.trackingMode == mode
                    val rowMod = if (selected) {
                        Modifier.neuDebossed(cornerRadius = 14.dp, depth = 3.5.dp, fillColor = NeuDebossedBg)
                    } else {
                        Modifier.neuRaised(cornerRadius = 14.dp, shadowElevation = 4.dp)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(rowMod)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                app.deviceProfileManager.update { it.copy(trackingMode = mode) }
                                app.trackingEngine.setMode(mode)
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = {
                                app.deviceProfileManager.update { it.copy(trackingMode = mode) }
                                app.trackingEngine.setMode(mode)
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = NexusCyan)
                        )
                        Column {
                            Text(mode.displayName, fontWeight = FontWeight.Medium, fontSize = 14.sp, color = NexusTextPrimary)
                            Text(mode.description, color = NexusTextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

private fun fmt(v: Float): String = String.format("%.3f", v)
