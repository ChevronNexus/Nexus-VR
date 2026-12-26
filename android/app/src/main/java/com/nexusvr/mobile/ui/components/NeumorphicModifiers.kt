package com.nexusvr.mobile.ui.components

import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexusvr.mobile.ui.theme.NeuDarkShadow
import com.nexusvr.mobile.ui.theme.NeuDebossedBg
import com.nexusvr.mobile.ui.theme.NeuLightShadow
import com.nexusvr.mobile.ui.theme.NeuRimHighlight
import com.nexusvr.mobile.ui.theme.NeuSurfaceBottom
import com.nexusvr.mobile.ui.theme.NeuSurfaceTop

/**
 * Embossed / Extruded Neumorphic surface modifier.
 * Draws dual soft shadows (top-left light highlight + bottom-right dark shadow)
 * and a soft convex surface fill sharing the monochromatic background tone.
 */
fun Modifier.neuRaised(
    cornerRadius: Dp = 22.dp,
    shadowElevation: Dp = 7.dp,
    topColor: Color = NeuSurfaceTop,
    bottomColor: Color = NeuSurfaceBottom,
    lightColor: Color = NeuLightShadow,
    darkColor: Color = NeuDarkShadow
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val offsetPx = shadowElevation.toPx()
    val blurPx = (offsetPx * 1.85f).coerceAtLeast(1f)
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@drawBehind

    drawIntoCanvas { canvas ->
        val nc = canvas.nativeCanvas

        // 1. Top-Left Light Highlight Shadow
        val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lightColor.copy(alpha = 0.85f).toArgb()
            maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        }
        nc.drawRoundRect(
            RectF(-offsetPx, -offsetPx, w - offsetPx, h - offsetPx),
            radiusPx,
            radiusPx,
            lightPaint
        )

        // 2. Bottom-Right Deep Drop Shadow
        val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = darkColor.copy(alpha = 0.95f).toArgb()
            maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        }
        nc.drawRoundRect(
            RectF(offsetPx, offsetPx, w + offsetPx, h + offsetPx),
            radiusPx,
            radiusPx,
            darkPaint
        )

        // 3. Soft Extruded Monochromatic Surface Fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                topColor.toArgb(),
                bottomColor.toArgb(),
                Shader.TileMode.CLAMP
            )
        }
        val surfaceRect = RectF(0f, 0f, w, h)
        nc.drawRoundRect(surfaceRect, radiusPx, radiusPx, fillPaint)

        // 4. Subtle top-left bevel highlight rim
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.dp.toPx()
            shader = LinearGradient(
                0f, 0f, w, h,
                NeuRimHighlight.copy(alpha = 0.55f).toArgb(),
                Color.Transparent.toArgb(),
                Shader.TileMode.CLAMP
            )
        }
        nc.drawRoundRect(surfaceRect, radiusPx, radiusPx, rimPaint)
    }
}

/**
 * Debossed / Sunken Neumorphic surface modifier.
 * Clips inside the rounded boundary and renders inward dark top-left & light bottom-right shadows.
 */
fun Modifier.neuDebossed(
    cornerRadius: Dp = 18.dp,
    depth: Dp = 5.dp,
    fillColor: Color = NeuDebossedBg,
    lightColor: Color = NeuLightShadow,
    darkColor: Color = NeuDarkShadow
): Modifier = this.drawBehind {
    val radiusPx = cornerRadius.toPx()
    val offsetPx = depth.toPx()
    val blurPx = (offsetPx * 1.7f).coerceAtLeast(1f)
    val strokeW = (offsetPx * 2.2f).coerceAtLeast(2f)
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return@drawBehind

    drawIntoCanvas { canvas ->
        val nc = canvas.nativeCanvas
        val innerRect = RectF(0f, 0f, w, h)

        // 1. Sunken Monochromatic Base Fill
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor.toArgb()
        }
        nc.drawRoundRect(innerRect, radiusPx, radiusPx, bgPaint)

        // 2. Clip to inner shape for CSS-equivalent inset shadows
        nc.save()
        val clipPath = Path().apply {
            addRoundRect(innerRect, radiusPx, radiusPx, Path.Direction.CW)
        }
        nc.clipPath(clipPath)

        val expanded = RectF(-strokeW * 0.5f, -strokeW * 0.5f, w + strokeW * 0.5f, h + strokeW * 0.5f)
        val expandedR = radiusPx + strokeW * 0.5f

        // Top-Left Inner Dark Shadow
        val innerDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = darkColor.copy(alpha = 0.92f).toArgb()
            maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        }
        nc.save()
        nc.translate(offsetPx * 0.65f, offsetPx * 0.65f)
        nc.drawRoundRect(expanded, expandedR, expandedR, innerDarkPaint)
        nc.restore()

        // Bottom-Right Inner Specular Highlight
        val innerLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeW
            color = lightColor.copy(alpha = 0.62f).toArgb()
            maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        }
        nc.save()
        nc.translate(-offsetPx * 0.65f, -offsetPx * 0.65f)
        nc.drawRoundRect(expanded, expandedR, expandedR, innerLightPaint)
        nc.restore()

        nc.restore()
    }
}
