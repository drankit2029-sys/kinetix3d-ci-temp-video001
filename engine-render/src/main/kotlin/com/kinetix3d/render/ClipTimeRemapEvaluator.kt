/*
 * Kinetix3D Studio — engine-render
 * Pure-JVM clip time-remap evaluation: maps a timeline playhead to the source
 * timestamp for a clip, honouring ConstantRate / VelocityBezierCurve remaps
 * and reversed playback. Zero android.* imports so this is unit-testable.
 */

package com.kinetix3d.render

import com.kinetix3d.evaluator.SpeedRampIntegrator
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload

/**
 * Selects the base video clip driving the preview source: only
 * [VideoClipPayload] clips on VIDEO tracks qualify, so a V2 text/overlay clip
 * (e.g. "Title" 2s..6s) can never hijack the V1 base video source. Prefers the
 * V1 clip covering [playheadUs], then any covering base clip, then falls back
 * to the first V1 / first base clip so scrubbing never drops to an empty source.
 */
internal fun selectBaseVideoClip(
    comp: CompositionGraph,
    playheadUs: Long,
): ClipNode? {
    val baseVideoClips =
        comp.clips.values.filter {
            it.payload is VideoClipPayload && comp.trackById(it.trackId)?.type == TrackType.VIDEO
        }
    val v1Clips = baseVideoClips.filter { it.trackId == "V1" }
    return v1Clips.firstOrNull { playheadUs in it.timelineInUs until it.timelineOutUs }
        ?: baseVideoClips.firstOrNull { playheadUs in it.timelineInUs until it.timelineOutUs }
        ?: v1Clips.firstOrNull()
        ?: baseVideoClips.firstOrNull()
}

object ClipTimeRemapEvaluator {
    /**
     * Lock-free single-entry cache of the last (curve, integrator) pair so the
     * 60 fps UI path does not rebuild a [SpeedRampIntegrator] per frame.
     * A stale-pair race only ever rebuilds the integrator; evaluation stays pure.
     */
    @Volatile private var cachedRamp: Pair<KeyframeCurve<Float>, SpeedRampIntegrator>? = null

    /**
     * Maps a timeline playhead inside `[timelineInUs, timelineOutUs]` to the
     * original-source timestamp for a segment with source range
     * `[sourceInUs, sourceOutUs]`, honouring ConstantRate / VelocityBezierCurve
     * remaps and reversed playback. Shared by preview and export so both
     * execute the exact same single source of truth.
     *
     * Freeze-frame fast path: a degenerate source range
     * (`sourceOutUs <= sourceInUs`) always returns [sourceInUs], matching
     * `ProjectState.kt:519 require(sourceOutUs >= sourceInUs)`.
     */
    fun evaluateSegmentSourcePtsUs(
        timelineInUs: Long,
        timelineOutUs: Long,
        sourceInUs: Long,
        sourceOutUs: Long,
        timeRemap: TimeRemapSpec,
        reversed: Boolean,
        playheadUs: Long,
    ): Long {
        if (sourceOutUs <= sourceInUs) return sourceInUs
        val durationUs = (timelineOutUs - timelineInUs).coerceAtLeast(1L)
        val progress =
            ((playheadUs - timelineInUs).toDouble() / durationUs.toDouble())
                .coerceIn(0.0, 1.0)
                .toFloat()
        val sourceSpanUs = (sourceOutUs - sourceInUs).coerceAtLeast(0L)
        val mappedOffsetUs =
            when (val remap = timeRemap) {
                is TimeRemapSpec.ConstantRate -> {
                    val safeRate = if (remap.rate.isFinite() && remap.rate > 0f) remap.rate.toDouble() else 1.0
                    ((playheadUs - timelineInUs).coerceAtLeast(0L) * safeRate)
                        .toLong()
                        .coerceIn(0L, sourceSpanUs)
                }

                is TimeRemapSpec.VelocityBezierCurve -> {
                    val curve = remap.curve
                    if (curve.keyframes.size < 2) {
                        (progress.toDouble() * sourceSpanUs.toDouble()).toLong().coerceIn(0L, sourceSpanUs)
                    } else {
                        val cached = cachedRamp
                        val integrator =
                            if (cached != null && cached.first == curve) {
                                cached.second
                            } else {
                                SpeedRampIntegrator.fromCurve(curve).also { cachedRamp = curve to it }
                            }
                        integrator.sourceTimeUs(progress, sourceSpanUs)
                    }
                }
            }
        return if (reversed) {
            (sourceOutUs - mappedOffsetUs).coerceIn(sourceInUs, sourceOutUs)
        } else {
            (sourceInUs + mappedOffsetUs).coerceIn(sourceInUs, sourceOutUs)
        }
    }

    fun evaluateSourcePtsUs(
        clip: ClipNode,
        playheadUs: Long,
    ): Long =
        evaluateSegmentSourcePtsUs(
            timelineInUs = clip.timelineInUs,
            timelineOutUs = clip.timelineOutUs,
            sourceInUs = clip.sourceInUs,
            sourceOutUs = clip.sourceOutUs,
            timeRemap = clip.timeRemap,
            reversed = clip.reversed,
            playheadUs = playheadUs,
        )
}
