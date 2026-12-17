package com.kinetix3d.render

import com.kinetix3d.media.AudioPlaybackInputAction
import com.kinetix3d.media.AudioPlaybackInputPolicy
import com.kinetix3d.media.PtsIndex
import com.kinetix3d.media.PtsIndexCodec
import com.kinetix3d.media.WavStemPublishPolicy
import com.kinetix3d.media.WavStemWriter
import com.kinetix3d.media.WaveformInputAction
import com.kinetix3d.media.WaveformInputPolicy
import com.kinetix3d.platform.project.ProjectStoreAtomicPolicy
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-037 WS-1 pure-JVM guards: null-input policies + atomic publication. */
class Task037CodecEofAndAtomicIoTest {
    @Test
    fun `synchronous video input policy retries transient null buffers then aborts to eos`() {
        assertEquals(64, SynchronousVideoInputPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            SynchronousVideoInputAction.RETRY_EMPTY_BUFFER,
            SynchronousVideoInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            SynchronousVideoInputAction.RETRY_EMPTY_BUFFER,
            SynchronousVideoInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 63,
            ),
        )
        assertEquals(
            SynchronousVideoInputAction.QUEUE_EOS_ABORT,
            SynchronousVideoInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 64,
            ),
        )
        assertEquals(
            SynchronousVideoInputAction.END_OF_STREAM,
            SynchronousVideoInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            SynchronousVideoInputAction.QUEUE_SAMPLE,
            SynchronousVideoInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 0),
        )
        assertEquals(
            SynchronousVideoInputAction.QUEUE_SAMPLE,
            SynchronousVideoInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 4096),
        )
    }

    @Test
    fun `audio playback input policy retries transient null buffers then aborts to eos`() {
        assertEquals(64, AudioPlaybackInputPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            AudioPlaybackInputAction.RETRY_EMPTY_BUFFER,
            AudioPlaybackInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            AudioPlaybackInputAction.RETRY_EMPTY_BUFFER,
            AudioPlaybackInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 63,
            ),
        )
        assertEquals(
            AudioPlaybackInputAction.QUEUE_EOS_ABORT,
            AudioPlaybackInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 64,
            ),
        )
        assertEquals(
            AudioPlaybackInputAction.END_OF_STREAM,
            AudioPlaybackInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            AudioPlaybackInputAction.QUEUE_SAMPLE,
            AudioPlaybackInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 1024),
        )
    }

    @Test
    fun `waveform input policy retries transient null buffers then aborts to eos`() {
        assertEquals(64, WaveformInputPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            WaveformInputAction.RETRY_EMPTY_BUFFER,
            WaveformInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            WaveformInputAction.RETRY_EMPTY_BUFFER,
            WaveformInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 63,
            ),
        )
        assertEquals(
            WaveformInputAction.QUEUE_EOS_ABORT,
            WaveformInputPolicy.decideInputBufferAction(
                hasBuffer = false,
                sampleSize = -1,
                consecutiveNullBuffers = 64,
            ),
        )
        assertEquals(
            WaveformInputAction.END_OF_STREAM,
            WaveformInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            WaveformInputAction.QUEUE_SAMPLE,
            WaveformInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 2048),
        )
    }

    @Test
    fun `wav stem publish replaces dest atomically and preserves dest when the move fails`() {
        val dir = Files.createTempDirectory("wav-publish").toFile()
        val dest = File(dir, "stem.wav").apply { writeText("old") }
        val source = File(dir, "source.tmp").apply { writeText("new") }

        WavStemPublishPolicy.publishAtomically(source, dest)

        assertEquals("new", dest.readText())
        assertFalse(source.exists(), "source consumed by publish")

        val blockedDest = File(dir, "blocked.wav")
        assertTrue(blockedDest.mkdirs())
        File(blockedDest, "child").writeText("keep")
        val doomedSource = File(dir, "doomed.tmp").apply { writeText("payload") }

        assertFailsWith<IOException> { WavStemPublishPolicy.publishAtomically(doomedSource, blockedDest) }

        assertTrue(blockedDest.isDirectory, "dest preserved, never pre-deleted")
        assertEquals("keep", File(blockedDest, "child").readText())
        assertFalse(doomedSource.exists(), "source cleaned up in finally")
    }

    @Test
    fun `pts index write is atomic leaves no temp files and survives concurrent writes`() {
        val dir = Files.createTempDirectory("pts-atomic").toFile()
        val file = File(dir, "index.ptsidx")
        val first = PtsIndex(durationUs = 1_000_000L, sampleCount = 10, syncPtsUs = longArrayOf(0L, 500_000L))
        PtsIndexCodec.writeAtomic(file, first)
        assertEquals(first, PtsIndexCodec.readOrNull(file))
        assertTrue(tempFiles(dir).isEmpty(), "no .tmp after write")

        val second = PtsIndex(durationUs = 2_000_000L, sampleCount = 20, syncPtsUs = longArrayOf(0L, 1_000_000L))
        val start = CountDownLatch(1)
        val writers =
            listOf(first, second).map { index ->
                thread {
                    start.await()
                    PtsIndexCodec.writeAtomic(file, index)
                }
            }
        start.countDown()
        writers.forEach { it.join() }

        val decoded = PtsIndexCodec.readOrNull(file)
        assertNotNull(decoded)
        assertTrue(decoded == first || decoded == second, "one complete index, never a torn write")
        assertTrue(tempFiles(dir).isEmpty(), "no .tmp after concurrent writes")

        val blocked = File(dir, "blocked.ptsidx")
        assertTrue(blocked.mkdirs())
        File(blocked, "child").writeText("keep")
        assertFailsWith<IOException> { PtsIndexCodec.writeAtomic(blocked, first) }
        assertTrue(blocked.isDirectory, "dest preserved on failed move")
        assertTrue(tempFiles(dir).isEmpty(), "temp cleaned in finally on failed move")
    }

    @Test
    fun `project replace with backup replaces target and restores it when publish fails`() {
        val dir = Files.createTempDirectory("project-publish").toFile()
        val target = File(dir, "p.kproj").apply { writeText("old") }
        val source = File(dir, "p.kproj.tmp").apply { writeText("new") }

        ProjectStoreAtomicPolicy.replaceWithBackup(source, target)

        assertEquals("new", target.readText())
        assertFalse(File(target.path + ".bak").exists(), ".bak deleted on success")

        val blockedTarget = File(dir, "blocked.kproj").apply { writeText("precious") }
        val missingSource = File(dir, "missing.tmp")
        val failure =
            assertFailsWith<IllegalStateException> {
                ProjectStoreAtomicPolicy.replaceWithBackup(missingSource, blockedTarget)
            }
        assertEquals("Failed to publish blocked.kproj", failure.message)
        assertEquals("precious", blockedTarget.readText(), "target restored from .bak")
        assertFalse(File(blockedTarget.path + ".bak").exists(), ".bak consumed by restore")

        // A target that never existed must not resurrect a stale .bak.
        val freshTarget = File(dir, "fresh.kproj")
        assertFailsWith<IllegalStateException> {
            ProjectStoreAtomicPolicy.replaceWithBackup(missingSource, freshTarget)
        }
        assertFalse(freshTarget.exists(), "no stale .bak resurrection")
    }

    @Test
    fun `project rename corrupt aside preserves an existing corrupt backup`() {
        val dir = Files.createTempDirectory("project-corrupt").toFile()
        val backup = File(dir, "p.kproj.corrupt").apply { writeText("older-corrupt") }
        val source = File(dir, "p.kproj").apply { writeText("newer-corrupt") }

        ProjectStoreAtomicPolicy.renameCorruptAside(source, backup)

        assertEquals("newer-corrupt", backup.readText())
        assertFalse(source.exists(), "corrupt source moved, never copied")
        val preserved = dir.listFiles()?.filter { it.name.startsWith(backup.name + ".") }.orEmpty()
        assertEquals(1, preserved.size, "previous corrupt backup preserved with a suffix")
        assertEquals("older-corrupt", preserved.single().readText())
    }

    @Test
    fun `wav stem writer publishes a valid riff header and pcm payload without temp leftovers`() {
        val dir = Files.createTempDirectory("wav-writer").toFile()
        val target = File(dir, "stem.wav")

        WavStemWriter(target, sampleRate = 48_000, channels = 2, bitsPerSample = 16).use { writer ->
            writer.writeSamples(floatArrayOf(0f, 0.5f, -0.5f, 1f))
            writer.finish()
        }

        val bytes = target.readBytes()
        assertEquals(44 + 8, bytes.size, "44-byte header + 4 samples * 2 bytes")
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(36 + 8, readIntLE(bytes, 4))
        assertEquals(8, readIntLE(bytes, 40))
        assertTrue(tempFiles(dir).isEmpty(), "no leftover temp file")
    }

    private fun tempFiles(dir: File): List<File> = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()

    private fun readIntLE(
        bytes: ByteArray,
        offset: Int,
    ): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
