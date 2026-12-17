/*
 * Kinetix3D Studio — ui-studio
 * Pure timeline hit-testing and trim math. Phone-first policy: clip edges use a
 * 24dp hit target even though the visual handle is only 4dp wide.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.TimelineMarker
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val MIN_CLIP_DURATION_US = 100_000L
internal const val TRIM_EDGE_HIT_DP = 48f
internal const val MARKER_HIT_DP = 16f
internal const val TRIM_EDGE_INNER_HIT_DP = 24f
internal const val TRIM_EDGE_OUTER_HIT_DP = 20f
internal const val TRIM_EDGE_MIN_TOTAL_HIT_DP = 44f
internal const val CLIP_MOVE_HOLD_MS = 250L

// TASK-013C D-09: one unified trim-grip contract shared by rendering and hit-testing.
internal const val TRIM_GRIP_MIN_CLIP_DP = 56f
internal const val TRIM_GRIP_FULL_CLIP_DP = 112f
internal const val TRIM_GRIP_VISUAL_WIDTH_DP = 9f
internal const val CLIP_LABEL_MIN_WIDTH_DP = 36f

internal fun computePinchZoomScrollPx(
    oldPxPerSecond: Float,
    newPxPerSecond: Float,
    oldScrollPx: Float,
    focalXInViewportPx: Float,
): Int {
    if (!oldScrollPx.isFinite() || !focalXInViewportPx.isFinite()) return 0
    if (oldPxPerSecond <= 0f || !oldPxPerSecond.isFinite() || !newPxPerSecond.isFinite()) {
        return oldScrollPx.toInt().coerceAtLeast(0)
    }
    val scale = (newPxPerSecond / oldPxPerSecond).coerceAtLeast(0.01f)
    val focalTimelinePx = (oldScrollPx + focalXInViewportPx).coerceAtLeast(0f)
    return (focalTimelinePx * scale - focalXInViewportPx).roundToInt().coerceAtLeast(0)
}

internal fun deltaPxToUs(
    deltaPx: Float,
    pxPerSecond: Float,
    density: Float,
): Long {
    val pxPerUs = (pxPerSecond * density) / 1_000_000f
    if (pxPerUs <= 0f || !pxPerUs.isFinite() || !deltaPx.isFinite()) return 0L
    return (deltaPx / pxPerUs).roundToLong()
}

internal enum class ClipEdge { START, END }

internal data class ClipEdgeHit(
    val clip: TimelineClipUi,
    val edge: ClipEdge,
)

/** Single source of truth for both visual trim-grip rendering and edge hit-testing. */
internal data class TrimGripSpec(
    val enabled: Boolean,
    val inwardDp: Float,
    val outwardDp: Float,
)

internal fun resolveTrimGripSpec(clipWidthDp: Float): TrimGripSpec {
    if (!clipWidthDp.isFinite() || clipWidthDp < TRIM_GRIP_MIN_CLIP_DP) {
        return TrimGripSpec(enabled = false, inwardDp = 0f, outwardDp = 0f)
    }
    if (clipWidthDp >= TRIM_GRIP_FULL_CLIP_DP) {
        return TrimGripSpec(enabled = true, inwardDp = 24f, outwardDp = 24f)
    }
    val inward = ((clipWidthDp - 44f) / 2f).coerceIn(6f, 24f)
    val outward = (TRIM_EDGE_HIT_DP - inward).coerceAtLeast(16f)
    return TrimGripSpec(enabled = true, inwardDp = inward, outwardDp = outward)
}

/** Computes label left inset in px so clip titles never collide with the selected left trim grip. */
internal fun computeClipLabelLeftInsetPx(
    selected: Boolean,
    gripEnabled: Boolean,
    density: Float,
): Float {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    return if (selected && gripEnabled) {
        (TRIM_GRIP_VISUAL_WIDTH_DP + 5f) * safeDensity
    } else {
        8f * safeDensity
    }
}

internal fun hitTestClip(
    x: Float,
    y: Float,
    project: TimelineProjectUi,
    widthPx: Float,
    rulerPx: Float = 0f,
    trackPx: Float,
    durationUs: Long,
): TimelineClipUi? {
    if (!x.isFinite() ||
        !y.isFinite() ||
        !widthPx.isFinite() ||
        !trackPx.isFinite() ||
        !rulerPx.isFinite() ||
        y < rulerPx ||
        widthPx <= 0f ||
        trackPx <= 0f ||
        durationUs <= 0L
    ) {
        return null
    }
    val trackIndex = ((y - rulerPx) / trackPx).toInt()
    val track = project.tracks.getOrNull(trackIndex) ?: return null
    return track.clips.firstOrNull { clip ->
        val left = (clip.startUs.toFloat() / durationUs.toFloat()) * widthPx
        val right = ((clip.startUs + clip.durationUs).toFloat() / durationUs.toFloat()) * widthPx
        x in left..right
    }
}

internal fun hitTestClipEdge(
    x: Float,
    y: Float,
    project: TimelineProjectUi,
    widthPx: Float,
    rulerPx: Float = 0f,
    trackPx: Float,
    durationUs: Long,
    edgeHitPx: Float,
    selectedClipId: String? = null,
    outerEdgeHitPx: Float = 0f,
    density: Float = 1f,
): ClipEdgeHit? {
    if (!x.isFinite() ||
        !y.isFinite() ||
        !widthPx.isFinite() ||
        !trackPx.isFinite() ||
        !rulerPx.isFinite() ||
        y < rulerPx ||
        widthPx <= 0f ||
        trackPx <= 0f ||
        durationUs <= 0L
    ) {
        return null
    }
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    if (selectedClipId != null && outerEdgeHitPx > 0f) {
        val trackIndex = ((y - rulerPx) / trackPx).toInt()
        val touchedTrack = project.tracks.getOrNull(trackIndex) ?: return null
        val selectedClip = touchedTrack.clips.firstOrNull { it.id == selectedClipId }
        if (selectedClip != null) {
            val leftSel = (selectedClip.startUs.toFloat() / durationUs.toFloat()) * widthPx
            val rightSel = ((selectedClip.startUs + selectedClip.durationUs).toFloat() / durationUs.toFloat()) * widthPx
            val clipWidthSel = (rightSel - leftSel).coerceAtLeast(0f)
            // TASK-013C D-09: a sub-56.dp clip has no visible grip, so its expanded
            // edge windows are skipped and the touch falls through to the standard
            // all-clips hit-test (never an early null: 013A fallthrough preserved).
            if (resolveTrimGripSpec(clipWidthSel / safeDensity).enabled) {
                val sorted = touchedTrack.clips.sortedBy { it.startUs }
                val selIndex = sorted.indexOfFirst { it.id == selectedClipId }
                val leftNeighbor = sorted.getOrNull(selIndex - 1)
                val rightNeighbor = sorted.getOrNull(selIndex + 1)
                val leftNeighborGapPx =
                    if (leftNeighbor == null) {
                        Float.POSITIVE_INFINITY
                    } else {
                        val lnRight =
                            ((leftNeighbor.startUs + leftNeighbor.durationUs).toFloat() / durationUs.toFloat()) *
                                widthPx
                        (leftSel - lnRight).coerceAtLeast(0f)
                    }
                val rightNeighborGapPx =
                    if (rightNeighbor == null) {
                        Float.POSITIVE_INFINITY
                    } else {
                        val rnLeft = (rightNeighbor.startUs.toFloat() / durationUs.toFloat()) * widthPx
                        (rnLeft - rightSel).coerceAtLeast(0f)
                    }
                val actualLeftOuterPx =
                    if (leftSel <= 0.5f) 0f else minOf(outerEdgeHitPx, leftSel, leftNeighborGapPx * 0.5f)
                val actualRightOuterPx = minOf(outerEdgeHitPx, rightNeighborGapPx * 0.5f)
                val minTotalHitPx = edgeHitPx + outerEdgeHitPx
                val leftInnerHitPx =
                    minOf((minTotalHitPx - actualLeftOuterPx).coerceAtLeast(edgeHitPx), clipWidthSel * 0.4f)
                val rightInnerHitPx =
                    minOf((minTotalHitPx - actualRightOuterPx).coerceAtLeast(edgeHitPx), clipWidthSel * 0.4f)
                val startMatch = x in (leftSel - actualLeftOuterPx)..(leftSel + leftInnerHitPx)
                val endMatch = x in (rightSel - rightInnerHitPx)..(rightSel + actualRightOuterPx)
                when {
                    startMatch && endMatch -> {
                        return ClipEdgeHit(
                            clip = selectedClip,
                            edge = if (abs(x - leftSel) <= abs(x - rightSel)) ClipEdge.START else ClipEdge.END,
                        )
                    }

                    startMatch -> {
                        return ClipEdgeHit(selectedClip, ClipEdge.START)
                    }

                    endMatch -> {
                        return ClipEdgeHit(selectedClip, ClipEdge.END)
                    }

                    else -> {
                        // Touch fell outside the selected clip's expanded edge windows:
                        // fall through to the standard all-clips edge hit-test below.
                    }
                }
            }
        }
        // Touched a different track or outside the selected windows: fall through.
    }
    val clip = hitTestClip(x, y, project, widthPx, rulerPx, trackPx, durationUs) ?: return null
    val left = (clip.startUs.toFloat() / durationUs.toFloat()) * widthPx
    val right = ((clip.startUs + clip.durationUs).toFloat() / durationUs.toFloat()) * widthPx
    val clipWidthPx = (right - left).coerceAtLeast(0f)
    // TASK-013C D-09: invisible accidental trims below 56.dp are impossible.
    if (!resolveTrimGripSpec(clipWidthPx / safeDensity).enabled) return null
    val effectiveEdgeHitPx = minOf(edgeHitPx, clipWidthPx * 0.35f)
    val startHit = abs(x - left) <= effectiveEdgeHitPx
    val endHit = abs(x - right) <= effectiveEdgeHitPx
    return when {
        startHit && endHit -> {
            ClipEdgeHit(
                clip = clip,
                edge = if (abs(x - left) <= abs(x - right)) ClipEdge.START else ClipEdge.END,
            )
        }

        startHit -> {
            ClipEdgeHit(clip, ClipEdge.START)
        }

        endHit -> {
            ClipEdgeHit(clip, ClipEdge.END)
        }

        else -> {
            null
        }
    }
}

/** Exact single-frame duration in microseconds for [fps] (clamped >= 1.0 fps, >= 1 us). */
internal fun frameDurationUs(fps: Double): Long {
    val safeFps = if (fps.isFinite() && fps >= 1.0) fps else 1.0
    return (1_000_000.0 / safeFps).toLong().coerceAtLeast(1L)
}

internal fun hitTestMarker(
    x: Float,
    y: Float,
    markers: List<com.kinetix3d.model.TimelineMarker>,
    widthPx: Float,
    rulerPx: Float,
    durationUs: Long,
    hitPx: Float,
): com.kinetix3d.model.TimelineMarker? {
    if (!x.isFinite() ||
        !y.isFinite() ||
        !widthPx.isFinite() ||
        !rulerPx.isFinite() ||
        y > rulerPx ||
        widthPx <= 0f ||
        durationUs <= 0L
    ) {
        return null
    }
    return markers
        .minByOrNull { marker ->
            abs(x - (marker.ptsUs.toFloat() / durationUs.toFloat()) * widthPx)
        }?.takeIf { marker ->
            abs(x - (marker.ptsUs.toFloat() / durationUs.toFloat()) * widthPx) <= hitPx
        }
}

internal fun xToUs(
    x: Float,
    widthPx: Float,
    durationUs: Long,
): Long {
    if (!x.isFinite() || !widthPx.isFinite() || widthPx <= 0f || durationUs <= 0L) return 0L
    val fraction = (x.coerceIn(0f, widthPx) / widthPx)
    return (fraction * durationUs).toLong().coerceIn(0L, durationUs)
}

internal fun usToX(
    ptsUs: Long,
    widthPx: Float,
    durationUs: Long,
): Float {
    if (!widthPx.isFinite() || widthPx <= 0f || durationUs <= 0L) return 0f
    val fraction = (ptsUs.toDouble() / durationUs.toDouble()).coerceIn(0.0, 1.0)
    return (fraction * widthPx).toFloat()
}

/** Standard NLE ruler major-tick ladder in microseconds (0.5s .. 60s). */
internal val RULER_MAJOR_STEPS_US: LongArray =
    longArrayOf(
        500_000L, // 0.5s (high zoom, >= 128 dp/s)
        1_000_000L, // 1s   (>= 64 dp/s)
        2_000_000L, // 2s   (>= 32 dp/s)
        5_000_000L, // 5s   (>= 12.8 dp/s)
        10_000_000L, // 10s
        15_000_000L, // 15s
        30_000_000L, // 30s
        60_000_000L, // 1:00
    )

/** Picks the finest NLE major-tick interval whose visual spacing is >= [minLabelSpacingDp]. */
internal fun computeAdaptiveRulerStepUs(
    pxPerSecondDp: Float,
    minLabelSpacingDp: Float = 64f,
): Long {
    if (!pxPerSecondDp.isFinite() || pxPerSecondDp <= 0f) return 5_000_000L
    val safeSpacing = if (minLabelSpacingDp.isFinite() && minLabelSpacingDp > 8f) minLabelSpacingDp else 64f
    for (stepUs in RULER_MAJOR_STEPS_US) {
        val spacingDp = (stepUs / 1_000_000f) * pxPerSecondDp
        if (spacingDp >= safeSpacing) return stepUs
    }
    return RULER_MAJOR_STEPS_US.last()
}

/** Formats a ruler tick timestamp cleanly (`0s`, `0.5s`, `12s`, `1:00`, `1:00.5`). */
internal fun formatRulerTickLabel(ptsUs: Long): String {
    val clamped = ptsUs.coerceAtLeast(0L)
    val wholeSec = clamped / 1_000_000L
    val remMs = (clamped % 1_000_000L) / 1_000L
    return when {
        wholeSec >= 60L -> {
            val mins = wholeSec / 60L
            val secs = wholeSec % 60L
            val secStr = secs.toString().padStart(2, '0')
            if (remMs == 500L) "$mins:$secStr.5" else "$mins:$secStr"
        }
        remMs == 500L -> "${wholeSec}.5s"
        else -> "${wholeSec}s"
    }
}

/** Resolves the track row under [y] (canvas coordinates, [rulerPx] band excluded) or null. */
internal fun resolveTrackAtY(
    y: Float,
    project: TimelineProjectUi,
    rulerPx: Float,
    trackPx: Float,
): TimelineTrackUi? {
    if (project.tracks.isEmpty() ||
        !y.isFinite() ||
        !rulerPx.isFinite() ||
        !trackPx.isFinite() ||
        y < rulerPx ||
        trackPx <= 0f
    ) {
        return null
    }
    val idx = ((y - rulerPx) / trackPx).toInt()
    return project.tracks.getOrNull(idx)
}

/** Snaps [candidateUs] to the nearest target within [thresholdUs]. */
internal fun snapUs(
    candidateUs: Long,
    targetsUs: List<Long>,
    thresholdUs: Long,
): Long {
    if (thresholdUs <= 0L) return candidateUs
    return targetsUs
        .minByOrNull { abs(it - candidateUs) }
        ?.takeIf { abs(it - candidateUs) <= thresholdUs }
        ?: candidateUs
}

/** Clip edges, the playhead and markers are snap targets; the dragged clip is excluded. */
internal fun snapTargetsUs(
    project: TimelineProjectUi,
    playheadUs: Long,
    markers: List<TimelineMarker>,
    excludeClipId: String?,
): List<Long> =
    buildList {
        project.tracks.forEach { track ->
            track.clips.forEach { clip ->
                if (clip.id != excludeClipId) {
                    add(clip.startUs)
                    add(clip.startUs + clip.durationUs)
                }
            }
        }
        add(playheadUs)
        markers.forEach { add(it.ptsUs) }
    }

internal fun trimRange(
    startUs: Long,
    endUs: Long,
    deltaUs: Long,
    edge: ClipEdge,
    minDurationUs: Long = MIN_CLIP_DURATION_US,
): Pair<Long, Long> =
    when (edge) {
        ClipEdge.START -> {
            val maxStart = (endUs - minDurationUs).coerceAtLeast(0L)
            val newStart = (startUs + deltaUs).coerceIn(0L, maxStart)
            newStart to endUs
        }

        ClipEdge.END -> {
            val newEnd = (endUs + deltaUs).coerceAtLeast(startUs + minDurationUs)
            startUs to newEnd
        }
    }
