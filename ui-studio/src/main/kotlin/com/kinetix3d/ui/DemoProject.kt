/*
 * Kinetix3D Studio — ui-studio
 * Demo ProjectState used by the timeline and the live renderer until the real
 * project/session layer lands.
 */

package com.kinetix3d.ui

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.render.demoClipGraph
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

fun demoProjectState(): ProjectState {
    val settings = CompSettings(width = 3840, height = 2160, fps = 60.0)
    val graph = demoClipGraph()
    val second = 1_000_000L
    val tracks =
        persistentListOf(
            TrackNode("V2", TrackType.VIDEO),
            TrackNode("V1", TrackType.VIDEO),
            TrackNode("A1", TrackType.AUDIO),
        )
    val clips =
        persistentMapOf(
            "Title" to
                ClipNode(
                    clipId = "Title",
                    trackId = "V2",
                    timelineInUs = 2 * second,
                    timelineOutUs = 6 * second,
                    payload = TextClipPayload(TextSource("Title")),
                    nodeGraph = graph,
                ),
            "Logo" to
                ClipNode(
                    clipId = "Logo",
                    trackId = "V2",
                    timelineInUs = 14 * second,
                    timelineOutUs = 19 * second,
                    payload = TextClipPayload(TextSource("Logo")),
                    nodeGraph = graph,
                ),
            "Winter Olympics" to
                ClipNode(
                    clipId = "Winter Olympics",
                    trackId = "V1",
                    timelineInUs = 0L,
                    timelineOutUs = 8 * second,
                    payload = VideoClipPayload,
                    nodeGraph = graph,
                ),
            "B-Roll" to
                ClipNode(
                    clipId = "B-Roll",
                    trackId = "V1",
                    timelineInUs = 8 * second,
                    timelineOutUs = 14 * second,
                    payload = VideoClipPayload,
                    nodeGraph = graph,
                ),
            "Interview" to
                ClipNode(
                    clipId = "Interview",
                    trackId = "V1",
                    timelineInUs = 14 * second,
                    timelineOutUs = 24 * second,
                    payload = VideoClipPayload,
                    nodeGraph = graph,
                ),
            "Music Bed" to
                ClipNode(
                    clipId = "Music Bed",
                    trackId = "A1",
                    timelineInUs = 0L,
                    timelineOutUs = 24 * second,
                    payload = AudioClipPayload,
                    nodeGraph = NodeGraph(),
                ),
        )
    val composition = CompositionGraph("main", "Demo Edit", settings, clips, tracks)
    return ProjectState(
        projectId = "demo",
        settings = settings,
        compositions = persistentMapOf("main" to composition),
        activeCompId = "main",
    )
}

/**
 * TASK-008E P0-2: honest blank project. Zero fake demo clips ("Winter
 * Olympics", "Music Bed") while keeping one video (V1) and one audio (A1)
 * track so the timeline has a real drop target on first launch.
 */
fun emptyProjectState(
    projectId: String = "untitled",
    compName: String = "Untitled Edit",
): ProjectState {
    val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
    val tracks =
        persistentListOf(
            TrackNode("V1", TrackType.VIDEO),
            TrackNode("A1", TrackType.AUDIO),
        )
    val composition =
        CompositionGraph(
            compositionId = "main",
            name = compName,
            settings = settings,
            clips = persistentMapOf(),
            tracks = tracks,
        )
    return ProjectState(
        projectId = projectId,
        settings = settings,
        compositions = persistentMapOf("main" to composition),
        activeCompId = "main",
    )
}

fun ProjectState.trimClip(
    clipId: String,
    newInUs: Long,
    newOutUs: Long,
): ProjectState =
    com.kinetix3d.model.ProjectEditor
        .trimClip(this, clipId, newInUs, newOutUs)

/**
 * TASK-022 TRK-01 NLE partition insert, mirrored locally until WS-A's
 * `ProjectEditor.insertTrackOrdered` lands with the WS-A merge: VIDEO tracks
 * stack upward at index 0 (V3, V2, V1), AUDIO tracks append at the tail
 * (A1, A2, A3). TODO(integration): replace with ProjectEditor.insertTrackOrdered.
 */
private fun PersistentList<TrackNode>.insertTrackNleOrdered(track: TrackNode): PersistentList<TrackNode> =
    if (track.type == TrackType.AUDIO) add(track) else add(0, track)

private const val MIN_IMAGE_CLIP_US = 3_000_000L
private const val MIN_BOUND_CLIP_US = 1_000_000L

/**
 * Rebinds the active V1 video clip (or the first V1 clip / a fresh one) to
 * [asset] so a selected/imported video is never overridden by an older clip.
 * Unbound demo placeholders are bound too, so scrubbing forward never drops
 * back to an empty source. Returns the updated project and the playhead that
 * shows the bound clip. Pure: unit-testable on the JVM.
 */
internal fun rebindV1ClipForAsset(
    state: ProjectState,
    asset: MediaAssetDescriptor,
    playheadUs: Long,
): Pair<ProjectState, Long> {
    val composition = state.activeComposition()
    val v1Track =
        composition.tracks.firstOrNull { it.trackId == "V1" && it.type == TrackType.VIDEO }
            ?: composition.tracks.firstOrNull { it.type == TrackType.VIDEO }
    val v1TrackId = v1Track?.trackId ?: "V1"
    val tracks =
        if (v1Track == null) {
            composition.tracks.insertTrackNleOrdered(TrackNode(v1TrackId, TrackType.VIDEO))
        } else {
            composition.tracks
        }
    var clips = composition.clips

    fun bound(clip: ClipNode): ClipNode {
        // Images (durationUs == 0) keep their clip length and NEVER collapse to 0.
        val duration =
            if (asset.durationUs <= 0L) {
                clip.durationUs.coerceAtLeast(MIN_IMAGE_CLIP_US)
            } else {
                val available = (asset.durationUs - clip.sourceInUs).coerceAtLeast(1L)
                clip.durationUs.coerceIn(1L, available)
            }
        return clip.copy(
            assetId = asset.assetId,
            timelineOutUs = clip.timelineInUs + duration,
            sourceOutUs = clip.sourceInUs + duration,
        )
    }

    val v1Clips = clips.values.filter { it.trackId == v1TrackId }.sortedBy { it.timelineInUs }
    val active = v1Clips.firstOrNull { playheadUs >= it.timelineInUs && playheadUs < it.timelineOutUs }
    var targetPlayheadUs = playheadUs
    if (active != null) {
        clips = clips.putting(active.clipId, bound(active))
    } else {
        val first = v1Clips.firstOrNull()
        if (first != null) {
            val rebound = bound(first)
            clips = clips.putting(first.clipId, rebound)
            targetPlayheadUs = rebound.timelineInUs
        } else {
            val duration =
                if (asset.durationUs > 0L) {
                    asset.durationUs.coerceAtLeast(MIN_BOUND_CLIP_US)
                } else {
                    MIN_IMAGE_CLIP_US
                }
            val clipId =
                generateSequence(1) { it + 1 }
                    .map { "v1-${asset.assetId}-$it" }
                    .first { it !in clips }
            clips =
                clips.putting(
                    clipId,
                    ClipNode(
                        clipId = clipId,
                        trackId = v1TrackId,
                        timelineInUs = 0L,
                        timelineOutUs = duration,
                        sourceInUs = 0L,
                        sourceOutUs = duration,
                        assetId = asset.assetId,
                    ),
                )
            targetPlayheadUs = 0L
        }
    }
    // Bind any remaining unbound V1 placeholders (e.g. demo clips).
    clips.values
        .filter { it.trackId == v1TrackId && it.assetId == null }
        .toList()
        .forEach { clips = clips.putting(it.clipId, bound(it)) }

    val updatedComposition = composition.copy(clips = clips, tracks = tracks)
    val updatedState =
        state.copy(
            mediaPool = state.mediaPool.putting(asset.assetId, asset),
            compositions = state.compositions.putting(composition.compositionId, updatedComposition),
        )
    return updatedState to targetPlayheadUs
}

/**
 * TASK-009A §3.4: appends [asset] as a NEW clip at the end of V1 (never rebinding
 * or replacing an existing clip). Ensures a real V1 video track exists, upserts
 * the asset into the media pool and returns the updated state plus the new
 * clip's timeline start. Pure: unit-testable on the JVM.
 */
internal fun appendV1ClipForAsset(
    state: ProjectState,
    asset: MediaAssetDescriptor,
): Pair<ProjectState, Long> {
    val composition = state.activeComposition()
    val hasV1 = composition.tracks.any { it.trackId == "V1" && it.type == TrackType.VIDEO }
    val withTrack =
        if (hasV1) {
            state
        } else {
            val tracks = composition.tracks.insertTrackNleOrdered(TrackNode("V1", TrackType.VIDEO))
            state.copy(
                compositions = state.compositions.putting(composition.compositionId, composition.copy(tracks = tracks)),
            )
        }
    val comp = withTrack.activeComposition()
    val v1Clips = comp.clips.values.filter { it.trackId == "V1" }
    val startUs = maxOf(0L, v1Clips.maxOfOrNull { it.timelineOutUs } ?: 0L)
    val duration =
        if (asset.kind == AssetKind.IMAGE || asset.durationUs <= 0L) {
            MIN_IMAGE_CLIP_US
        } else if (asset.kind == AssetKind.VIDEO) {
            asset.durationUs
                .coerceAtLeast(com.kinetix3d.model.MIN_CLIP_DURATION_US)
                .coerceAtMost(asset.durationUs)
        } else {
            asset.durationUs.coerceAtLeast(MIN_BOUND_CLIP_US)
        }
    val clipId =
        generateSequence(1) { it + 1 }
            .map { "v1-append-${asset.assetId}-$it" }
            .first { it !in comp.clips }
    val clip =
        ClipNode(
            clipId = clipId,
            trackId = "V1",
            timelineInUs = startUs,
            timelineOutUs = startUs + duration,
            sourceInUs = 0L,
            sourceOutUs = duration,
            assetId = asset.assetId,
        )
    val updatedComp = comp.copy(clips = comp.clips.putting(clipId, clip))
    val updated =
        withTrack.copy(
            mediaPool = withTrack.mediaPool.putting(asset.assetId, asset),
            compositions = withTrack.compositions.putting(comp.compositionId, updatedComp),
        )
    return updated to startUs
}

internal fun appendClipNonOverlappingForAsset(
    state: ProjectState,
    asset: MediaAssetDescriptor,
): Pair<ProjectState, Long> {
    if (asset.kind != AssetKind.AUDIO) {
        return appendV1ClipForAsset(state, asset)
    }
    val composition = state.activeComposition()
    val hasA1 = composition.tracks.any { it.trackId == "A1" && it.type == TrackType.AUDIO }
    val withTrack =
        if (hasA1) {
            state
        } else {
            val tracks = composition.tracks.insertTrackNleOrdered(TrackNode("A1", TrackType.AUDIO))
            state.copy(
                compositions =
                    state.compositions.putting(
                        composition.compositionId,
                        composition.copy(tracks = tracks),
                    ),
            )
        }
    val comp = withTrack.activeComposition()
    val a1Clips = comp.clips.values.filter { it.trackId == "A1" }
    val startUs = maxOf(0L, a1Clips.maxOfOrNull { it.timelineOutUs } ?: 0L)
    val timelineDurationUs =
        if (asset.durationUs > 0L) {
            asset.durationUs.coerceAtLeast(com.kinetix3d.model.MIN_CLIP_DURATION_US)
        } else {
            MIN_BOUND_CLIP_US
        }
    val sourceOutUs =
        if (asset.durationUs > 0L) {
            asset.durationUs
        } else {
            timelineDurationUs
        }
    val safeTimelineDurationUs = timelineDurationUs
    val clipId =
        generateSequence(1) { it + 1 }
            .map { "a1-append-${asset.assetId}-$it" }
            .first { it !in comp.clips }
    val clip =
        ClipNode(
            clipId = clipId,
            trackId = "A1",
            timelineInUs = startUs,
            timelineOutUs = startUs + safeTimelineDurationUs,
            sourceInUs = 0L,
            sourceOutUs = sourceOutUs,
            assetId = asset.assetId,
            payload = AudioClipPayload,
        )
    val updatedComp = comp.copy(clips = comp.clips.putting(clipId, clip))
    val updated =
        withTrack.copy(
            mediaPool = withTrack.mediaPool.putting(asset.assetId, asset),
            compositions = withTrack.compositions.putting(comp.compositionId, updatedComp),
        )
    return updated to startUs
}
