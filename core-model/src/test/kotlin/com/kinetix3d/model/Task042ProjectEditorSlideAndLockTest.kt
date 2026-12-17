package com.kinetix3d.model

import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * TASK-042 WS-1 (S001-01/S001-02): slideClip must respect track locks, saturate
 * Long timeline/source math and keep reversed/speed-ramped neighbor source ranges
 * consistent; addClip/addClipNonOverlapping must skip locked tracks.
 */
class Task042ProjectEditorSlideAndLockTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun asset(
        id: String,
        durationUs: Long,
    ): MediaAssetDescriptor =
        MediaAssetDescriptor(
            assetId = id,
            uri = "/tmp/$id.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1,
            kind = AssetKind.VIDEO,
            durationUs = durationUs,
        )

    private fun stateOf(
        vararg clips: ClipNode,
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        media: List<MediaAssetDescriptor> = emptyList(),
    ): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                tracks = tracks.toPersistentList(),
                clips = persistentMapOf(*clips.map { it.clipId to it }.toTypedArray()),
            )
        return ProjectState(
            projectId = "demo",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
            mediaPool = persistentMapOf(*media.map { it.assetId to it }.toTypedArray()),
        )
    }

    @Test
    fun `slide clip on a locked track returns the original state`() {
        val state =
            stateOf(
                ClipNode("c", "V1", 1_000_000L, 2_000_000L),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)),
            )
        assertSame(state, ProjectEditor.slideClip(state, "c", 500_000L))
    }

    @Test
    fun `slide clip with an extreme delta saturates instead of overflowing`() {
        val previous = ClipNode("p", "V1", 0L, Long.MAX_VALUE - 10L)
        val clip = ClipNode("c", "V1", Long.MAX_VALUE - 10L, Long.MAX_VALUE - 5L)
        val moved = ProjectEditor.slideClip(stateOf(previous, clip), "c", Long.MAX_VALUE)
        val clips = moved.activeComposition().clips
        assertEquals(Long.MAX_VALUE, clips.getValue("c").timelineOutUs)
        assertEquals(Long.MAX_VALUE - 5L, clips.getValue("p").timelineOutUs)
        assertTrue(clips.getValue("c").timelineInUs < clips.getValue("c").timelineOutUs)
        assertTrue(clips.getValue("p").timelineInUs < clips.getValue("p").timelineOutUs)
    }

    @Test
    fun `slide clip with a reversed next adjusts source out and keeps source in`() {
        val clip = ClipNode("c", "V1", 1_000_000L, 2_000_000L)
        val next =
            ClipNode(
                "n",
                "V1",
                2_000_000L,
                3_000_000L,
                sourceInUs = 1_000_000L,
                sourceOutUs = 4_000_000L,
                reversed = true,
                assetId = "a1",
            )
        val media = listOf(asset("a1", 5_000_000L))
        val moved = ProjectEditor.slideClip(stateOf(clip, next, media = media), "c", 500_000L)
        val updated = moved.activeComposition().clips.getValue("n")
        assertEquals(1_000_000L, updated.sourceInUs)
        assertEquals(3_500_000L, updated.sourceOutUs)
        assertEquals(2_500_000L, updated.timelineInUs)
    }

    @Test
    fun `slide clip with a reversed previous adjusts source in and keeps source out`() {
        val previous =
            ClipNode(
                "p",
                "V1",
                0L,
                1_000_000L,
                sourceInUs = 2_000_000L,
                sourceOutUs = 4_000_000L,
                reversed = true,
            )
        val clip = ClipNode("c", "V1", 1_000_000L, 2_000_000L)
        val moved = ProjectEditor.slideClip(stateOf(previous, clip), "c", 500_000L)
        val updated = moved.activeComposition().clips.getValue("p")
        assertEquals(1_500_000L, updated.sourceInUs)
        assertEquals(4_000_000L, updated.sourceOutUs)
        assertEquals(1_500_000L, updated.timelineOutUs)
    }

    @Test
    fun `slide clip with speed-ramped reversed neighbors preserves media bounds`() {
        val media = listOf(asset("a1", 5_000_000L))
        val previous =
            ClipNode(
                "p",
                "V1",
                0L,
                1_000_000L,
                sourceInUs = 1_000_000L,
                sourceOutUs = 3_000_000L,
                reversed = true,
                assetId = "a1",
                timeRemap = TimeRemapSpec.ConstantRate(2f),
            )
        val clip = ClipNode("c", "V1", 1_000_000L, 2_000_000L)
        val next =
            ClipNode(
                "n",
                "V1",
                2_000_000L,
                4_000_000L,
                sourceInUs = 1_000_000L,
                sourceOutUs = 4_000_000L,
                reversed = true,
                assetId = "a1",
                timeRemap = TimeRemapSpec.ConstantRate(2f),
            )
        val moved = ProjectEditor.slideClip(stateOf(previous, clip, next, media = media), "c", Long.MAX_VALUE)
        val clips = moved.activeComposition().clips
        val p = clips.getValue("p")
        val n = clips.getValue("n")
        assertTrue(p.sourceInUs >= 0L && p.sourceInUs < p.sourceOutUs && p.sourceOutUs <= 5_000_000L)
        assertTrue(n.sourceInUs >= 0L && n.sourceInUs < n.sourceOutUs && n.sourceOutUs <= 5_000_000L)
        assertEquals(3_000_000L, p.sourceOutUs)
        assertEquals(1_000_000L, n.sourceInUs)
    }

    @Test
    fun `slide clip with unbounded reversed neighbors keeps source invariants`() {
        val previous =
            ClipNode(
                "p",
                "V1",
                0L,
                200_000L,
                sourceInUs = 1_000L,
                sourceOutUs = Long.MAX_VALUE,
                reversed = true,
            )
        val clip = ClipNode("c", "V1", 200_000L, 200_100L)
        val moved = ProjectEditor.slideClip(stateOf(previous, clip), "c", Long.MAX_VALUE)
        val p = moved.activeComposition().clips.getValue("p")
        assertEquals(0L, p.sourceInUs)
        assertEquals(Long.MAX_VALUE, p.sourceOutUs)
        assertTrue(p.sourceInUs < p.sourceOutUs)

        val target = ClipNode("c", "V1", 200_000L, 200_100L)
        val next =
            ClipNode(
                "n",
                "V1",
                200_100L,
                1_200_100L,
                sourceInUs = 5L,
                sourceOutUs = Long.MAX_VALUE - 5L,
                reversed = true,
            )
        val movedLeft = ProjectEditor.slideClip(stateOf(target, next), "c", -100L)
        val n = movedLeft.activeComposition().clips.getValue("n")
        assertEquals(Long.MAX_VALUE, n.sourceOutUs)
        assertEquals(5L, n.sourceInUs)
        assertTrue(n.sourceInUs < n.sourceOutUs)
    }

    @Test
    fun `add clip respects locks and non overlapping skips locked tracks`() {
        val locked =
            stateOf(
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO, isLocked = true),
                        TrackNode("V2", TrackType.VIDEO),
                    ),
            )
        assertSame(locked, ProjectEditor.addClip(locked, "V1", 0L, 1_000_000L))
        val inserted = ProjectEditor.addClip(locked, "V2", 0L, 1_000_000L)
        assertEquals(
            "V2",
            inserted
                .activeComposition()
                .clips.values
                .single()
                .trackId,
        )

        val onlyLocked = stateOf(tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)))
        val spilled = ProjectEditor.addClipNonOverlapping(onlyLocked, "V1", 0L, 1_000_000L)
        val spilledComp = spilled.activeComposition()
        assertEquals(
            "V2",
            spilledComp.clips.values
                .single()
                .trackId,
        )
        assertEquals(2, spilledComp.tracks.size)

        val oneFree =
            stateOf(
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO, isLocked = true),
                        TrackNode("V2", TrackType.VIDEO),
                    ),
            )
        val placed = ProjectEditor.addClipNonOverlapping(oneFree, "V1", 0L, 1_000_000L)
        assertEquals(
            "V2",
            placed
                .activeComposition()
                .clips.values
                .single()
                .trackId,
        )
    }
}
