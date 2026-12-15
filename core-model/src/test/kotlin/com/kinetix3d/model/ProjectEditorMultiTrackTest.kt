package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectEditorMultiTrackTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    /** Baseline: empty V1 + A1 tracks, no clips. */
    private fun state(): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                tracks =
                    persistentListOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("A1", TrackType.AUDIO),
                    ),
            )
        return ProjectState(
            projectId = "demo",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun assertNoSameTrackOverlap(state: ProjectState) {
        val composition = state.activeComposition()
        composition.tracks.forEach { track ->
            val clips =
                composition.clips.values
                    .filter { it.trackId == track.trackId }
                    .sortedBy { it.timelineInUs }
            for (i in 1 until clips.size) {
                assertTrue(
                    clips[i].timelineInUs >= clips[i - 1].timelineOutUs,
                    "overlap on ${track.trackId}: ${clips[i - 1].clipId} vs ${clips[i].clipId}",
                )
            }
        }
    }

    @Test
    fun addTrackNumbersVideoAndAudioIndependently() {
        var state = state()
        state = ProjectEditor.addTrack(state, TrackType.VIDEO)
        assertEquals(listOf("V2", "V1", "A1"), state.activeComposition().tracks.map { it.trackId })
        state = ProjectEditor.addTrack(state, TrackType.VIDEO)
        assertEquals(
            "V3",
            state
                .activeComposition()
                .tracks
                .first()
                .trackId,
        )
        assertEquals(
            TrackType.VIDEO,
            state
                .activeComposition()
                .tracks
                .first()
                .type,
        )
        state = ProjectEditor.addTrack(state, TrackType.AUDIO)
        assertEquals(
            "A2",
            state
                .activeComposition()
                .tracks
                .last()
                .trackId,
        )
        assertEquals(
            TrackType.AUDIO,
            state
                .activeComposition()
                .tracks
                .last()
                .type,
        )
    }

    @Test
    fun addClipNonOverlappingInsertsAudioPayloadOnAudioTrack() {
        val updated =
            ProjectEditor.addClipNonOverlapping(
                state = state(),
                preferredTrackId = "A1",
                startUs = 1_000_000L,
                durationUs = 2_000_000L,
                assetId = "audio-1",
                isAudio = true,
            )
        val clip =
            updated
                .activeComposition()
                .clips.values
                .single()
        assertEquals("A1", clip.trackId)
        assertEquals(AudioClipPayload, clip.payload)
        assertEquals("audio-1", clip.assetId)
        assertEquals(1_000_000L, clip.timelineInUs)
        assertEquals(3_000_000L, clip.timelineOutUs)
        assertNoSameTrackOverlap(updated)
    }

    @Test
    fun threeClipsAtSamePlayheadSpillV1ToV2ToV3() {
        var state = state()
        repeat(3) {
            state =
                ProjectEditor.addClipNonOverlapping(
                    state = state,
                    preferredTrackId = "V1",
                    startUs = 2_000_000L,
                    durationUs = 1_000_000L,
                )
        }
        val composition = state.activeComposition()
        assertEquals(listOf("V3", "V2", "V1", "A1"), composition.tracks.map { it.trackId })
        val byTrack = composition.clips.values.groupBy { it.trackId }
        assertEquals(listOf("V1", "V2", "V3"), byTrack.keys.sorted())
        byTrack.values.forEach { assertEquals(1, it.size) }
        assertNoSameTrackOverlap(state)
    }

    @Test
    fun twoAudioClipsAtSamePlayheadSpillA1ToA2() {
        var state = state()
        repeat(2) {
            state =
                ProjectEditor.addClipNonOverlapping(
                    state = state,
                    preferredTrackId = "A1",
                    startUs = 500_000L,
                    durationUs = 1_000_000L,
                    isAudio = true,
                )
        }
        val composition = state.activeComposition()
        assertEquals(listOf("V1", "A1", "A2"), composition.tracks.map { it.trackId })
        assertEquals(
            setOf("A1", "A2"),
            composition.clips.values
                .map { it.trackId }
                .toSet(),
        )
        composition.clips.values.forEach { assertEquals(AudioClipPayload, it.payload) }
        assertNoSameTrackOverlap(state)
    }

    @Test
    fun nonOverlappingInsertReusesFreePreferredTrackAndClamps() {
        // A clip far from the playhead window reuses V1 (no spill, no new track).
        val updated =
            ProjectEditor.addClipNonOverlapping(
                state = state(),
                preferredTrackId = "V1",
                startUs = -5_000L,
                durationUs = 1L,
            )
        val clip =
            updated
                .activeComposition()
                .clips.values
                .single()
        assertEquals("V1", clip.trackId)
        assertEquals(0L, clip.timelineInUs)
        assertEquals(MIN_CLIP_DURATION_US, clip.timelineOutUs)
        assertEquals(2, updated.activeComposition().tracks.size)
    }

    @Test
    fun singleStepUndoRevertsAutoCreatedTrackAndClip() {
        // First clip lands on V1; second at the same playhead auto-creates V2
        // in the SAME pure transition as its clip insertion.
        val beforeSecond =
            ProjectEditor.addClipNonOverlapping(
                state = state(),
                preferredTrackId = "V1",
                startUs = 0L,
                durationUs = 1_000_000L,
            )
        val afterSecond =
            ProjectEditor.addClipNonOverlapping(
                state = beforeSecond,
                preferredTrackId = "V1",
                startUs = 0L,
                durationUs = 1_000_000L,
            )
        assertTrue(afterSecond.activeComposition().tracks.any { it.trackId == "V2" })
        assertEquals(2, afterSecond.activeComposition().clips.size)
        // Undo is a single step back to the immutable pre-call state: the
        // auto-created V2 track and its clip disappear together.
        val reverted =
            afterSecond.copy(
                compositions =
                    afterSecond.compositions.putting(
                        afterSecond.activeComposition().compositionId,
                        beforeSecond.activeComposition(),
                    ),
            )
        assertEquals(beforeSecond, reverted)
        assertTrue(reverted.activeComposition().tracks.none { it.trackId == "V2" })
        assertEquals(1, reverted.activeComposition().clips.size)
    }

    @Test
    fun deleteTrackRemovesEmptyTrackAndKeepsRemainingTracks() {
        val updated = ProjectEditor.deleteTrack(state(), "A1")
        assertEquals(listOf("V1"), updated.activeComposition().tracks.map { it.trackId })
        assertTrue(updated.activeComposition().clips.isEmpty())
        // The source state is immutable and untouched.
        assertEquals(listOf("V1", "A1"), state().activeComposition().tracks.map { it.trackId })
    }

    @Test
    fun deleteTrackCleansClipsTransitionsAndOrphanedLinkGroup() {
        val video = ClipNode("v1", "V1", 0L, 2_000_000L, linkGroupId = "lg")
        val video2 = ClipNode("v2", "V1", 2_000_000L, 4_000_000L)
        val audio = ClipNode("a1", "A1", 0L, 2_000_000L, payload = AudioClipPayload, linkGroupId = "lg")
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf("v1" to video, "v2" to video2, "a1" to audio),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO), TrackNode("A1", TrackType.AUDIO)),
                transitions = persistentListOf(CutTransition("tr1", "v1", "v2", 100_000L)),
            )
        val before =
            ProjectState(
                projectId = "demo",
                settings = settings,
                compositions = persistentMapOf("main" to composition),
                activeCompId = "main",
            )
        assertTrue(before.activeComposition().validateIntegrity().isEmpty())
        val updated = ProjectEditor.deleteTrack(before, "V1")
        val after = updated.activeComposition()
        assertEquals(listOf("A1"), after.tracks.map { it.trackId })
        assertEquals(setOf("a1"), after.clips.keys)
        assertNull(after.clips["a1"]?.linkGroupId, "lone survivor must lose the orphaned link group")
        assertTrue(after.transitions.isEmpty())
        assertTrue(after.validateIntegrity().isEmpty())
    }

    @Test
    fun deleteTrackRefusesLockedTrack() {
        val locked =
            state().let { source ->
                val comp = source.activeComposition()
                val tracks =
                    comp.tracks
                        .map { if (it.trackId == "V1") it.copy(isLocked = true) else it }
                        .toPersistentList()
                source.copy(compositions = source.compositions.putting(comp.compositionId, comp.copy(tracks = tracks)))
            }
        assertEquals(locked, ProjectEditor.deleteTrack(locked, "V1"))
    }

    @Test
    fun deleteTrackRefusesLastRemainingTrack() {
        val single =
            state().let { source ->
                val comp = source.activeComposition()
                source.copy(
                    compositions =
                        source.compositions.putting(
                            comp.compositionId,
                            comp.copy(tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO))),
                        ),
                )
            }
        assertEquals(single, ProjectEditor.deleteTrack(single, "V1"))
    }
}
