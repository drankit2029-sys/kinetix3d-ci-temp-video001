package com.kinetix3d.media

import com.kinetix3d.media.AudioTrackExtractorInputPolicy.InputBufferAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Task039AudioExtractorAndFadeMathTest {
    private val curves = listOf(FadeCurveType.LINEAR, FadeCurveType.RAISED_COSINE)

    @Test
    fun `null input slots reclaim below cap and abort at cap`() {
        assertEquals(64, AudioTrackExtractorInputPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            InputBufferAction.RECLAIM_EMPTY,
            AudioTrackExtractorInputPolicy.decideInputBufferAction(false, 0, 0),
        )
        assertEquals(
            InputBufferAction.RECLAIM_EMPTY,
            AudioTrackExtractorInputPolicy.decideInputBufferAction(false, 0, 63),
        )
        assertEquals(
            InputBufferAction.QUEUE_EOS_ABORT,
            AudioTrackExtractorInputPolicy.decideInputBufferAction(false, 0, 64),
        )
        assertEquals(
            InputBufferAction.QUEUE_EOS_ABORT,
            AudioTrackExtractorInputPolicy.decideInputBufferAction(false, 1024, 65),
        )
        // A real buffer resets the streak, so the cap never aborts a valid sample.
        assertEquals(
            InputBufferAction.QUEUE_SAMPLE,
            AudioTrackExtractorInputPolicy.decideInputBufferAction(true, 1024, 64),
        )
    }

    @Test
    fun `two arg default compatibility`() {
        assertEquals(InputBufferAction.QUEUE_EOS, AudioTrackExtractorInputPolicy.decideInputBufferAction(true, -1))
        assertEquals(InputBufferAction.QUEUE_SAMPLE, AudioTrackExtractorInputPolicy.decideInputBufferAction(true, 0))
        assertEquals(InputBufferAction.QUEUE_SAMPLE, AudioTrackExtractorInputPolicy.decideInputBufferAction(true, 4096))
        assertEquals(InputBufferAction.RECLAIM_EMPTY, AudioTrackExtractorInputPolicy.decideInputBufferAction(false, 0))
    }

    @Test
    fun `pts sanitizer clamps negative timestamps`() {
        assertEquals(0L, AudioTrackExtractorInputPolicy.sanitizePtsUs(-1L))
        assertEquals(0L, AudioTrackExtractorInputPolicy.sanitizePtsUs(Long.MIN_VALUE))
        assertEquals(0L, AudioTrackExtractorInputPolicy.sanitizePtsUs(0L))
        assertEquals(1_250_000L, AudioTrackExtractorInputPolicy.sanitizePtsUs(1_250_000L))
    }

    @Test
    fun `fade gain stays finite for degenerate durations and both curves`() {
        for (curve in curves) {
            assertEquals(1f, AudioFadeMath.fadeGainAt(0L, 0L, 0L, 0L, curve))
            assertEquals(1f, AudioFadeMath.fadeGainAt(0L, -1_000L, 0L, 0L, curve))
            for (offset in listOf(-500L, 0L, 250_000L, 500_000L, 1_000_000L, 2_000_000L)) {
                val gain = AudioFadeMath.fadeGainAt(offset, 1_000_000L, 400_000L, 400_000L, curve)
                assertTrue(gain.isFinite(), "curve=$curve offset=$offset gain=$gain")
                assertTrue(gain in 0f..1f, "curve=$curve offset=$offset gain=$gain")
            }
        }
    }

    @Test
    fun `db to linear handles non finite input and clamps`() {
        assertEquals(1f, AudioFadeMath.dbToLinear(Float.NaN))
        assertEquals(1f, AudioFadeMath.dbToLinear(Float.POSITIVE_INFINITY))
        assertEquals(1f, AudioFadeMath.dbToLinear(Float.NEGATIVE_INFINITY))
        assertEquals(AudioFadeMath.dbToLinear(12f), AudioFadeMath.dbToLinear(120f))
        assertEquals(AudioFadeMath.dbToLinear(-60f), AudioFadeMath.dbToLinear(-120f))
        assertTrue(AudioFadeMath.dbToLinear(0f) > AudioFadeMath.dbToLinear(-6f))
    }

    @Test
    fun `ducking envelope sanitizes non finite parameters`() {
        val params =
            listOf(
                listOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
                listOf(
                    Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                ),
                listOf(
                    Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY,
                ),
            )
        for ((threshold, duckDb, attack, release) in params) {
            val envelope =
                AudioDuckingEnvelope(
                    thresholdLinear = threshold,
                    duckGainDb = duckDb,
                    attackSeconds = attack,
                    releaseSeconds = release,
                )
            val trigger = FloatArray(480) { 0.5f }
            val ducked = FloatArray(480) { 1f }
            val gain = envelope.applyInPlace(trigger, ducked)
            assertTrue(gain.isFinite() && gain in 0f..1f, "gain=$gain params=$threshold/$duckDb/$attack/$release")
            val current = envelope.currentGain()
            assertTrue(current.isFinite() && current in 0f..1f, "current=$current")
            assertTrue(ducked.all { it.isFinite() && it in 0f..1f }, "ducked block must stay finite in [0,1]")
        }
    }
}
