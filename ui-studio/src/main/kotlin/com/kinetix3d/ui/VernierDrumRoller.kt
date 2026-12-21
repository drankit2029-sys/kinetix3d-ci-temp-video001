package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.platform.api.HapticsAndInputApiManager
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTimecodeStyle
import java.util.Locale

/** Drum scroll axis. */
enum class VernierDrumOrientation { VERTICAL, HORIZONTAL }

/** Minimum touch target for the drum (>= 48.dp). */
val VERNIER_DRUM_MIN_TOUCH_TARGET: Dp = 48.dp

/** Cumulative-travel detent spacing in dp. */
const val VERNIER_DETENT_DP = 4f

/** Upper bound on haptic IPC calls fired by a single pointer move event. */
internal const val MAX_DETENTS_PER_EVENT = 8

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
        if (!rawDp.isFinite()) return 0
        scrollDp = (scrollDp + rawDp).takeIf { it.isFinite() } ?: scrollDp
        travelDp = (travelDp + kotlin.math.abs(rawDp)).takeIf { it.isFinite() } ?: travelDp
        val nextRem = remainderDp + kotlin.math.abs(rawDp)
        if (!nextRem.isFinite()) {
            remainderDp = 0f
            return 0
        }
        val detents = (nextRem / VERNIER_DETENT_DP).toInt()
        remainderDp = nextRem % VERNIER_DETENT_DP
        return detents
    }
}

/** Positive-modulo tick offset so the strip wraps cleanly for either scroll direction. */
internal fun tickScrollOffset(
    scrollDp: Float,
    density: Float,
    tickSpacingPx: Float,
): Float {
    if (!scrollDp.isFinite() || !density.isFinite() || density <= 0f) return 0f
    if (!tickSpacingPx.isFinite() || tickSpacingPx <= 0f) return 0f
    val raw = (scrollDp * density) % tickSpacingPx
    if (!raw.isFinite()) return 0f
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
 *   via [HapticsAndInputApiManager], capped at [MAX_DETENTS_PER_EVENT] IPC calls per event.
 * - Live tabular monospace (`tnum`) numeric readout ([studioTimecodeStyle()]) that stays
 *   single-line and ellipsizes; the readout is hidden from accessibility while the drum's
 *   contentDescription/stateDescription always expose the full numeric value.
 * - **2-finger 0.1x** fine gear.
 * - Optional [valueRange] bounds initial state, drags, TalkBack [ProgressBarRangeInfo]/
 *   `SetProgress` and the Increment/Decrement actions symmetrically. Bounded drums keep
 *   `stateDescription` + custom actions (Task038 contract) alongside the coarse range seek.
 * - Focusable with a WCAG 2.4.7 focus ring; arrow keys step HORIZONTAL drums via
 *   Left/Right and VERTICAL drums via Up/Down (Shift = 0.1x fine step), leaving the
 *   cross-axis keys free for parent scroll containers.
 *
 * Layout notes: BoxWithConstraints horizontal padding assumes a bounded caller width;
 * LaunchedEffect(value, valueRange) re-syncs after parent recomposition. 48.dp vertical
 * drums at fontScale = 2.0f have a ~2-glyph visual ceiling (single-line ellipsis) - prefer
 * >= 88.dp width for full 5-character readouts (e.g. "60.00") or HORIZONTAL orientation for
 * labeled readouts. VERTICAL drums with maxWidth >= 93.dp at fontScale < 1.1f apply 16.dp
 * horizontal padding (+2.dp past the 14.dp outer notches); crossing 1.1f switches to 8.dp
 * padding with 2.dp shortened side notches.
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
    valueRange: ClosedFloatingPointRange<Float>? = null,
) {
    val haptics = hapticsAndInput ?: rememberHapticsAndInputApiManager()
    val density = LocalDensity.current.density
    val currentDensity by rememberUpdatedState(density)

    var current by remember { mutableFloatStateOf(clampToRange(sanitizeVernierFloat(value), valueRange)) }

    // keep in sync when parent-controlled value changes externally
    LaunchedEffect(value, valueRange) { current = clampToRange(sanitizeVernierFloat(value), valueRange) }

    // live callbacks/values inside pointerInput without restarting the gesture handler
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnCommit by rememberUpdatedState(onCommit)
    val currentStep by rememberUpdatedState(step)
    val currentHaptics by rememberUpdatedState(haptics)
    val currentOrientation by rememberUpdatedState(orientation)
    val currentValueProvider by rememberUpdatedState(valueProvider)
    val currentValueRange by rememberUpdatedState(valueRange)

    // gesture-local holders; scrollDp backed by Compose state so Canvas redraws on drum scroll
    val drag = remember { VernierDragState() }

    var isFocused by remember { mutableStateOf(false) }

    val effectiveMinTouchTarget =
        if (LocalLargeTouchTargets.current) minTouchTarget.coerceAtLeast(48.dp) else minTouchTarget
    val effectiveMinHeight =
        if (LocalDensity.current.fontScale > 1.5f) {
            maxOf(effectiveMinTouchTarget, 36.dp)
        } else {
            effectiveMinTouchTarget
        }
    val range = valueRange
    val safeSemanticsRange =
        if (range != null &&
            range.start.isFinite() &&
            range.endInclusive.isFinite() &&
            range.start <= range.endInclusive
        ) {
            if (range.start == range.endInclusive) {
                val up = Math.nextUp(range.start)
                if (up.isFinite()) range.start..up else Math.nextDown(range.start)..range.start
            } else {
                range
            }
        } else {
            null
        }

    fun accessibleStep(): Float = if (currentStep.isFinite() && currentStep != 0f) kotlin.math.abs(currentStep) else 1f

    fun applyAccessibleValue(
        base: Float,
        target: Float,
    ) {
        val next = clampToRange(target, currentValueRange)
        currentOnValueChange(next)
        currentOnCommit(next)
        val providerAfter = currentValueProvider?.invoke()
        current =
            clampToRange(
                sanitizeVernierFloat(
                    if (providerAfter != null && providerAfter.isFinite() && providerAfter != base) {
                        providerAfter
                    } else {
                        next
                    },
                    next,
                ),
                currentValueRange,
            )
    }

    Box(
        modifier =
            modifier
                .defaultMinSize(minWidth = effectiveMinTouchTarget, minHeight = effectiveMinHeight)
                .background(LocalKinetixColors.current.surfaceChrome, RoundedCornerShape(StudioShapeTokens.radiusMd))
                .testTag("vernier_drum")
                .let {
                    if (isFocused) {
                        it.border(
                            1.5.dp,
                            LocalKinetixColors.current.accentPrimary,
                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                        )
                    } else {
                        it
                    }
                }.onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        val dir =
                            when {
                                orientation == VernierDrumOrientation.HORIZONTAL && ev.key == Key.DirectionRight -> 1f
                                orientation == VernierDrumOrientation.HORIZONTAL && ev.key == Key.DirectionLeft -> -1f
                                orientation == VernierDrumOrientation.VERTICAL && ev.key == Key.DirectionUp -> 1f
                                orientation == VernierDrumOrientation.VERTICAL && ev.key == Key.DirectionDown -> -1f
                                else -> 0f
                            }
                        if (dir == 0f) {
                            false
                        } else {
                            val baseStep = accessibleStep()
                            val s = (if (ev.isShiftPressed) baseStep * 0.1f else baseStep) * dir
                            val b = sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current)
                            applyAccessibleValue(b, sanitizeVernierFloat(b + s, b))
                            drag.scrollDp = (drag.scrollDp + VERNIER_DETENT_DP * dir).takeIf { it.isFinite() } ?: 0f
                            true
                        }
                    }
                }.onFocusChanged {
                    isFocused = it.isFocused
                    if (!it.isFocused) drag.scrollDp = 0f
                }.focusable()
                .semantics(mergeDescendants = true) {
                    contentDescription = if (label.isNotBlank()) "$label vernier drum" else "Vernier drum"
                    stateDescription = formatReadout("", current)
                    customActions =
                        listOf(
                            CustomAccessibilityAction("Increment") {
                                val base = sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current)
                                applyAccessibleValue(base, sanitizeVernierFloat(base + accessibleStep(), base))
                                true
                            },
                            CustomAccessibilityAction("Decrement") {
                                val base = sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current)
                                applyAccessibleValue(base, sanitizeVernierFloat(base - accessibleStep(), base))
                                true
                            },
                        )
                    val semanticsRange = safeSemanticsRange
                    if (semanticsRange != null) {
                        progressBarRangeInfo =
                            ProgressBarRangeInfo(clampToRange(current, valueRange), semanticsRange)
                        setProgress { target ->
                            if (target.isFinite()) {
                                applyAccessibleValue(
                                    sanitizeVernierFloat(currentValueProvider?.invoke() ?: current, current),
                                    target,
                                )
                                true
                            } else {
                                false
                            }
                        }
                    }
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
                                if (!posPx.isFinite()) continue

                                when (event.type) {
                                    PointerEventType.Press -> {
                                        event.changes.forEach { it.consume() }
                                        currentValueProvider?.invoke()?.let {
                                            current = clampToRange(sanitizeVernierFloat(it, current), currentValueRange)
                                        }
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
                                            val safeDensity =
                                                if (currentDensity.isFinite() && currentDensity >= 0.1f) {
                                                    currentDensity
                                                } else {
                                                    1f
                                                }
                                            val rawDp = deltaPx / safeDensity
                                            if (!rawDp.isFinite()) continue
                                            // vertical drum: drag down = increase; invert for natural feel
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
                                                val rawSpeed = kotlin.math.abs(signedDp) / dtSec
                                                val speedDpPerSec = if (rawSpeed.isFinite()) rawSpeed else 0f
                                                val intensity = OmniTrackpadMath.detentIntensity(speedDpPerSec)
                                                repeat(detents.coerceAtMost(MAX_DETENTS_PER_EVENT)) {
                                                    currentHaptics.tickVernierDetent(intensity)
                                                }
                                            }

                                            if (appliedDp != 0f && currentStep.isFinite() && currentStep != 0f) {
                                                drag.moved = true
                                                val delta = appliedDp * currentStep * 0.25f
                                                val next =
                                                    clampToRange(
                                                        sanitizeVernierFloat(current + delta, current),
                                                        currentValueRange,
                                                    )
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
        Canvas(modifier = Modifier.matchParentSize().padding(4.dp)) {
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

            // DrawScope is a Density, but the captured `density` is a Float: guard it explicitly.
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val tickSpacingPx = VERNIER_DETENT_DP * safeDensity
            val compactHeight = size.height <= 36.dp.toPx()
            val narrowVertical = vertical && size.width <= 48.dp.toPx()
            val shortTicks =
                if (vertical) size.width <= 84.dp.toPx() || fontScale >= 1.1f else fontScale >= 1.1f
            val tickLenPx = if (shortTicks) 2.dp.toPx() else 6.dp.toPx()
            val notchLenPx = if (shortTicks) 2.dp.toPx() else tickLenPx + 4.dp.toPx()
            val tickColor = canvasColors.dividerHairline
            val scroll = tickScrollOffset(drag.scrollDp, safeDensity, tickSpacingPx)
            if (vertical) {
                if (!narrowVertical && !compactHeight) {
                    var yy = scroll - tickSpacingPx
                    while (tickSpacingPx.isFinite() && tickSpacingPx >= 1f && yy <= h + tickSpacingPx) {
                        drawLine(tickColor, Offset(0f, yy), Offset(tickLenPx, yy), strokeWidth = 1f)
                        drawLine(tickColor, Offset(w - tickLenPx, yy), Offset(w, yy), strokeWidth = 1f)
                        yy += tickSpacingPx
                    }
                    // center cyan indicator notch
                    drawLine(
                        canvasColors.accentPrimary,
                        Offset(0f, h / 2f),
                        Offset(notchLenPx, h / 2f),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawLine(
                        canvasColors.accentPrimary,
                        Offset(w - notchLenPx, h / 2f),
                        Offset(w, h / 2f),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            } else {
                if (!compactHeight) {
                    var xx = scroll - tickSpacingPx
                    while (tickSpacingPx.isFinite() && tickSpacingPx >= 1f && xx <= w + tickSpacingPx) {
                        drawLine(tickColor, Offset(xx, 0f), Offset(xx, tickLenPx), strokeWidth = 1f)
                        drawLine(tickColor, Offset(xx, h - tickLenPx), Offset(xx, h), strokeWidth = 1f)
                        xx += tickSpacingPx
                    }
                    drawLine(
                        canvasColors.accentPrimary,
                        Offset(w / 2f, 0f),
                        Offset(w / 2f, notchLenPx),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawLine(
                        canvasColors.accentPrimary,
                        Offset(w / 2f, h - notchLenPx),
                        Offset(w / 2f, h),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            }

            // outer recessed stroke (suppressed when the drum is too short for it)
            if (!compactHeight) {
                drawRect(
                    canvasColors.dividerHairline,
                    topLeft = Offset(0f, 0f),
                    size = size,
                    style = Stroke(1.dp.toPx()),
                )
            }
        }

        // live tabular monospace readout (tnum): single line, ellipsized, hidden from TalkBack
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val horizontalPadding =
                when {
                    orientation == VernierDrumOrientation.HORIZONTAL -> 8.dp
                    effectiveMinTouchTarget < 48.dp && minWidth < 57.dp -> 0.dp
                    !maxWidth.value.isFinite() -> 8.dp
                    maxWidth < 57.dp -> 0.dp
                    maxWidth < 93.dp || LocalDensity.current.fontScale >= 1.1f -> 8.dp
                    else -> 16.dp
                }
            Text(
                text = formatReadout(label, current),
                color = LocalKinetixColors.current.inkPrimary,
                style = studioTimecodeStyle(),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier =
                    Modifier
                        .padding(horizontal = horizontalPadding)
                        .testTag("vernier_drum_readout")
                        .semantics { hideFromAccessibility() },
            )
        }
    }
}

/** Clamps [value] into [range] only when it is finite and non-inverted. */
private fun clampToRange(
    value: Float,
    range: ClosedFloatingPointRange<Float>?,
): Float {
    if (range == null) return value
    if (!range.start.isFinite() || !range.endInclusive.isFinite() || range.start > range.endInclusive) return value
    return value.coerceIn(range.start, range.endInclusive)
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
