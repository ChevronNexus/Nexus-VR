package com.nexusvr.mobile.ui.screens

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.network.ConnectionPhase
import com.nexusvr.mobile.protocol.ConnectionMode
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicChip
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusIndigo
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary
import com.nexusvr.mobile.ui.theme.NexusWarning

@Composable
fun ConnectPcScreen(app: NexusVrApplication) {
    val context = LocalContext.current
    val netState by app.networkPolicyManager.state.collectAsState()
    val connState by app.connectionEngine.state.collectAsState()
    val config by app.deviceProfileManager.config.collectAsState()

    var ipInput by remember(config.pcHostIp) { mutableStateOf(config.pcHostIp) }

    val locationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        app.networkPolicyManager.refresh()
    }

    val isConnected = connState.phase == ConnectionPhase.CONNECTED
    val isConnecting = connState.phase == ConnectionPhase.CONNECTING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Strict Connection Policy Gate
        val policyColor = if (netState.activeMode.isAllowedForVr) NexusSuccess else NexusWarning
        NexusCard {
            StatusPill(label = netState.activeMode.label, color = policyColor)
            Text(text = netState.policyMessage, fontSize = 13.sp, color = NexusTextSecondary)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NeumorphicButton(
                    onClick = { app.networkPolicyManager.refresh() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Scan Network", color = NexusCyan, fontWeight = FontWeight.Bold)
                }
                if (netState.activeMode == ConnectionMode.WIFI_BAND_UNKNOWN) {
                    NeumorphicButton(
                        onClick = { locationPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Verify 5 GHz", color = NexusWarning, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Milestone 3: Live NexusVR Protocol Link & Telemetry Session
        NexusCard {
            val phaseColor = when (connState.phase) {
                ConnectionPhase.CONNECTED -> NexusSuccess
                ConnectionPhase.CONNECTING, ConnectionPhase.DISCOVERING -> NexusCyan
                ConnectionPhase.BLOCKED, ConnectionPhase.ERROR -> NexusError
                ConnectionPhase.IDLE -> NexusTextSecondary
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("NexusVR Protocol Link", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(label = connState.phase.label, color = phaseColor)
            }

            Text(text = connState.statusDetail, fontSize = 12.sp, color = NexusTextSecondary)

            NeumorphicWell {
                MetricRow("Connected Host", connState.connectedHostName ?: "—")
                MetricRow("Round-Trip Ping", if (isConnected) "${connState.rttMs} ms" else "—")
                MetricRow("Tracking Telemetry Tx", if (isConnected) "${connState.trackingTxHz} Hz (${connState.packetsSent} pkts)" else "0 Hz")
                MetricRow(
                    label = "SteamVR Host Status",
                    value = if (connState.steamVrReady) "OpenVR Driver Ready" else "Standby",
                    valueColor = if (connState.steamVrReady) NexusSuccess else NexusTextSecondary
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NeumorphicButton(
                    onClick = {
                        if (isConnected || isConnecting) {
                            app.connectionEngine.disconnect()
                        } else {
                            val cleanIp = ipInput.trim()
                            app.deviceProfileManager.update { it.copy(pcHostIp = cleanIp) }
                            app.connectionEngine.connect(cleanIp)
                        }
                    },
                    enabled = netState.activeMode.isAllowedForVr || isConnected || isConnecting,
                    modifier = Modifier.weight(1f),
                    accentGlow = true,
                    accentColor = if (isConnected || isConnecting) NexusError else NexusBlue
                ) {
                    Text(
                        text = when {
                            isConnected -> "Disconnect"
                            isConnecting -> "Cancel"
                            else -> "Connect to PC"
                        },
                        color = NexusTextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }

                NeumorphicButton(
                    onClick = { app.connectionEngine.discoverHosts() },
                    enabled = !connState.isDiscovering && netState.activeMode.isAllowedForVr,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (connState.isDiscovering) "Scanning..." else "Discover PC",
                        color = NexusCyan,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (connState.discoveredHosts.isNotEmpty()) {
                Text("Discovered Hosts", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = NexusCyan)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    connState.discoveredHosts.forEach { host ->
                        NeumorphicChip(
                            selected = ipInput == host.ipAddress,
                            onClick = {
                                ipInput = host.ipAddress
                                app.deviceProfileManager.update {
                                    it.copy(
                                        pcHostIp = host.ipAddress,
                                        controlPort = host.controlPort,
                                        trackingPort = host.trackingPort,
                                        videoPort = host.videoPort
                                    )
                                }
                            },
                            label = "${host.hostName} (${host.ipAddress})${if (host.steamVrReady) " • SteamVR Ready" else ""}",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        // Target Windows PC Endpoint
        NexusCard {
            Text("Windows Host Endpoint", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell(contentPadding = 6.dp) {
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text("PC Host IP Address") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = NeuDebossedBg,
                        unfocusedContainerColor = NeuDebossedBg,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = NexusTextPrimary,
                        unfocusedTextColor = NexusTextPrimary,
                        focusedLabelColor = NexusCyan
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            NeumorphicWell {
                MetricRow("Discovery (UDP)", ":50499")
                MetricRow("Control Channel (TCP)", ":${config.controlPort}")
                MetricRow("Tracking Channel (UDP)", ":${config.trackingPort}")
                MetricRow("Video Stream (UDP)", ":${config.videoPort}")
            }

            NeumorphicButton(
                onClick = { app.deviceProfileManager.update { it.copy(pcHostIp = ipInput.trim()) } },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusIndigo
            ) {
                Text("Save PC Endpoint", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
            }
        }

        // Wired USB Card
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("1. Wired USB-C Connection", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = if (netState.usbTetherDetected) "Active" else "Inactive",
                    color = if (netState.usbTetherDetected) NexusSuccess else NexusTextSecondary
                )
            }
            NeumorphicWell {
                MetricRow("Interface", netState.usbInterfaceName ?: "None")
                MetricRow("Local USB IP", netState.usbIpAddress ?: "—")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NeumorphicButton(
                    onClick = { app.connectionEngine.discoverHosts(autoConnectFirst = true) },
                    enabled = netState.usbTetherDetected && !connState.isDiscovering,
                    modifier = Modifier.weight(1f),
                    accentGlow = netState.usbTetherDetected,
                    accentColor = NexusBlue
                ) {
                    Text(
                        text = if (connState.isDiscovering) "Scanning USB..." else "USB Auto-Connect",
                        color = NexusTextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                NeumorphicButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Tether Settings", color = NexusCyan, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 5 GHz Wi-Fi Card
        NexusCard {
            val wifiColor = when {
                netState.wifiFrequencyMhz >= 4900 -> NexusSuccess
                netState.wifiFrequencyMhz in 2000..2800 -> NexusError
                netState.wifiConnected -> NexusWarning
                else -> NexusTextSecondary
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("2. 5 GHz Local Wi-Fi", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                StatusPill(
                    label = when {
                        netState.wifiFrequencyMhz >= 4900 -> "5 GHz OK"
                        netState.wifiFrequencyMhz in 2000..2800 -> "2.4 GHz Blocked"
                        netState.wifiConnected -> "Connected"
                        else -> "Offline"
                    },
                    color = wifiColor
                )
            }
            NeumorphicWell {
                MetricRow("Frequency", if (netState.wifiFrequencyMhz > 0) "${netState.wifiFrequencyMhz} MHz" else "Unknown")
                MetricRow("Local LAN IP", netState.wifiIpAddress ?: "—")
            }
            Text(
                text = "Strict Policy: 2.4 GHz Wi-Fi, Bluetooth networking, cellular data, and cloud relays are blocked.",
                fontSize = 12.sp,
                color = NexusTextSecondary
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}
