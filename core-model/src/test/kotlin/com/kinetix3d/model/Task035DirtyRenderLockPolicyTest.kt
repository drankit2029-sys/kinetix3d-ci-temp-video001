package com.kinetix3d.model

import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * TASK-035 §2.4: pure-JVM coverage for the dual-close policy and the lock
 * round trip. A channel close failure must never skip the access close.
 */
class Task035DirtyRenderLockPolicyTest {
    private class RecordingCloseable(
        private val failure: Throwable? = null,
    ) : Closeable {
        var closeCount = 0
            private set

        override fun close() {
            closeCount++
            failure?.let { throw it }
        }
    }

    @Test
    fun `channel close failure still closes access and returns the channel error`() {
        val channelFailure = IOException("channel close failed")
        val channel = RecordingCloseable(channelFailure)
        val access = RecordingCloseable()

        val returned = DirtyRenderLockPolicy.closeSeparately(channel, access)

        assertSame(channelFailure, returned)
        assertEquals(1, channel.closeCount)
        assertEquals(1, access.closeCount)
    }

    @Test
    fun `closeSeparately prefers the channel error and reports an access only error`() {
        val accessFailure = IOException("access close failed")

        assertNull(DirtyRenderLockPolicy.closeSeparately(RecordingCloseable(), RecordingCloseable()))
        assertSame(
            accessFailure,
            DirtyRenderLockPolicy.closeSeparately(RecordingCloseable(), RecordingCloseable(accessFailure)),
        )
    }

    @Test
    fun `round trip leaves no stale lock descriptor`() {
        val dir = Files.createTempDirectory("k3d-dirty-lock-035").toFile()
        try {
            DirtyRenderLock(dir).use { lock ->
                lock.beginFrame(generation = 7L, nodeIdHash = 99L)
                assertEquals(DirtyRenderLock.State.ACTIVE_RECORD, lock.inspect().state)
                lock.clearAfterSwap()
                assertEquals(DirtyRenderLock.State.CLEAN, lock.inspect().state)
            }
            DirtyRenderLock(dir).use { reopened ->
                assertEquals(DirtyRenderLock.State.CLEAN, reopened.inspect().state)
            }
            val closedTwice = DirtyRenderLock(dir)
            closedTwice.close()
            closedTwice.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
