/*
 * Kinetix3D Studio — core-model
 *
 * TASK-009A §1.3: pure-JVM helper that attaches a real extracted WAV as a
 * linked audio clip in ONE immutable state transition (one undo step reverts
 * the media-pool entry, the audio clip, the linkGroupId and any auto-created
 * A(n+1) track). ProjectEditor.detachAudio stays unchanged.
 */

package com.kinetix3d.model

object ExtractedAudioProjectHelper {
    /** True when [sourceClipId] is a video clip already linked to an extracted audio clip. */
    fun hasExtractedAudio(
        state: ProjectState,
        sourceClipId: String,
    ): Boolean {
        val clip = state.activeComposition().clips[sourceClipId] ?: return false
        if (clip.payload !is VideoClipPayload) return false
        val linkGroup = clip.linkGroupId ?: return false
        return state.activeComposition().clips.values.any {
            it.clipId != sourceClipId && it.payload is AudioClipPayload && it.linkGroupId == linkGroup
        }
    }

    /**
     * Attaches [wavUri] as an [AssetKind.AUDIO] media-pool asset plus a linked
     * [AudioClipPayload] clip on the first non-overlapping audio track (A1
     * first, then remaining audio tracks in order), auto-creating A(n+1) via
     * [ProjectEditor.addTrack] when every existing audio track overlaps.
     * Returns [state] unchanged for missing/non-video/already-extracted clips
     * or a non-positive effective duration.
     */
    @Suppress("LongParameterList")
    fun attachExtractedAudioClip(
        state: ProjectState,
        sourceClipId: String,
        wavUri: String,
        wavSizeBytes: Long,
        extractedDurationUs: Long,
        newAssetId: String = "asset-audio-$sourceClipId",
        newClipId: String = "$sourceClipId-extracted-audio",
        linkGroupId: String = "link-$sourceClipId",
    ): ProjectState {
        val comp = state.activeComposition()
        val sourceClip = comp.clips[sourceClipId] ?: return state
        if (sourceClip.payload !is VideoClipPayload || hasExtractedAudio(state, sourceClipId)) return state
        val effectiveDurationUs = extractedDurationUs.takeIf { it > 0L } ?: sourceClip.durationUs
        if (effectiveDurationUs <= 0L) return state
        val startUs = sourceClip.timelineInUs
        val endUs = startUs + effectiveDurationUs

        fun hasOverlap(trackId: String): Boolean =
            comp.clips.values.any {
                it.trackId == trackId && it.timelineInUs < endUs && it.timelineOutUs > startUs
            }

        // TASK-013C D-07: locked audio tracks are never a destination.
        val audioTracks = comp.tracks.filter { it.type == TrackType.AUDIO && !it.isLocked }
        // "A1" first if present, then the remaining audio tracks in declaration order.
        val orderedTracks = audioTracks.filter { it.trackId == "A1" } + audioTracks.filter { it.trackId != "A1" }
        val freeTrack = orderedTracks.firstOrNull { !hasOverlap(it.trackId) }
        val withTrack: ProjectState
        val chosenAudioTrackId: String
        if (freeTrack != null) {
            withTrack = state
            chosenAudioTrackId = freeTrack.trackId
        } else {
            withTrack = ProjectEditor.addTrack(state, TrackType.AUDIO)
            chosenAudioTrackId =
                withTrack
                    .activeComposition()
                    .tracks
                    .last()
                    .trackId
        }

        val baseComp = withTrack.activeComposition()

        fun uniqueId(
            base: String,
            taken: Set<String>,
        ): String {
            if (base !in taken) return base
            var n = 2
            while ("$base-$n" in taken) n++
            return "$base-$n"
        }

        val uniqueAssetId = uniqueId(newAssetId, withTrack.mediaPool.keys)
        val uniqueClipId = uniqueId(newClipId, baseComp.clips.keys)
        val effectiveLinkGroup = sourceClip.linkGroupId ?: linkGroupId

        val asset =
            MediaAssetDescriptor(
                assetId = uniqueAssetId,
                uri = wavUri,
                mimeType = "audio/wav",
                sizeBytes = wavSizeBytes.coerceAtLeast(0L),
                kind = AssetKind.AUDIO,
                durationUs = effectiveDurationUs,
            )
        val audioClip =
            ClipNode(
                clipId = uniqueClipId,
                trackId = chosenAudioTrackId,
                timelineInUs = startUs,
                timelineOutUs = endUs,
                sourceInUs = 0L,
                sourceOutUs = effectiveDurationUs,
                assetId = uniqueAssetId,
                payload = AudioClipPayload,
                linkGroupId = effectiveLinkGroup,
            )
        val updatedClips =
            baseComp.clips
                .putting(sourceClipId, sourceClip.copy(linkGroupId = effectiveLinkGroup))
                .putting(uniqueClipId, audioClip)
        val updatedComp = baseComp.copy(clips = updatedClips)
        return withTrack.copy(
            mediaPool = withTrack.mediaPool.putting(uniqueAssetId, asset),
            compositions = withTrack.compositions.putting(baseComp.compositionId, updatedComp),
        )
    }
}
