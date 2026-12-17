package com.kinetix3d.media

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-031 WS-1: pure-JVM seek-barrier protocol, stale-position gating and
 * waveform cache key/atomic write hardening. No AudioTrack, no native library.
 */
class Task031AudioSeekAndWaveformTest {
    // 2.4.1
    @Test
    fun `seek barrier marks pending immediately and clears only after apply`() {
        val barrier = TimelineSeekBarrier()
        assertFalse(barrier.isSeekPending())
        barrier.requestSeek(0L)
        assertTrue(barrier.isSeekPending(), "requestSeek(0) must mark pending, not be a no-op")
        val (gen, target) = barrier.consumePendingSeek() ?: error("expected a pending seek")
        assertEquals(0L, target)
        assertEquals(barrier.currentGeneration(), gen)
        assertTrue(barrier.isSeekPending(), "consuming without committing must stay pending")
        barrier.commitAppliedSeek(gen)
        assertFalse(barrier.isSeekPending())
        assertNull(barrier.consumePendingSeek(), "a committed seek must never be re-applied")
    }

    // 2.4.2
    @Test
    fun `seek barrier keeps a second in-flight request pending after the first commit`() {
        val barrier = TimelineSeekBarrier()
        barrier.requestSeek(-50L)
        val first = barrier.consumePendingSeek() ?: error("first seek missing")
        assertEquals(0L, first.second, "negative targets clamp to zero")
        barrier.requestSeek(222L) // arrives while the first seek is still in flight
        assertTrue(barrier.isSeekPending())
        barrier.commitAppliedSeek(first.first)
        assertTrue(barrier.isSeekPending(), "committing the old generation must not clear the new seek")
        val second = barrier.consumePendingSeek() ?: error("second seek missing")
        assertEquals(222L, second.second)
        barrier.commitAppliedSeek(second.first)
        assertFalse(barrier.isSeekPending())
    }

    // 2.4.2: write order (target before generation) under concurrent requests.
    @Test
    fun `seek barrier never pairs an observed generation with an older target`() {
        val barrier = TimelineSeekBarrier()
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val lastConsumed = AtomicLong(0L)
        val consumer =
            Thread {
                try {
                    while (!done.get()) {
                        val (gen, target) = barrier.consumePendingSeek() ?: continue
                        // requestSeek stores the target before bumping the
                        // generation, so a target older than the observed
                        // generation is impossible.
                        check(target >= gen * 100L) { "gen=$gen paired with older target=$target" }
                        barrier.commitAppliedSeek(gen)
                        lastConsumed.set(target)
                    }
                } catch (throwable: Throwable) {
                    failure.set(throwable)
                }
            }
        consumer.start()
        for (i in 1L..1_000L) barrier.requestSeek(i * 100L)
        done.set(true)
        consumer.join(5_000L)
        assertFalse(consumer.isAlive)
        failure.get()?.let { throw it }
        // Drain anything the consumer did not reach: the final target wins.
        var pending = barrier.consumePendingSeek()
        while (pending != null) {
            barrier.commitAppliedSeek(pending.first)
            lastConsumed.set(pending.second)
            pending = barrier.consumePendingSeek()
        }
        assertFalse(barrier.isSeekPending())
        assertEquals(100_000L, lastConsumed.get())
    }

    // 2.4.3
    @Test
    fun `timeline position is null when inactive or seek pending never stale eof`() {
        val playback = TimelineAudioPlayback(TimelineAudioMixPlan(emptyList(), MasterDspConfig()))
        try {
            // Simulate the EOF-stale transport clock parked at the duration.
            val position = TimelineAudioPlayback::class.java.getDeclaredField("currentPosUs")
            position.isAccessible = true
            position.setLong(playback, 1_000_000L)
            assertNull(playback.positionUsOrNull(), "inactive playback must not report a position")
            playback.seekToUs(0L)
            assertNull(playback.positionUsOrNull(), "a pending seek must not report the stale position")
            playback.start(0L)
            assertNull(playback.positionUsOrNull(), "just-resumed playback must not report stale EOF")
        } finally {
            playback.stop()
        }
    }

    // 2.4.4
    @Test
    fun `waveform cache key prefers fingerprint else stable sha256 hex`() {
        val path = "/media/kinetix/clip one.mp4"
        assertEquals("fp-123", WaveformGenerator.waveformCacheKey(path, "fp-123"))
        assertEquals(
            "sha-256",
            WaveformGenerator.waveformCacheKey(path, "sha-256"),
            "any non-blank fingerprint is used verbatim",
        )
        val key = WaveformGenerator.waveformCacheKey(path, null)
        assertTrue(key.matches(Regex("[0-9a-f]{64}")), "expected 64 lowercase hex chars, was $key")
        assertEquals(key, WaveformGenerator.waveformCacheKey(path, "   "), "blank fingerprints fall back")
        assertNotEquals(path.hashCode().toString(), key, "32-bit hashCode collisions are the bug")
        assertNotEquals(key, WaveformGenerator.waveformCacheKey("$path-other", null))
        // Known SHA-256 vector: "abc".
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            WaveformGenerator.waveformCacheKey("abc", null),
        )
    }

    // 2.4.5
    @Test
    fun `move file atomically creates parents replaces target and cleans tmp`() {
        val root = Files.createTempDirectory("wf-atomic").toFile()
        try {
            // Missing parents are created.
            val fresh = File(root, "deep/nested/key.wf")
            val firstTmp = File(root, "wf-key.first.wf.tmp")
            firstTmp.writeBytes(byteArrayOf(1, 2, 3))
            WaveformGenerator.moveFileAtomically(firstTmp, fresh)
            assertFalse(firstTmp.exists())
            assertContentEquals(byteArrayOf(1, 2, 3), fresh.readBytes())

            // An existing target is atomically replaced.
            val secondTmp = File(root, "wf-key.second.wf.tmp")
            secondTmp.writeBytes(byteArrayOf(9, 8))
            WaveformGenerator.moveFileAtomically(secondTmp, fresh)
            assertFalse(secondTmp.exists())
            assertContentEquals(byteArrayOf(9, 8), fresh.readBytes())

            // Failure path: a non-empty directory target cannot be replaced.
            val blocked = File(root, "blocked.wf").apply { mkdirs() }
            File(blocked, "child").writeText("x")
            val failingTmp = File(root, "wf-blocked.wf.tmp")
            failingTmp.writeBytes(byteArrayOf(4))
            assertFailsWith<Exception> { WaveformGenerator.moveFileAtomically(failingTmp, blocked) }
            assertFalse(failingTmp.exists(), "tmp must be deleted on failure")
            assertTrue(File(blocked, "child").isFile, "target must be untouched on failure")
        } finally {
            root.deleteRecursively()
        }
    }
}
