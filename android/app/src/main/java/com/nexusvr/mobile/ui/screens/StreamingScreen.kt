package com.nexusvr.mobile.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import com.nexusvr.mobile.device.BufferStrategy
import com.nexusvr.mobile.device.TargetResolution
import com.nexusvr.mobile.device.VideoCodecPreference
import com.nexusvr.mobile.network.ConnectionPhase
import com.nexusvr.mobile.renderer.VRViewportActivity
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicChip
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary
import com.nexusvr.mobile.ui.theme.NexusWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StreamingScreen(app: NexusVrApplication) {
    val context = LocalContext.current
    val config by app.deviceProfileManager.config.collectAsState()
    val connState by app.connectionEngine.state.collectAsState()
    val decoders = remember { app.mediaCapabilityEngine.inspectHardwareDecoders() }
    val isConnected = connState.phase == ConnectionPhase.CONNECTED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Active Session & SteamVR Bridge Card
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("VR Stream & SteamVR Link", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = if (isConnected && connState.steamVrReady) "SteamVR Ready"
                    else if (isConnected) "PC Linked"
                    else "Standby",
                    color = if (isConnected && connState.steamVrReady) NexusSuccess
                    else if (isConnected) NexusCyan
                    else NexusWarning
                )
            }
            NeumorphicWell {
                MetricRow("Desktop Host", connState.connectedHostName ?: "Not Connected")
                MetricRow("SteamVR OpenVR Driver", if (connState.steamVrReady) "Registered / Active" else "Pending")
                MetricRow("Tracking Cadence", if (isConnected) "${connState.trackingTxHz} Hz" else "0 Hz")
            }
            NeumorphicButton(
                onClick = { context.startActivity(Intent(context, VRViewportActivity::class.java)) },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusBlue,
                height = 46.dp
            ) {
                Text(
                    text = if (isConnected) "Enter VR Stereo Stream" else "Launch Local VR Stereo Viewport",
                    color = NexusTextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Codec Selection
        NexusCard {
            Text("Preferred Video Decoder Codec", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            Text(
                text = "Advertised to Windows PC encoder (NVENC / AMF / QSV) during NexusVR Protocol handshake.",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                VideoCodecPreference.entries.forEach { codec ->
                    val hasHw = decoders.any { it.mimeType == codec.mimeType && it.isHardwareAccelerated }
                    NeumorphicChip(
                        selected = config.codecPreference == codec,
                        onClick = { app.deviceProfileManager.update { it.copy(codecPreference = codec) } },
                        label = "${codec.label} ${if (hasHw) "[HW]" else "[SW]"}"
                    )
                }
            }
        }

        // Resolution & Bitrate
        NexusCard {
            Text("Stream Quality & Resolution", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TargetResolution.entries.forEach { res ->
                    NeumorphicChip(
                        selected = config.targetResolution == res,
                        onClick = { app.deviceProfileManager.update { it.copy(targetResolution = res) } },
                        label = res.label
                    )
                }
            }

            NeumorphicWell {
                MetricRow("Target Video Bitrate", "${config.targetBitrateMbps} Mbps")
                Slider(
                    value = config.targetBitrateMbps.toFloat(),
                    onValueChange = { mbps ->
                        app.deviceProfileManager.update { it.copy(targetBitrateMbps = mbps.toInt()) }
                    },
                    valueRange = 15f..150f,
                    colors = SliderDefaults.colors(
                        thumbColor = NexusCyan,
                        activeTrackColor = NexusBlue,
                        inactiveTrackColor = NeuDebossedBg
                    )
                )
            }
        }

        // Decoder Buffer Strategy
        NexusCard {
            Text("MediaCodec Latency Policy", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BufferStrategy.entries.forEach { strat ->
                    NeumorphicChip(
                        selected = config.bufferStrategy == strat,
                        onClick = { app.deviceProfileManager.update { it.copy(bufferStrategy = strat) } },
                        label = strat.label
                    )
                }
            }
        }

        // Device Hardware Decoder Capabilities
        NexusCard {
            Text("Detected MediaCodec Decoders", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell {
                decoders.take(8).forEach { dec ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(dec.codecLabel, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = NexusTextPrimary)
                            Text(dec.decoderName, fontSize = 11.sp, color = NexusTextSecondary)
                        }
                        StatusPill(
                            label = if (dec.isHardwareAccelerated) "HW" else "SW",
                            color = if (dec.isHardwareAccelerated) NexusSuccess else NexusWarning
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}
