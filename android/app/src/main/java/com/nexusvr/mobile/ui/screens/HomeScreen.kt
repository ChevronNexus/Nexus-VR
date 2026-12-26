package com.nexusvr.mobile.ui.screens

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.R
import com.nexusvr.mobile.network.ConnectionPhase
import com.nexusvr.mobile.protocol.ConnectionMode
import com.nexusvr.mobile.renderer.VRViewportActivity
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.components.StatusPill
import com.nexusvr.mobile.ui.components.neuDebossed
import com.nexusvr.mobile.ui.navigation.NexusRoute
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusError
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary
import com.nexusvr.mobile.ui.theme.NexusWarning

@Composable
fun HomeScreen(
    app: NexusVrApplication,
    onNavigate: (NexusRoute) -> Unit
) {
    val context = LocalContext.current
    val sensorSnapshot by app.sensorEngine.snapshot.collectAsState()
    val networkState by app.networkPolicyManager.state.collectAsState()
    val connState by app.connectionEngine.state.collectAsState()
    val config by app.deviceProfileManager.config.collectAsState()
    val controllerState by app.controllerEngine.state.collectAsState()

    val batteryPct = remember { readBatteryPercent(context) }
    val thermalStatus = remember { readThermalLabel(context) }

    val (connLabel, connColor) = when (networkState.activeMode) {
        ConnectionMode.USB_TETHER -> "USB-C Ready" to NexusSuccess
        ConnectionMode.WIFI_5GHZ -> "5 GHz Ready" to NexusSuccess
        ConnectionMode.REJECTED_24GHZ -> "2.4 GHz Blocked" to NexusError
        ConnectionMode.WIFI_BAND_UNKNOWN -> "Wi-Fi Unknown" to NexusWarning
        ConnectionMode.DISCONNECTED -> "Offline" to NexusWarning
    }

    val sensorReady = sensorSnapshot.hasGyroscope || sensorSnapshot.hasGameRotationVector

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Deck
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 56.dp, height = 40.dp)
                            .neuDebossed(cornerRadius = 10.dp, depth = 3.dp, fillColor = Color.Black)
                            .padding(4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.nexus_vr_logo),
                            contentDescription = "NVR",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Column {
                        Text(
                            text = config.deviceName,
                            color = NexusTextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (connState.phase == ConnectionPhase.CONNECTED) {
                                "${connState.connectedHostName} • ${connState.rttMs}ms"
                            } else {
                                networkState.policyMessage
                            },
                            color = NexusTextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                StatusPill(label = connLabel, color = connColor)
            }

            NeumorphicButton(
                onClick = {
                    if (connState.phase == ConnectionPhase.CONNECTED) {
                        app.connectionEngine.requestVideoKeyFrame()
                    }
                    val intent = Intent(context, VRViewportActivity::class.java)
                        .putExtra(VRViewportActivity.EXTRA_FORCE_3D_TEST_ENV, false)
                    context.startActivity(intent)
                },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusBlue,
                cornerRadius = 16.dp,
                height = 56.dp
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = NexusTextPrimary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "LAUNCH PC VR",
                        color = NexusTextPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Direct PC screen in VR",
                        color = NexusCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Compact 2x2 Live Pipeline Grid
        NexusCard {
            Text(
                "System Overview",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = NexusTextPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactStatTile(
                    modifier = Modifier.weight(1f),
                    title = "IMU Tracking",
                    value = if (sensorReady) "${sensorSnapshot.samplingRateHz} Hz" else "No Gyro",
                    color = if (sensorReady) NexusSuccess else NexusWarning
                )
                CompactStatTile(
                    modifier = Modifier.weight(1f),
                    title = "Controllers",
                    value = if (config.controllersEnabled) {
                        "${controllerState.connectedControllers.size} Pad • ${config.defaultPointerHand.label.substringBefore(' ')}"
                    } else {
                        "OFF"
                    },
                    color = if (config.controllersEnabled) NexusCyan else NexusWarning
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactStatTile(
                    modifier = Modifier.weight(1f),
                    title = "Stream",
                    value = "${config.codecPreference.name} • ${config.targetRefreshRateHz}Hz",
                    color = NexusTextPrimary
                )
                CompactStatTile(
                    modifier = Modifier.weight(1f),
                    title = "Battery / Temp",
                    value = "$batteryPct% • $thermalStatus",
                    color = NexusTextPrimary
                )
            }
        }

        // Focused 2x2 Quick Tools (Remaining routes live in bottom bar & Modules)
        Text(
            text = "Quick Tools",
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = NexusTextSecondary
        )

        val primaryTools = listOf(NexusRoute.CONTROLLERS, NexusRoute.STREAMING, NexusRoute.DIAGNOSTICS, NexusRoute.SETTINGS)
        primaryTools.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                pair.forEach { route ->
                    NexusCard(
                        modifier = Modifier.weight(1f),
                        cornerRadius = 16.dp,
                        onClick = { onNavigate(route) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .neuDebossed(cornerRadius = 10.dp, depth = 3.dp, fillColor = NeuDebossedBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = route.icon,
                                    contentDescription = route.title,
                                    tint = NexusCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = route.shortLabel,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = NexusTextPrimary
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun CompactStatTile(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    color: Color
) {
    NeumorphicWell(
        modifier = modifier,
        cornerRadius = 14.dp,
        depth = 3.dp,
        contentPadding = 10.dp
    ) {
        Text(title, fontSize = 11.sp, color = NexusTextSecondary)
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun readBatteryPercent(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
}

private fun readThermalLabel(context: Context): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> "Cool"
            PowerManager.THERMAL_STATUS_MODERATE -> "Warm"
            PowerManager.THERMAL_STATUS_SEVERE -> "Hot"
            else -> "Throttling"
        }
    }
    return "Normal"
}
