package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-045 WS-1: createTextClip must never place a new text clip on a locked video track. */
class Task045TextClipLockedTrackTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun state(tracks: List<TrackNode>): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                tracks = tracks.fold(persistentListOf<TrackNode>()) { acc, track -> acc.adding(track) },
            )
        return ProjectState(
            projectId = "demo",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun trackOf(
        state: ProjectState,
        clipId: String,
    ): String? = state.activeComposition().clips[clipId]?.trackId

    @Test
    fun skipsLockedUpperV2AndUsesUnlockedV3() {
        val s =
            state(
                // NLE stacking order: upper tracks precede V1.
                listOf(
                    TrackNode("V3", TrackType.VIDEO),
                    TrackNode("V2", TrackType.VIDEO, isLocked = true),
                    TrackNode("V1", TrackType.VIDEO),
                ),
            )
        val (updated, clipId) = TextClipHelper.createTextClip(s, playheadUs = 0L)
        assertEquals("V3", trackOf(updated, clipId))
    }

    @Test
    fun addsNewUnlockedVideoTrackWhenAllUpperTracksLocked() {
        val s =
            state(
                listOf(
                    TrackNode("V1", TrackType.VIDEO),
                    TrackNode("V2", TrackType.VIDEO, isLocked = true),
                ),
            )
        val (updated, clipId) = TextClipHelper.createTextClip(s, playheadUs = 0L)
        val usedTrack = trackOf(updated, clipId)
        assertTrue(usedTrack != null && usedTrack != "V2")
        val track = updated.activeComposition().tracks.first { it.trackId == usedTrack }
        assertTrue(!track.isLocked)
    }

    @Test
    fun skipsLockedTrackInFallbackWhenV1Absent() {
        val s =
            state(
                listOf(
                    TrackNode("VA", TrackType.VIDEO, isLocked = true),
                    TrackNode("VB", TrackType.VIDEO),
                ),
            )
        val (updated, clipId) = TextClipHelper.createTextClip(s, playheadUs = 0L)
        assertEquals("VB", trackOf(updated, clipId))
    }

    @Test
    fun addsNewVideoTrackWhenV1LockedAndNoUpperTracksExist() {
        val s = state(listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)))
        val (updated, clipId) = TextClipHelper.createTextClip(s, playheadUs = 0L)
        val usedTrack = trackOf(updated, clipId)
        assertTrue(usedTrack != null && usedTrack != "V1")
        val track = updated.activeComposition().tracks.first { it.trackId == usedTrack }
        assertTrue(!track.isLocked)
    }
}
