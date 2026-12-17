package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertEquals

/** TASK-043 WS-1: null-input cap for the MediaCodec source slot policy. */
class Task043MediaCodecSlotCapTest {
    @Test
    fun `null buffer cap aborts to eos at 64 consecutive misses`() {
        assertEquals(64, MediaCodecInputSlotPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0, 0),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(false, -1, 63),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS_ABORT,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0, 64),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS_ABORT,
            MediaCodecInputSlotPolicy.decideSlotAction(false, 0, 100),
        )
    }

    @Test
    fun `two arg callers keep the null reclaim contract`() {
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = 0),
        )
    }

    @Test
    fun `a real buffer always wins over the null counter`() {
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE,
            MediaCodecInputSlotPolicy.decideSlotAction(true, 1_024, 64),
        )
    }

    @Test
    fun `sanitizePtsUs floors negative timestamps`() {
        assertEquals(0L, MediaCodecInputSlotPolicy.sanitizePtsUs(-1L))
        assertEquals(0L, MediaCodecInputSlotPolicy.sanitizePtsUs(Long.MIN_VALUE))
        assertEquals(123L, MediaCodecInputSlotPolicy.sanitizePtsUs(123L))
    }
}
