package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.studioTimecodeStyle

/** Drum scroll axis. */
enum class VernierDrumOrientation { VERTICAL, HORIZONTAL }

/** Minimum touch target for the drum (>= 48.dp). */
val VERNIER_DRUM_MIN_TOUCH_TARGET: Dp = 48.dp

/** Cumulative-travel detent spacing in dp. */
const val VERNIER_DETENT_DP = 4f

/**
 * Tactile cylindrical **Vernier drum roller** (Obsidian NLE).
 *
 * - Vertical/horizontal cylindrical drum, **>= 48.dp** width/touch target.
 * - Obsidian recessed gradient vignette, scrolling tick marks, center
 *   [LocalKinetixColors.current.accentPrimary] indicator notch.
 * - Tracks cumulative travel in dp: every **4.dp** detent fires
 *   `haptics.tickVernierDetent(intensity = (speedDpPerSec / 600f).coerceIn(0.25f, 1.0f))`
 *   via [HapticsAndInputApiManager].
 * - Live tabular monospace (`tnum`) numeric readout ([studioTimecodeStyle()]).
 * - **2-finger 0.1x** fine gear.
 *
 * `value`, `onValueChange`, `modifier`, `label`, `step` remain
 * source-compatible with the skeleton; everything new is optional.
 */
@Composable
fun VernierDrumRoller(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    step: Float = 1f,
    orientation: VernierDrumOrientation = VernierDrumOrientation.VERTICAL,
    minTouchTarget: Dp = VERNIER_DRUM_MIN_TOUCH_TARGET,
    hapticsAndInput: HapticsAndInputApiManager? = null,
    onCommit: (Float) -> Unit = {},
    valueProvider: (() -> Float)? = null,
) {
    val haptics = hapticsAndInput ?: rememberHapticsAndInputApiManager()
    val density = LocalDensity.current.density

    var current by remember { mutableFloatStateOf(value) }

    // keep in sync when parent-controlled value changes externally
    LaunchedEffect(value) { current = value }

    // live callbacks/values inside pointerInput without restarting the gesture handler
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentStep by rememberUpdatedState(step)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentOrientation by rememberUpdatedState(orientation)
    val currentValueProvider by rememberUpdatedState(valueProvider)

    // gesture-local holders; travelDp backed by Compose state so Canvas redraws on drum scroll
    val drag =
        remember {
            object {
                var travelDp by mutableFloatStateOf(0f)
                var remainderDp = 0f
                var lastPosPx = 0f
                var lastUptimeMs = 0L
                var count = 0
            }
        }

    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .background(LocalKinetixColors.current.canvas, RoundedCornerShape(10.dp))
                .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(10.dp))
                .pointerInput(Unit) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                val count = pressed.size
                                val change = event.changes.firstOrNull() ?: continue
                                val posPx =
                                    if (currentOrientation ==
                                        VernierDrumOrientation.VERTICAL
                                    ) {
                                        change.position.y
                                    } else {
                                        change.position.x
                                    }

                                when (event.type) {
                                    PointerEventType.Press -> {
                                        change.consume()
                                        currentValueProvider?.invoke()?.let { current = it }
                                        drag.lastPosPx = posPx
                                        drag.lastUptimeMs = change.uptimeMillis
                                        drag.count = count
                                        // 2nd finger re-anchors (zero jump); pointer count change resets gear baseline
                                        if (count != 1) drag.lastPosPx = posPx
                                    }

                                    PointerEventType.Move -> {
                                        change.consume()
                                        val countChanged = count != drag.count
                                        drag.count = count
                                        if (countChanged) {
                                            // re-anchor on pointer-count transition, no jump
                                            drag.lastPosPx = posPx
                                            drag.lastUptimeMs = change.uptimeMillis
                                        } else if (count > 0) {
                                            val deltaPx = posPx - drag.lastPosPx
                                            val dtSec =
                                                ((change.uptimeMillis - drag.lastUptimeMs).coerceAtLeast(1L)) / 1000f
                                            drag.lastPosPx = posPx
                                            drag.lastUptimeMs = change.uptimeMillis

                                            // px -> dp; 2-finger = 0.1x fine gear
                                            val rawDp = deltaPx / density
                                            // vertical drum: drag down = increase (like a physical scroll wheel); invert for natural feel
                                            val signedDp =
                                                if (currentOrientation ==
                                                    VernierDrumOrientation.VERTICAL
                                                ) {
                                                    -rawDp
                                                } else {
                                                    rawDp
                                                }
                                            val gear = if (count >= 2) OmniTrackpadMath.VERNIER_FACTOR else 1f
                                            val appliedDp = signedDp * gear

                                            // cumulative travel + 4.dp detent accumulator (on raw travel)
                                            drag.travelDp += kotlin.math.abs(signedDp)
                                            drag.remainderDp += kotlin.math.abs(signedDp)
                                            val detents = (drag.remainderDp / VERNIER_DETENT_DP).toInt()
                                            if (detents > 0) {
                                                drag.remainderDp -= detents * VERNIER_DETENT_DP
                                                val speedDpPerSec = kotlin.math.abs(signedDp) / dtSec
                                                val intensity = OmniTrackpadMath.detentIntensity(speedDpPerSec)
                                                repeat(detents) { currentHaptics.tickVernierDetent(intensity) }
                                            }

                                            if (appliedDp != 0f) {
                                                val newValue = current + appliedDp * currentStep * 0.25f
                                                current = newValue
                                                currentOnValueChange(newValue)
                                            }
                                        }
                                    }

                                    PointerEventType.Release -> {
                                        if (count == 0) {
                                            currentOnCommit(current)
                                            drag.travelDp = 0f
                                            drag.remainderDp = 0f
                                            drag.count = 0
                                        } else {
                                            // finger lifted, others remain: re-anchor
                                            drag.lastPosPx = posPx
                                            drag.lastUptimeMs = change.uptimeMillis
                                            drag.count = count
                                        }
                                    }

                                    else -> {}
                                }
                            }
                        }
                    } finally {
                        drag.travelDp = 0f
                        drag.remainderDp = 0f
                        drag.count = 0
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        val canvasColors = LocalKinetixColors.current
        Canvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
            val w = size.width
            val h = size.height
            val vertical = orientation == VernierDrumOrientation.VERTICAL
            // recessed cylindrical vignette
            val vignette =
                if (vertical) {
                    Brush.horizontalGradient(
                        listOf(canvasColors.canvas, canvasColors.surfaceElevated, canvasColors.canvas),
                        startX = 0f,
                        endX = w,
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(canvasColors.canvas, canvasColors.surfaceElevated, canvasColors.canvas),
                        startY = 0f,
                        endY = h,
                    )
                }
            drawRect(vignette)

            // scrolling tick marks
            val tickSpacingPx = VERNIER_DETENT_DP * density
            val tickLenPx = 6.dp.toPx()
            val tickColor = canvasColors.dividerHairline
            val scroll = (drag.travelDp * density) % tickSpacingPx
            if (vertical) {
                var yy = scroll - tickSpacingPx
                while (yy <= h + tickSpacingPx) {
                    drawLine(tickColor, Offset(0f, yy), Offset(tickLenPx, yy), strokeWidth = 1f)
                    drawLine(tickColor, Offset(w - tickLenPx, yy), Offset(w, yy), strokeWidth = 1f)
                    yy += tickSpacingPx
                }
                // center cyan indicator notch
                drawLine(
                    canvasColors.accentPrimary,
                    Offset(0f, h / 2f),
                    Offset(tickLenPx + 4.dp.toPx(), h / 2f),
                    strokeWidth = 2.dp.toPx(),
                )
                drawLine(
                    canvasColors.accentPrimary,
                    Offset(w - tickLenPx - 4.dp.toPx(), h / 2f),
                    Offset(w, h / 2f),
                    strokeWidth = 2.dp.toPx(),
                )
            } else {
                var xx = scroll - tickSpacingPx
                while (xx <= w + tickSpacingPx) {
                    drawLine(tickColor, Offset(xx, 0f), Offset(xx, tickLenPx), strokeWidth = 1f)
                    drawLine(tickColor, Offset(xx, h - tickLenPx), Offset(xx, h), strokeWidth = 1f)
                    xx += tickSpacingPx
                }
                drawLine(
                    canvasColors.accentPrimary,
                    Offset(w / 2f, 0f),
                    Offset(w / 2f, tickLenPx + 4.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
                drawLine(
                    canvasColors.accentPrimary,
                    Offset(w / 2f, h - tickLenPx - 4.dp.toPx()),
                    Offset(w / 2f, h),
                    strokeWidth = 2.dp.toPx(),
                )
            }

            // outer recessed stroke
            drawRect(
                canvasColors.dividerHairline,
                topLeft = Offset(0f, 0f),
                size = size,
                style = Stroke(1.dp.toPx()),
            )
        }

        // live tabular monospace readout (tnum)
        Text(
            text = formatReadout(label, current),
            color = LocalKinetixColors.current.inkPrimary,
            style = studioTimecodeStyle(),
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

private fun formatReadout(
    label: String,
    value: Float,
): String {
    val num = "%.2f".format(value)
    return if (label.isEmpty()) num else "$label $num"
}
