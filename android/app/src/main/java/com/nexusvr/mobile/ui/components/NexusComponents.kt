package com.nexusvr.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NeuSurfaceBottom
import com.nexusvr.mobile.ui.theme.NeuSurfaceTop
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary

/**
 * Embossed soft-extruded Neumorphic card container.
 */
@Composable
fun NexusCard(
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") borderColor: Color = Color.Transparent,
    cornerRadius: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val surfaceMod = if (onClick != null && pressed) {
        modifier
            .fillMaxWidth()
            .neuDebossed(cornerRadius = cornerRadius, depth = 3.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
    } else if (onClick != null) {
        modifier
            .fillMaxWidth()
            .neuRaised(cornerRadius = cornerRadius, shadowElevation = 4.dp)
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
    } else {
        modifier
            .fillMaxWidth()
            .neuRaised(cornerRadius = cornerRadius, shadowElevation = 4.dp)
    }

    Column(
        modifier = surfaceMod.padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

/**
 * Debossed / Sunken Neumorphic well for telemetry panels, viewports, and logo frames.
 */
@Composable
fun NeumorphicWell(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    depth: Dp = 5.dp,
    fillColor: Color = NeuDebossedBg,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .neuDebossed(cornerRadius = cornerRadius, depth = depth, fillColor = fillColor)
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

/**
 * Interactive Neumorphic button that transitions smoothly between Embossed (unpressed)
 * and Debossed (pressed).
 */
@Composable
fun NeumorphicButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accentGlow: Boolean = false,
    accentColor: Color = NexusBlue,
    cornerRadius: Dp = 16.dp,
    height: Dp = 50.dp,
    content: @Composable RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val topFill = when {
        !enabled -> NeuDebossedBg
        accentGlow -> accentColor
        else -> NeuSurfaceTop
    }
    val bottomFill = when {
        !enabled -> NeuDebossedBg
        accentGlow -> accentColor.copy(alpha = 0.80f)
        else -> NeuSurfaceBottom
    }

    val shapeMod = if (pressed || !enabled) {
        Modifier.neuDebossed(
            cornerRadius = cornerRadius,
            depth = 4.dp,
            fillColor = if (accentGlow && enabled) accentColor.copy(alpha = 0.72f) else NeuDebossedBg
        )
    } else {
        Modifier.neuRaised(
            cornerRadius = cornerRadius,
            shadowElevation = 5.dp,
            topColor = topFill,
            bottomColor = bottomFill
        )
    }

    Row(
        modifier = modifier
            .height(height)
            .then(shapeMod)
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * Selectable Neumorphic Chip (raised when unselected, sunken debossed well with glow when selected).
 */
@Composable
fun NeumorphicChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    val shapeMod = if (selected) {
        Modifier.neuDebossed(cornerRadius = 14.dp, depth = 3.5.dp, fillColor = NeuDebossedBg)
    } else {
        Modifier.neuRaised(cornerRadius = 14.dp, shadowElevation = 4.dp)
    }

    Row(
        modifier = modifier
            .then(shapeMod)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(NexusCyan)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = label,
            color = if (selected) NexusCyan else NexusTextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

/**
 * Debossed status indicator pill with glowing LED dot.
 */
@Composable
fun StatusPill(
    label: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .neuDebossed(cornerRadius = 50.dp, depth = 3.dp, fillColor = NeuDebossedBg)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun MetricRow(label: String, value: String, valueColor: Color = NexusTextPrimary) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = NexusTextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
