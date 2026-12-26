package com.nexusvr.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val NexusNeumorphicColorScheme = darkColorScheme(
    primary = NexusBlue,
    onPrimary = NexusTextPrimary,
    secondary = NexusCyan,
    onSecondary = NeuObsidianWell,
    background = NeuBase,
    onBackground = NexusTextPrimary,
    surface = NeuBase,
    onSurface = NexusTextPrimary,
    surfaceVariant = NeuDebossedBg,
    onSurfaceVariant = NexusTextSecondary,
    outline = NeuRimHighlight,
    error = NexusError
)

private val NexusTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 23.sp,
        letterSpacing = (-0.4).sp,
        color = NexusTextPrimary
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        color = NexusTextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        color = NexusTextSecondary
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        color = NexusCyan
    )
)

@Composable
fun NexusVRTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NexusNeumorphicColorScheme,
        typography = NexusTypography,
        content = content
    )
}
