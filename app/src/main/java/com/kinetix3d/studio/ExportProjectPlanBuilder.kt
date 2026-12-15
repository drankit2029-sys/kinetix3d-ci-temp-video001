/*
 * Kinetix3D Studio — app
 * Pure-JVM builder converting a ProjectState snapshot (plus optional ducking
 * sidecar) into the multi-clip video plan, the canonical multi-track audio mix
 * plan, and the legacy audio-clip fallback list consumed by export.
 * Zero android.* imports so the conversion is unit-testable.
 */

package com.kinetix3d.studio

import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.export.ExportClipSource
import com.kinetix3d.render.export.MultiClipExportPlan
import com.kinetix3d.render.export.MultiClipExportTimeline

/** Everything the export pipeline needs from one project snapshot. */
data class BuiltExportPlan(
    val multiClipPlan: MultiClipExportPlan?,
    val mixPlan: TimelineAudioMixPlan?,
    val audioClips: List<AudioClipSource>,
)

/**
 * Converts a [ProjectState] (or a null project) into the export plan triple.
 *
 * * Video sources always use `asset.uri` (never `asset.proxyUri`), honouring
 *   Pro-NLE track mute/solo visibility and canonical bottom-to-top V<n> Z-order.
 * * The mix plan is the single canonical 48 kHz multi-track plan (V1+A1
 *   simultaneous audio, link-group de-duplication, mute/solo, ClipAudioSpec and
 *   `duckingByClipId`).
 * * The legacy audio-clip list falls back to `fallbackSourcePath` only when the
 *   project is null or has no clips at all, so a fully muted (or freeze-frame
 *   only) project is never silently un-muted.
 */
object ExportProjectPlanBuilder {
    fun build(
        project: ProjectState?,
        fallbackSourcePath: String,
        startUs: Long,
        durationUs: Long,
        includeAudio: Boolean,
        duckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    ): BuiltExportPlan {
        val windowStart = startUs.coerceAtLeast(0L)
        val safeRange = durationUs.coerceAtLeast(0L)
        if (project == null) {
            return BuiltExportPlan(
                multiClipPlan = null,
                mixPlan = null,
                audioClips =
                    if (includeAudio) {
                        listOf(
                            AudioClipSource(
                                clipId = "source",
                                sourcePath = fallbackSourcePath,
                                timelineInUs = windowStart,
                                timelineOutUs = windowStart + safeRange,
                                sourceInUs = windowStart,
                                sourceOutUs = windowStart + safeRange,
                            ),
                        )
                    } else {
                        emptyList()
                    },
            )
        }

        val comp = project.activeComposition()
        val videoTracks = comp.tracks.filter { it.type == TrackType.VIDEO }
        val anyVideoSolo = videoTracks.any { it.isSolo }
        val videoClips =
            comp.clips.values
                .sortedBy { it.timelineInUs }
                .mapNotNull { clip ->
                    val track = comp.trackById(clip.trackId) ?: return@mapNotNull null
                    if (track.type != TrackType.VIDEO) return@mapNotNull null
                    // Pro-NLE visibility: muted tracks hide, solo restricts to soloed tracks.
                    if (track.isMuted || (anyVideoSolo && !track.isSolo)) return@mapNotNull null
                    val asset = clip.assetId?.let { project.mediaPool[it] } ?: return@mapNotNull null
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
                        hasAudio = asset.kind == AssetKind.VIDEO || asset.kind == AssetKind.AUDIO,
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
        val multiClipPlan =
            MultiClipExportTimeline.plan(
                clips = videoClips,
                transitions = comp.transitions.toList(),
                startUs = windowStart,
                rangeUs = safeRange,
            )
        val mixPlan =
            if (includeAudio) {
                TimelineAudioMixPlan.fromProjectState(project, duckingByClipId)
            } else {
                null
            }
        val audioClips =
            if (!includeAudio) {
                emptyList()
            } else {
                audioClipsFromProject(project, fallbackSourcePath, windowStart, safeRange)
            }
        return BuiltExportPlan(multiClipPlan = multiClipPlan, mixPlan = mixPlan, audioClips = audioClips)
    }

    /**
     * Canonical bottom-to-top V<n> Z-order: V1 -> 1, V2 -> 2, ... regardless of
     * the top-to-bottom UI list order ([V2, V1, A1]). Non-V<n> ids fall back to
     * the reversed-list position (`videoTrackCount - index`).
     */
    internal fun trackOrderFor(
        trackId: String,
        videoTrackCount: Int,
        trackIndex: Int,
    ): Int {
        val parsed = trackId.removePrefix("V").toIntOrNull()?.takeIf { trackId.startsWith("V") && it > 0 }
        return parsed ?: (videoTrackCount - trackIndex).coerceAtLeast(1)
    }

    internal fun audioClipsFromProject(
        project: ProjectState,
        fallbackSourcePath: String,
        startUs: Long,
        durationUs: Long,
    ): List<AudioClipSource> {
        val comp = project.activeComposition()
        // Solo is scoped to audio-bearing tracks: soloing V1 must not silence A1.
        val audioTracks = comp.tracks.filter { it.type == TrackType.AUDIO }
        val anyAudioSolo = audioTracks.any { it.isSolo }
        val fromProject =
            comp.clips.values.mapNotNull { clip ->
                val track = comp.trackById(clip.trackId) ?: return@mapNotNull null
                if (track.isMuted) return@mapNotNull null
                if (track.type == TrackType.AUDIO && anyAudioSolo && !track.isSolo) return@mapNotNull null
                val asset = clip.assetId?.let { project.mediaPool[it] } ?: return@mapNotNull null
                val isAudio = track.type == TrackType.AUDIO || asset.kind == AssetKind.AUDIO
                if (!isAudio) return@mapNotNull null
                AudioClipSource(
                    clipId = clip.clipId,
                    sourcePath = asset.uri,
                    timelineInUs = clip.timelineInUs,
                    timelineOutUs = clip.timelineOutUs,
                    sourceInUs = clip.sourceInUs,
                    sourceOutUs = clip.sourceOutUs,
                    reversed = clip.reversed,
                )
            }
        if (fromProject.isNotEmpty()) return fromProject
        // Fallback strictly limited to an empty project: never un-mute a
        // fully muted / freeze-frame-only project.
        return if (comp.clips.isEmpty()) {
            listOf(
                AudioClipSource(
                    clipId = "source",
                    sourcePath = fallbackSourcePath,
                    timelineInUs = startUs,
                    timelineOutUs = startUs + durationUs,
                    sourceInUs = startUs,
                    sourceOutUs = startUs + durationUs,
                ),
            )
        } else {
            emptyList()
        }
    }
}
