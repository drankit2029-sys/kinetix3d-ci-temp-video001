package com.kinetix3d.ui.state

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioClipPayload
import com.kinetix3d.model.Easing
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.demoProjectState
import com.kinetix3d.ui.emptyProjectState
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-013C WS-1: coordinator track lock/shy/reorder/delete + persisted clip edits. */
class TimelineTrackLockAndEditTest {
    private fun videoAsset(
        id: String,
        durationUs: Long = 2_000_000L,
    ) = MediaAssetDescriptor(
        assetId = id,
        uri = "/tmp/$id.mp4",
        mimeType = "video/mp4",
        sizeBytes = 1024,
        kind = AssetKind.VIDEO,
        durationUs = durationUs,
    )

    private fun curve(vararg values: Pair<Long, Float>) =
        KeyframeCurve(values.map { (timeUs, value) -> Keyframe(timeUs, value, Easing.Linear) })

    /** Empty V1/A1 project with one linked video+audio clip pair. */
    private fun linkedPairCoordinator(): Triple<TimelineEditCoordinator, String, String> {
        var state = emptyProjectState()
        state = ProjectEditor.addClipNonOverlapping(state, "V1", 0L, 2_000_000L)
        val videoId = state.activeComposition().clips.values.single().clipId
        state = ProjectEditor.detachAudio(state, videoId)
        val audioId = state.activeComposition().clips.values.first { it.payload is AudioClipPayload }.clipId
        return Triple(TimelineEditCoordinator(state), videoId, audioId)
    }

    private fun TimelineEditCoordinator.clip(id: String) = demoState.activeComposition().clips[id]

    private fun TimelineEditCoordinator.trackIds() = demoState.activeComposition().tracks.map { it.trackId }

    private fun TimelineEditCoordinator.clipsOn(trackId: String) =
        demoState.activeComposition().clips.values.filter { it.trackId == trackId }.map { it.clipId }.toSet()

    // ---------------- lock query helpers ----------------

    @Test
    fun isTrackLockedReflectsTrackStateAndUnknownIds() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        assertFalse(coordinator.isTrackLocked("V1"))
        coordinator.toggleTrackLock("V1")
        assertTrue(coordinator.isTrackLocked("V1"))
        assertFalse(coordinator.isTrackLocked("V2"))
        assertFalse(coordinator.isTrackLocked("missing"))
    }

    @Test
    fun isClipOnLockedTrackSeesOwnTrackLock() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        assertFalse(coordinator.isClipOnLockedTrack("Winter Olympics"))
        coordinator.toggleTrackLock("V1")
        assertTrue(coordinator.isClipOnLockedTrack("Winter Olympics"))
        assertTrue(coordinator.isClipOnLockedTrack("B-Roll"))
        assertFalse(coordinator.isClipOnLockedTrack("Title"))
        assertFalse(coordinator.isClipOnLockedTrack("missing"))
    }

    @Test
    fun isClipOnLockedTrackFollowsLinkedCompanionLock() {
        val (coordinator, videoId, audioId) = linkedPairCoordinator()
        val audioTrackId = coordinator.clip(audioId)!!.trackId
        assertNotEquals("V1", audioTrackId)
        assertFalse(coordinator.isClipOnLockedTrack(videoId))
        coordinator.toggleTrackLock(audioTrackId)
        assertTrue(coordinator.isClipOnLockedTrack(videoId), "linked video must inherit the companion lock")
        assertTrue(coordinator.isClipOnLockedTrack(audioId))
    }

    // ---------------- track lock / shy / reorder ----------------

    @Test
    fun toggleTrackLockCommitsOneUndoablePersist() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertTrue(coordinator.toggleTrackLock("V1"))
        assertTrue(coordinator.demoState.activeComposition().tracks.first { it.trackId == "V1" }.isLocked)
        assertEquals(listOf("track locked"), persisted)
        assertEquals(1, coordinator.undoStackDepth)
        coordinator.undo()
        assertFalse(coordinator.demoState.activeComposition().tracks.first { it.trackId == "V1" }.isLocked)
        assertFalse(coordinator.toggleTrackLock("missing"))
    }

    @Test
    fun toggleTrackShyCommitsOneUndoablePersist() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertTrue(coordinator.toggleTrackShy("A1"))
        assertTrue(coordinator.demoState.activeComposition().tracks.first { it.trackId == "A1" }.isShy)
        assertEquals(listOf("track hidden"), persisted)
        coordinator.undo()
        assertFalse(coordinator.demoState.activeComposition().tracks.first { it.trackId == "A1" }.isShy)
    }

    @Test
    fun reorderTrackMovesTrackWithSingleUndo() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertEquals(listOf("V2", "V1", "A1"), coordinator.trackIds())
        assertTrue(coordinator.reorderTrack(0, 1))
        assertEquals(listOf("V1", "V2", "A1"), coordinator.trackIds())
        assertEquals(listOf("track reordered"), persisted)
        coordinator.undo()
        assertEquals(listOf("V2", "V1", "A1"), coordinator.trackIds())
        // Cross-partition moves (VIDEO <-> AUDIO) are rejected.
        assertFalse(coordinator.reorderTrack(0, 2))
    }

    @Test
    fun reorderTrackRejectsInvalidIndices() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val before = coordinator.demoState
        assertFalse(coordinator.reorderTrack(1, 1))
        assertFalse(coordinator.reorderTrack(-1, 0))
        assertFalse(coordinator.reorderTrack(0, 9))
        assertEquals(before, coordinator.demoState)
        assertEquals(0, coordinator.undoStackDepth)
    }

    // ---------------- persisted clip mute / speed / audio curves ----------------

    @Test
    fun toggleClipMutePersistsAndUndoRestores() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertFalse(coordinator.clip("Winter Olympics")!!.audio.isMuted)
        assertTrue(coordinator.toggleClipMute("Winter Olympics"))
        assertTrue(coordinator.clip("Winter Olympics")!!.audio.isMuted)
        assertEquals(listOf("clip muted"), persisted)
        coordinator.undo()
        assertFalse(coordinator.clip("Winter Olympics")!!.audio.isMuted)
        assertFalse(coordinator.toggleClipMute("missing"))
    }

    @Test
    fun toggleClipMuteBlockedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        assertFalse(coordinator.toggleClipMute("Winter Olympics"))
        assertEquals(before, coordinator.demoState)
    }

    @Test
    fun cycleClipSpeedWalksCanonicalRates() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        fun rate() = (coordinator.clip("Winter Olympics")!!.timeRemap as TimeRemapSpec.ConstantRate).rate
        assertEquals(1f, rate())
        assertEquals(1.5f, coordinator.cycleClipSpeed("Winter Olympics"))
        assertEquals(1.5f, rate())
        assertEquals(2f, coordinator.cycleClipSpeed("Winter Olympics"))
        assertEquals(0.5f, coordinator.cycleClipSpeed("Winter Olympics"))
        assertEquals(1f, coordinator.cycleClipSpeed("Winter Olympics"))
        // A bezier speed curve resets to 1x on the next cycle.
        coordinator.updateClipSpeedCurve("Winter Olympics", curve(0L to 1.25f, 1_000_000L to 1.5f))
        assertTrue(coordinator.clip("Winter Olympics")!!.timeRemap is TimeRemapSpec.VelocityBezierCurve)
        assertEquals(1f, coordinator.cycleClipSpeed("Winter Olympics"))
        assertEquals(TimeRemapSpec.ConstantRate(1f), coordinator.clip("Winter Olympics")!!.timeRemap)
    }

    @Test
    fun cycleClipSpeedBlockedOnLockedTrackAndMissingClip() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        assertNull(coordinator.cycleClipSpeed("Winter Olympics"))
        assertNull(coordinator.cycleClipSpeed("missing"))
        assertEquals(before, coordinator.demoState)
    }

    @Test
    fun updateClipAudioCurveCommitsVolumeCurveWithUndo() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        val volume = curve(0L to -6f, 1_000_000L to 0f)
        coordinator.updateClipAudioCurve("Winter Olympics", "audio.volumeDb", volume)
        assertEquals(volume, coordinator.clip("Winter Olympics")!!.audio.volumeCurve)
        assertNull(coordinator.clip("Winter Olympics")!!.audio.panCurve)
        assertEquals(listOf("audio curve saved"), persisted)
        coordinator.undo()
        assertNull(coordinator.clip("Winter Olympics")!!.audio.volumeCurve)
    }

    @Test
    fun updateClipAudioCurveRoutesPanAndIgnoresUnknownChannel() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        val pan = curve(0L to -1f, 500_000L to 1f)
        coordinator.updateClipAudioCurve("Winter Olympics", "audio.pan", pan)
        assertEquals(pan, coordinator.clip("Winter Olympics")!!.audio.panCurve)
        val before = coordinator.demoState
        coordinator.updateClipAudioCurve("Winter Olympics", "audio.unknown", pan)
        assertEquals(before, coordinator.demoState)
        assertEquals(1, coordinator.undoStackDepth)
    }

    @Test
    fun updateClipAudioCurveBlockedOnLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        coordinator.updateClipAudioCurve("Winter Olympics", "audio.volumeDb", curve(0L to -6f))
        assertEquals(before, coordinator.demoState)
        assertEquals(1, coordinator.undoStackDepth)
    }

    // ---------------- linked A/V, cross-track ripple, locked insert/extract ----------------

    @Test
    fun linkedVideoOnUnlockedTrackIsLockedWhenCompanionTrackLockedAndSplitBlocked() {
        val (coordinator, videoId, audioId) = linkedPairCoordinator()
        val audioTrackId = coordinator.clip(audioId)!!.trackId
        coordinator.toggleTrackLock(audioTrackId)
        val depthAfterLock = coordinator.undoStackDepth
        assertTrue(coordinator.isClipOnLockedTrack(videoId))
        val before = coordinator.demoState
        coordinator.splitClip(videoId, 1_000_000L)
        assertEquals(before, coordinator.demoState, "split must not mutate the locked A/V companion")
        assertEquals(depthAfterLock, coordinator.undoStackDepth)
    }

    @Test
    fun rippleDeleteWithSyncLeavesLockedTrackClipsUntouched() {
        var state = emptyProjectState()
        state = ProjectEditor.addClipNonOverlapping(state, "V1", 0L, 2_000_000L)
        state = ProjectEditor.addClipNonOverlapping(state, "V1", 4_000_000L, 2_000_000L)
        state = ProjectEditor.addClipNonOverlapping(state, "A1", 4_000_000L, 2_000_000L, isAudio = true)
        val v1Clips = state.activeComposition().clips.values.filter { it.trackId == "V1" }
        val firstVideo = v1Clips.minByOrNull { it.timelineInUs }!!.clipId
        val downstreamVideo = v1Clips.maxByOrNull { it.timelineInUs }!!.clipId
        val audioId = state.activeComposition().clips.values.first { it.trackId == "A1" }.clipId
        val coordinator = TimelineEditCoordinator(state)
        coordinator.toggleTrackLock("A1")
        coordinator.deleteClip(firstVideo, ripple = true, syncAllTracks = true)
        val after = coordinator.demoState.activeComposition()
        assertEquals(2_000_000L, after.clips[downstreamVideo]!!.timelineInUs, "unlocked V1 ripples")
        assertEquals(4_000_000L, after.clips[audioId]!!.timelineInUs, "locked A1 must not ripple")
    }

    @Test
    fun addAssetToTimelineAvoidsLockedVideoTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val v1Before = coordinator.clipsOn("V1")
        coordinator.addAssetToTimeline(videoAsset("v-locked"), playheadUs = 30_000_000L)
        val inserted = coordinator.demoState.activeComposition().clips.values.first { it.assetId == "v-locked" }
        assertEquals("V2", inserted.trackId)
        assertEquals(v1Before, coordinator.clipsOn("V1"))
        assertEquals(3, coordinator.trackIds().size)

        // Every existing video track locked forces a fresh unlocked track.
        val allLocked = TimelineEditCoordinator(demoProjectState())
        allLocked.toggleTrackLock("V1")
        allLocked.toggleTrackLock("V2")
        allLocked.addAssetToTimeline(videoAsset("v-fresh"), playheadUs = 30_000_000L)
        val fresh = allLocked.demoState.activeComposition().clips.values.first { it.assetId == "v-fresh" }
        assertEquals("V3", fresh.trackId)
        assertFalse(allLocked.isTrackLocked("V3"))
    }

    @Test
    fun attachExtractedAudioNeverPlacesClipOnLockedAudioTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("A1")
        val a1Before = coordinator.clipsOn("A1")
        assertTrue(coordinator.attachExtractedAudio("Winter Olympics", "content://wav", 2048L, 8_000_000L))
        val comp = coordinator.demoState.activeComposition()
        val extracted = comp.clips.values.first { it.clipId.startsWith("Winter Olympics-extracted-audio") }
        assertEquals("A2", extracted.trackId)
        assertTrue(comp.tracks.first { it.trackId == "A1" }.isLocked)
        assertEquals(a1Before, coordinator.clipsOn("A1"))
    }

    // ---------------- remaining mutation guards ----------------

    @Test
    fun commitTrimAndMoveBlockedOnLockedTracks() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val before = coordinator.demoState
        coordinator.commitTrim("Winter Olympics", 0L, 4_000_000L)
        assertEquals(before, coordinator.demoState)
        coordinator.commitMove("Winter Olympics", 2_000_000L)
        assertEquals(before, coordinator.demoState)
        // Moving an unlocked clip onto a locked track is rejected too.
        coordinator.commitMove("Title", 30_000_000L, targetTrackId = "V1")
        assertEquals(before, coordinator.demoState)
    }

    @Test
    fun splitAllSkipsClipsOnLockedTracks() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val v1Before = coordinator.demoState.activeComposition().clips.values.count { it.trackId == "V1" }
        val v2Before = coordinator.demoState.activeComposition().clips.values.count { it.trackId == "V2" }
        coordinator.splitAll(4_000_000L)
        val clips = coordinator.demoState.activeComposition().clips.values
        assertEquals(v1Before, clips.count { it.trackId == "V1" })
        assertEquals(v2Before + 1, clips.count { it.trackId == "V2" })
    }

    // ---------------- deleteTrack ----------------

    @Test
    fun deleteTrackRemovesEmptyTrackAndPersists() {
        val coordinator = TimelineEditCoordinator(emptyProjectState())
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertTrue(coordinator.deleteTrack("A1"))
        assertEquals(listOf("V1"), coordinator.trackIds())
        assertEquals(listOf("track deleted"), persisted)
        assertEquals(1, coordinator.undoStackDepth)
    }

    @Test
    fun deleteTrackClearsSelectionAndUndoRedoRestoresTrackAndClips() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.selectedClipIdState.value = "Winter Olympics"
        val clipsBefore = coordinator.demoState.activeComposition().clips.size
        val v1Clips = coordinator.clipsOn("V1").size
        assertTrue(coordinator.deleteTrack("V1"))
        assertNull(coordinator.selectedClipIdState.value)
        assertTrue(coordinator.trackIds().none { it == "V1" })
        assertEquals(clipsBefore - v1Clips, coordinator.demoState.activeComposition().clips.size)
        coordinator.undo()
        assertEquals(3, coordinator.trackIds().size)
        assertEquals(clipsBefore, coordinator.demoState.activeComposition().clips.size)
        coordinator.redo()
        assertTrue(coordinator.trackIds().none { it == "V1" })
        assertEquals(clipsBefore - v1Clips, coordinator.demoState.activeComposition().clips.size)
    }

    @Test
    fun deleteTrackRefusesLockedTrack() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTrackLock("V1")
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        val before = coordinator.demoState
        assertFalse(coordinator.deleteTrack("V1"))
        assertEquals(before, coordinator.demoState)
        assertTrue(persisted.isEmpty())
    }

    @Test
    fun deleteTrackRefusesLastRemainingTrack() {
        val single =
            emptyProjectState().let { source ->
                val comp = source.activeComposition()
                source.copy(
                    compositions =
                        source.compositions.putting(
                            comp.compositionId,
                            comp.copy(tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO))),
                        ),
                )
            }
        val coordinator = TimelineEditCoordinator(single)
        val persisted = mutableListOf<String>()
        coordinator.onPersist = { _, status -> persisted += status }
        assertFalse(coordinator.deleteTrack("V1"))
        assertEquals(single, coordinator.demoState)
        assertTrue(persisted.isEmpty())
    }
}
