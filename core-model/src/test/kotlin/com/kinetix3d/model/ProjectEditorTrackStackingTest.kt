package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectEditorTrackStackingTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun state(
        tracks: List<TrackNode>,
        clips: List<ClipNode> = emptyList(),
    ): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                tracks = tracks.toPersistentList(),
                clips = clips.associate { it.clipId to it }.toPersistentMap(),
            )
        return ProjectState(
            projectId = "stacking",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun video(id: String) = TrackNode(id, TrackType.VIDEO)

    private fun audio(id: String) = TrackNode(id, TrackType.AUDIO)

    private fun clipOn(trackId: String) = ClipNode("clip-$trackId", trackId, 0L, 2_000_000L)

    private fun ProjectState.trackIds(): List<String> = activeComposition().tracks.map { it.trackId }

    private fun ProjectState.clips(): List<ClipNode> = activeComposition().clips.values.toList()

    private fun ProjectState.clip(clipId: String): ClipNode = activeComposition().clips.getValue(clipId)

    @Test
    fun insertTrackOrderedStacksVideoUpwardAndAudioDownward() {
        var tracks = persistentListOf(video("V1"), audio("A1"))
        tracks = ProjectEditor.insertTrackOrdered(tracks, video("V2"))
        assertEquals(listOf("V2", "V1", "A1"), tracks.map { it.trackId })
        tracks = ProjectEditor.insertTrackOrdered(tracks, audio("A2"))
        assertEquals(listOf("V2", "V1", "A1", "A2"), tracks.map { it.trackId })
    }

    @Test
    fun insertTrackOrderedTreatsNonAudioTrackAsVideo() {
        val folder = TrackNode("F1", TrackType.FOLDER)
        val tracks = ProjectEditor.insertTrackOrdered(persistentListOf(video("V1")), folder)
        assertEquals(listOf("F1", "V1"), tracks.map { it.trackId })
    }

    @Test
    fun addTrackKeepsVideoAboveAudio() {
        var state = state(listOf(video("V1"), audio("A1")))
        state = ProjectEditor.addTrack(state, TrackType.VIDEO)
        state = ProjectEditor.addTrack(state, TrackType.VIDEO)
        state = ProjectEditor.addTrack(state, TrackType.AUDIO)
        assertEquals(listOf("V3", "V2", "V1", "A1", "A2"), state.trackIds())
    }

    @Test
    fun videoSpillPicksNearestFreeTrackAboveV1() {
        val base =
            state(
                listOf(video("V3"), video("V2"), video("V1"), audio("A1")),
                listOf(clipOn("V1")),
            )
        val first =
            ProjectEditor.addClipNonOverlapping(
                base,
                preferredTrackId = "V1",
                startUs = 0L,
                durationUs = 1_000_000L,
            )
        assertEquals(1, first.clips().count { it.trackId == "V2" })
        assertEquals(0, first.clips().count { it.trackId == "V3" })
        val second =
            ProjectEditor.addClipNonOverlapping(
                first,
                preferredTrackId = "V1",
                startUs = 0L,
                durationUs = 1_000_000L,
            )
        assertEquals(1, second.clips().count { it.trackId == "V3" })
    }

    @Test
    fun videoSpillCreatesNewTrackAtHeadWhenAllOccupied() {
        val base =
            state(
                listOf(video("V2"), video("V1"), audio("A1")),
                listOf(clipOn("V1"), clipOn("V2")),
            )
        val updated =
            ProjectEditor.addClipNonOverlapping(
                base,
                preferredTrackId = "V1",
                startUs = 0L,
                durationUs = 1_000_000L,
            )
        assertEquals(listOf("V3", "V2", "V1", "A1"), updated.trackIds())
        assertEquals(1, updated.clips().count { it.trackId == "V3" })
    }

    @Test
    fun audioSpillPicksFirstFreeTrackBelow() {
        val base = state(listOf(video("V1"), audio("A1"), audio("A2")))
        val updated =
            ProjectEditor.addClipNonOverlapping(
                base,
                preferredTrackId = "A1",
                startUs = 0L,
                durationUs = 1_000_000L,
                isAudio = true,
            )
        assertEquals("A1", updated.clips().single().trackId)
    }

    @Test
    fun detachAudioAppendsAudioTrackAtTail() {
        val base = state(listOf(video("V1"), audio("A1")), listOf(clipOn("V1")))
        val updated = ProjectEditor.detachAudio(base, "clip-V1")
        assertEquals(listOf("V1", "A1", "A2"), updated.trackIds())
        assertEquals(
            "A2",
            updated.clips().first { it.clipId == "clip-V1-audio" }.trackId,
        )
    }

    @Test
    fun textClipPrefersNearestFreeUpperTrackAboveV1() {
        val base = state(listOf(video("V3"), video("V2"), video("V1"), audio("A1")))
        val (updated, clipId) = TextClipHelper.createTextClip(base, playheadUs = 0L)
        assertEquals("V2", updated.clip(clipId).trackId)
    }

    @Test
    fun textClipSkipsOccupiedNearestUpperTrack() {
        val base =
            state(
                listOf(video("V3"), video("V2"), video("V1"), audio("A1")),
                listOf(clipOn("V2")),
            )
        val (updated, clipId) = TextClipHelper.createTextClip(base, playheadUs = 0L)
        assertEquals("V3", updated.clip(clipId).trackId)
    }

    @Test
    fun textClipFallsBackToNewVideoTrackAtHead() {
        val base = state(listOf(video("V1"), audio("A1")))
        val (updated, clipId) = TextClipHelper.createTextClip(base, playheadUs = 0L)
        assertEquals(listOf("V2", "V1", "A1"), updated.trackIds())
        assertEquals("V2", updated.clip(clipId).trackId)
    }

    @Test
    fun textClipSearchesAllVideoTracksWhenV1Missing() {
        val base = state(listOf(video("V2"), audio("A1")))
        val (updated, clipId) = TextClipHelper.createTextClip(base, playheadUs = 0L)
        assertEquals("V2", updated.clip(clipId).trackId)
    }
}
