package com.kinetix3d.media

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * TASK-033 §2.5: pure-JVM coverage for the codec input-buffer policy, the media
 * URI routing/naming policy and the probe's pre-android rejection gates.
 */
class Task033MediaUriAndCodecPolicyTest {
    @Test
    fun `input buffer policy reclaims empty buffers and never fakes eos`() {
        assertEquals(
            StreamingMixerInputPolicy.InputBufferAction.RECLAIM_EMPTY,
            StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = 0),
        )
        // No buffer means no EOS, whatever the sample size would have been.
        assertEquals(
            StreamingMixerInputPolicy.InputBufferAction.RECLAIM_EMPTY,
            StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            StreamingMixerInputPolicy.InputBufferAction.QUEUE_EOS,
            StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            StreamingMixerInputPolicy.InputBufferAction.QUEUE_SAMPLE,
            StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 0),
        )
        assertEquals(
            StreamingMixerInputPolicy.InputBufferAction.QUEUE_SAMPLE,
            StreamingMixerInputPolicy.decideInputBufferAction(hasBuffer = true, sampleSize = 4096),
        )
    }

    @Test
    fun `classify source routes android uri schemes case-insensitively`() {
        val androidUris =
            listOf(
                "content://media/external/audio/1",
                "CONTENT://media/external/audio/1",
                "Content://media/external/audio/1",
                "file:///sdcard/Movies/clip.mp4",
                "File:///sdcard/Movies/clip.mp4",
                "FILE:///sdcard/Movies/clip.mp4",
                "android.resource://com.kinetix3d.studio/raw/demo",
                "ANDROID.RESOURCE://com.kinetix3d.studio/raw/demo",
            )
        androidUris.forEach { raw ->
            assertEquals(
                AudioSourceRoutingPolicy.SourceRoute.ANDROID_URI,
                AudioSourceRoutingPolicy.classifySource(raw),
                "expected ANDROID_URI for $raw",
            )
        }
        // Leading/trailing whitespace never changes the route.
        assertEquals(
            AudioSourceRoutingPolicy.SourceRoute.ANDROID_URI,
            AudioSourceRoutingPolicy.classifySource("  content://media/external/audio/1  "),
        )
    }

    @Test
    fun `classify source rejects network and script schemes and accepts local paths`() {
        val unsupported =
            listOf(
                "http://example.com/clip.mp4",
                "https://example.com/clip.mp4",
                "rtsp://example.com/live",
                "ftp://example.com/clip.mp4",
                "javascript:alert(1)",
                "data:audio/wav;base64,AAAA",
            )
        unsupported.forEach { raw ->
            assertEquals(
                AudioSourceRoutingPolicy.SourceRoute.UNSUPPORTED_SCHEME,
                AudioSourceRoutingPolicy.classifySource(raw),
                "expected UNSUPPORTED_SCHEME for $raw",
            )
        }
        val localPaths =
            listOf(
                "/sdcard/Movies/clip.mp4",
                "clip.mp4",
                "relative/dir/clip.wav",
                "",
            )
        localPaths.forEach { raw ->
            assertEquals(
                AudioSourceRoutingPolicy.SourceRoute.LOCAL_FILE,
                AudioSourceRoutingPolicy.classifySource(raw),
                "expected LOCAL_FILE for $raw",
            )
        }
    }

    @Test
    fun `next output file name is unique under concurrency for the same clock`() {
        val nowMs = 1_700_000_000_000L
        val threads = 8
        val perThread = 16
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val names = Collections.synchronizedSet(mutableSetOf<String>())
        try {
            repeat(threads) {
                pool.execute {
                    start.await()
                    repeat(perThread) {
                        names.add(AudioSourceRoutingPolicy.nextOutputFileName("clip-1", nowMs))
                    }
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "naming workers did not finish")
        }
        assertEquals(threads * perThread, names.size, "filenames must be strictly unique")
        names.forEach { name ->
            assertTrue(name.endsWith(".wav"), "not a wav: $name")
            assertTrue(name.startsWith("clip-1-$nowMs-"), "missing clip/time prefix: $name")
            assertTrue(Regex("^[A-Za-z0-9_-]+-\\d+-\\d+-[0-9a-f]{8}\\.wav$").matches(name), "bad shape: $name")
        }
    }

    @Test
    fun `next output file name sanitizes unsafe clip ids`() {
        val name = AudioSourceRoutingPolicy.nextOutputFileName("my clip/../with:bad*chars?and|more", 42L)
        // 34 safe chars are truncated to the 32-char cap: "my_clip____with_bad_chars_and_mo".
        assertTrue(name.startsWith("my_clip____with_bad_chars_and_mo-42-"), name)
        assertTrue(Regex("^[A-Za-z0-9_-]+-42-\\d+-[0-9a-f]{8}\\.wav$").matches(name), name)
        // Long ids are truncated to 32 safe chars and blank ids fall back to "clip".
        val long = AudioSourceRoutingPolicy.nextOutputFileName("x".repeat(100), 7L)
        assertTrue(long.startsWith("${"x".repeat(32)}-7-"), long)
        val blank = AudioSourceRoutingPolicy.nextOutputFileName("///", 9L)
        assertTrue(blank.startsWith("___-9-"), blank)
        val empty = AudioSourceRoutingPolicy.nextOutputFileName("", 9L)
        assertTrue(empty.startsWith("clip-9-"), empty)
    }

    @Test
    fun `probe rejects unsupported scheme before touching android media apis`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                MediaImportProbe.probe("https://example.com/clip.mp4")
            }
        assertTrue(
            error.message.orEmpty().contains("Unsupported media URI scheme"),
            "unexpected message: ${error.message}",
        )
    }

    @Test
    fun `probe requires context for content uri before touching android media apis`() {
        val error =
            assertFailsWith<IllegalArgumentException> {
                MediaImportProbe.probe("content://media/external/video/123", context = null)
            }
        assertTrue(
            error.message.orEmpty().contains("Context required"),
            "unexpected message: ${error.message}",
        )
    }
}
