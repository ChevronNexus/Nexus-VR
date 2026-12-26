package com.nexusvr.mobile.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.network.ConnectionPhase
import com.nexusvr.mobile.renderer.VRViewportActivity
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary

@Composable
fun DiagnosticsScreen(app: NexusVrApplication) {
    val context = LocalContext.current
    val sensorSnapshot by app.sensorEngine.snapshot.collectAsState()
    val netState by app.networkPolicyManager.state.collectAsState()
    val connState by app.connectionEngine.state.collectAsState()
    val mediaStats by app.mediaReceiver.stats.collectAsState()
    val ctrlState by app.controllerEngine.state.collectAsState()
    val sensorAudit = remember { app.sensorEngine.auditHardwareSensors() }
    val isConnected = connState.phase == ConnectionPhase.CONNECTED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Test Environment (1st-Person 3D VR View)
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("3D Test Environment (1st-Person View)", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = if (isConnected) "PC Ready" else "Standalone",
                    color = if (isConnected) NexusSuccess else NexusCyan
                )
            }
            Text(
                text = "Walk and look around in 1st-person 3D inside your headset to verify lens alignment, head tracking, analog sticks, and PC streaming.",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            NeumorphicButton(
                onClick = {
                    val intent = Intent(context, VRViewportActivity::class.java).apply {
                        putExtra(VRViewportActivity.EXTRA_PC_FIRST_PERSON_ENV, true)
                    }
                    context.startActivity(intent)
                },
                enabled = isConnected,
                accentGlow = isConnected,
                accentColor = NexusBlue,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isConnected) "Launch PC 3D Environment (1st-Person Stream)" else "Connect to PC for PC 3D Environment",
                    color = NexusTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            NeumorphicButton(
                onClick = {
                    val intent = Intent(context, VRViewportActivity::class.java).apply {
                        putExtra(VRViewportActivity.EXTRA_FORCE_3D_TEST_ENV, true)
                    }
                    context.startActivity(intent)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Launch On-Device 3D Room (1st-Person 120Hz)",
                    color = NexusCyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Video & Audio Stream Diagnostics
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Video & Audio Pipeline Diagnostics", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = if (mediaStats.receivingVideo) "${mediaStats.videoFps} FPS" else "Idle",
                    color = if (mediaStats.receivingVideo) NexusSuccess else NexusTextSecondary
                )
            }
            NeumorphicWell {
                MetricRow("Decoder Codec", "${mediaStats.codecLabel} (${if (mediaStats.videoWidth > 0) "${mediaStats.videoWidth}x${mediaStats.videoHeight}" else "Waiting"})")
                MetricRow("Decoded / Dropped Frames", "${mediaStats.decodedFrames} / ${mediaStats.droppedFrames}")
                MetricRow("WASAPI Audio Packets (UDP :50503)", "${mediaStats.audioPackets}")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                NeumorphicButton(
                    onClick = { app.connectionEngine.requestVideoKeyFrame() },
                    enabled = isConnected,
                    height = 40.dp,
                    cornerRadius = 12.dp,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Force IDR Keyframe", fontSize = 12.sp, color = NexusCyan, fontWeight = FontWeight.SemiBold)
                }
                NeumorphicButton(
                    onClick = {
                        app.trackingEngine.recenter()
                        app.controllerEngine.recenterGamepadGyro()
                        app.connectionEngine.notifyRecenterToHost()
                    },
                    height = 40.dp,
                    cornerRadius = 12.dp,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Recenter All", fontSize = 12.sp, color = NexusTextPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Input & Controller Calibration Telemetry
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Controller & Gamepad Input Test", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = if (!ctrlState.controllersEnabled) "OFF" else if (ctrlState.connectedControllers.isNotEmpty()) "Gamepad" else "Standby",
                    color = if (!ctrlState.controllersEnabled) NexusTextSecondary else if (ctrlState.connectedControllers.isNotEmpty()) NexusSuccess else NexusCyan
                )
            }
            NeumorphicWell {
                MetricRow("Active Inputs", "${ctrlState.formatActiveButtons()} (0x${Integer.toHexString(ctrlState.buttonMask).uppercase()})")
                MetricRow("Left / Right Sticks", "(${f2(ctrlState.effectiveLeftStickX)}, ${f2(ctrlState.effectiveLeftStickY)}) / (${f2(ctrlState.hardwareRightStickX)}, ${f2(ctrlState.hardwareRightStickY)})")
                MetricRow("Gamepad IMU Gyro", if (ctrlState.ctrlGyroActive) "${ctrlState.ctrlGyroRateHz} Hz Active" else "None")
            }
        }

        // Live Raw IMU Stream
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Live Raw IMU Telemetry", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = "${sensorSnapshot.samplingRateHz} Hz",
                    color = if (sensorSnapshot.samplingRateHz > 0) NexusSuccess else NexusTextSecondary
                )
            }
            NeumorphicWell {
                MetricRow(
                    "Gyroscope (rad/s)",
                    "${f2(sensorSnapshot.gyroX)}, ${f2(sensorSnapshot.gyroY)}, ${f2(sensorSnapshot.gyroZ)}"
                )
                MetricRow(
                    "Accelerometer (m/s²)",
                    "${f2(sensorSnapshot.accelX)}, ${f2(sensorSnapshot.accelY)}, ${f2(sensorSnapshot.accelZ)}"
                )
                MetricRow(
                    "Magnetometer (µT)",
                    "${f2(sensorSnapshot.magX)}, ${f2(sensorSnapshot.magY)}, ${f2(sensorSnapshot.magZ)}"
                )
            }
        }

        // Hardware Sensor Inventory
        NexusCard {
            Text("Hardware Sensor Audit", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell {
                sensorAudit.forEach { s ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(s.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = NexusTextPrimary)
                            Text(
                                text = if (s.present) "${s.vendor} • max ${s.maxRateHz} Hz" else s.vendor,
                                fontSize = 11.sp,
                                color = NexusTextSecondary
                            )
                        }
                        StatusPill(
                            label = if (s.present) "OK" else "MISSING",
                            color = if (s.present) NexusSuccess else NexusError
                        )
                    }
                }
            }
        }

        // Protocol Telemetry Tx Diagnostics
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("NexusVR Protocol Stream", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = connState.phase.label,
                    color = if (connState.phase == com.nexusvr.mobile.network.ConnectionPhase.CONNECTED) NexusSuccess else NexusTextSecondary
                )
            }
            NeumorphicWell {
                MetricRow("Target Host", connState.connectedHostName ?: connState.connectedIp ?: "None")
                MetricRow("Control RTT Ping", if (connState.rttMs > 0) "${connState.rttMs} ms" else "—")
                MetricRow("UDP Tracking Tx Rate", "${connState.trackingTxHz} Hz")
                MetricRow("Total Packets Sent", "${connState.packetsSent}")
            }
        }

        // Active Network Interface Dump
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Network Interfaces (IPv4)", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                NeumorphicButton(
                    onClick = { app.networkPolicyManager.refresh() },
                    height = 38.dp,
                    cornerRadius = 12.dp
                ) {
                    Text("Refresh", fontSize = 12.sp, color = NexusCyan, fontWeight = FontWeight.SemiBold)
                }
            }
            NeumorphicWell {
                if (netState.interfaces.isEmpty()) {
                    Text("No non-loopback IPv4 interfaces active.", fontSize = 12.sp, color = NexusTextSecondary)
                } else {
                    netState.interfaces.forEach { iface ->
                        MetricRow(
                            label = "${iface.name} (${if (iface.isUsbLike) "USB/Wired" else "Wireless"})",
                            value = iface.ipv4Address
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

private fun f2(v: Float): String = String.format("%.2f", v)
