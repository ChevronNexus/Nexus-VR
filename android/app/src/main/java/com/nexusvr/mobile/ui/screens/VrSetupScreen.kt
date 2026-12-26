package com.nexusvr.mobile.ui.screens

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.device.LensPreset
import com.nexusvr.mobile.renderer.VRViewportActivity
import com.nexusvr.mobile.ui.components.MetricRow
import com.nexusvr.mobile.ui.components.NeumorphicButton
import com.nexusvr.mobile.ui.components.NeumorphicChip
import com.nexusvr.mobile.ui.components.NeumorphicWell
import com.nexusvr.mobile.ui.components.NexusCard
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NeuObsidianWell
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusIndigo
import com.nexusvr.mobile.ui.theme.NexusTextPrimary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VrSetupScreen(app: NexusVrApplication) {
    val context = LocalContext.current
    val config by app.deviceProfileManager.config.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Stereo Lens Optical Preview inside Debossed Well
        NexusCard {
            Text("Stereo Optical Alignment Preview", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            NeumorphicWell(
                cornerRadius = 18.dp,
                depth = 5.dp,
                fillColor = NeuObsidianWell,
                contentPadding = 6.dp
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(145.dp)
                ) {
                    val centerY = size.height / 2f
                    val ipdNorm = ((config.ipdMm - 54f) / 20f).coerceIn(0f, 1f)
                    val halfSep = size.width * (0.21f + ipdNorm * 0.06f)
                    val radius = (size.height * 0.40f) * config.viewportScale

                    drawLine(
                        color = Color.White.copy(alpha = 0.25f),
                        start = Offset(size.width / 2f, 10f),
                        end = Offset(size.width / 2f, size.height - 10f),
                        strokeWidth = 2f
                    )

                    listOf(size.width / 2f - halfSep, size.width / 2f + halfSep).forEach { cx ->
                        drawCircle(
                            color = NexusCyan.copy(alpha = 0.14f),
                            radius = radius,
                            center = Offset(cx, centerY)
                        )
                        drawCircle(
                            color = NexusCyan,
                            radius = radius,
                            center = Offset(cx, centerY),
                            style = Stroke(width = 3f)
                        )
                        drawLine(
                            color = NexusIndigo,
                            start = Offset(cx - 12f, centerY),
                            end = Offset(cx + 12f, centerY),
                            strokeWidth = 2f
                        )
                        drawLine(
                            color = NexusIndigo,
                            start = Offset(cx, centerY - 12f),
                            end = Offset(cx, centerY + 12f),
                            strokeWidth = 2f
                        )
                    }
                }
            }

            NeumorphicButton(
                onClick = { context.startActivity(Intent(context, VRViewportActivity::class.java)) },
                modifier = Modifier.fillMaxWidth(),
                accentGlow = true,
                accentColor = NexusBlue
            ) {
                Text("Test Live 3D Stereo Renderer", color = NexusTextPrimary, fontWeight = FontWeight.Bold)
            }
        }

        // Lens Presets
        NexusCard {
            Text("Headset Lens Profile", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LensPreset.entries.forEach { preset ->
                    NeumorphicChip(
                        selected = config.lensPreset == preset,
                        onClick = { app.deviceProfileManager.applyLensPreset(preset) },
                        label = preset.displayName
                    )
                }
            }
        }

        // Optical Sliders inside Debossed Well
        NexusCard {
            Text("Optical & Distortion Tuning", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)

            val sliderColors = SliderDefaults.colors(
                thumbColor = NexusCyan,
                activeTrackColor = NexusBlue,
                inactiveTrackColor = NeuDebossedBg
            )

            NeumorphicWell {
                MetricRow("Interpupillary Distance (IPD)", "${String.format("%.1f", config.ipdMm)} mm")
                Slider(
                    value = config.ipdMm,
                    onValueChange = { v ->
                        app.deviceProfileManager.update { it.copy(lensPreset = LensPreset.CUSTOM, ipdMm = v) }
                    },
                    valueRange = 54f..74f,
                    colors = sliderColors
                )

                MetricRow("Barrel Distortion k1", String.format("%.2f", config.distortionK1))
                Slider(
                    value = config.distortionK1,
                    onValueChange = { v ->
                        app.deviceProfileManager.update { it.copy(lensPreset = LensPreset.CUSTOM, distortionK1 = v) }
                    },
                    valueRange = 0f..0.6f,
                    colors = sliderColors
                )

                MetricRow("Barrel Distortion k2", String.format("%.2f", config.distortionK2))
                Slider(
                    value = config.distortionK2,
                    onValueChange = { v ->
                        app.deviceProfileManager.update { it.copy(lensPreset = LensPreset.CUSTOM, distortionK2 = v) }
                    },
                    valueRange = 0f..0.5f,
                    colors = sliderColors
                )

                MetricRow("Viewport Scale", "${(config.viewportScale * 100).toInt()}%")
                Slider(
                    value = config.viewportScale,
                    onValueChange = { v ->
                        app.deviceProfileManager.update { it.copy(lensPreset = LensPreset.CUSTOM, viewportScale = v) }
                    },
                    valueRange = 0.65f..1.15f,
                    colors = sliderColors
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}
