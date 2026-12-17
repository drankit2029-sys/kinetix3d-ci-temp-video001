// Kinetix3D Studio - engine-render: Phase 6B multi-clip export timeline (pure JVM).

package com.kinetix3d.render.export

import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.AudioSegment
import com.kinetix3d.media.MultiClipAudioPlan
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.ClipTimeRemapEvaluator

/** Sign-aware saturating add: never wraps past Long.MAX_VALUE / Long.MIN_VALUE. */
private fun saturatingAdd(
    a: Long,
    b: Long,
): Long =
    try {
        Math.addExact(a, b)
    } catch (_: ArithmeticException) {
        if (b >= 0L) Long.MAX_VALUE else Long.MIN_VALUE
    }

/** Sign-aware saturating subtract: never wraps past Long.MAX_VALUE / Long.MIN_VALUE. */
private fun saturatingSub(
    a: Long,
    b: Long,
): Long =
    try {
        Math.subtractExact(a, b)
    } catch (_: ArithmeticException) {
        if (b < 0L) Long.MAX_VALUE else Long.MIN_VALUE
    }

/**
 * One original-source video clip placed on the export timeline.
 *
 * [sourcePath] MUST point at the original asset — proxies are rejected by
 * [ExportSourceGuard]. [sourceOutUs] <= [sourceInUs] means "unspecified".
 */
data class ExportClipSource(
    val clipId: String,
    val sourcePath: String,
    val timelineInUs: Long,
    val timelineOutUs: Long,
    val sourceInUs: Long = 0L,
    val sourceOutUs: Long = 0L,
    val trackId: String = "v1",
    val reversed: Boolean = false,
    val audioGain: Float = 1f,
    val hasAudio: Boolean = true,
    /** Original source width (px); 0 = unknown. Never a proxy dimension. */
    val sourceWidth: Int = 0,
    /** Original source height (px); 0 = unknown. Never a proxy dimension. */
    val sourceHeight: Int = 0,
    /** Original (non-proxy) source path used for both video and audio. */
    val originalSourcePath: String = sourcePath,
    /** Bottom-to-top V<n> Z-order (V1 = 1, V2 = 2, ...); 0 = unspecified. */
    val trackOrder: Int = 0,
    val timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
    val nodeGraph: NodeGraph = NodeGraph(),
    val blendMode: BlendMode = BlendMode.NORMAL,
    /** Freeze frame: sourceInUs == sourceOutUs, always reads a single source frame. */
    val isFreezeFrame: Boolean = false,
) {
    init {
        require(clipId.isNotBlank()) { "clipId must not be blank" }
        require(timelineOutUs > timelineInUs) { "timelineOutUs must be > timelineInUs for clip '$clipId'" }
    }

    /** Timeline length in microseconds. */
    val lengthUs: Long get() = saturatingSub(timelineOutUs, timelineInUs).coerceAtLeast(0L)

    /** Source length in microseconds (timeline length when sourceOut unspecified). */
    val sourceLengthUs: Long
        get() = if (sourceOutUs > sourceInUs) saturatingSub(sourceOutUs, sourceInUs).coerceAtLeast(0L) else lengthUs

    /** Original-source effective source end (exclusive-ish), never proxy. */
    val effectiveSourceOutUs: Long
        get() =
            when {
                isFreezeFrame -> sourceInUs
                sourceOutUs > sourceInUs -> sourceOutUs
                else -> saturatingAdd(sourceInUs, sourceLengthUs)
            }
}

/** One resolved video cut inside the export window. */
data class VideoSegment(
    val clipId: String,
    val sourcePath: String,
    /** Absolute timeline start (us), clipped to the export window. */
    val timelineStartUs: Long,
    /** Absolute timeline end (us), clipped to the export window. */
    val timelineEndUs: Long,
    /** Segment start relative to the export window start (us). */
    val outputStartUs: Long,
    /** Segment end relative to the export window start (us). */
    val outputEndUs: Long,
    /** Original-source position (us) at [timelineStartUs]. */
    val sourceStartUs: Long,
    /** Original-source position (us) at [timelineEndUs]. */
    val sourceEndUs: Long,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val reversed: Boolean,
    val trackId: String,
    /** Bottom-to-top V<n> Z-order (V1 = 1, V2 = 2, ...); 0 = unspecified. */
    val trackOrder: Int = 0,
    /** Absolute clip timeline bounds (us) for time-remap evaluation. */
    val clipTimelineInUs: Long = timelineStartUs,
    val clipTimelineOutUs: Long = timelineEndUs,
    /** Clip source bounds (us), ordered low..high, for time-remap evaluation. */
    val clipSourceInUs: Long = minOf(sourceStartUs, sourceEndUs),
    val clipSourceOutUs: Long = maxOf(sourceStartUs, sourceEndUs),
    val timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
    val nodeGraph: NodeGraph = NodeGraph(),
    val blendMode: BlendMode = BlendMode.NORMAL,
    val isFreezeFrame: Boolean = false,
)

/** A [CutTransition] overlap region inside the export window. */
data class TransitionOverlap(
    val transitionId: String,
    val outgoingClipId: String,
    val incomingClipId: String,
    /** Cut point on the absolute timeline (us). */
    val cutUs: Long,
    /** Overlap start relative to the export window start (us). */
    val outputStartUs: Long,
    /** Overlap end relative to the export window start (us). */
    val outputEndUs: Long,
    /** Absolute overlap start (us). */
    val timelineStartUs: Long,
    /** Absolute overlap end (us). */
    val timelineEndUs: Long,
    val handlePolicy: HandlePolicy,
    val alignment: Float,
    /** Progress curve sampled 0->1 across the overlap is applied downstream. */
    val durationUs: Long,
    /** Transition preset graph (BuiltInTransitions) driving the compositor. */
    val nodeGraph: NodeGraph = NodeGraph(),
    /** User-authored progress curve; `KeyframeCurve.linear()` has no keyframes. */
    val progressCurve: KeyframeCurve<Float> = KeyframeCurve.linear(),
)

/** Full multi-clip export plan for `[startUs, startUs + rangeUs]`. */
data class MultiClipExportPlan(
    val startUs: Long,
    val rangeUs: Long,
    val videoSegments: List<VideoSegment>,
    val transitions: List<TransitionOverlap>,
    val audioSegments: List<AudioSegment>,
)

/** Pure-JVM planner. */
object MultiClipExportTimeline {
    /**
     * Builds a [MultiClipExportPlan]. Clips are sorted by timeline position;
     * each intersected clip yields a clipped [VideoSegment]; matching
     * [CutTransition]s produce [TransitionOverlap]s; audio-sync segments come
     * from 6A's [MultiClipAudioPlan]. Original-source resolution enforced per
     * clip via [ExportSourceGuard.validate].
     */
    fun plan(
        clips: List<ExportClipSource>,
        transitions: List<CutTransition> = emptyList(),
        startUs: Long,
        rangeUs: Long,
    ): MultiClipExportPlan {
        val windowStart = startUs.coerceAtLeast(0L)
        val safeRange = rangeUs.coerceAtLeast(0L)
        val windowEnd = saturatingAdd(windowStart, safeRange)

        // Original-source resolution; never export a proxy.
        clips.forEach { clip ->
            ExportSourceGuard.validate(clip.sourcePath, null)
            ExportSourceGuard.validate(clip.originalSourcePath, null)
        }

        val sorted = clips.sortedWith(compareBy({ it.timelineInUs }, { it.timelineOutUs }, { it.clipId }))

        val videoSegments = ArrayList<VideoSegment>()
        for (clip in sorted) {
            if (clip.timelineOutUs <= windowStart) continue
            if (clip.timelineInUs >= windowEnd) continue
            val overlapStart = maxOf(clip.timelineInUs, windowStart)
            val overlapEnd = minOf(clip.timelineOutUs, windowEnd)
            if (overlapStart >= overlapEnd) continue

            val offsetIn = saturatingSub(overlapStart, clip.timelineInUs)
            val offsetOut = saturatingSub(overlapEnd, clip.timelineInUs)
            val sourceLen = clip.sourceLengthUs
            val effectiveOut = clip.effectiveSourceOutUs

            val sourceStart: Long
            val sourceEnd: Long
            if (clip.isFreezeFrame) {
                // Freeze frame: a single source frame, always in range even when
                // a reversed freeze clip is clipped by the export window.
                sourceStart = clip.sourceInUs
                sourceEnd = clip.sourceInUs
            } else if (clip.reversed) {
                // Reversed: timeline start reads the END of the source range.
                sourceStart = saturatingSub(effectiveOut, offsetIn).coerceAtMost(effectiveOut)
                sourceEnd = saturatingSub(effectiveOut, offsetOut).coerceAtLeast(clip.sourceInUs)
            } else {
                sourceStart = saturatingAdd(clip.sourceInUs, offsetIn).coerceAtMost(effectiveOut)
                sourceEnd = saturatingAdd(clip.sourceInUs, offsetOut).coerceAtMost(effectiveOut)
            }

            // Guard against a degenerate source range (freeze frames are intentional).
            if (sourceStart == sourceEnd && sourceLen <= 0L && !clip.isFreezeFrame) continue

            videoSegments.add(
                VideoSegment(
                    clipId = clip.clipId,
                    sourcePath = clip.originalSourcePath,
                    timelineStartUs = overlapStart,
                    timelineEndUs = overlapEnd,
                    outputStartUs = overlapStart - windowStart,
                    outputEndUs = overlapEnd - windowStart,
                    sourceStartUs = sourceStart,
                    sourceEndUs = sourceEnd,
                    sourceWidth = clip.sourceWidth,
                    sourceHeight = clip.sourceHeight,
                    reversed = clip.reversed,
                    trackId = clip.trackId,
                    trackOrder = clip.trackOrder,
                    clipTimelineInUs = clip.timelineInUs,
                    clipTimelineOutUs = clip.timelineOutUs,
                    // Full clip source bounds (not the window-clipped segment
                    // range) so reversed playback evaluates identically to
                    // preview at any export window offset.
                    clipSourceInUs = clip.sourceInUs,
                    clipSourceOutUs = clip.effectiveSourceOutUs,
                    timeRemap = clip.timeRemap,
                    nodeGraph = clip.nodeGraph,
                    blendMode = clip.blendMode,
                    isFreezeFrame = clip.isFreezeFrame,
                ),
            )
        }

        // Cut transitions: overlap region around the cut point. Dangling
        // participants (ranged export cut boundary) are omitted (EXP-06).
        val byId = sorted.associateBy { it.clipId }
        val plannedClipIds = videoSegments.mapTo(HashSet(videoSegments.size)) { it.clipId }
        val transitionOverlaps = ArrayList<TransitionOverlap>()
        for (t in transitions) {
            if (t.outgoingClipId !in plannedClipIds || t.incomingClipId !in plannedClipIds) continue
            val outgoing = byId[t.outgoingClipId] ?: continue
            val incoming = byId[t.incomingClipId] ?: continue
            // Natural cut point: end of outgoing clip (== incoming start in a ripple cut).
            val cut = outgoing.timelineOutUs
            val align =
                if (t.alignment.isFinite()) {
                    t.alignment.coerceIn(0f, 1f).let { if (it == 0f) 0f else it }
                } else {
                    0.5f
                }
            val safeDuration = t.durationUs.coerceAtLeast(0L)
            val before = (safeDuration.toDouble() * align).toLong().coerceIn(0L, safeDuration)
            val after = safeDuration - before
            val overlapStart = saturatingSub(cut, before)
            val overlapEnd = saturatingAdd(cut, after)

            // Intersect with the export window.
            val clipStart = maxOf(overlapStart, windowStart)
            val clipEnd = minOf(overlapEnd, windowEnd)
            if (clipStart >= clipEnd) continue

            transitionOverlaps.add(
                TransitionOverlap(
                    transitionId = t.transitionId,
                    outgoingClipId = t.outgoingClipId,
                    incomingClipId = t.incomingClipId,
                    cutUs = cut,
                    outputStartUs = clipStart - windowStart,
                    outputEndUs = clipEnd - windowStart,
                    timelineStartUs = clipStart,
                    timelineEndUs = clipEnd,
                    handlePolicy = t.handlePolicy,
                    alignment = align,
                    durationUs = safeDuration,
                    nodeGraph = t.nodeGraph,
                    progressCurve = t.progressCurve,
                ),
            )
        }
        transitionOverlaps.sortBy { it.timelineStartUs }

        // Audio-sync segments (6A OfflineAudioMixer input). Original sources only;
        // freeze frames own no audio span.
        val audioClips =
            sorted
                .filter { it.hasAudio && !it.isFreezeFrame }
                .map { clip ->
                    AudioClipSource(
                        clipId = clip.clipId,
                        sourcePath = clip.originalSourcePath,
                        timelineInUs = clip.timelineInUs,
                        timelineOutUs = clip.timelineOutUs,
                        sourceInUs = clip.sourceInUs,
                        sourceOutUs = clip.effectiveSourceOutUs,
                        gain = clip.audioGain,
                        reversed = clip.reversed,
                    )
                }
        val audioSegments = MultiClipAudioPlan.resolve(audioClips, windowStart, safeRange)

        return MultiClipExportPlan(
            startUs = windowStart,
            rangeUs = safeRange,
            videoSegments = videoSegments,
            transitions = transitionOverlaps,
            audioSegments = audioSegments,
        )
    }

    /**
     * Returns the video segments active at output time [outputUs], ordered by
     * timeline start; both transition participants are returned inside an
     * overlap even when one clip's trimmed segment has already ended.
     */
    fun activeSegmentsAt(
        plan: MultiClipExportPlan,
        outputUs: Long,
    ): List<VideoSegment> {
        val active = ArrayList(plan.videoSegments.filter { outputUs in it.outputStartUs until it.outputEndUs })
        val transition =
            plan.transitions.firstOrNull { outputUs in it.outputStartUs until it.outputEndUs }
                ?: return active.sortedWith(SEGMENT_Z_ORDER)
        for (segment in plan.videoSegments) {
            val participant = segment.clipId == transition.outgoingClipId || segment.clipId == transition.incomingClipId
            if (participant && active.none { it.clipId == segment.clipId }) active.add(segment)
        }
        return active.sortedWith(SEGMENT_Z_ORDER)
    }

    /** Deterministic bottom-to-top Z-order: V1 (trackOrder = 1) precedes V2. */
    private val SEGMENT_Z_ORDER: Comparator<VideoSegment> =
        compareBy<VideoSegment>({ it.trackOrder }, { it.timelineStartUs }, { it.clipId })

    /** Original-source position (us) for [segment] at [outputUs]; freeze frames read one frame. */
    fun sourcePtsUsAt(
        segment: VideoSegment,
        outputUs: Long,
    ): Long {
        if (segment.isFreezeFrame) return segment.clipSourceInUs
        val absoluteTimelineUs = segment.timelineStartUs + (outputUs - segment.outputStartUs)
        return ClipTimeRemapEvaluator.evaluateSegmentSourcePtsUs(
            timelineInUs = segment.clipTimelineInUs,
            timelineOutUs = segment.clipTimelineOutUs,
            sourceInUs = segment.clipSourceInUs,
            sourceOutUs = segment.clipSourceOutUs,
            timeRemap = segment.timeRemap,
            reversed = segment.reversed,
            playheadUs = absoluteTimelineUs,
        )
    }

    /** Builds the export plan from a [ProjectState] snapshot (MP4 export + offscreen reader). */
    fun fromProjectState(
        state: ProjectState,
        startUs: Long,
        rangeUs: Long,
    ): MultiClipExportPlan {
        val comp = state.activeComposition()
        val videoTracks = comp.tracks.filter { it.type == TrackType.VIDEO }
        val anyVideoSolo = videoTracks.any { it.isSolo }
        val clips =
            comp.clips.values
                .sortedBy { it.timelineInUs }
                .mapNotNull { clip ->
                    val track = comp.trackById(clip.trackId) ?: return@mapNotNull null
                    if (track.type != TrackType.VIDEO) return@mapNotNull null
                    if (track.isMuted || (anyVideoSolo && !track.isSolo)) return@mapNotNull null
                    val asset = clip.assetId?.let { state.mediaPool[it] } ?: return@mapNotNull null
                    val trackIndex = videoTracks.indexOfFirst { it.trackId == clip.trackId }
                    ExportClipSource(
                        clipId = clip.clipId,
                        sourcePath = asset.uri,
                        timelineInUs = clip.timelineInUs,
                        timelineOutUs = clip.timelineOutUs,
                        sourceInUs = clip.sourceInUs,
                        sourceOutUs = clip.sourceOutUs,
                        trackId = clip.trackId,
                        reversed = clip.reversed,
                        hasAudio = asset.kind == AssetKind.VIDEO,
                        sourceWidth = asset.width,
                        sourceHeight = asset.height,
                        originalSourcePath = asset.uri,
                        trackOrder = trackOrderFor(clip.trackId, videoTracks.size, trackIndex),
                        timeRemap = clip.timeRemap,
                        nodeGraph = clip.nodeGraph,
                        blendMode = clip.blendMode,
                        isFreezeFrame = clip.sourceOutUs == clip.sourceInUs,
                    )
                }
        return plan(clips, comp.transitions.toList(), startUs, rangeUs)
    }

    /** Canonical bottom-to-top V<n> Z-order (V1 -> 1, V2 -> 2, ...) with a reversed-list fallback. */
    internal fun trackOrderFor(
        trackId: String,
        videoTrackCount: Int,
        trackIndex: Int,
    ): Int {
        val parsed = trackId.removePrefix("V").toIntOrNull()?.takeIf { trackId.startsWith("V") && it > 0 }
        return parsed ?: (videoTrackCount - trackIndex).coerceAtLeast(1)
    }
}
