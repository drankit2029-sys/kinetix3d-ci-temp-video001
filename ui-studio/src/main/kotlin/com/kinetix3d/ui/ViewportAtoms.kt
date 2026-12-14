/*
 * Kinetix3D Studio — :ui-studio
 * Viewport fallback atoms extracted from StudioViewportContainer.kt.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors

/**
 * FIX-005 calibrated obsidian technical grid for the empty/error viewport.
 * Pure-Compose Canvas: zero pointer input / clickable (touches pass through to
 * the layer below), never reads playhead state, zero-size guarded.
 */
@Composable
internal fun CalibratedViewportGrid(modifier: Modifier = Modifier) {
    val colors = LocalKinetixColors.current
    val baseColor = colors.canvas
    val gridColor = colors.surfaceControl
    val frameColor = colors.dividerHairline
    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        drawRect(baseColor)
        val stepPx = 24.dp.toPx()
        if (stepPx > 0f) {
            var x = stepPx
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += stepPx
            }
            var y = stepPx
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += stepPx
            }
        }
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val reticlePx = 24.dp.toPx()
        drawLine(
            frameColor,
            Offset(centerX - reticlePx, centerY),
            Offset(centerX + reticlePx, centerY),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(centerX, centerY - reticlePx),
            Offset(centerX, centerY + reticlePx),
            strokeWidth = 1f,
        )
        drawCircle(
            frameColor,
            radius = 6.dp.toPx(),
            center = Offset(centerX, centerY),
            style =
                androidx.compose.ui.graphics.drawscope
                    .Stroke(width = 1f),
        )
        val insetPx = 16.dp.toPx()
        val armPx = 24.dp.toPx()
        // Corner framing brackets.
        drawLine(frameColor, Offset(insetPx, insetPx), Offset(insetPx + armPx, insetPx), strokeWidth = 1f)
        drawLine(frameColor, Offset(insetPx, insetPx), Offset(insetPx, insetPx + armPx), strokeWidth = 1f)
        drawLine(
            frameColor,
            Offset(size.width - insetPx - armPx, insetPx),
            Offset(size.width - insetPx, insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx, insetPx),
            Offset(size.width - insetPx, insetPx + armPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(insetPx, size.height - insetPx - armPx),
            Offset(insetPx, size.height - insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(insetPx, size.height - insetPx),
            Offset(insetPx + armPx, size.height - insetPx),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx, size.height - insetPx - armPx),
            Offset(
                size.width - insetPx,
                size.height - insetPx,
            ),
            strokeWidth = 1f,
        )
        drawLine(
            frameColor,
            Offset(size.width - insetPx - armPx, size.height - insetPx),
            Offset(
                size.width - insetPx,
                size.height - insetPx,
            ),
            strokeWidth = 1f,
        )
    }
}
