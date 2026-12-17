package com.kinetix3d.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * TASK-035 §2.4: pure-JVM coverage for the MediaMetadataRetriever guard policy.
 * The retriever must be released on every path, and a failing release must
 * never mask the block's own result or exception.
 */
class Task035MediaSourceGuardPolicyTest {
    @Test
    fun `guarded resource releases on normal completion and returns the block result`() {
        var released = false

        val result =
            MediaSourceGuardPolicy.withGuardedResource(
                acquire = { StringBuilder("resource") },
                release = { released = true },
            ) { resource ->
                resource.append("-used").toString()
            }

        assertEquals("resource-used", result)
        assertTrue(released)
    }

    @Test
    fun `guarded resource releases when the block throws and keeps the block exception`() {
        var released = false

        val failure =
            assertFailsWith<IllegalArgumentException> {
                MediaSourceGuardPolicy.withGuardedResource(
                    acquire = { Any() },
                    release = {
                        released = true
                        throw IllegalStateException("release failed")
                    },
                ) {
                    throw IllegalArgumentException("block failed")
                }
            }

        assertTrue(released)
        assertEquals("block failed", failure.message)
    }

    @Test
    fun `frame timestamp is half the duration in microseconds and zero otherwise`() {
        assertEquals(500_000L, MediaSourceGuardPolicy.computeFrameTimestampUs(1_000L))
        assertEquals(1_500_000L, MediaSourceGuardPolicy.computeFrameTimestampUs(3_000L))
        assertEquals(0L, MediaSourceGuardPolicy.computeFrameTimestampUs(null))
        assertEquals(0L, MediaSourceGuardPolicy.computeFrameTimestampUs(0L))
        assertEquals(0L, MediaSourceGuardPolicy.computeFrameTimestampUs(-5L))
    }
}
