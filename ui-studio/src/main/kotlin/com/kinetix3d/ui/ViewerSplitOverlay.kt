/*
 * Kinetix3D Studio — :ui-studio
 * Obsidian NLE **ViewerSplitOverlay**: Layer-1 Modifier.matchParentSize()
 * interactive A/B wipe divider overlay.
 *
 * - 2.dp LocalKinetixColors.current.accentPrimary vertical wipe line
 * - >= 44.dp draggable center handle
 * - A / B ObsidianPillBadge labels
 * - splitFraction clamped strictly 0.05f..0.95f via pure-Kotlin
 *   computeSplitFraction(dragX, widthPx) (zero-width safe)
 * - imperative onSplitFractionChanged WITHOUT forcing 60 Hz parent recomposition:
 *   fraction is non-delegated MutableState read only in draw/layout; the parent
 *   callback is invoked imperatively and no parent state is touched.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.hypot
import kotlin.math.roundToInt

/** splitFraction lower bound. */
const val SPLIT_FRACTION_MIN = 0.05f

/** splitFraction upper bound. */
const val SPLIT_FRACTION_MAX = 0.95f

/** Default split. */
const val SPLIT_FRACTION_DEFAULT = 0.5f

/** Wipe line width. */
val SPLIT_LINE_WIDTH = 2.dp

/** Draggable center handle size (>= 44.dp). */
val SPLIT_HANDLE_SIZE = 44.dp

/** Handle hit target (>= 44.dp). */
const val SPLIT_HANDLE_HIT_SIZE_DP = 44f

/**
 * Pure-Kotlin drag-to-fraction. `splitFraction = dragX / widthPx` clamped
 * strictly to [SPLIT_FRACTION_MIN]..[SPLIT_FRACTION_MAX]; zero-width safe
 * (non-positive / non-finite width -> [SPLIT_FRACTION_DEFAULT]); non-finite
 * dragX -> [SPLIT_FRACTION_DEFAULT].
 */
fun computeSplitFraction(
    dragX: Float,
    widthPx: Float,
): Float {
    if (!widthPx.isFinite() || widthPx <= 0f) return SPLIT_FRACTION_DEFAULT
    if (!dragX.isFinite()) return SPLIT_FRACTION_DEFAULT
    return (dragX / widthPx).coerceIn(SPLIT_FRACTION_MIN, SPLIT_FRACTION_MAX)
}

/** Clamp an existing fraction. */
fun clampSplitFraction(fraction: Float): Float =
    if (!fraction.isFinite()) SPLIT_FRACTION_DEFAULT else fraction.coerceIn(SPLIT_FRACTION_MIN, SPLIT_FRACTION_MAX)

/** >= 44.dp handle hit test (inclusive). */
fun isSplitHandleHit(
    touchXPx: Float,
    touchYPx: Float,
    handleCenterXPx: Float,
    handleCenterYPx: Float,
    density: Float,
    handleHitDp: Float = SPLIT_HANDLE_HIT_SIZE_DP,
): Boolean {
    val d = if (density.isFinite() && density > 0f) density else 1f
    val hitPx =
        (if (handleHitDp.isFinite()) handleHitDp else SPLIT_HANDLE_HIT_SIZE_DP).coerceAtLeast(
            SPLIT_HANDLE_HIT_SIZE_DP,
        ) *
            d
    return hypot((touchXPx - handleCenterXPx).toDouble(), (touchYPx - handleCenterYPx).toDouble()).toFloat() <= hitPx
}

/**
 * Layer-1 A/B wipe overlay. Place inside a Box; uses Modifier.matchParentSize().
 *
 * @param initialFraction initial split (clamped)
 * @param onSplitFractionChanged imperative; no forced parent recomposition
 */
@Composable
fun BoxScope.ViewerSplitOverlay(
    onSplitFractionChanged: (Float) -> Unit,
    modifier: Modifier = Modifier,
    initialFraction: Float = SPLIT_FRACTION_DEFAULT,
    aLabel: String = "A",
    bLabel: String = "B",
) {
    val density = LocalDensity.current
    val fractionState = rememberSaveable { mutableFloatStateOf(clampSplitFraction(initialFraction)) }
    var lastSyncedInitial by rememberSaveable { mutableFloatStateOf(clampSplitFraction(initialFraction)) }
    val onSplitFractionChangedState = rememberUpdatedState(onSplitFractionChanged)
    val handlePx = with(density) { SPLIT_HANDLE_SIZE.toPx() }
    var isDragging by remember { mutableStateOf(false) }
    LaunchedEffect(initialFraction) {
        val clampedInitial = clampSplitFraction(initialFraction)
        // Never clobber a restored/dragged fraction when initialFraction has not actually changed.
        if (!isDragging && clampedInitial != lastSyncedInitial) {
            fractionState.floatValue = clampedInitial
            lastSyncedInitial = clampedInitial
        }
    }

    BoxWithConstraints(
        modifier = modifier.matchParentSize(),
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val currentWidthPx by rememberUpdatedState(widthPx)

        // wipe line — reads fraction inside draw only
        val wipeColors = LocalKinetixColors.current
        Canvas(modifier = Modifier.fillMaxSize()) {
            val fraction = fractionState.value
            val x = (size.width * fraction).coerceIn(0f, size.width)
            drawLine(
                color = wipeColors.accentPrimary,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = with(density) { SPLIT_LINE_WIDTH.toPx() },
            )
            // hairline shadow for contrast
            drawLine(
                color = wipeColors.dividerHairline.copy(alpha = 0.6f),
                start = Offset(x + 1f, 0f),
                end = Offset(x + 1f, size.height),
                strokeWidth = 1f,
            )
        }

        // A / B ObsidianPillBadge labels
        ObsidianPillBadge(text = aLabel, modifier = Modifier.align(Alignment.TopStart).padding(8.dp))
        ObsidianPillBadge(text = bLabel, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))

        // >=44.dp full-height draggable hit strip centered on the wipe line; offset read in layout only
        Box(
            modifier =
                Modifier
                    .align(Alignment.CenterStart)
                    .offset {
                        IntOffset(
                            x = (widthPx * fractionState.value - handlePx / 2f).roundToInt(),
                            // Alignment.CenterStart already centers vertically; no extra y offset (fix double vertical offset).
                            y = 0,
                        )
                    }.width(SPLIT_HANDLE_SIZE)
                    .fillMaxHeight()
                    .pointerInput(Unit) {
                        // Keyed on Unit so a width resize never restarts (and leaks) the gesture;
                        // the current width is read through rememberUpdatedState instead.
                        try {
                            detectDragGestures(
                                onDragStart = { isDragging = true },
                                onDragEnd = { isDragging = false },
                                onDragCancel = { isDragging = false },
                            ) { change, dragAmount ->
                                change.consume()
                                val w = currentWidthPx
                                val current = fractionState.value
                                val next = computeSplitFraction(current * w + dragAmount.x, w)
                                fractionState.value = next
                                onSplitFractionChangedState.value(next) // imperative; no parent recomposition forced
                            }
                        } finally {
                            // A cancelled pointerInput coroutine must never leave isDragging stuck true.
                            isDragging = false
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            val handleColors = LocalKinetixColors.current
            Box(
                modifier =
                    Modifier
                        .size(SPLIT_HANDLE_SIZE)
                        .background(
                            handleColors.surfaceChrome.copy(alpha = 0.9f),
                            RoundedCornerShape(StudioShapeTokens.radiusPill),
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(SPLIT_HANDLE_SIZE)) {
                    drawLine(
                        color = handleColors.accentPrimary,
                        start = Offset(size.width / 2f - 6f, size.height / 2f),
                        end = Offset(size.width / 2f + 6f, size.height / 2f),
                        strokeWidth = 3f,
                    )
                    drawCircle(
                        color = handleColors.accentPrimary,
                        radius = 5f,
                        center =
                            Offset(
                                size.width / 2f,
                                size.height / 2f,
                            ),
                    )
                }
            }
        }
    }
}
