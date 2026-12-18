package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** TASK-045 WS-1: ProjectEditor must honour track locks for primary clips, linked companions and target tracks. */
class Task045ProjectEditorLockedGroupTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun project(
        clips: List<ClipNode>,
        tracks: List<TrackNode> =
            listOf(
                TrackNode("V1", TrackType.VIDEO),
                TrackNode("V2", TrackType.VIDEO),
                TrackNode("A1", TrackType.AUDIO),
                TrackNode("A2", TrackType.AUDIO),
            ),
    ): ProjectState {
        val clipMap =
            clips.fold(persistentMapOf<String, ClipNode>()) { acc, clip -> acc.putting(clip.clipId, clip) }
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = clipMap,
                tracks = tracks.fold(persistentListOf<TrackNode>()) { acc, track -> acc.adding(track) },
            )
        return ProjectState(
            projectId = "demo",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun clip(
        id: String,
        trackId: String = "V1",
        inUs: Long = 0L,
        outUs: Long,
        linkGroupId: String? = null,
    ): ClipNode =
        ClipNode(
            clipId = id,
            trackId = trackId,
            timelineInUs = inUs,
            timelineOutUs = outUs,
            sourceInUs = 0L,
            sourceOutUs = outUs - inUs,
            linkGroupId = linkGroupId,
        )

    private fun lockedTrack(
        id: String,
        type: TrackType = TrackType.VIDEO,
    ): TrackNode = TrackNode(id, type, isLocked = true)

    @Test
    fun splitClipRejectedOnLockedPrimaryTrack() {
        val state =
            project(
                clips = listOf(clip("c1", outUs = 2_000_000L)),
                tracks = listOf(lockedTrack("V1"), TrackNode("V2", TrackType.VIDEO)),
            )
        assertSame(state, ProjectEditor.splitClip(state, "c1", 1_000_000L))
    }

    @Test
    fun splitClipRejectedWhenLinkedCompanionIsLockedAndPreservesLinkGroup() {
        val state =
            project(
                clips =
                    listOf(
                        clip("v1", trackId = "V1", outUs = 2_000_000L, linkGroupId = "g1"),
                        clip("a1", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g1"),
                    ),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("A1", TrackType.AUDIO)),
            )
        assertSame(state, ProjectEditor.splitClip(state, "v1", 1_000_000L))
        assertEquals(
            "g1",
            state
                .activeComposition()
                .clips
                .getValue("v1")
                .linkGroupId,
        )
    }

    @Test
    fun splitAllSkipsLockedAndLinkedToLockedClips() {
        val state =
            project(
                clips =
                    listOf(
                        clip("free", trackId = "V1", outUs = 2_000_000L),
                        clip("locked", trackId = "V2", outUs = 2_000_000L),
                        clip("linked", trackId = "V3", outUs = 2_000_000L, linkGroupId = "g2"),
                        clip("companion", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g2"),
                    ),
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO),
                        lockedTrack("V2"),
                        TrackNode("V3", TrackType.VIDEO),
                        lockedTrack("A1", TrackType.AUDIO),
                    ),
            )
        val result = ProjectEditor.splitAll(state, 1_000_000L)
        val clips = result.activeComposition().clips
        // Only the unlocked, unlinked clip splits: 4 originals + 1 new right half.
        assertEquals(5, clips.size)
        assertTrue(clips.values.none { it.clipId == "locked" && it.timelineInUs == 1_000_000L })
        assertTrue(clips.values.none { it.clipId == "linked" && it.timelineInUs == 1_000_000L })
        assertEquals(1, clips.values.count { it.clipId == "companion" })
    }

    @Test
    fun detachAudioRejectedOnLockedPrimaryOrCompanion() {
        val lockedPrimary =
            project(
                clips = listOf(clip("v1", trackId = "V1", outUs = 2_000_000L)),
                tracks = listOf(lockedTrack("V1"), TrackNode("A1", TrackType.AUDIO)),
            )
        assertSame(lockedPrimary, ProjectEditor.detachAudio(lockedPrimary, "v1"))
        val lockedCompanion =
            project(
                clips =
                    listOf(
                        clip("v2", trackId = "V1", outUs = 2_000_000L, linkGroupId = "g3"),
                        clip("a2", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g3"),
                    ),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("A1", TrackType.AUDIO)),
            )
        assertSame(lockedCompanion, ProjectEditor.detachAudio(lockedCompanion, "v2"))
    }

    @Test
    fun slipClipRejectedOnLockedPrimaryAndCompanion() {
        val lockedPrimary =
            project(
                clips = listOf(clip("c1", outUs = 2_000_000L)),
                tracks = listOf(lockedTrack("V1")),
            )
        assertSame(lockedPrimary, ProjectEditor.slipClip(lockedPrimary, "c1", 100_000L))
        val lockedCompanion =
            project(
                clips =
                    listOf(
                        clip("v1", trackId = "V1", outUs = 2_000_000L, linkGroupId = "g4"),
                        clip("a1", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g4"),
                    ),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("A1", TrackType.AUDIO)),
            )
        assertSame(lockedCompanion, ProjectEditor.slipClip(lockedCompanion, "v1", 100_000L))
    }

    @Test
    fun moveClipRejectedWhenLinkedCompanionIsLocked() {
        val state =
            project(
                clips =
                    listOf(
                        clip("v1", trackId = "V1", outUs = 2_000_000L, linkGroupId = "g5"),
                        clip("a1", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g5"),
                    ),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("A1", TrackType.AUDIO)),
            )
        assertSame(state, ProjectEditor.moveClip(state, "v1", 500_000L))
    }

    @Test
    fun moveClipToTrackRejectedOnLockedTargetAndLockedCompanionAndLockedTransformOrKeyframe() {
        val lockedTarget =
            project(
                clips = listOf(clip("c1", outUs = 2_000_000L)),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("V2")),
            )
        assertSame(lockedTarget, ProjectEditor.moveClipToTrack(lockedTarget, "c1", "V2", 0L))
        val lockedCompanion =
            project(
                clips =
                    listOf(
                        clip("v1", trackId = "V1", outUs = 2_000_000L, linkGroupId = "g6"),
                        clip("a1", trackId = "A1", outUs = 2_000_000L, linkGroupId = "g6"),
                    ),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), lockedTrack("A1", TrackType.AUDIO)),
            )
        assertSame(lockedCompanion, ProjectEditor.moveClipToTrack(lockedCompanion, "v1", "V2", 0L))
        val lockedTransform =
            project(clips = listOf(clip("t1", outUs = 2_000_000L)), tracks = listOf(lockedTrack("V1")))
        assertSame(
            lockedTransform,
            ProjectEditor.updateClipTransform(lockedTransform, "t1") { it.copy(opacity = 0.5f) },
        )
        assertSame(
            lockedTransform,
            ProjectEditor.upsertParamKeyframe(lockedTransform, "t1", "n1", "gain", Keyframe(0L, 1f)),
        )
    }
}
