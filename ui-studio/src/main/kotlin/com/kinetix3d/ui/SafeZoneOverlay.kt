/*
 * Kinetix3D Studio — :ui-studio
 * Phase 7A 9:16 creator safe-zone viewport overlay.
 *
 * Pure-Kotlin math (100% JVM-testable without Compose runtime) + a pure-Compose
 * Canvas overlay. Non-interactive (zero pointerInput / clickable; viewport
 * gestures pass through). Never reads playheadUsState (KinetixRecomp == 0, zero
 * recomposition on playhead ticks). Never touches EGL; 100% excluded from export.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioThemePalette

/** Which safe-zone guide set to render. */
enum class SafeZonePreset(
    val label: String,
) {
    OFF("Safe Off"),
    REELS_TIKTOK_9_16("9:16 Reels"),
    SHORTS_9_16("9:16 Shorts"),
    TITLE_ACTION_16_9("16:9 Safe"),
}

/** Normalized rect in 0..1 space; width/height are non-negative. */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/** Full guide spec for a preset. */
data class SafeZoneGuideSpec(
    val preset: SafeZonePreset,
    val primarySafeRect: NormalizedRect,
    /** e.g. Title Safe inside Action Safe for 16:9. */
    val secondaryRect: NormalizedRect? = null,
    val bottomBlockedRect: NormalizedRect? = null,
    val rightBlockedRect: NormalizedRect? = null,
)

/** Pure-Kotlin safe-zone math. */
object SafeZoneMath {
    /** Guide spec for [preset]; `null` when [SafeZonePreset.OFF]. */
    fun specFor(preset: SafeZonePreset): SafeZoneGuideSpec? =
        when (preset) {
            SafeZonePreset.OFF -> {
                null
            }

            SafeZonePreset.REELS_TIKTOK_9_16 -> {
                val primary = NormalizedRect(left = 0.06f, top = 0.14f, right = 0.84f, bottom = 0.78f)
                SafeZoneGuideSpec(
                    preset = preset,
                    primarySafeRect = primary,
                    bottomBlockedRect = NormalizedRect(left = 0.0f, top = primary.bottom, right = 1.0f, bottom = 1.0f),
                    rightBlockedRect = NormalizedRect(left = primary.right, top = 0.0f, right = 1.0f, bottom = 1.0f),
                )
            }

            SafeZonePreset.SHORTS_9_16 -> {
                val primary = NormalizedRect(left = 0.05f, top = 0.12f, right = 0.85f, bottom = 0.80f)
                SafeZoneGuideSpec(
                    preset = preset,
                    primarySafeRect = primary,
                    bottomBlockedRect = NormalizedRect(left = 0.0f, top = primary.bottom, right = 1.0f, bottom = 1.0f),
                    rightBlockedRect = NormalizedRect(left = primary.right, top = 0.0f, right = 1.0f, bottom = 1.0f),
                )
            }

            SafeZonePreset.TITLE_ACTION_16_9 -> {
                SafeZoneGuideSpec(
                    preset = preset,
                    // Broadcast SMPTE Action Safe (90%).
                    primarySafeRect = NormalizedRect(left = 0.05f, top = 0.05f, right = 0.95f, bottom = 0.95f),
                    // Title Safe (80%), strictly inside Action Safe.
                    secondaryRect = NormalizedRect(left = 0.10f, top = 0.10f, right = 0.90f, bottom = 0.90f),
                )
            }
        }

    /** Cycle OFF -> REELS_TIKTOK_9_16 -> SHORTS_9_16 -> TITLE_ACTION_16_9 -> OFF. */
    fun nextPreset(current: SafeZonePreset): SafeZonePreset {
        val values = SafeZonePreset.entries
        val idx = values.indexOf(current)
        return values[(idx + 1) % values.size]
    }
}

/**
 * Non-interactive safe-zone overlay. Early-returns immediately when
 * [preset] == [SafeZonePreset.OFF]. Draws blocked-zone shading, dashed
 * guide lines, and a tiny corner preset pill. No gestures; no EGL.
 */
@Composable
fun SafeZoneOverlay(
    preset: SafeZonePreset,
    modifier: Modifier = Modifier,
    compositionRect: Rect? = null,
    clearBottomQuickTools: Boolean = false,
    polygonPenEnabled: Boolean = false,
) {
    if (preset == SafeZonePreset.OFF) return
    val spec = SafeZoneMath.specFor(preset) ?: return
    val colors = LocalKinetixColors.current
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f) }
    val density = LocalDensity.current
    val hasRect = compositionRect != null && compositionRect.width > 0f && compositionRect.height > 0f

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .drawBehind { drawSafeZone(spec, dashEffect, compositionRect, colors) },
        )
        if (hasRect) {
            val rect = compositionRect!!
            val offsetPx = with(density) { IntOffset(rect.left.toInt(), rect.top.toInt()) }
            val sizePx =
                with(density) {
                    androidx.compose.ui.unit
                        .IntSize(rect.width.toInt(), rect.height.toInt())
                }
            Box(
                modifier =
                    Modifier
                        .absoluteOffset {
                            offsetPx
                        }.size(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() }),
            ) {
                val bottomPad =
                    when {
                        polygonPenEnabled -> 72.dp
                        clearBottomQuickTools -> 60.dp
                        else -> 6.dp
                    }
                Box(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPad)) {
                    PresetPillContent(preset)
                }
            }
        } else {
            PresetPill(preset)
        }
    }
}

@Composable
private fun PresetPillContent(preset: SafeZonePreset) {
    val colors = LocalKinetixColors.current
    val guideColor = colors.accentPrimary.copy(alpha = 0.75f)
    Box(
        modifier =
            Modifier
                .background(colors.glassSurface, RoundedCornerShape(999.dp))
                .border(1.dp, guideColor, RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = preset.label,
            color = guideColor,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun BoxScope.PresetPill(preset: SafeZonePreset) {
    val colors = LocalKinetixColors.current
    val guideColor = colors.accentPrimary.copy(alpha = 0.75f)
    Box(
        modifier =
            Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .background(colors.glassSurface, RoundedCornerShape(999.dp))
                .border(1.dp, guideColor, RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = preset.label,
            color = guideColor,
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun DrawScope.drawSafeZone(
    spec: SafeZoneGuideSpec,
    dashEffect: PathEffect,
    compositionRect: Rect? = null,
    colors: StudioThemePalette,
) {
    val hasRect = compositionRect != null && compositionRect.width > 0f && compositionRect.height > 0f

    fun mapX(nx: Float): Float = if (hasRect) compositionRect!!.left + nx * compositionRect.width else nx * size.width

    fun mapY(ny: Float): Float = if (hasRect) compositionRect!!.top + ny * compositionRect.height else ny * size.height

    fun mapW(nw: Float): Float = if (hasRect) nw * compositionRect!!.width else nw * size.width

    fun mapH(nh: Float): Float = if (hasRect) nh * compositionRect!!.height else nh * size.height
    val strokeWidth = 1.5f
    spec.bottomBlockedRect?.let { r ->
        drawRect(
            color = colors.scrimModal.copy(alpha = 0.20f),
            topLeft = Offset(mapX(r.left), mapY(r.top)),
            size = Size(mapW(r.width), mapH(r.height)),
        )
    }
    spec.rightBlockedRect?.let { r ->
        drawRect(
            color = colors.scrimModal.copy(alpha = 0.20f),
            topLeft = Offset(mapX(r.left), mapY(r.top)),
            size = Size(mapW(r.width), mapH(r.height)),
        )
    }
    drawDashedRectMapped(
        spec.primarySafeRect,
        strokeWidth,
        dashEffect,
        colors.accentPrimary.copy(alpha = 0.75f),
        ::mapX,
        ::mapY,
        ::mapW,
        ::mapH,
    )
    spec.secondaryRect?.let {
        drawDashedRectMapped(
            it,
            strokeWidth,
            dashEffect,
            colors.accentPrimary.copy(alpha = 0.75f),
            ::mapX,
            ::mapY,
            ::mapW,
            ::mapH,
        )
    }
}

private fun DrawScope.drawDashedRectMapped(
    r: NormalizedRect,
    strokeWidth: Float,
    dashEffect: PathEffect,
    lineColor: Color,
    mapX: (Float) -> Float,
    mapY: (Float) -> Float,
    mapW: (Float) -> Float,
    mapH: (Float) -> Float,
) {
    drawRect(
        color = lineColor,
        topLeft = Offset(mapX(r.left), mapY(r.top)),
        size = Size(mapW(r.width), mapH(r.height)),
        style = Stroke(width = strokeWidth, pathEffect = dashEffect),
    )
}
