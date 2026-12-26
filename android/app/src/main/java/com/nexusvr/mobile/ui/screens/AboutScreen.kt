package com.nexusvr.mobile.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.BuildConfig
import com.nexusvr.mobile.R
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.components.neuDebossed
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusIndigo
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary

@Composable
fun AboutScreen() {
    val context = LocalContext.current

    fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { context.startActivity(intent) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Redesigned Hero Identity Card with Obsidian Logo Well & Studio Tagline
        NexusCard {
            NeumorphicWell(
                cornerRadius = 20.dp,
                depth = 5.dp,
                fillColor = Color.Black,
                contentPadding = 16.dp
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.nexus_vr_logo),
                        contentDescription = "NVR — Nexus VR",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(126.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "NEXUS VR",
                                color = NexusCyan,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "By Chevron Nexus • Spatial PC VR Bridge",
                                color = NexusTextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        StatusPill(label = "v${BuildConfig.VERSION_NAME}", color = NexusCyan)
                    }
                }
            }

            Text(
                text = "Turn any Android smartphone into a crisp, sub-10ms SteamVR & PC VR headset — engineered purely for local USB-C tethering and direct 5 GHz Wi-Fi with zero cloud relay.",
                color = NexusTextPrimary,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        }

        // 2x2 Spatial Feature Highlights Grid
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            AboutHighlightTile(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Usb,
                title = "USB-C & 5 GHz",
                subtitle = "Direct peer link, zero 2.4G jitter"
            )
            AboutHighlightTile(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Speed,
                title = "HEVC / H.264",
                subtitle = "Zero-copy MediaCodec pipeline"
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            AboutHighlightTile(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Memory,
                title = "OpenVR Driver",
                subtitle = "Native HMD + dual controllers"
            )
            AboutHighlightTile(
                modifier = Modifier.weight(1f),
                icon = Icons.Default.Lock,
                title = "100% Private",
                subtitle = "Offline LAN, zero telemetry"
            )
        }

        // System Architecture & Protocol Contract
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Architecture & Protocol",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = NexusTextPrimary
                )
                StatusPill(label = "Protocol v${NexusProtocol.PROTOCOL_VERSION}", color = NexusSuccess)
            }
            NeumorphicWell {
                MetricRow("Phase 1 — Mobile HMD", "Compose UI • GLES 3.0 SBS • 200Hz+ IMU • Gamepad Gyro")
                MetricRow("Phase 2 — PC Virtual Env", "WinUI 3 Control Center • 3D Diorama • GPU Capture")
                MetricRow("SteamVR Bridge", "driver_nexusvr.dll • Lock-Free Shared Memory IPC")
                MetricRow("Transport Channels", "TCP :50500 • Tracking :50501 • Video :50502 • Audio :50503")
                MetricRow("Wire Magic", NexusProtocol.MAGIC_STRING)
            }
        }

        // Chevron Nexus Company Studio & Official Links
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "BUILT BY",
                        color = NexusIndigo,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Chevron Nexus",
                        color = NexusTextPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                StatusPill(label = "Local-First", color = NexusSuccess)
            }

            NeumorphicWell {
                Text(
                    text = "Chevron Nexus develops local-first, decentralized software that turns your everyday hardware into secure, private infrastructure. No cloud subscriptions. Just complete ownership.",
                    color = NexusTextPrimary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }

            NeumorphicButton(
                onClick = { openUrl("https://www.ChevronNexus.com") },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusBlue
            ) {
                Icon(Icons.Default.Language, contentDescription = null, tint = NexusTextPrimary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Website: www.ChevronNexus.com", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
            }

            NeumorphicButton(
                onClick = { openUrl("https://github.com/ChevronNexus") },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusCyan
            ) {
                Icon(Icons.Default.Code, contentDescription = null, tint = NexusCyan)
                Spacer(modifier = Modifier.width(8.dp))
                Text("GitHub: github.com/ChevronNexus", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
            }

            NeumorphicButton(
                onClick = { openUrl("https://www.instagram.com/chevron_nexus") },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Public, contentDescription = null, tint = NexusCyan)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Instagram: @chevron_nexus", color = NexusTextPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
private fun AboutHighlightTile(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    NexusCard(modifier = modifier, cornerRadius = 18.dp) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .neuDebossed(cornerRadius = 11.dp, depth = 3.dp, fillColor = NeuDebossedBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = NexusCyan,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = title,
            color = NexusTextPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        Text(
            text = subtitle,
            color = NexusTextSecondary,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
    }
}
