package com.kinetix3d.platform.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Task039OtgCancellationTest {
    private class CloseTrackingStream : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    @Test
    fun `writeAtomically rethrows CancellationException instead of returning false`() =
        runBlocking {
            val stream = CloseTrackingStream()
            val thrown =
                try {
                    OtgPublishPolicy.writeAtomically(openStream = { stream }) {
                        throw CancellationException("export cancelled")
                    }
                    null
                } catch (ce: CancellationException) {
                    ce
                }
            assertTrue(thrown is CancellationException, "CancellationException must propagate, got $thrown")
            assertTrue(stream.closed, "stream must still be closed on cancellation")
        }

    @Test
    fun `writeAtomically returns false on IOException and null stream`() =
        runBlocking {
            assertFalse(
                OtgPublishPolicy.writeAtomically(openStream = { ByteArrayOutputStream() }) {
                    throw IOException("disk full")
                },
            )
            assertFalse(OtgPublishPolicy.writeAtomically(openStream = { null }) { })
        }

    @Test
    fun `writeAtomically returns true and closes the stream on success`() =
        runBlocking {
            val stream = CloseTrackingStream()
            val ok =
                OtgPublishPolicy.writeAtomically(openStream = { stream }) { out ->
                    out.write("kinetix".toByteArray())
                }
            assertTrue(ok)
            assertTrue(stream.closed, "stream must be closed after a successful publish")
            assertEquals("kinetix", stream.toString())
        }
}
