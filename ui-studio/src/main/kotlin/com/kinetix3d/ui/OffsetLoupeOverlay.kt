package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge

/**
 * Offset loupe overlay.
 *
 * - Circular **110.dp** diameter, **8.dp** inner margin.
 * - **72.dp above** touch by default, auto-flip **72.dp below** near top edge.
 * - Strictly clamped inside the `KinetixRenderView` pixel rect.
 * - Crisp **2.dp** [LocalKinetixColors.current.accentPrimary] circular ring + **1.px** center crosshair +
 *   **3x** badge aligned with the GPU loupe cutout.
 * - Emits normalized [LoupeUiState].
 *
 * `anchorXPx`, `anchorYPx`, `containerWidthPx`, `containerHeightPx`,
 * `modifier`, `visible` remain source-compatible with the skeleton.
 */
@Composable
fun OffsetLoupeOverlay(
    anchorXPx: Float,
    anchorYPx: Float,
    containerWidthPx: Float,
    containerHeightPx: Float,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    active: Boolean = true,
    onLoupeStateChanged: (LoupeUiState) -> Unit = {},
) {
    if (!visible || !active) {
        // Explicitly clear any latched GPU loupe state when hidden/inactive.
        LaunchedEffect(visible, active, onLoupeStateChanged) {
            onLoupeStateChanged(
                LoupeUiState(
                    active = false,
                    sampleNormX = 0f,
                    sampleNormY = 0f,
                    displayNormX = 0f,
                    displayNormY = 0f,
                    radiusNormY = 0f,
                ),
            )
        }
        return
    }
    val densityObj = LocalDensity.current
    val density = densityObj.density

    val touchPx = Offset(anchorXPx, anchorYPx)
    val renderViewSizePx = Size(containerWidthPx, containerHeightPx)

    val p =
        remember(anchorXPx, anchorYPx, containerWidthPx, containerHeightPx, density) {
            OffsetLoupeMath.computeLoupePlacement(touchPx, renderViewSizePx, density)
        }

    val loupeState =
        remember(anchorXPx, anchorYPx, containerWidthPx, containerHeightPx, p) {
            OffsetLoupeMath.loupeUiState(
                active = active,
                touchPx = touchPx,
                renderViewSizePx = renderViewSizePx,
                placement = p,
            )
        }
    // Emit outside raw composition; re-emit on every loupe-state change, clear on dispose.
    LaunchedEffect(loupeState, onLoupeStateChanged) {
        onLoupeStateChanged(loupeState)
    }
    androidx.compose.runtime.DisposableEffect(onLoupeStateChanged) {
        onDispose {
            onLoupeStateChanged(
                LoupeUiState(
                    active = false,
                    sampleNormX = 0f,
                    sampleNormY = 0f,
                    displayNormX = 0f,
                    displayNormY = 0f,
                    radiusNormY = 0f,
                ),
            )
        }
    }

    val diameterDp = with(densityObj) { p.diameterPx.toDp() }

    Box(
        modifier =
            modifier
                .offset { IntOffset(p.leftPx.toInt(), p.topPx.toInt()) }
                .size(diameterDp),
    ) {
        val offsetLoupeColors = LocalKinetixColors.current
        Canvas(modifier = Modifier.matchParentSize()) {
            val r = size.minDimension / 2f
            // No opaque interior fill: keep only cyan/hairline rings + 1px crosshair
            // so the 3x GPU magnified cutout from LoupeOverlayPass shows through.
            drawCircle(offsetLoupeColors.accentPrimary, radius = r - 1.dp.toPx(), style = Stroke(width = 2.dp.toPx()))
            drawCircle(offsetLoupeColors.dividerHairline, radius = r - 3.dp.toPx(), style = Stroke(width = 1f))
            val cx = size.width / 2f
            val cy = size.height / 2f
            val arm = 6.dp.toPx()
            drawLine(offsetLoupeColors.accentPrimary, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1f)
            drawLine(offsetLoupeColors.accentPrimary, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1f)
        }

        Box(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            ObsidianPillBadge(text = "3x", statusColor = LocalKinetixColors.current.accentPrimary)
        }
    }
}
