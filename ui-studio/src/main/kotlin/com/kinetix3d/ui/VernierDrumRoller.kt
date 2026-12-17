package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle
import java.util.Locale

/** Drum scroll axis. */
enum class VernierDrumOrientation { VERTICAL, HORIZONTAL }

/** Minimum touch target for the drum (>= 48.dp). */
val VERNIER_DRUM_MIN_TOUCH_TARGET: Dp = 48.dp

/** Cumulative-travel detent spacing in dp. */
const val VERNIER_DETENT_DP = 4f

/** Returns [candidate] when finite, otherwise [fallback] (0f when that is non-finite too). */
internal fun sanitizeVernierFloat(
    candidate: Float,
    fallback: Float = 0f,
): Float =
    if (candidate.isFinite()) {
        candidate
    } else if (fallback.isFinite()) {
        fallback
    } else {
        0f
    }

/**
 * Gesture-local drum drag state. [scrollDp] is backed by Compose state so the
 * Canvas tick strip redraws while the finger moves.
 */
internal class VernierDragState {
    var travelDp by mutableFloatStateOf(0f)
    var scrollDp by mutableFloatStateOf(0f)
    var remainderDp = 0f
    var lastPosPx = 0f
    var lastUptimeMs = 0L
    var count = 0
    var moved = false

    /** Accumulates one raw screen-space delta (dp) and returns crossed detents. */
    fun onMoveDelta(rawDp: Float): Int {
        scrollDp += rawDp
        travelDp += kotlin.math.abs(rawDp)
        remainderDp += kotlin.math.abs(rawDp)
        val detents = (remainderDp / VERNIER_DETENT_DP).toInt()
        if (detents > 0) remainderDp -= detents * VERNIER_DETENT_DP
        return detents
    }
}

/** Positive-modulo tick offset so the strip wraps cleanly for either scroll direction. */
internal fun tickScrollOffset(
    scrollDp: Float,
    density: Float,
    tickSpacingPx: Float,
): Float {
    if (tickSpacingPx <= 0f) return 0f
    val raw = (scrollDp * density) % tickSpacingPx
    return if (raw < 0f) raw + tickSpacingPx else raw
}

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

    var current by remember { mutableFloatStateOf(sanitizeVernierFloat(value)) }

    // keep in sync when parent-controlled value changes externally
    LaunchedEffect(value) { current = sanitizeVernierFloat(value) }

    // live callbacks/values inside pointerInput without restarting the gesture handler
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentStep by rememberUpdatedState(step)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentOrientation by rememberUpdatedState(orientation)
    val currentValueProvider by rememberUpdatedState(valueProvider)

    // gesture-local holders; scrollDp backed by Compose state so Canvas redraws on drum scroll
    val drag = remember { VernierDragState() }

    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = minTouchTarget, minHeight = minTouchTarget)
                .background(LocalKinetixColors.current.surfaceChrome, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .testTag("vernier_drum")
                .semantics(mergeDescendants = true) {
                    contentDescription = if (label.isNotBlank()) "$label vernier drum" else "Vernier drum"
                    stateDescription = formatReadout("", current)
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Increment") {
                                val base =
                                    sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current)
                                val safeStep =
                                    if (currentStep.isFinite() && currentStep != 0f) {
                                        kotlin.math.abs(currentStep)
                                    } else {
                                        1f
                                    }
                                val next = sanitizeVernierFloat(base + safeStep, base)
                                current = next
                                currentOnValueChange(next)
                                currentOnCommit(next)
                                true
                            },
                            CustomAccessibilityAction("Decrement") {
                                val base =
                                    sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current)
                                val safeStep =
                                    if (currentStep.isFinite() && currentStep != 0f) {
                                        kotlin.math.abs(currentStep)
                                    } else {
                                        1f
                                    }
                                val next = sanitizeVernierFloat(base - safeStep, base)
                                current = next
                                currentOnValueChange(next)
                                currentOnCommit(next)
                                true
                            },
                        )
                }.pointerInput(Unit) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                val count = pressed.size
                                val change = event.changes.firstOrNull() ?: continue
                                // centroid of the pressed pointers keeps multi-touch transitions jump-free
                                val posPx =
                                    if (pressed.isNotEmpty()) {
                                        val axisPositions =
                                            pressed.map {
                                                if (currentOrientation == VernierDrumOrientation.VERTICAL) {
                                                    it.position.y
                                                } else {
                                                    it.position.x
                                                }
                                            }
                                        axisPositions.average().toFloat()
                                    } else {
                                        drag.lastPosPx
                                    }

                                when (event.type) {
                                    PointerEventType.Press -> {
                                        event.changes.forEach { it.consume() }
                                        currentValueProvider?.invoke()?.let { current = sanitizeVernierFloat(it) }
                                        if (drag.count == 0) drag.moved = false
                                        drag.lastPosPx = posPx
                                        drag.lastUptimeMs = change.uptimeMillis
                                        drag.count = count
                                    }

                                    PointerEventType.Move -> {
                                        if (count == 0) continue // hover never consumes or scrolls
                                        pressed.forEach { it.consume() }
                                        val countChanged = count != drag.count
                                        drag.count = count
                                        if (countChanged) {
                                            // re-anchor on pointer-count transition, no jump
                                            drag.lastPosPx = posPx
                                            drag.lastUptimeMs = change.uptimeMillis
                                        } else {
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

                                            // signed screen-space scroll (ticks follow the finger) + detent accumulator
                                            val detents = drag.onMoveDelta(rawDp)
                                            if (detents > 0) {
                                                val speedDpPerSec = kotlin.math.abs(signedDp) / dtSec
                                                val intensity = OmniTrackpadMath.detentIntensity(speedDpPerSec)
                                                repeat(detents) { currentHaptics.tickVernierDetent(intensity) }
                                            }

                                            if (appliedDp != 0f && currentStep.isFinite() && currentStep != 0f) {
                                                drag.moved = true
                                                val delta = appliedDp * currentStep * 0.25f
                                                val next = sanitizeVernierFloat(current + delta, current)
                                                current = next
                                                currentOnValueChange(next)
                                            }
                                        }
                                    }

                                    PointerEventType.Release -> {
                                        if (count == 0) {
                                            if (drag.moved) currentOnCommit(current)
                                            drag.travelDp = 0f
                                            drag.scrollDp = 0f
                                            drag.remainderDp = 0f
                                            drag.count = 0
                                            drag.moved = false
                                        } else {
                                            // finger lifted, others remain: re-anchor to the remaining centroid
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
                        drag.scrollDp = 0f
                        drag.remainderDp = 0f
                        drag.count = 0
                        drag.moved = false
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        val canvasColors = LocalKinetixColors.current
        Canvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
            val w = size.width
            val h = size.height
            val vertical = orientation == VernierDrumOrientation.VERTICAL
            // recessed cylindrical vignette on the tonal OLED drum backing
            val vignette =
                if (vertical) {
                    Brush.horizontalGradient(
                        listOf(canvasColors.surfaceControl, canvasColors.surfaceElevated, canvasColors.surfaceControl),
                        startX = 0f,
                        endX = w,
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(canvasColors.surfaceControl, canvasColors.surfaceElevated, canvasColors.surfaceControl),
                        startY = 0f,
                        endY = h,
                    )
                }
            drawRect(vignette)

            // scrolling tick marks
            val tickSpacingPx = VERNIER_DETENT_DP * density
            val tickLenPx = 6.dp.toPx()
            val tickColor = canvasColors.dividerHairline
            val scroll = tickScrollOffset(drag.scrollDp, density, tickSpacingPx)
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

internal fun formatReadout(
    label: String,
    value: Float,
): String {
    val safe = sanitizeVernierFloat(value, 0f)
    // collapse -0.00 (and near-zero rounding noise) to a plain 0.00
    val clean = if (kotlin.math.abs(safe) < 0.005f) 0f else safe
    val num = String.format(Locale.US, "%.2f", clean)
    return if (label.isEmpty()) num else "$label $num"
}
