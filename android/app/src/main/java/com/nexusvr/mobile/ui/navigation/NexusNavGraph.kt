package com.nexusvr.mobile.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VideoSettings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.graphics.vector.ImageVector

enum class NexusRoute(
    val route: String,
    val title: String,
    val shortLabel: String,
    val icon: ImageVector,
    val showInBottomBar: Boolean = false
) {
    HOME("home", "Nexus VR Home", "Home", Icons.Default.Home, showInBottomBar = true),
    CONNECT_PC("connect_pc", "Connect PC", "Connect", Icons.Default.Wifi, showInBottomBar = true),
    VR_SETUP("vr_setup", "VR Setup", "VR Setup", Icons.Default.CenterFocusStrong, showInBottomBar = true),
    TRACKING("tracking", "Tracking Engine", "Tracking", Icons.Default.Speed, showInBottomBar = true),
    CONTROLLERS("controllers", "Controllers", "Controls", Icons.Default.Gamepad),
    STREAMING("streaming", "Streaming & Codecs", "Stream", Icons.Default.VideoSettings),
    DIAGNOSTICS("diagnostics", "Diagnostics", "Diag", Icons.Default.Build),
    SETTINGS("settings", "System Settings", "Settings", Icons.Default.Settings),
    ABOUT("about", "About Nexus VR", "About", Icons.Default.Info)
}
