package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-034 §2.1: pure-JVM coverage for the codec input-slot policy. A null
 * input buffer must reclaim the dequeued slot, never queue a premature EOS.
 */
class Task034MediaCodecSlotPolicyTest {
    @Test
    fun `missing input buffer reclaims the slot and never fakes eos`() {
        // A null buffer means "nothing to read", not end-of-stream: even with a
        // would-be -1 sample size the action must stay RECLAIM_EMPTY.
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = false, sampleSize = 0),
        )
    }

    @Test
    fun `negative sample size on a real buffer queues eos`() {
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = -1),
        )
    }

    @Test
    fun `non negative sample size on a real buffer queues the sample`() {
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = 0),
        )
        assertEquals(
            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE,
            MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = 4096),
        )
    }
}
