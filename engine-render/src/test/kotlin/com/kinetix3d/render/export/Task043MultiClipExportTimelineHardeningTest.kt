package com.kinetix3d.render.export

import com.kinetix3d.model.CutTransition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** TASK-043 WS-1 (B002-01): overflow-safe multi-clip export timeline math. */
class Task043MultiClipExportTimelineHardeningTest {
    private fun clip(
        id: String,
        inUs: Long,
        outUs: Long,
        sourceIn: Long = 0L,
        sourceOut: Long = 0L,
    ) = ExportClipSource(
        clipId = id,
        sourcePath = "/sdcard/DCIM/original_$id.mp4",
        timelineInUs = inUs,
        timelineOutUs = outUs,
        sourceInUs = sourceIn,
        sourceOutUs = sourceOut,
    )

    @Test
    fun `window range near Long MAX saturates instead of wrapping negative`() {
        val clips = listOf(clip("a", Long.MAX_VALUE - 100L, Long.MAX_VALUE))
        val plan = MultiClipExportTimeline.plan(clips, startUs = Long.MAX_VALUE - 50L, rangeUs = Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE - 50L, plan.startUs)
        assertEquals(Long.MAX_VALUE, plan.rangeUs)
        val segment = plan.videoSegments.single()
        assertEquals(0L, segment.outputStartUs)
        assertEquals(50L, segment.outputEndUs)
        assertTrue(segment.timelineEndUs >= segment.timelineStartUs)
    }

    @Test
    fun `huge transition duration near Long MAX never wraps the overlap negative`() {
        val clips =
            listOf(
                clip("a", Long.MAX_VALUE - 2_000L, Long.MAX_VALUE - 1_000L),
                clip("b", Long.MAX_VALUE - 1_000L, Long.MAX_VALUE),
            )
        val transition = CutTransition("t1", "a", "b", durationUs = Long.MAX_VALUE, alignment = 0.5f)
        val plan =
            MultiClipExportTimeline.plan(
                clips,
                listOf(transition),
                startUs = Long.MAX_VALUE - 2_000L,
                rangeUs = Long.MAX_VALUE,
            )
        val overlap = plan.transitions.single()
        assertTrue(overlap.timelineStartUs >= 0L)
        assertEquals(Long.MAX_VALUE, overlap.timelineEndUs)
        assertEquals(Long.MAX_VALUE, overlap.durationUs)
    }

    @Test
    fun `zero alignment places the whole overlap after the cut`() {
        val clips = listOf(clip("a", 0L, 1_000L), clip("b", 1_000L, 2_000L))
        val transition = CutTransition("t1", "a", "b", durationUs = 400L, alignment = 0f)
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 0L, rangeUs = 2_000L)
        val overlap = plan.transitions.single()
        assertEquals(0f, overlap.alignment)
        assertEquals(400L, overlap.durationUs)
        assertEquals(1_000L, overlap.timelineStartUs)
        assertEquals(1_400L, overlap.timelineEndUs)
    }

    @Test
    fun `cut transition model still rejects non finite alignment and non positive duration`() {
        // plan() sanitizes defensively for deserialized/legacy snapshots; the
        // public constructor keeps its strict contract.
        assertFailsWith<IllegalArgumentException> {
            CutTransition("t1", "a", "b", durationUs = 100L, alignment = Float.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            CutTransition("t1", "a", "b", durationUs = 100L, alignment = Float.POSITIVE_INFINITY)
        }
        assertFailsWith<IllegalArgumentException> {
            CutTransition("t1", "a", "b", durationUs = -1L)
        }
    }

    @Test
    fun `export clip source lengths saturate for extreme bounds`() {
        val wide = clip("w", Long.MIN_VALUE, Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, wide.lengthUs)
        val nearMax = clip("n", 0L, 10L, sourceIn = Long.MAX_VALUE - 5L)
        assertEquals(10L, nearMax.sourceLengthUs)
        assertEquals(Long.MAX_VALUE, nearMax.effectiveSourceOutUs)
    }
}
