package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-036 §2.1: pure-JVM coverage for the bounded null input-buffer guard.
 * A transient null input buffer must be retried, never treated as EOF.
 */
class Task036OfflineAudioMixerInputPolicyTest {
    @Test
    fun `null buffer below the cap retries even when sample size looks valid`() {
        assertEquals(
            OfflineMixerInputAction.RETRY_EMPTY_BUFFER,
            OfflineMixerInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 1,
            ),
        )
        assertEquals(
            OfflineMixerInputAction.RETRY_EMPTY_BUFFER,
            OfflineMixerInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = 1024,
                consecutiveNullBuffers = OfflineMixerInputPolicy.MAX_NULL_INPUT_BUFFERS - 1,
            ),
        )
    }

    @Test
    fun `null buffer at or above the cap aborts with eos`() {
        assertEquals(
            OfflineMixerInputAction.QUEUE_EOS_ABORT,
            OfflineMixerInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = OfflineMixerInputPolicy.MAX_NULL_INPUT_BUFFERS,
            ),
        )
        assertEquals(
            OfflineMixerInputAction.QUEUE_EOS_ABORT,
            OfflineMixerInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = OfflineMixerInputPolicy.MAX_NULL_INPUT_BUFFERS + 5,
            ),
        )
    }

    @Test
    fun `real buffer maps negative size to eos and non negative to sample`() {
        assertEquals(
            OfflineMixerInputAction.END_OF_STREAM,
            OfflineMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            OfflineMixerInputAction.QUEUE_SAMPLE,
            OfflineMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 1024),
        )
        assertEquals(
            OfflineMixerInputAction.QUEUE_SAMPLE,
            OfflineMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 0),
        )
    }

    @Test
    fun `default consecutive null count is treated as below the cap`() {
        assertEquals(
            OfflineMixerInputAction.RETRY_EMPTY_BUFFER,
            OfflineMixerInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(64, OfflineMixerInputPolicy.MAX_NULL_INPUT_BUFFERS)
    }
}
