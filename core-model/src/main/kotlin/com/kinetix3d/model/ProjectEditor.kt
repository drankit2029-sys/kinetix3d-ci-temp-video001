/*
 * Kinetix3D Studio — core-model
 * Pure timeline edit operations shared by the UI, WAL replay and export.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentList
import kotlin.math.floor
import kotlin.math.roundToLong

const val MIN_CLIP_DURATION_US: Long = 100_000L

object ProjectEditor {
    private fun finiteMediaDurationUs(
        state: ProjectState,
        clip: ClipNode,
    ): Long? {
        if (clip.assetId == null) return null
        if (clip.payload !is VideoClipPayload && clip.payload !is AudioClipPayload) return null
        val asset = state.mediaPool[clip.assetId] ?: return null
        if (asset.kind == AssetKind.IMAGE || asset.durationUs <= 0L) return null
        return asset.durationUs
    }

    private fun finiteMediaDurationForAsset(
        state: ProjectState,
        assetId: String?,
        @Suppress("UNUSED_PARAMETER") isAudio: Boolean,
    ): Long? {
        if (assetId == null) return null
        val asset = state.mediaPool[assetId] ?: return null
        if (asset.kind == AssetKind.IMAGE || asset.durationUs <= 0L) return null
        return asset.durationUs
    }

    private fun linkedGroup(
        composition: CompositionGraph,
        clip: ClipNode,
    ): List<ClipNode> =
        if (clip.linkGroupId == null) {
            listOf(clip)
        } else {
            composition.clips.values.filter { it.linkGroupId == clip.linkGroupId }
        }

    private fun uniqueLinkGroupId(
        composition: CompositionGraph,
        base: String,
    ): String {
        val used =
            composition.clips.values
                .mapNotNull { it.linkGroupId }
                .toSet()
        if (base !in used) return base
        var index = 2
        while ("$base-$index" in used) index++
        return "$base-$index"
    }

    private fun computeSplitSourceOutUs(
        clip: ClipNode,
        atUs: Long,
    ): Long? {
        val sourceSpan = clip.sourceOutUs - clip.sourceInUs
        val timelineSpan = clip.durationUs
        if (sourceSpan < 2L || timelineSpan <= 0L) return null
        if (sourceSpan == timelineSpan) {
            return (clip.sourceInUs + (atUs - clip.timelineInUs)).coerceIn(clip.sourceInUs + 1L, clip.sourceOutUs - 1L)
        }
        val proportional =
            clip.sourceInUs +
                (((atUs - clip.timelineInUs).toDouble() / timelineSpan.toDouble()) * sourceSpan.toDouble())
                    .roundToLong()
        return proportional.coerceIn(clip.sourceInUs + 1L, clip.sourceOutUs - 1L)
    }

    /**
     * Splits [clipId] at [atUs]. The left half keeps the original id; the right
     * half gets a unique `<id>-b` (then `-c`, …) id. Returns the original state
     * when the split point is outside the clip or too close to an edge.
     */
    fun splitClip(
        state: ProjectState,
        clipId: String,
        atUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        val group = linkedGroup(composition, clip)
        if (group.any { isTrackLocked(composition, it.trackId) }) return state
        if (atUs <= clip.timelineInUs + MIN_CLIP_DURATION_US) return state
        if (atUs >= clip.timelineOutUs - MIN_CLIP_DURATION_US) return state
        val primaryLeftSourceOut = computeSplitSourceOutUs(clip, atUs) ?: return state
        val leftLinkGroup = clip.linkGroupId
        var clips = composition.clips
        val retargetMap = mutableMapOf<String, String>()
        val primarySplitSourceUs =
            if (clip.reversed) {
                (clip.sourceOutUs - (primaryLeftSourceOut - clip.sourceInUs))
                    .coerceIn(clip.sourceInUs + 1L, clip.sourceOutUs - 1L)
            } else {
                primaryLeftSourceOut
            }
        val left =
            if (clip.reversed) {
                // Reversed playback runs backward from sourceOutUs toward sourceInUs:
                // the left (earlier) half keeps the upper source range.
                clip.copy(
                    timelineOutUs = atUs,
                    sourceInUs = primarySplitSourceUs,
                    sourceOutUs = clip.sourceOutUs,
                    linkGroupId = leftLinkGroup,
                )
            } else {
                clip.copy(
                    timelineOutUs = atUs,
                    sourceOutUs = primaryLeftSourceOut,
                    linkGroupId = leftLinkGroup,
                )
            }
        val rightLinkGroup =
            leftLinkGroup?.let { uniqueLinkGroupId(composition, "$it-r") }
        val right =
            if (clip.reversed) {
                // The right (later) half keeps the lower source range.
                clip.copy(
                    clipId = uniqueClipId(composition, clipId),
                    timelineInUs = atUs,
                    sourceInUs = clip.sourceInUs,
                    sourceOutUs = primarySplitSourceUs,
                    linkGroupId = rightLinkGroup,
                )
            } else {
                clip.copy(
                    clipId = uniqueClipId(composition, clipId),
                    timelineInUs = atUs,
                    sourceInUs = primaryLeftSourceOut,
                    linkGroupId = rightLinkGroup,
                )
            }
        clips = clips.putting(left.clipId, left).putting(right.clipId, right)
        retargetMap[clipId] = right.clipId
        if (leftLinkGroup != null) {
            val companions =
                composition.clips.values.filter { it.clipId != clipId && it.linkGroupId == leftLinkGroup }
            for (c in companions) {
                val spans =
                    atUs > c.timelineInUs + MIN_CLIP_DURATION_US && atUs < c.timelineOutUs - MIN_CLIP_DURATION_US
                when {
                    spans -> {
                        val cLeftSourceOut = computeSplitSourceOutUs(c, atUs)
                        if (cLeftSourceOut != null) {
                            val cSplitSourceUs =
                                if (c.reversed) {
                                    (c.sourceOutUs - (cLeftSourceOut - c.sourceInUs))
                                        .coerceIn(c.sourceInUs + 1L, c.sourceOutUs - 1L)
                                } else {
                                    cLeftSourceOut
                                }
                            val cLeft =
                                if (c.reversed) {
                                    c.copy(
                                        timelineOutUs = atUs,
                                        sourceInUs = cSplitSourceUs,
                                        sourceOutUs = c.sourceOutUs,
                                        linkGroupId = leftLinkGroup,
                                    )
                                } else {
                                    c.copy(
                                        timelineOutUs = atUs,
                                        sourceOutUs = cLeftSourceOut,
                                        linkGroupId = leftLinkGroup,
                                    )
                                }
                            val cRight =
                                if (c.reversed) {
                                    c.copy(
                                        clipId = uniqueClipId(composition.copy(clips = clips), c.clipId),
                                        timelineInUs = atUs,
                                        sourceInUs = c.sourceInUs,
                                        sourceOutUs = cSplitSourceUs,
                                        linkGroupId = rightLinkGroup,
                                    )
                                } else {
                                    c.copy(
                                        clipId = uniqueClipId(composition.copy(clips = clips), c.clipId),
                                        timelineInUs = atUs,
                                        sourceInUs = cLeftSourceOut,
                                        linkGroupId = rightLinkGroup,
                                    )
                                }
                            clips = clips.putting(cLeft.clipId, cLeft).putting(cRight.clipId, cRight)
                            retargetMap[c.clipId] = cRight.clipId
                        } else {
                            clips = clips.putting(c.clipId, c.copy(linkGroupId = null))
                        }
                    }

                    c.timelineOutUs <= atUs -> {
                        clips = clips.putting(c.clipId, c.copy(linkGroupId = leftLinkGroup))
                    }

                    c.timelineInUs >= atUs -> {
                        clips = clips.putting(c.clipId, c.copy(linkGroupId = rightLinkGroup))
                    }

                    else -> {
                        clips = clips.putting(c.clipId, c.copy(linkGroupId = null))
                    }
                }
            }
        }
        val updatedTransitions =
            composition.transitions
                .map { transition ->
                    val retargeted = retargetMap[transition.outgoingClipId]
                    if (retargeted != null) transition.copy(outgoingClipId = retargeted) else transition
                }.toPersistentList()
        val updatedComposition = composition.copy(clips = clips, transitions = updatedTransitions)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /** Splits every clip that spans [atUs] across all tracks. */
    fun splitAll(
        state: ProjectState,
        atUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val ids =
            composition.clips.values
                .filter { !isTrackLocked(composition, it.trackId) }
                .filter { atUs > it.timelineInUs + MIN_CLIP_DURATION_US }
                .filter { atUs < it.timelineOutUs - MIN_CLIP_DURATION_US }
                .map { it.clipId }
        return ids.fold(state) { current, id -> splitClip(current, id, atUs) }
    }

    /** Source-media units consumed per timeline unit (time-remap aware). */
    private fun effectiveSourceRate(clip: ClipNode): Double =
        when (val tr = clip.timeRemap) {
            is TimeRemapSpec.ConstantRate -> {
                tr.rate.toDouble().coerceAtLeast(1e-6)
            }

            else -> {
                val srcSpan = (clip.sourceOutUs - clip.sourceInUs).coerceAtLeast(1L).toDouble()
                val tlSpan = clip.durationUs.coerceAtLeast(1L).toDouble()
                (srcSpan / tlSpan).coerceAtLeast(1e-6)
            }
        }

    private fun scaleTimelineToSourceUs(
        deltaTimelineUs: Long,
        rate: Double,
    ): Long = (deltaTimelineUs.toDouble() * rate).roundToLong()

    private fun maxTimelineSpanForSource(
        sourceBudgetUs: Long,
        rate: Double,
    ): Long = floor(sourceBudgetUs.coerceAtLeast(0L).toDouble() / rate).toLong()

    private fun saturatingAdd(
        a: Long,
        b: Long,
    ): Long =
        try {
            Math.addExact(a, b)
        } catch (_: ArithmeticException) {
            if (b >= 0L) Long.MAX_VALUE else Long.MIN_VALUE
        }

    private fun saturatingSub(
        a: Long,
        b: Long,
    ): Long =
        try {
            Math.subtractExact(a, b)
        } catch (_: ArithmeticException) {
            if (a >= 0L && b < 0L) Long.MAX_VALUE else Long.MIN_VALUE
        }

    fun trimClip(
        state: ProjectState,
        clipId: String,
        newInUs: Long,
        newOutUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        val group = linkedGroup(composition, clip)
        if (group.any { isTrackLocked(composition, it.trackId) }) return state
        val groupIds = group.map { it.clipId }.toSet()
        val reqDeltaIn = newInUs - clip.timelineInUs
        val reqDeltaOut = newOutUs - clip.timelineOutUs
        var minDeltaIn = Long.MIN_VALUE
        var maxDeltaIn = Long.MAX_VALUE
        var minDeltaOut = Long.MIN_VALUE
        var maxDeltaOut = Long.MAX_VALUE
        for (m in group) {
            val onTrack =
                composition.clips.values.filter { it.trackId == m.trackId && it.clipId !in groupIds }
            val leftNeighbor =
                onTrack.filter { it.timelineOutUs <= m.timelineInUs }.maxByOrNull { it.timelineOutUs }
            val rightNeighbor =
                onTrack.filter { it.timelineInUs >= m.timelineOutUs }.minByOrNull { it.timelineInUs }
            val rate = effectiveSourceRate(m)
            val sourceSpan = (m.sourceOutUs - m.sourceInUs).coerceAtLeast(1L)
            val mediaDur = finiteMediaDurationUs(state, m)
            val maxShrinkUs = maxTimelineSpanForSource(sourceSpan - 1L, rate)
            // Reversed playback walks sourceOutUs -> sourceInUs, so the left timeline edge
            // moves sourceOutUs and the right edge moves sourceInUs.
            val leftSrcHeadroom: Long
            val rightSrcHeadroom: Long
            if (!m.reversed) {
                leftSrcHeadroom = maxTimelineSpanForSource(m.sourceInUs, rate)
                rightSrcHeadroom =
                    mediaDur?.let { maxTimelineSpanForSource(it - m.sourceOutUs, rate) } ?: Long.MAX_VALUE
            } else {
                leftSrcHeadroom =
                    mediaDur?.let { maxTimelineSpanForSource(it - m.sourceOutUs, rate) } ?: Long.MAX_VALUE
                rightSrcHeadroom = maxTimelineSpanForSource(m.sourceInUs, rate)
            }
            val memberMinDeltaIn =
                maxOf(
                    -m.timelineInUs,
                    -leftSrcHeadroom,
                    leftNeighbor?.let { it.timelineOutUs - m.timelineInUs } ?: Long.MIN_VALUE,
                )
            val memberMaxDeltaIn = minOf(m.durationUs - MIN_CLIP_DURATION_US, maxShrinkUs)
            val memberMinDeltaOut =
                maxOf(MIN_CLIP_DURATION_US - m.durationUs, -maxShrinkUs)
            val memberMaxDeltaOut =
                minOf(
                    rightNeighbor?.let { it.timelineInUs - m.timelineOutUs } ?: Long.MAX_VALUE,
                    rightSrcHeadroom,
                )
            minDeltaIn = maxOf(minDeltaIn, memberMinDeltaIn)
            maxDeltaIn = minOf(maxDeltaIn, memberMaxDeltaIn)
            minDeltaOut = maxOf(minDeltaOut, memberMinDeltaOut)
            maxDeltaOut = minOf(maxDeltaOut, memberMaxDeltaOut)
        }
        if (minDeltaIn > maxDeltaIn || minDeltaOut > maxDeltaOut) return state
        var deltaIn = 0L
        var deltaOut = 0L
        when {
            reqDeltaIn != 0L && reqDeltaOut == 0L -> {
                deltaIn = reqDeltaIn.coerceIn(minDeltaIn, maxDeltaIn)
            }

            reqDeltaOut != 0L && reqDeltaIn == 0L -> {
                deltaOut = reqDeltaOut.coerceIn(minDeltaOut, maxDeltaOut)
            }

            reqDeltaIn != 0L && reqDeltaOut != 0L -> {
                deltaIn = reqDeltaIn.coerceIn(minDeltaIn, maxDeltaIn)
                val adjMinDeltaOut =
                    group.maxOf { m ->
                        val rate = effectiveSourceRate(m)
                        val remainingSourceSpan =
                            (m.sourceOutUs - m.sourceInUs) - scaleTimelineToSourceUs(deltaIn, rate)
                        maxOf(
                            MIN_CLIP_DURATION_US - (m.durationUs - deltaIn),
                            -maxTimelineSpanForSource(remainingSourceSpan - 1L, rate),
                        )
                    }
                if (adjMinDeltaOut > maxDeltaOut) return state
                deltaOut = reqDeltaOut.coerceIn(adjMinDeltaOut, maxDeltaOut)
            }

            else -> {
                return state
            }
        }
        if (deltaIn == 0L && deltaOut == 0L) return state
        var clips = composition.clips
        for (m in group) {
            val rate = effectiveSourceRate(m)
            val mediaDur = finiteMediaDurationUs(state, m)
            val srcDeltaIn = scaleTimelineToSourceUs(deltaIn, rate)
            val srcDeltaOut = scaleTimelineToSourceUs(deltaOut, rate)
            val newSourceIn: Long
            val newSourceOut: Long
            if (!m.reversed) {
                val maxIn = mediaDur?.let { (it - 1L).coerceAtLeast(0L) }
                newSourceIn =
                    (m.sourceInUs + srcDeltaIn).coerceAtLeast(0L).let { v ->
                        maxIn?.let { v.coerceAtMost(it) } ?: v
                    }
                newSourceOut =
                    (m.sourceOutUs + srcDeltaOut).coerceAtLeast(newSourceIn + 1L).let { v ->
                        mediaDur?.let { v.coerceAtMost(it) } ?: v
                    }
            } else {
                val clampedOut =
                    (m.sourceOutUs - srcDeltaIn).let { v ->
                        mediaDur?.let { v.coerceAtMost(it) } ?: v
                    }
                newSourceOut = clampedOut.coerceAtLeast(1L)
                newSourceIn = (m.sourceInUs - srcDeltaOut).coerceIn(0L, newSourceOut - 1L)
            }
            clips =
                clips.putting(
                    m.clipId,
                    m.copy(
                        timelineInUs = m.timelineInUs + deltaIn,
                        timelineOutUs = m.timelineOutUs + deltaOut,
                        sourceInUs = newSourceIn,
                        sourceOutUs = newSourceOut,
                    ),
                )
        }
        val updatedComposition = composition.copy(clips = clips)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    fun clampReversedRippleSourceRange(
        sourceInUs: Long,
        sourceOutUs: Long,
        srcDelta: Long,
    ): Pair<Long, Long> {
        val safeOut = sourceOutUs.coerceAtLeast(1L)
        val shiftedIn =
            try {
                Math.subtractExact(sourceInUs, srcDelta)
            } catch (_: ArithmeticException) {
                if (srcDelta < 0L) Long.MAX_VALUE else Long.MIN_VALUE
            }
        return shiftedIn.coerceIn(0L, safeOut - 1L) to safeOut
    }

    /**
     * Trims the clip's out point and shifts every later clip on the same track
     * by the same delta, closing or opening the gap.
     */
    fun rippleTrimOut(
        state: ProjectState,
        clipId: String,
        newOutUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        val group = linkedGroup(composition, clip)
        if (group.any { isTrackLocked(composition, it.trackId) }) return state
        val groupIds = group.map { it.clipId }.toSet()
        val reqDelta = newOutUs - clip.timelineOutUs
        if (reqDelta == 0L) return state
        var minDelta = Long.MIN_VALUE
        var maxDelta = Long.MAX_VALUE
        for (m in group) {
            val rate = effectiveSourceRate(m)
            val sourceSpan = (m.sourceOutUs - m.sourceInUs).coerceAtLeast(1L)
            val mediaDur = finiteMediaDurationUs(state, m)
            val maxShrinkUs = maxTimelineSpanForSource(sourceSpan - 1L, rate)
            // Reversed playback moves sourceInUs when the right timeline edge moves.
            val rightSrcHeadroom =
                if (!m.reversed) {
                    mediaDur?.let { maxTimelineSpanForSource(it - m.sourceOutUs, rate) } ?: Long.MAX_VALUE
                } else {
                    maxTimelineSpanForSource(m.sourceInUs, rate)
                }
            minDelta = maxOf(minDelta, MIN_CLIP_DURATION_US - m.durationUs, -maxShrinkUs)
            maxDelta = minOf(maxDelta, rightSrcHeadroom)
            for (d in composition.clips.values) {
                if (d.clipId in groupIds || d.trackId != m.trackId) continue
                if (d.timelineInUs >= m.timelineOutUs) {
                    if (isTrackLocked(composition, d.trackId)) {
                        // Locked downstream clip never shifts: m must not overlap it.
                        maxDelta = minOf(maxDelta, d.timelineInUs - m.timelineOutUs)
                    } else {
                        // Downstream shifts by the same delta, preserving its gap to
                        // m's new out point; only the >= 0 timeline bound can bind.
                        minDelta = maxOf(minDelta, -d.timelineInUs)
                    }
                }
            }
        }
        if (minDelta > maxDelta) return state
        val delta = reqDelta.coerceIn(minDelta, maxDelta)
        if (delta == 0L) return state
        var clips = composition.clips
        for (m in group) {
            val rate = effectiveSourceRate(m)
            val mediaDur = finiteMediaDurationUs(state, m)
            val srcDelta = scaleTimelineToSourceUs(delta, rate)
            val newSourceIn: Long
            val newSourceOut: Long
            if (!m.reversed) {
                newSourceIn = m.sourceInUs
                newSourceOut =
                    (m.sourceOutUs + srcDelta).coerceAtLeast(newSourceIn + 1L).let { v ->
                        mediaDur?.let { v.coerceAtMost(it) } ?: v
                    }
            } else {
                val (clampedIn, clampedOut) = clampReversedRippleSourceRange(m.sourceInUs, m.sourceOutUs, srcDelta)
                newSourceIn = clampedIn
                newSourceOut = clampedOut
            }
            clips =
                clips.putting(
                    m.clipId,
                    m.copy(
                        timelineOutUs = m.timelineOutUs + delta,
                        sourceInUs = newSourceIn,
                        sourceOutUs = newSourceOut,
                    ),
                )
        }
        for (d in composition.clips.values) {
            if (d.clipId in groupIds) continue
            if (isTrackLocked(composition, d.trackId)) continue
            val isDownstreamOfGroup =
                group.any { it.trackId == d.trackId && d.timelineInUs >= it.timelineOutUs }
            if (isDownstreamOfGroup) {
                clips =
                    clips.putting(
                        d.clipId,
                        d.copy(
                            timelineInUs = (d.timelineInUs + delta).coerceAtLeast(0L),
                            timelineOutUs = d.timelineOutUs + delta,
                        ),
                    )
            }
        }
        val updatedComposition = composition.copy(clips = clips)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * Creates a linked audio clip on the first audio track for a video clip.
     * The video and audio clips share a [ClipNode.linkGroupId] so later tools
     * can move/trim them together.
     */
    fun detachAudio(
        state: ProjectState,
        clipId: String,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (linkedGroup(composition, clip).any { isTrackLocked(composition, it.trackId) }) return state
        if (clip.payload !is VideoClipPayload) return state
        if (clip.linkGroupId != null) return state
        val audioTrackId = nextAudioTrackId(composition)
        val linkGroup = uniqueLinkGroupId(composition, "link-$clipId")
        val audioClip =
            clip.copy(
                clipId = uniqueClipId(composition, "$clipId-audio"),
                trackId = audioTrackId,
                payload = AudioClipPayload,
                nodeGraph = NodeGraph(),
                linkGroupId = linkGroup,
            )
        val linkedVideo = clip.copy(linkGroupId = linkGroup)
        val updatedComposition =
            composition.copy(
                tracks = insertTrackOrdered(composition.tracks, TrackNode(audioTrackId, TrackType.AUDIO)),
                clips =
                    composition.clips
                        .putting(clipId, linkedVideo)
                        .putting(audioClip.clipId, audioClip),
            )
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    private fun uniqueMarkerId(
        state: ProjectState,
        baseId: String,
    ): String {
        if (state.markers.none { it.markerId == baseId }) return baseId
        var index = 2
        while (state.markers.any { it.markerId == "$baseId-$index" }) index++
        return "$baseId-$index"
    }

    fun addMarker(
        state: ProjectState,
        ptsUs: Long,
        label: String = "",
    ): ProjectState {
        val marker =
            TimelineMarker(
                markerId = uniqueMarkerId(state, "marker-${state.markers.size + 1}-${ptsUs.coerceAtLeast(0L)}"),
                ptsUs = ptsUs.coerceAtLeast(0L),
                label = label,
            )
        return state.copy(markers = state.markers.add(marker))
    }

    fun removeMarker(
        state: ProjectState,
        markerId: String,
    ): ProjectState {
        if (state.markers.none { it.markerId == markerId }) return state
        return state.copy(markers = state.markers.removeAll { it.markerId == markerId })
    }

    /** Adds a video clip to [trackId] at [startUs] with an optional source offset. */
    fun addClip(
        state: ProjectState,
        trackId: String,
        startUs: Long,
        durationUs: Long,
        sourceInUs: Long = 0L,
        assetId: String? = null,
    ): ProjectState {
        val composition = state.activeComposition()
        val track = composition.tracks.firstOrNull { it.trackId == trackId } ?: return state
        if (track.type != TrackType.VIDEO) return state
        if (isTrackLocked(composition, trackId)) return state
        val sourceIn = sourceInUs.coerceAtLeast(0L)
        val duration =
            run {
                val mediaMax = finiteMediaDurationForAsset(state, assetId, isAudio = false)
                if (mediaMax != null) {
                    if (mediaMax - sourceIn < MIN_CLIP_DURATION_US) return state
                    durationUs.coerceIn(MIN_CLIP_DURATION_US, mediaMax - sourceIn)
                } else {
                    durationUs.coerceAtLeast(MIN_CLIP_DURATION_US)
                }
            }
        var candidateStart = startUs.coerceAtLeast(0L)
        val existing =
            composition.clips.values
                .filter { it.trackId == trackId }
                .sortedBy { it.timelineInUs }
        for (other in existing) {
            if (other.timelineOutUs <= candidateStart) continue
            if (other.timelineInUs < saturatingAdd(candidateStart, duration)) {
                candidateStart = other.timelineOutUs
            } else {
                break
            }
        }
        val start = candidateStart
        if (start > Long.MAX_VALUE - MIN_CLIP_DURATION_US) return state
        val clampedDur = minOf(duration, Long.MAX_VALUE - start)
        val clip =
            ClipNode(
                clipId = uniqueClipId(composition, "clip-${composition.clips.size + 1}"),
                trackId = trackId,
                timelineInUs = start,
                timelineOutUs = start + clampedDur,
                sourceInUs = sourceIn,
                sourceOutUs = saturatingAdd(sourceIn, clampedDur),
                assetId = assetId,
                payload = VideoClipPayload,
            )
        val updatedComposition = composition.copy(clips = composition.clips.putting(clip.clipId, clip))
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * Inserts [track] in NLE stacking order: VIDEO (and any non-AUDIO) track at
     * the head so video stacks V3, V2, V1 upward; AUDIO at the tail so audio
     * stacks A1, A2, A3 downward.
     */
    fun insertTrackOrdered(
        tracks: PersistentList<TrackNode>,
        track: TrackNode,
    ): PersistentList<TrackNode> = if (track.type == TrackType.AUDIO) tracks.add(track) else tracks.add(0, track)

    /**
     * TASK-008A §4: adds a new track of [type] (`V<n>` / `A<n>`, numbered
     * one past the highest existing index of that kind) to the active
     * composition in NLE stacking order. Pure state transition (one undo step
     * for callers).
     */
    fun addTrack(
        state: ProjectState,
        type: TrackType,
    ): ProjectState {
        val composition = state.activeComposition()
        val track = TrackNode(trackId = nextTrackId(composition, type), type = type)
        val updatedComposition = composition.copy(tracks = insertTrackOrdered(composition.tracks, track))
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    private fun isTrackLocked(
        composition: CompositionGraph,
        trackId: String,
    ): Boolean = composition.tracks.firstOrNull { it.trackId == trackId }?.isLocked == true

    /**
     * Shared post-deletion repair: drops transitions touching [removedClipIds] and clears
     * surviving clips' `parentClipId`, `matteSourceClipId`/`matteMode` and orphaned
     * `linkGroupId` (a group left with fewer than two members) so `validateIntegrity()`
     * stays empty after removeClip / rippleDelete / deleteTrack.
     */
    private fun cleanupAfterClipRemoval(
        composition: CompositionGraph,
        clipsAfterRemoval: PersistentMap<String, ClipNode>,
        removedClipIds: Set<String>,
    ): Pair<PersistentMap<String, ClipNode>, PersistentList<CutTransition>> {
        var clips = clipsAfterRemoval
        if (removedClipIds.isNotEmpty()) {
            val remainingLinkCounts =
                clipsAfterRemoval.values
                    .mapNotNull { it.linkGroupId }
                    .groupingBy { it }
                    .eachCount()
            for ((clipId, clip) in clipsAfterRemoval) {
                val clearParent = clip.parentClipId != null && clip.parentClipId in removedClipIds
                val clearMatte = clip.matteSourceClipId != null && clip.matteSourceClipId in removedClipIds
                val clearLink = clip.linkGroupId != null && (remainingLinkCounts[clip.linkGroupId] ?: 0) < 2
                if (clearParent || clearMatte || clearLink) {
                    clips =
                        clips.putting(
                            clipId,
                            clip.copy(
                                parentClipId = if (clearParent) null else clip.parentClipId,
                                matteSourceClipId = if (clearMatte) null else clip.matteSourceClipId,
                                matteMode = if (clearMatte) MatteMode.NONE else clip.matteMode,
                                linkGroupId = if (clearLink) null else clip.linkGroupId,
                            ),
                        )
                }
            }
        }
        val transitions =
            composition.transitions
                .filterNot { it.outgoingClipId in removedClipIds || it.incomingClipId in removedClipIds }
                .toPersistentList()
        return clips to transitions
    }

    /**
     * Removes [trackId] and every clip assigned to it in one pure state transition.
     * Refuses when `tracks.size <= 1` (never leaves a 0-track composition), when
     * [trackId] is absent, or when the target track is locked. Cleans up dangling
     * transitions, `parentFolderId`, orphaned `linkGroupId`, `parentClipId` and
     * `matteSourceClipId` references so `validateIntegrity()` stays empty.
     */
    fun deleteTrack(
        state: ProjectState,
        trackId: String,
    ): ProjectState {
        val composition = state.activeComposition()
        if (composition.tracks.size <= 1) return state
        val target = composition.tracks.firstOrNull { it.trackId == trackId } ?: return state
        if (target.isLocked) return state
        val removedClipIds =
            composition.clips.values
                .filter { it.trackId == trackId }
                .map { it.clipId }
                .toSet()
        val updatedTracks =
            composition.tracks
                .filterNot { it.trackId == trackId }
                .map { track ->
                    if (track.parentFolderId == trackId) track.copy(parentFolderId = null) else track
                }.toPersistentList()
        var updatedClips = composition.clips
        for (clipId in removedClipIds) {
            updatedClips = updatedClips.remove(clipId)
        }
        val (cleanedClips, updatedTransitions) =
            cleanupAfterClipRemoval(composition, updatedClips, removedClipIds)
        val updatedComposition =
            composition.copy(tracks = updatedTracks, clips = cleanedClips, transitions = updatedTransitions)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * TASK-008A §4: inserts a clip at [startUs] onto the first non-overlapping
     * track of the target kind — [preferredTrackId] first (when it matches the
     * target type), then any existing free track, otherwise a freshly created
     * `V<n>`/`A<n>` track — all in ONE pure state transition (one undo step
     * reverts both the auto-created track and the clip). An overlap on track T
     * is any clip with `timelineInUs < safeStart + safeDur && timelineOutUs >
     * safeStart`. [addClip] above is preserved unchanged for compatibility.
     */
    fun addClipNonOverlapping(
        state: ProjectState,
        preferredTrackId: String?,
        startUs: Long,
        durationUs: Long,
        sourceInUs: Long = 0L,
        assetId: String? = null,
        isAudio: Boolean = false,
    ): ProjectState {
        val composition = state.activeComposition()
        val targetType = if (isAudio) TrackType.AUDIO else TrackType.VIDEO
        val payload: ClipPayload = if (isAudio) AudioClipPayload else VideoClipPayload
        val safeStart = startUs.coerceAtLeast(0L)
        val safeSourceIn = sourceInUs.coerceAtLeast(0L)
        val safeDur =
            run {
                val mediaMax = finiteMediaDurationForAsset(state, assetId, isAudio = isAudio)
                if (mediaMax != null) {
                    if (mediaMax - safeSourceIn < MIN_CLIP_DURATION_US) return state
                    durationUs.coerceIn(MIN_CLIP_DURATION_US, mediaMax - safeSourceIn)
                } else {
                    durationUs.coerceAtLeast(MIN_CLIP_DURATION_US)
                }
            }
        if (safeStart > Long.MAX_VALUE - MIN_CLIP_DURATION_US) return state
        val clampedSafeDur = minOf(safeDur, Long.MAX_VALUE - safeStart)
        val safeEnd = saturatingAdd(safeStart, clampedSafeDur)

        fun hasOverlap(trackId: String): Boolean =
            composition.clips.values.any { clip ->
                clip.trackId == trackId &&
                    clip.timelineInUs < safeEnd &&
                    clip.timelineOutUs > safeStart
            }

        val preferred =
            composition.tracks.firstOrNull { it.trackId == preferredTrackId && it.type == targetType && !it.isLocked }
        val targetTrackId =
            when {
                preferred != null && !hasOverlap(preferred.trackId) -> {
                    preferred.trackId
                }

                else -> {
                    val matchingFree =
                        composition.tracks.filter { it.type == targetType && !it.isLocked && !hasOverlap(it.trackId) }
                    val spillTrack =
                        if (targetType != TrackType.AUDIO) {
                            matchingFree.lastOrNull()
                        } else {
                            matchingFree.firstOrNull()
                        }
                    spillTrack?.trackId ?: nextTrackId(composition, targetType)
                }
            }
        val trackExists = composition.tracks.any { it.trackId == targetTrackId }
        val clipId = uniqueClipId(composition, "clip-${composition.clips.size + 1}")
        val clip =
            ClipNode(
                clipId = clipId,
                trackId = targetTrackId,
                timelineInUs = safeStart,
                timelineOutUs = safeStart + clampedSafeDur,
                sourceInUs = safeSourceIn,
                sourceOutUs = saturatingAdd(safeSourceIn, clampedSafeDur),
                assetId = assetId,
                payload = payload,
            )
        val updatedComposition =
            composition.copy(
                tracks =
                    if (trackExists) {
                        composition.tracks
                    } else {
                        insertTrackOrdered(composition.tracks, TrackNode(trackId = targetTrackId, type = targetType))
                    },
                clips = composition.clips.putting(clipId, clip),
            )
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    private fun nextTrackId(
        composition: CompositionGraph,
        type: TrackType,
    ): String {
        val prefix = if (type == TrackType.AUDIO) "A" else "V"
        val highest =
            composition.tracks
                .filter { it.type == type }
                .mapNotNull { track -> track.trackId.removePrefix(prefix).toIntOrNull() }
                .maxOrNull()
                ?: 0
        return "$prefix${highest + 1}"
    }

    /** Moves [assetId] into [binId]; blank names fall back to [DEFAULT_MEDIA_BIN]. */
    fun setAssetBin(
        state: ProjectState,
        assetId: String,
        binId: String,
    ): ProjectState {
        val asset = state.mediaPool[assetId] ?: return state
        val normalized = binId.trim().ifEmpty { DEFAULT_MEDIA_BIN }
        if (asset.binId == normalized) return state
        return state.copy(
            mediaPool = state.mediaPool.putting(assetId, asset.copy(binId = normalized)),
        )
    }

    /** Adds a trimmed, non-blank tag to [assetId] if it is not already present. */
    fun addAssetTag(
        state: ProjectState,
        assetId: String,
        tag: String,
    ): ProjectState {
        val asset = state.mediaPool[assetId] ?: return state
        val normalized = tag.trim()
        if (normalized.isEmpty() || normalized in asset.tags) return state
        return state.copy(
            mediaPool = state.mediaPool.putting(assetId, asset.copy(tags = asset.tags + normalized)),
        )
    }

    /** Removes [tag] from [assetId]. */
    fun removeAssetTag(
        state: ProjectState,
        assetId: String,
        tag: String,
    ): ProjectState {
        val asset = state.mediaPool[assetId] ?: return state
        if (tag !in asset.tags) return state
        return state.copy(
            mediaPool = state.mediaPool.putting(assetId, asset.copy(tags = asset.tags - tag)),
        )
    }

    /** Shifts the clip's source range without moving its timeline range (slip). */
    fun slipClip(
        state: ProjectState,
        clipId: String,
        deltaUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (linkedGroup(composition, clip).any { isTrackLocked(composition, it.trackId) }) return state
        if (deltaUs == 0L) return state
        val minDelta = -clip.sourceInUs
        val maxDelta = finiteMediaDurationUs(state, clip)?.let { it - clip.sourceOutUs } ?: Long.MAX_VALUE
        if (minDelta > maxDelta) return state
        val actualDelta = deltaUs.coerceIn(minDelta, maxDelta)
        if (actualDelta == 0L) return state
        val newIn = clip.sourceInUs + actualDelta
        val slipped =
            clip.copy(
                sourceInUs = newIn,
                sourceOutUs = clip.sourceOutUs + actualDelta,
            )
        val updatedComposition = composition.copy(clips = composition.clips.putting(clipId, slipped))
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * Slides a clip by [deltaUs], extending the previous clip's out point and
     * shortening the next clip's in point so the track duration is unchanged.
     */
    fun slideClip(
        state: ProjectState,
        clipId: String,
        deltaUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (isTrackLocked(composition, clip.trackId)) return state
        if (deltaUs == 0L) return state
        val trackClips =
            composition.clips.values
                .filter { it.trackId == clip.trackId }
                .sortedBy { it.timelineInUs }
        val index = trackClips.indexOfFirst { it.clipId == clipId }
        if (index < 0) return state
        val previous = trackClips.getOrNull(index - 1)
        val next = trackClips.getOrNull(index + 1)
        val prevRate = previous?.let { effectiveSourceRate(it) } ?: 1.0
        val prevMediaDur = previous?.let { finiteMediaDurationUs(state, it) }
        val nextRate = next?.let { effectiveSourceRate(it) } ?: 1.0
        val nextMediaDur = next?.let { finiteMediaDurationUs(state, it) }
        val prevHeadroom =
            previous?.let { p ->
                if (!p.reversed) {
                    prevMediaDur?.let { maxTimelineSpanForSource(it - p.sourceOutUs, prevRate) } ?: Long.MAX_VALUE
                } else {
                    maxTimelineSpanForSource(p.sourceInUs, prevRate)
                }
            } ?: Long.MAX_VALUE
        val nextHeadroom =
            next?.let { n ->
                nextMediaDur?.let { d ->
                    maxTimelineSpanForSource(if (n.reversed) d - n.sourceOutUs else n.sourceInUs, nextRate)
                } ?: Long.MAX_VALUE
            } ?: Long.MAX_VALUE
        val minDelta =
            maxOf(
                -clip.timelineInUs,
                previous?.let { MIN_CLIP_DURATION_US - it.durationUs } ?: Long.MIN_VALUE,
                previous?.let { -maxTimelineSpanForSource((it.sourceOutUs - it.sourceInUs) - 1L, prevRate) }
                    ?: Long.MIN_VALUE,
                -nextHeadroom,
            )
        val maxDelta =
            minOf(
                next?.let { (it.timelineOutUs - MIN_CLIP_DURATION_US) - it.timelineInUs } ?: Long.MAX_VALUE,
                next?.let { maxTimelineSpanForSource((it.sourceOutUs - it.sourceInUs) - 1L, nextRate) }
                    ?: Long.MAX_VALUE,
                prevHeadroom,
                Long.MAX_VALUE - clip.timelineOutUs,
                previous?.let { Long.MAX_VALUE - it.timelineOutUs } ?: Long.MAX_VALUE,
            )
        if (minDelta > maxDelta) return state
        val actualDelta = deltaUs.coerceIn(minDelta, maxDelta)
        if (actualDelta == 0L) return state
        val newStart = clip.timelineInUs + actualDelta
        var updated = composition.clips
        updated =
            updated.putting(
                clipId,
                clip.copy(
                    timelineInUs = newStart,
                    timelineOutUs = newStart + clip.durationUs,
                ),
            )
        if (previous != null) {
            val prevSrcDelta = scaleTimelineToSourceUs(actualDelta, prevRate)
            updated =
                updated.putting(
                    previous.clipId,
                    if (!previous.reversed) {
                        previous.copy(
                            timelineOutUs = saturatingAdd(previous.timelineOutUs, actualDelta),
                            sourceOutUs =
                                saturatingAdd(previous.sourceOutUs, prevSrcDelta)
                                    .coerceAtLeast(saturatingAdd(previous.sourceInUs, 1L))
                                    .let { v -> prevMediaDur?.let { v.coerceAtMost(it) } ?: v },
                        )
                    } else {
                        val safeOut = previous.sourceOutUs.coerceAtLeast(1L)
                        previous.copy(
                            timelineOutUs = saturatingAdd(previous.timelineOutUs, actualDelta),
                            sourceInUs = saturatingSub(previous.sourceInUs, prevSrcDelta).coerceIn(0L, safeOut - 1L),
                            sourceOutUs = safeOut,
                        )
                    },
                )
        }
        if (next != null) {
            val nextSrcDelta = scaleTimelineToSourceUs(actualDelta, nextRate)
            updated =
                updated.putting(
                    next.clipId,
                    if (!next.reversed) {
                        val safeOut = next.sourceOutUs.coerceAtLeast(1L)
                        next.copy(
                            timelineInUs = saturatingAdd(next.timelineInUs, actualDelta),
                            sourceInUs = saturatingAdd(next.sourceInUs, nextSrcDelta).coerceIn(0L, safeOut - 1L),
                            sourceOutUs = safeOut,
                        )
                    } else {
                        next.copy(
                            timelineInUs = saturatingAdd(next.timelineInUs, actualDelta),
                            sourceOutUs =
                                saturatingSub(next.sourceOutUs, nextSrcDelta)
                                    .coerceAtLeast(saturatingAdd(next.sourceInUs, 1L))
                                    .let { v -> nextMediaDur?.let { v.coerceAtMost(it) } ?: v },
                        )
                    },
                )
        }
        val updatedComposition = composition.copy(clips = updated)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /** Moves a clip to [newStartUs], preserving its duration and source range. */
    fun moveClip(
        state: ProjectState,
        clipId: String,
        newStartUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        val group = linkedGroup(composition, clip)
        if (group.any { isTrackLocked(composition, it.trackId) }) return state
        val groupIds = group.map { it.clipId }.toSet()
        val minTimelineDelta = -group.minOf { it.timelineInUs }
        val rawDelta = (newStartUs - clip.timelineInUs).coerceAtLeast(minTimelineDelta)
        if (rawDelta == 0L) return state

        fun isGroupDeltaCollisionFree(delta: Long): Boolean {
            for (m in group) {
                val mStart = m.timelineInUs + delta
                val mEnd = m.timelineOutUs + delta
                for (other in composition.clips.values) {
                    if (other.clipId in groupIds || other.trackId != m.trackId) continue
                    if (other.timelineInUs < mEnd && other.timelineOutUs > mStart) return false
                }
            }
            return true
        }

        val finalDelta =
            when {
                isGroupDeltaCollisionFree(rawDelta) -> {
                    rawDelta
                }

                rawDelta > 0L -> {
                    var maxRightDelta = rawDelta
                    for (m in group) {
                        val nearest =
                            composition.clips.values
                                .filter {
                                    it.clipId !in groupIds && it.trackId == m.trackId &&
                                        it.timelineInUs >= m.timelineOutUs
                                }.minByOrNull { it.timelineInUs }
                        if (nearest != null) {
                            maxRightDelta = minOf(maxRightDelta, nearest.timelineInUs - m.timelineOutUs)
                        }
                    }
                    if (maxRightDelta >= 0L && isGroupDeltaCollisionFree(maxRightDelta)) maxRightDelta else 0L
                }

                rawDelta < 0L -> {
                    var maxLeftDelta = rawDelta
                    for (m in group) {
                        val nearest =
                            composition.clips.values
                                .filter {
                                    it.clipId !in groupIds && it.trackId == m.trackId &&
                                        it.timelineOutUs <= m.timelineInUs
                                }.maxByOrNull { it.timelineOutUs }
                        if (nearest != null) {
                            maxLeftDelta = maxOf(maxLeftDelta, nearest.timelineOutUs - m.timelineInUs)
                        }
                    }
                    if (maxLeftDelta <= 0L && isGroupDeltaCollisionFree(maxLeftDelta)) maxLeftDelta else 0L
                }

                else -> {
                    0L
                }
            }
        if (finalDelta == 0L) return state
        val delta = finalDelta
        var updatedClips = composition.clips
        composition.clips.values.forEach { other ->
            if (other.clipId in groupIds) {
                val movedStart = other.timelineInUs + delta
                updatedClips =
                    updatedClips.putting(
                        other.clipId,
                        other.copy(
                            timelineInUs = movedStart,
                            timelineOutUs = movedStart + other.durationUs,
                        ),
                    )
            }
        }
        val updatedComposition = composition.copy(clips = updatedClips)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * Moves [clipId] (and its linked group if single-clip or compatible) to [targetTrackId] at [newStartUs].
     * Rejects incompatible track types (e.g. VIDEO -> AUDIO) or non-existent tracks by returning [state] unchanged.
     * Resolves collisions on [targetTrackId] using the same nearest-collision-free placement as [moveClip].
     */
    fun moveClipToTrack(
        state: ProjectState,
        clipId: String,
        targetTrackId: String,
        newStartUs: Long,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (targetTrackId == clip.trackId) return moveClip(state, clipId, newStartUs)
        val targetTrack = composition.trackById(targetTrackId) ?: return state
        val sourceTrack = composition.trackById(clip.trackId) ?: return state
        if (sourceTrack.type != targetTrack.type) return state
        if (targetTrack.isLocked) return state
        if (linkedGroup(composition, clip).any { isTrackLocked(composition, it.trackId) }) return state
        val group = linkedGroup(composition, clip)
        val groupIds = group.map { it.clipId }.toSet()
        val minTimelineDelta = -group.minOf { it.timelineInUs }
        val rawDelta = (newStartUs - clip.timelineInUs).coerceAtLeast(minTimelineDelta)

        fun destinationTrackIdFor(member: ClipNode): String =
            if (member.clipId == clipId) targetTrackId else member.trackId

        fun isGroupDeltaCollisionFree(delta: Long): Boolean {
            for (m in group) {
                val mStart = m.timelineInUs + delta
                if (mStart < 0L) return false
                val mEnd = m.timelineOutUs + delta
                val destinationTrackId = destinationTrackIdFor(m)
                for (other in composition.clips.values) {
                    if (other.clipId in groupIds || other.trackId != destinationTrackId) continue
                    if (other.timelineInUs < mEnd && other.timelineOutUs > mStart) return false
                }
            }
            return true
        }

        val finalDelta =
            when {
                rawDelta == 0L -> {
                    // Pure vertical cross-track move: still relocate when the destination is free.
                    if (isGroupDeltaCollisionFree(0L)) 0L else return state
                }

                isGroupDeltaCollisionFree(rawDelta) -> {
                    rawDelta
                }

                rawDelta > 0L -> {
                    var maxRightDelta = rawDelta
                    for (m in group) {
                        val destinationTrackId = destinationTrackIdFor(m)
                        val nearest =
                            composition.clips.values
                                .filter {
                                    it.clipId !in groupIds && it.trackId == destinationTrackId &&
                                        it.timelineInUs >= m.timelineOutUs
                                }.minByOrNull { it.timelineInUs }
                        if (nearest != null) {
                            maxRightDelta = minOf(maxRightDelta, nearest.timelineInUs - m.timelineOutUs)
                        }
                    }
                    if (maxRightDelta >= 0L && isGroupDeltaCollisionFree(maxRightDelta)) {
                        maxRightDelta
                    } else {
                        return state
                    }
                }

                else -> {
                    var maxLeftDelta = rawDelta
                    for (m in group) {
                        val destinationTrackId = destinationTrackIdFor(m)
                        val nearest =
                            composition.clips.values
                                .filter {
                                    it.clipId !in groupIds && it.trackId == destinationTrackId &&
                                        it.timelineOutUs <= m.timelineInUs
                                }.maxByOrNull { it.timelineOutUs }
                        if (nearest != null) {
                            maxLeftDelta = maxOf(maxLeftDelta, nearest.timelineOutUs - m.timelineInUs)
                        }
                    }
                    if (maxLeftDelta <= 0L && isGroupDeltaCollisionFree(maxLeftDelta)) {
                        maxLeftDelta
                    } else {
                        return state
                    }
                }
            }

        var updatedClips = composition.clips
        for (m in group) {
            val movedStart = m.timelineInUs + finalDelta
            updatedClips =
                updatedClips.putting(
                    m.clipId,
                    m.copy(
                        trackId = destinationTrackIdFor(m),
                        timelineInUs = movedStart,
                        timelineOutUs = movedStart + m.durationUs,
                    ),
                )
        }
        val updatedTransitions =
            composition.transitions
                .filterNot { transition ->
                    val referencesMovedClip =
                        transition.outgoingClipId == clipId || transition.incomingClipId == clipId
                    if (!referencesMovedClip) {
                        false
                    } else {
                        val outgoingTrack = updatedClips[transition.outgoingClipId]?.trackId
                        val incomingTrack = updatedClips[transition.incomingClipId]?.trackId
                        outgoingTrack == null || incomingTrack == null || outgoingTrack != incomingTrack
                    }
                }.toPersistentList()
        val updatedComposition =
            composition.copy(clips = updatedClips, transitions = updatedTransitions)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    fun removeClip(
        state: ProjectState,
        clipId: String,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (isTrackLocked(composition, clip.trackId)) return state
        val (clips, transitions) =
            cleanupAfterClipRemoval(composition, composition.clips.remove(clipId), setOf(clipId))
        val updatedComposition = composition.copy(clips = clips, transitions = transitions)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    /**
     * Removes [clipId] and shifts every downstream clip (`timelineInUs >= clip.timelineOutUs`)
     * on the same track — or across all tracks when [syncAllTracks] is true — left by
     * `clip.durationUs`, clamping `timelineInUs >= 0L` while preserving each clip's duration.
     */
    fun rippleDelete(
        state: ProjectState,
        clipId: String,
        syncAllTracks: Boolean = false,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (isTrackLocked(composition, clip.trackId)) return state
        val shiftUs = clip.durationUs
        var updatedClips = composition.clips.remove(clipId)
        val affectedTracks =
            composition.clips.values
                .filter {
                    it.clipId != clipId &&
                        !isTrackLocked(composition, it.trackId) &&
                        (syncAllTracks || it.trackId == clip.trackId)
                }.map { it.trackId }
                .distinct()
        for (trackId in affectedTracks) {
            val onTrack =
                composition.clips.values
                    .filter { it.clipId != clipId && it.trackId == trackId }
                    .sortedBy { it.timelineInUs }
            var barrierUs = 0L
            for (other in onTrack) {
                if (other.timelineInUs < clip.timelineOutUs) {
                    barrierUs = maxOf(barrierUs, other.timelineOutUs)
                } else {
                    val newIn = (other.timelineInUs - shiftUs).coerceAtLeast(barrierUs)
                    val newOut = newIn + other.durationUs
                    updatedClips =
                        updatedClips.putting(
                            other.clipId,
                            other.copy(timelineInUs = newIn, timelineOutUs = newOut),
                        )
                    barrierUs = newOut
                }
            }
        }
        val (clips, transitions) = cleanupAfterClipRemoval(composition, updatedClips, setOf(clipId))
        val updatedComposition = composition.copy(clips = clips, transitions = transitions)
        return state.copy(
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    }

    private fun nextAudioTrackId(composition: CompositionGraph): String {
        val highest =
            composition.tracks
                .mapNotNull { track -> track.trackId.removePrefix("A").toIntOrNull() }
                .maxOrNull()
                ?: 0
        return "A${highest + 1}"
    }

    private fun uniqueClipId(
        composition: CompositionGraph,
        baseId: String,
    ): String {
        if (baseId !in composition.clips) return baseId
        var index = 2
        while (true) {
            val candidate = "$baseId-$index"
            if (candidate !in composition.clips) return candidate
            index++
        }
    }

    fun upsertPolygon(
        state: ProjectState,
        polygon: PolygonShape,
    ): ProjectState {
        val composition = state.activeComposition()
        val updated = composition.copy(polygons = composition.polygons.putting(polygon.polygonId, polygon))
        return state.copy(compositions = state.compositions.putting(composition.compositionId, updated))
    }

    fun removePolygon(
        state: ProjectState,
        polygonId: String,
    ): ProjectState {
        val composition = state.activeComposition()
        if (polygonId !in composition.polygons) return state
        val updated = composition.copy(polygons = composition.polygons.remove(polygonId))
        return state.copy(compositions = state.compositions.putting(composition.compositionId, updated))
    }

    private fun isFiniteTransform(t: TransformBlock): Boolean =
        t.position.x.isFinite() && t.position.y.isFinite() && t.position.z.isFinite() &&
            t.anchor.x.isFinite() && t.anchor.y.isFinite() && t.anchor.z.isFinite() &&
            t.rotation.x.isFinite() && t.rotation.y.isFinite() && t.rotation.z.isFinite() && t.rotation.w.isFinite() &&
            t.scale.x.isFinite() && t.scale.y.isFinite() && t.scale.z.isFinite() &&
            t.skewDegrees.x.isFinite() && t.skewDegrees.y.isFinite() &&
            t.bend.isFinite() && t.opacity.isFinite() && t.opacity in 0f..1f

    fun updateClipTransform(
        state: ProjectState,
        clipId: String,
        transform: (TransformBlock) -> TransformBlock,
    ): ProjectState {
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (isTrackLocked(composition, clip.trackId)) return state
        val updatedTransform =
            try {
                transform(clip.transform)
            } catch (_: IllegalArgumentException) {
                return state
            }
        if (!isFiniteTransform(updatedTransform)) return state
        val updatedClip = clip.copy(transform = updatedTransform)
        val updated = composition.copy(clips = composition.clips.putting(clipId, updatedClip))
        return state.copy(compositions = state.compositions.putting(composition.compositionId, updated))
    }

    fun upsertParamKeyframe(
        state: ProjectState,
        clipId: String,
        nodeId: String,
        paramKey: String,
        keyframe: Keyframe<Float>,
    ): ProjectState {
        if (!keyframe.value.isFinite() || keyframe.timeUs < 0L) return state
        val composition = state.activeComposition()
        val clip = composition.clips[clipId] ?: return state
        if (isTrackLocked(composition, clip.trackId)) return state
        val node = clip.nodeGraph.nodes[nodeId] ?: return state
        val existing = node.params[paramKey] ?: ParamChannel.constant(0f)
        val curve = existing.curve ?: KeyframeCurve()
        val replaced = curve.keyframes.filterNot { it.timeUs == keyframe.timeUs } + keyframe
        val updatedCurve = curve.copy(keyframes = replaced.sortedBy { it.timeUs })
        val updatedNode = node.copy(params = node.params.putting(paramKey, existing.copy(curve = updatedCurve)))
        val updatedGraph = clip.nodeGraph.copy(nodes = clip.nodeGraph.nodes.putting(nodeId, updatedNode))
        val updatedClip = clip.copy(nodeGraph = updatedGraph)
        val updated = composition.copy(clips = composition.clips.putting(clipId, updatedClip))
        return state.copy(compositions = state.compositions.putting(composition.compositionId, updated))
    }
}
