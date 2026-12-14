package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProjectEditorSplitAndMoveTrackTest {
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
        transitions: List<CutTransition> = emptyList(),
    ): ProjectState {
        val clipMap =
            clips.fold(persistentMapOf<String, ClipNode>()) { acc, clip -> acc.putting(clip.clipId, clip) }
        val transitionList =
            transitions.fold(persistentListOf<CutTransition>()) { acc, transition -> acc.adding(transition) }
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = clipMap,
                tracks = tracks.fold(persistentListOf<TrackNode>()) { acc, track -> acc.adding(track) },
                transitions = transitionList,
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
        sourceInUs: Long = 0L,
        sourceOutUs: Long = outUs - inUs,
        reversed: Boolean = false,
        linkGroupId: String? = null,
    ): ClipNode =
        ClipNode(
            clipId = id,
            trackId = trackId,
            timelineInUs = inUs,
            timelineOutUs = outUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            reversed = reversed,
            linkGroupId = linkGroupId,
        )

    @Test
    fun splitClip_retargetsOutgoingCutTransitionToRightHalf() {
        val state =
            project(
                clips =
                    listOf(
                        clip("clip-1", outUs = 2_000_000L),
                        clip("clip-2", inUs = 2_000_000L, outUs = 4_000_000L),
                    ),
                transitions =
                    listOf(
                        CutTransition(
                            transitionId = "t1",
                            outgoingClipId = "clip-1",
                            incomingClipId = "clip-2",
                            durationUs = 100_000L,
                        ),
                    ),
            )
        val result = ProjectEditor.splitClip(state, "clip-1", 1_000_000L)
        val rightId =
            result
                .activeComposition()
                .clips
                .values
                .first { it.clipId != "clip-1" && it.timelineInUs == 1_000_000L }
                .clipId
        val transition = result.activeComposition().transitions.single()
        assertEquals(rightId, transition.outgoingClipId)
        assertEquals("clip-2", transition.incomingClipId)
    }

    @Test
    fun splitClip_preservesIncomingCutTransitionOnLeftHalf() {
        val state =
            project(
                clips =
                    listOf(
                        clip("clip-0", outUs = 2_000_000L),
                        clip("clip-1", inUs = 2_000_000L, outUs = 4_000_000L),
                    ),
                transitions =
                    listOf(
                        CutTransition(
                            transitionId = "t1",
                            outgoingClipId = "clip-0",
                            incomingClipId = "clip-1",
                            durationUs = 100_000L,
                        ),
                    ),
            )
        val result = ProjectEditor.splitClip(state, "clip-1", 3_000_000L)
        val transition = result.activeComposition().transitions.single()
        assertEquals("clip-0", transition.outgoingClipId)
        assertEquals("clip-1", transition.incomingClipId)
        val leftHalf = result.activeComposition().clips.getValue("clip-1")
        assertEquals(3_000_000L, leftHalf.timelineOutUs)
    }

    @Test
    fun splitClip_forwardSourceRangesContiguous() {
        val state =
            project(
                clips = listOf(clip("clip-1", outUs = 2_000_000L, sourceInUs = 500_000L, sourceOutUs = 2_500_000L)),
            )
        val result = ProjectEditor.splitClip(state, "clip-1", 1_000_000L)
        val left = result.activeComposition().clips.getValue("clip-1")
        val splitClips = result.activeComposition().clips
        val right = splitClips.values.single { it.clipId != "clip-1" }
        assertEquals(0L, left.timelineInUs)
        assertEquals(1_000_000L, left.timelineOutUs)
        assertEquals(500_000L, left.sourceInUs)
        assertEquals(1_500_000L, left.sourceOutUs)
        assertEquals(1_000_000L, right.timelineInUs)
        assertEquals(2_000_000L, right.timelineOutUs)
        assertEquals(left.sourceOutUs, right.sourceInUs)
        assertEquals(2_500_000L, right.sourceOutUs)
    }

    @Test
    fun splitClip_reversedClipMapsLeftToUpperSourceAndRightToLowerSource() {
        val state =
            project(
                clips =
                    listOf(
                        clip(
                            "clip-1",
                            outUs = 2_000_000L,
                            sourceInUs = 500_000L,
                            sourceOutUs = 2_500_000L,
                            reversed = true,
                        ),
                    ),
            )
        val result = ProjectEditor.splitClip(state, "clip-1", 1_000_000L)
        val left = result.activeComposition().clips.getValue("clip-1")
        val splitClips = result.activeComposition().clips
        val right = splitClips.values.single { it.clipId != "clip-1" }
        assertTrue(left.reversed && right.reversed)
        // Reversed playback runs backward: the left/timeline-first half plays the upper source range.
        assertEquals(1_500_000L, left.sourceInUs)
        assertEquals(2_500_000L, left.sourceOutUs)
        assertEquals(500_000L, right.sourceInUs)
        assertEquals(1_500_000L, right.sourceOutUs)
        assertEquals(left.sourceInUs, right.sourceOutUs)
    }

    @Test
    fun splitClip_linkedReversedCompanionSplitsConsistently() {
        val state =
            project(
                clips =
                    listOf(
                        clip(
                            "v-1",
                            outUs = 2_000_000L,
                            sourceInUs = 500_000L,
                            sourceOutUs = 2_500_000L,
                            reversed = true,
                            linkGroupId = "g1",
                        ),
                        clip(
                            "a-1",
                            trackId = "A1",
                            outUs = 2_000_000L,
                            sourceInUs = 1_000_000L,
                            sourceOutUs = 3_000_000L,
                            reversed = true,
                            linkGroupId = "g1",
                        ),
                    ),
            )
        val result = ProjectEditor.splitClip(state, "v-1", 1_000_000L)
        val composition = result.activeComposition()
        val aLeft = composition.clips.getValue("a-1")
        val aRight = composition.clips.values.single { it.trackId == "A1" && it.clipId != "a-1" }
        // Companion split mirrors the reversed primary math: left keeps [splitSourceUs, sourceOutUs].
        assertEquals(2_000_000L, aLeft.sourceInUs)
        assertEquals(3_000_000L, aLeft.sourceOutUs)
        assertEquals(1_000_000L, aRight.sourceInUs)
        assertEquals(2_000_000L, aRight.sourceOutUs)
        assertEquals(aLeft.timelineOutUs, aRight.timelineInUs)
    }

    @Test
    fun moveClipToTrack_videoToVideoSucceedsAndUpdatesTrackId() {
        val state = project(clips = listOf(clip("clip-1", outUs = 1_000_000L)))
        val result = ProjectEditor.moveClipToTrack(state, "clip-1", "V2", 500_000L)
        val moved = result.activeComposition().clips.getValue("clip-1")
        assertEquals("V2", moved.trackId)
        assertEquals(500_000L, moved.timelineInUs)
        assertEquals(1_500_000L, moved.timelineOutUs)
    }

    @Test
    fun moveClipToTrack_audioToAudioSucceeds() {
        val state =
            project(
                clips = listOf(clip("a-1", trackId = "A1", outUs = 1_000_000L)),
                tracks = listOf(TrackNode("A1", TrackType.AUDIO), TrackNode("A2", TrackType.AUDIO)),
            )
        val result = ProjectEditor.moveClipToTrack(state, "a-1", "A2", 0L)
        val moved = result.activeComposition().clips.getValue("a-1")
        assertEquals("A2", moved.trackId)
        assertEquals(0L, moved.timelineInUs)
        assertEquals(1_000_000L, moved.timelineOutUs)
    }

    @Test
    fun moveClipToTrack_videoToAudioRejectedNoOp() {
        val state = project(clips = listOf(clip("clip-1", outUs = 1_000_000L)))
        assertSame(state, ProjectEditor.moveClipToTrack(state, "clip-1", "A1", 0L))
        assertSame(state, ProjectEditor.moveClipToTrack(state, "clip-1", "V9", 0L))
        assertSame(state, ProjectEditor.moveClipToTrack(state, "missing", "V2", 0L))
    }

    @Test
    fun moveClipToTrack_clampsAgainstCollisionOnTargetTrack() {
        val state =
            project(
                clips =
                    listOf(
                        clip("clip-1", outUs = 1_000_000L),
                        clip("blocker", trackId = "V2", inUs = 2_000_000L, outUs = 3_000_000L),
                    ),
            )
        val result = ProjectEditor.moveClipToTrack(state, "clip-1", "V2", 1_500_000L)
        val moved = result.activeComposition().clips.getValue("clip-1")
        assertEquals("V2", moved.trackId)
        assertEquals(1_000_000L, moved.timelineInUs)
        assertEquals(2_000_000L, moved.timelineOutUs)
    }

    @Test
    fun moveClipToTrack_sameTrackDelegatesToMoveClip() {
        val state =
            project(
                clips =
                    listOf(
                        clip("clip-1", outUs = 1_000_000L),
                        clip("blocker", inUs = 2_000_000L, outUs = 3_000_000L),
                    ),
            )
        val expected = ProjectEditor.moveClip(state, "clip-1", 1_500_000L)
        val actual = ProjectEditor.moveClipToTrack(state, "clip-1", "V1", 1_500_000L)
        assertEquals(expected, actual)
        val moved = actual.activeComposition().clips.getValue("clip-1")
        assertEquals(1_000_000L, moved.timelineInUs)
    }

    @Test
    fun moveClipToTrack_pureVerticalSameStartUsSucceedsWhenTargetFree() {
        val state = project(clips = listOf(clip("clip-1", inUs = 500_000L, outUs = 1_500_000L)))
        val result = ProjectEditor.moveClipToTrack(state, "clip-1", "V2", 500_000L)
        val moved = result.activeComposition().clips.getValue("clip-1")
        assertEquals("V2", moved.trackId)
        assertEquals(500_000L, moved.timelineInUs)
        assertEquals(1_500_000L, moved.timelineOutUs)
    }

    @Test
    fun moveClipToTrack_pureVerticalSameStartUsRejectedWhenTargetOccupied() {
        val state =
            project(
                clips =
                    listOf(
                        clip("clip-1", outUs = 1_000_000L),
                        clip("blocker", trackId = "V2", outUs = 2_000_000L),
                    ),
            )
        assertSame(state, ProjectEditor.moveClipToTrack(state, "clip-1", "V2", 0L))
    }
}
