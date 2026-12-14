/*
 * Kinetix3D Studio — ui-studio
 * Phase 7A timeline beat markers & magnetic beat-snap.
 *
 * Pure-Kotlin snap math (100% JVM-testable without Compose runtime) + a pure
 * Canvas overlay. Non-interactive (zero pointerInput / clickable; timeline
 * gestures pass through). Never reads playheadUsState (KinetixRecomp == 0,
 * zero recomposition on playhead ticks).
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import com.kinetix3d.ui.theme.LocalKinetixColors

object BeatSnapMath {
    const val DEFAULT_TOLERANCE_US: Long = 80_000L

    /**
     * Snaps [ptsUs] to the nearest beat in [beatsUs] within [toleranceUs] using
     * O(log N) binary search with overflow-safe 64-bit distance checks.
     * Handles empty, unsorted, negative, and Long.MIN_VALUE / Long.MAX_VALUE inputs.
     */
    fun snapToNearestBeat(
        ptsUs: Long,
        beatsUs: List<Long>,
        toleranceUs: Long = DEFAULT_TOLERANCE_US,
    ): Long {
        if (beatsUs.isEmpty() || toleranceUs <= 0L) return ptsUs

        val sorted: List<Long> = if (beatsUs.isNonDecreasing()) beatsUs else beatsUs.sorted()

        // Kotlin binarySearch returns the index when found, or -(insertionPoint) - 1 when not found.
        val rawIndex = sorted.binarySearch(ptsUs)
        val insertionPoint = if (rawIndex >= 0) rawIndex else -(rawIndex + 1)

        var bestBeat = ptsUs
        var bestDist = Long.MAX_VALUE
        var found = false

        for (candidateIndex in intArrayOf(insertionPoint - 1, insertionPoint)) {
            if (candidateIndex < 0 || candidateIndex >= sorted.size) continue
            val beat = sorted[candidateIndex]
            // Overflow-safe absolute distance: never evaluate a wrapped negative Long.
            val dist = if (beat >= ptsUs) beat - ptsUs else ptsUs - beat
            // Valid candidate only when dist in 0L..toleranceUs (rejects wrapped negative overflow!).
            if (dist !in 0L..toleranceUs) continue
            if (!found || dist < bestDist || (dist == bestDist && beat < bestBeat)) {
                bestBeat = beat
                bestDist = dist
                found = true
            }
        }
        return if (found) bestBeat else ptsUs
    }

    private fun List<Long>.isNonDecreasing(): Boolean {
        for (index in 1 until size) {
            if (this[index - 1] > this[index]) return false
        }
        return true
    }
}

/**
 * Zero-recomposition beat marker overlay. Early-returns immediately when
 * [beatsUs] is empty or [durationUs] <= 0L. Pure Canvas; no gestures.
 *
 * [scrollPxProvider] / [viewportWidthPxProvider] are read in draw phase only so
 * off-screen beats are culled without disturbing KinetixRecomp == 0.
 */
@Composable
fun BeatMarkersOverlay(
    beatsUs: List<Long>,
    durationUs: Long,
    modifier: Modifier = Modifier,
    scrollPxProvider: () -> Float = { 0f },
    viewportWidthPxProvider: () -> Float = { Float.MAX_VALUE },
) {
    if (beatsUs.isEmpty() || durationUs <= 0L) return

    val beatColor = LocalKinetixColors.current.semanticWarn
    val diamondPath = remember { Path() }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val diamondRadiusPx = 3f
        val diamondHalfHeightPx = 3f
        val visibleLeft = scrollPxProvider()
        val visibleRight = visibleLeft + viewportWidthPxProvider()
        beatsUs.forEach { beatUs ->
            val x = usToX(beatUs, w, durationUs)
            if (x < visibleLeft - diamondRadiusPx || x > visibleRight + diamondRadiusPx) return@forEach

            // Crisp vertical translucent beat guide line.
            drawLine(
                color = beatColor.copy(alpha = 0.35f),
                start = Offset(x, 0f),
                end = Offset(x, h),
                strokeWidth = 1f,
            )

            // Subtle top-ruler beat diamond marker.
            diamondPath.reset()
            diamondPath.moveTo(x, 0f)
            diamondPath.lineTo(x + diamondRadiusPx, diamondHalfHeightPx)
            diamondPath.lineTo(x, diamondHalfHeightPx * 2f)
            diamondPath.lineTo(x - diamondRadiusPx, diamondHalfHeightPx)
            diamondPath.close()
            drawPath(diamondPath, color = beatColor.copy(alpha = 0.6f))
        }
    }
}
