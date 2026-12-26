package com.nexusvr.mobile.ui.screens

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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.NexusVrApplication
import com.nexusvr.mobile.device.ControllerMapping
import com.nexusvr.mobile.device.GamepadKeyMappingPreset
import com.nexusvr.mobile.device.GamepadKeyMappings
import com.nexusvr.mobile.device.PointerHand
import com.nexusvr.mobile.ui.components.ControllerLayoutCard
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

private enum class ControllerSectionTab(val label: String) {
    LAYOUT("Gamepad & Keys"),
    POINTER("Pointer & Gyro"),
    TOUCH("Touch & Test")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControllersScreen(app: NexusVrApplication) {
    val ctrlState by app.controllerEngine.state.collectAsState()
    val config by app.deviceProfileManager.config.collectAsState()
    var activeTab by remember { mutableStateOf(ControllerSectionTab.LAYOUT) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Compact Master Switch + Status Card
        NexusCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("VR Controllers", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                    Text(
                        text = if (config.controllersEnabled) {
                            "${ctrlState.connectedControllers.size} external • ${config.defaultPointerHand.label}"
                        } else {
                            "Disabled — HMD-only mode"
                        },
                        fontSize = 12.sp,
                        color = NexusTextSecondary
                    )
                }
                Switch(
                    checked = config.controllersEnabled,
                    onCheckedChange = { enabled ->
                        app.deviceProfileManager.update { it.copy(controllersEnabled = enabled) }
                        app.controllerEngine.setControllersEnabled(enabled)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = NexusCyan,
                        checkedTrackColor = NeuDebossedBg
                    )
                )
            }

            // Segmented Sub-Tab Bar
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ControllerSectionTab.entries.forEach { tab ->
                    NeumorphicChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = tab.label
                    )
                }
            }
        }

        when (activeTab) {
            ControllerSectionTab.LAYOUT -> {
                // Quick Mapping Presets + Unified Interactive Wireframe & Key Binding
                NexusCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Quick Mapping Presets", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = NexusTextPrimary)
                        NeumorphicChip(
                            selected = false,
                            onClick = { app.controllerEngine.refreshConnectedDevices() },
                            label = "Rescan Pads"
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        GamepadKeyMappingPreset.entries.forEach { preset ->
                            val presetMap = GamepadKeyMappings.preset(preset)
                            NeumorphicChip(
                                selected = config.gamepadKeyMap == presetMap,
                                onClick = {
                                    app.deviceProfileManager.update { it.copy(gamepadKeyMap = presetMap) }
                                    app.controllerEngine.setKeyMapping(presetMap)
                                },
                                label = preset.label
                            )
                        }
                    }
                    if (ctrlState.connectedControllers.isNotEmpty()) {
                        NeumorphicWell(contentPadding = 10.dp) {
                            ctrlState.connectedControllers.forEach { dev ->
                                MetricRow(
                                    label = dev.name,
                                    value = if (dev.hasGyroSensor) "Gyro OK" else "Stick-Aim Ready",
                                    valueColor = if (dev.hasGyroSensor) NexusSuccess else NexusCyan
                                )
                            }
                        }
                    }
                }

                ControllerLayoutCard(
                    deviceName = ctrlState.lastActiveDeviceName,
                    buttonMask = ctrlState.buttonMask,
                    leftX = ctrlState.effectiveLeftStickX,
                    leftY = ctrlState.effectiveLeftStickY,
                    rightX = ctrlState.hardwareRightStickX,
                    rightY = ctrlState.hardwareRightStickY,
                    leftTrigger = ctrlState.hardwareLeftTrigger,
                    rightTrigger = ctrlState.hardwareRightTrigger,
                    activeLabels = ctrlState.formatActiveButtons(),
                    keyMapping = config.gamepadKeyMap,
                    onRemapKey = { key, action ->
                        val updated = config.gamepadKeyMap.toMutableMap().apply { put(key, action) }
                        app.deviceProfileManager.update { it.copy(gamepadKeyMap = updated) }
                        app.controllerEngine.setKeyMapping(updated)
                    },
                    onResetMapping = {
                        val defMap = GamepadKeyMappings.defaultMap()
                        app.deviceProfileManager.update { it.copy(gamepadKeyMap = defMap) }
                        app.controllerEngine.setKeyMapping(defMap)
                    }
                )
            }

            ControllerSectionTab.POINTER -> {
                // Default SteamVR Pointer + Right-Stick Aim (for No-Gyro Gamepads)
                NexusCard {
                    Text("Primary SteamVR Pointer", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PointerHand.entries.forEach { hand ->
                            NeumorphicChip(
                                selected = config.defaultPointerHand == hand,
                                onClick = {
                                    app.deviceProfileManager.update { it.copy(defaultPointerHand = hand) }
                                    app.connectionEngine.setDefaultPointerTarget(hand.code)
                                },
                                label = hand.label
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Right-Stick Pointer Aim (No Gyro)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = NexusTextPrimary)
                            Text(
                                text = "Moves the VR laser pointer using the Right Analog Stick when your gamepad has no gyroscope.",
                                fontSize = 12.sp,
                                color = NexusTextSecondary
                            )
                        }
                        Switch(
                            checked = config.stickPointerFallbackEnabled,
                            onCheckedChange = { enabled ->
                                app.deviceProfileManager.update { it.copy(stickPointerFallbackEnabled = enabled) }
                                app.connectionEngine.setStickPointerFallback(enabled)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = NexusCyan,
                                checkedTrackColor = NeuDebossedBg
                            )
                        )
                    }

                    NeumorphicButton(
                        onClick = { app.connectionEngine.recenterPointerAim() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Recenter Stick Pointer Aim", color = NexusCyan, fontWeight = FontWeight.SemiBold)
                    }
                }

                // External Hardware Gamepad Gyro Card
                NexusCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Gamepad Gyroscope", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                        StatusPill(
                            label = when {
                                ctrlState.ctrlGyroActive -> "Active • ${ctrlState.ctrlGyroRateHz} Hz"
                                ctrlState.ctrlGyroAvailable -> "Ready"
                                else -> "No Gyro Sensor"
                            },
                            color = if (ctrlState.ctrlGyroActive || ctrlState.ctrlGyroAvailable) NexusSuccess else NexusTextSecondary
                        )
                    }
                    NeumorphicWell {
                        MetricRow("Device", ctrlState.ctrlGyroDeviceName ?: "None")
                        MetricRow(
                            "Orientation",
                            if (ctrlState.ctrlGyroActive) {
                                "Y ${ctrlState.ctrlYawDeg.toInt()}° • P ${ctrlState.ctrlPitchDeg.toInt()}° • R ${ctrlState.ctrlRollDeg.toInt()}°"
                            } else {
                                "—"
                            }
                        )
                        MetricRow(
                            "Bias Calibration",
                            when {
                                ctrlState.ctrlCalibratingGyro -> "Calibrating ${(ctrlState.ctrlCalibrationProgress * 100).toInt()}%..."
                                ctrlState.ctrlGyroCalibrated -> "Calibrated"
                                else -> "Default"
                            },
                            valueColor = if (ctrlState.ctrlGyroCalibrated) NexusSuccess else NexusTextSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        NeumorphicButton(
                            onClick = { app.controllerEngine.calibrateGamepadGyro() },
                            enabled = ctrlState.ctrlGyroAvailable && !ctrlState.ctrlCalibratingGyro,
                            modifier = Modifier.weight(1f),
                            accentGlow = ctrlState.ctrlCalibratingGyro,
                            accentColor = NexusBlue
                        ) {
                            Text(
                                if (ctrlState.ctrlCalibratingGyro) "Calibrating..." else "Calibrate Gyro",
                                color = NexusTextPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        NeumorphicButton(
                            onClick = { app.controllerEngine.recenterGamepadGyro() },
                            enabled = ctrlState.ctrlGyroAvailable,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Recenter Gyro", color = NexusCyan, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            ControllerSectionTab.TOUCH -> {
                // Live Telemetry & VR Touch Overlay
                NexusCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Telemetry", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                        StatusPill(
                            label = ctrlState.formatActiveButtons(),
                            color = if (ctrlState.buttonMask != 0) NexusCyan else NexusTextSecondary
                        )
                    }
                    NeumorphicWell {
                        MetricRow("Last Active Device", ctrlState.lastActiveDeviceName)
                        MetricRow("Button Mask", "0x${ctrlState.buttonMask.toString(16).uppercase()}")
                        MetricRow(
                            "Left / Right Stick",
                            "(${String.format("%.2f", ctrlState.effectiveLeftStickX)}, ${String.format("%.2f", ctrlState.effectiveLeftStickY)}) / (${String.format("%.2f", ctrlState.hardwareRightStickX)}, ${String.format("%.2f", ctrlState.hardwareRightStickY)})"
                        )
                        MetricRow(
                            "Triggers (L2 / R2)",
                            "${(ctrlState.hardwareLeftTrigger * 100).toInt()}% / ${(ctrlState.hardwareRightTrigger * 100).toInt()}%"
                        )
                    }
                }

                NexusCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("VR Touch Overlay", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                            Text("Corner Trigger & Grip pads in VR View", fontSize = 12.sp, color = NexusTextSecondary)
                        }
                        Switch(
                            checked = config.virtualTouchOverlayEnabled,
                            onCheckedChange = { enabled ->
                                app.deviceProfileManager.update { it.copy(virtualTouchOverlayEnabled = enabled) }
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = NexusCyan, checkedTrackColor = NeuDebossedBg)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        NeumorphicButton(
                            onClick = { app.controllerEngine.setTouchTrigger(!ctrlState.touchTriggerPressed) },
                            modifier = Modifier.weight(1f),
                            accentGlow = ctrlState.touchTriggerPressed,
                            accentColor = NexusBlue
                        ) {
                            Text(
                                text = if (ctrlState.touchTriggerPressed) "Trigger: ON" else "Test Trigger",
                                color = if (ctrlState.touchTriggerPressed) NexusTextPrimary else NexusCyan,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        NeumorphicButton(
                            onClick = { app.controllerEngine.setTouchGrip(!ctrlState.touchGripPressed) },
                            modifier = Modifier.weight(1f),
                            accentGlow = ctrlState.touchGripPressed,
                            accentColor = NexusBlue
                        ) {
                            Text(
                                text = if (ctrlState.touchGripPressed) "Grip: ON" else "Test Grip",
                                color = if (ctrlState.touchGripPressed) NexusTextPrimary else NexusCyan,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    val sliderColors = SliderDefaults.colors(
                        thumbColor = NexusCyan,
                        activeTrackColor = NexusBlue,
                        inactiveTrackColor = NeuDebossedBg
                    )
                    NeumorphicWell {
                        MetricRow("Touch Stick X / Y", "${String.format("%.2f", ctrlState.touchStickX)} / ${String.format("%.2f", ctrlState.touchStickY)}")
                        Slider(
                            value = ctrlState.touchStickX,
                            onValueChange = { x -> app.controllerEngine.setTouchStick(x, ctrlState.touchStickY) },
                            valueRange = -1f..1f,
                            colors = sliderColors
                        )
                        Slider(
                            value = ctrlState.touchStickY,
                            onValueChange = { y -> app.controllerEngine.setTouchStick(ctrlState.touchStickX, y) },
                            valueRange = -1f..1f,
                            colors = sliderColors
                        )
                    }

                    Text("PC / SteamVR Mapping Target", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = NexusTextPrimary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ControllerMapping.entries.forEach { mapping ->
                            NeumorphicChip(
                                selected = config.controllerMapping == mapping,
                                onClick = { app.deviceProfileManager.update { it.copy(controllerMapping = mapping) } },
                                label = mapping.label
                            )
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}
