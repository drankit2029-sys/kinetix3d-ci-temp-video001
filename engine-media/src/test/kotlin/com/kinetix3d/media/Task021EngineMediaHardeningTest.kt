package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * TASK-021 WS-C: pure-JVM hardening tests for the audio clock, timeline
 * lifecycle, offline DSP fallback, lossless ring writes and surround downmix.
 * Zero Robolectric, zero native library.
 */
class Task021EngineMediaHardeningTest {
    // ----------------------------------------------------------------------
    // EM-02: exact frame clock (no cumulative truncation drift)
    // ----------------------------------------------------------------------
    @Test
    fun `exact frame clock has zero drift over sixty minutes`() {
        val clock = ExactAudioFrameClock(48_000)
        clock.reset(0L)
        val blocks = 84_375 // 60 min of 2048-frame blocks at 48 kHz
        repeat(blocks) { clock.advance(2_048) }
        assertEquals(3_600_000_000L, clock.positionUs())

        // The old per-block integer division loses 2/3 µs per block (~56 ms/hour).
        var naiveUs = 0L
        repeat(blocks) { naiveUs += 2_048 * 1_000_000L / 48_000 }
        assertEquals(3_599_943_750L, naiveUs)
        assertTrue(3_600_000_000L - naiveUs > 50_000L, "naive drift must be ~56 ms")
    }

    @Test
    fun `exact frame clock is anchored and rounds to nearest microsecond`() {
        val clock = ExactAudioFrameClock(48_000)
        clock.reset(1_000_000L)
        assertEquals(1_000_000L, clock.positionUs())
        // 480 frames = exactly 10 ms.
        assertEquals(1_010_000L, clock.advance(480))
        // 2048 frames = 42_666.67 µs -> rounded to 42_667.
        assertEquals(1_052_667L, clock.advance(2_048))
        // Negative anchors are clamped to zero.
        clock.reset(-5L)
        assertEquals(0L, clock.positionUs())
    }

    // ----------------------------------------------------------------------
    // EM-01: pause() -> start() resumes instead of deadlocking
    // ----------------------------------------------------------------------
    @Test
    fun `pause then start resumes playing without spawning a second thread`() {
        val lifecycle = TimelinePlaybackLifecycle()
        assertTrue(lifecycle.beginStart(), "first start spawns the render thread")
        assertTrue(lifecycle.running && lifecycle.playing)

        lifecycle.pause()
        assertTrue(lifecycle.running, "pause keeps the loop alive")
        assertFalse(lifecycle.playing)

        assertFalse(lifecycle.beginStart(), "start while running must not spawn a second thread")
        assertTrue(lifecycle.playing, "pause -> start must resume playback")

        lifecycle.stop()
        assertFalse(lifecycle.running || lifecycle.playing)
    }

    @Test
    fun `worker exit always clears the lifecycle`() {
        val lifecycle = TimelinePlaybackLifecycle()
        lifecycle.beginStart()
        lifecycle.workerExited()
        assertFalse(lifecycle.running || lifecycle.playing)
        assertTrue(lifecycle.beginStart(), "a later start spawns a fresh loop")
    }

    @Test
    fun `timeline start does not alter caller thread priority`() {
        val playback = TimelineAudioPlayback(TimelineAudioMixPlan(emptyList(), MasterDspConfig()))
        val callerPriority = Thread.currentThread().priority
        try {
            // The old code ran Process.setThreadPriority on the caller thread
            // (Main/UI): on the JVM stub that throws here, on device it
            // corrupted the UI thread priority.
            playback.start(0L)
            assertEquals(callerPriority, Thread.currentThread().priority)
        } finally {
            playback.stop()
        }
    }

    // ----------------------------------------------------------------------
    // EM-04: offline DSP fallback (no native library on the JVM)
    // ----------------------------------------------------------------------
    @Test
    fun `applyNative applies fallback EQ compressor and limiter without native`() {
        assertFalse(KinetixAudioNative.isNativeLoaded, "JVM tests run without libkinetix_audio")
        val mixer = OfflineAudioMixer(eqLowDb = 6f, eqMidDb = -3f, eqHighDb = 4f)
        val frames = 512
        val block = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val v = (0.5 * sin(2.0 * PI * 440.0 * f / 48_000.0)).toFloat()
            block[f * 2] = v
            block[f * 2 + 1] = v
        }
        val original = block.copyOf()
        val dsp = OfflineAudioMixer.NativeDspState()
        val out = mixer.applyNative(block, dsp)
        assertSame(block, out)

        var maxDiff = 0f
        for (i in out.indices) maxDiff = maxOf(maxDiff, abs(out[i] - original[i]))
        assertTrue(maxDiff > 1e-3f, "EQ must be non-identity, maxDiff=$maxDiff")
        assertTrue(dsp.eqState.any { it != 0f }, "EQ state must be consumed")
        assertTrue(dsp.compressorState[0] > 0f, "compressor envelope must be tracked")
        assertTrue(out.all { abs(it) <= 0.98f + 1e-6f }, "limiter ceiling must hold")
    }

    @Test
    fun `applyNative routes EQ through applyEqSafe with exact stereo framing`() {
        assertFalse(KinetixAudioNative.isNativeLoaded, "JVM tests run without libkinetix_audio")
        // Ratio 1 + limit 1 make compressor/limiter identity, isolating the EQ.
        val mixer =
            OfflineAudioMixer(
                eqLowDb = 6f,
                eqMidDb = -3f,
                eqHighDb = 4f,
                compressorRatio = 1f,
                outputLimit = 1f,
            )
        val frames = 256
        val block = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val v = (0.2 * sin(2.0 * PI * 1_000.0 * f / 48_000.0)).toFloat()
            block[f * 2] = v
            block[f * 2 + 1] = v
        }
        val expected = block.copyOf()
        val expectedState = FloatArray(12)
        MasterAudioDspFallback.applyEq(expected, frames, 6f, -3f, 4f, 48_000f, 2, expectedState)

        val dsp = OfflineAudioMixer.NativeDspState()
        mixer.applyNative(block, dsp)
        for (i in block.indices) assertEquals(expected[i], block[i], 1e-6f, "sample $i")
        for (i in expectedState.indices) assertEquals(expectedState[i], dsp.eqState[i], 1e-6f, "eq state $i")
    }

    // ----------------------------------------------------------------------
    // EM-04: lossless ring write loop
    // ----------------------------------------------------------------------
    @Test
    fun `lossless ring write loop drains oversized blocks with zero dropped samples`() {
        val ring = FloatRingBuffer(capacityFloats = 8)
        val blockSamples = 4
        val block = FloatArray(40) { it.toFloat() }
        val emitted = ArrayList<Float>()
        drainRingLossless(ring, block, blockSamples) { out -> out.forEach { emitted.add(it) } }
        assertEquals(block.size, emitted.size, "zero samples may be dropped")
        assertEquals(block.toList(), emitted)
        assertEquals(0, ring.sizeFloats)

        // A partial tail stays buffered for the final short-block flush.
        val ring2 = FloatRingBuffer(capacityFloats = 8)
        val block2 = FloatArray(10) { (100 + it).toFloat() }
        val emitted2 = ArrayList<Float>()
        drainRingLossless(ring2, block2, blockSamples) { out -> out.forEach { emitted2.add(it) } }
        assertEquals((100 until 108).map { it.toFloat() }, emitted2)
        assertEquals(2, ring2.sizeFloats)
    }

    // ----------------------------------------------------------------------
    // EM-05: >2ch surround downmix (exact length, reusable, gain preserving)
    // ----------------------------------------------------------------------
    @Test
    fun `downmix folds 5_1 into exact length reusable stereo scratch`() {
        val frames = 64
        val six = FloatArray(frames * 6)
        for (f in 0 until frames) {
            six[f * 6] = 0.4f
            six[f * 6 + 1] = -0.2f
            six[f * 6 + 2] = 0.1f
            six[f * 6 + 3] = 0.1f
            six[f * 6 + 4] = 0.1f
            six[f * 6 + 5] = 0.1f
        }
        var scratch = FloatArray(0)
        val first = downmixForPlayback(six, 6, scratch)
        assertEquals(frames * 2, first.size)
        // extra = 0.1: L = (0.4 + 0.1) / 2, R = (-0.2 + 0.1) / 2.
        assertEquals(0.25f, first[0], 1e-6f)
        assertEquals(-0.05f, first[1], 1e-6f)

        scratch = first
        val second = downmixForPlayback(six, 6, scratch)
        assertSame(first, second, "steady state must not reallocate the scratch")
    }

    @Test
    fun `downmix preserves constant gain and passes mono and stereo through`() {
        val six = FloatArray(6 * 8) { 0.5f }
        val stereo = downmixForPlayback(six, 6, FloatArray(0))
        assertEquals(8 * 2, stereo.size)
        for (s in stereo) assertEquals(0.5f, s, 1e-6f)

        val mono = floatArrayOf(0.1f, -0.2f)
        assertSame(mono, downmixForPlayback(mono, 1, FloatArray(0)))
        val two = floatArrayOf(0.1f, -0.2f, 0.3f, -0.4f)
        assertSame(two, downmixForPlayback(two, 2, FloatArray(0)))
    }
}
