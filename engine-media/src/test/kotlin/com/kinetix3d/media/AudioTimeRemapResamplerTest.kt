package com.kinetix3d.media

import com.kinetix3d.evaluator.SpeedRampIntegrator
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TimeRemapSpec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AudioTimeRemapResamplerTest {
    private val sampleRate = 48_000

    private fun sineFrames(
        frames: Int,
        frequencyHz: Double = 440.0,
        amplitude: Float = 0.5f,
    ): FloatArray =
        FloatArray(frames * 2) { index ->
            val frame = index / 2
            amplitude * sin(2.0 * PI * frequencyHz * frame / sampleRate).toFloat()
        }

    private fun meanCrossingInterval(
        data: FloatArray,
        fromFrame: Int,
        toFrame: Int,
    ): Double {
        var first = -1
        var last = -1
        var intervals = 0
        var previous = data[fromFrame * 2]
        for (frame in fromFrame + 1 until toFrame) {
            val value = data[frame * 2]
            if (previous <= 0f && value > 0f) {
                if (first < 0) {
                    first = frame
                } else {
                    last = frame
                    intervals++
                }
            }
            previous = value
        }
        return if (intervals > 0) (last - first).toDouble() / intervals else Double.NaN
    }

    private fun evaluate(
        timeRemap: TimeRemapSpec,
        reversed: Boolean = false,
        playheadUs: Long,
    ): Long =
        AudioTimeRemapEvaluator.evaluateSourcePtsUs(
            timelineInUs = 0L,
            timelineOutUs = 1_000_000L,
            sourceInUs = 0L,
            sourceOutUs = 1_000_000L,
            timeRemap = timeRemap,
            reversed = reversed,
            playheadUs = playheadUs,
        )

    @Test
    fun `evaluator constant rate 1x forward matches linear timeline`() {
        val remap = TimeRemapSpec.ConstantRate(1f)
        val result =
            AudioTimeRemapEvaluator.evaluateSourcePtsUs(
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 2_000_000L,
                timeRemap = remap,
                reversed = false,
                playheadUs = 500_000L,
            )
        assertEquals(500_000L, result)
        assertEquals(0L, evaluate(remap, playheadUs = 0L))
        assertEquals(1_000_000L, evaluate(remap, playheadUs = 1_000_000L))
    }

    @Test
    fun `evaluator constant rate 2x forward clamps at sourceOutUs`() {
        val remap = TimeRemapSpec.ConstantRate(2f)
        assertEquals(500_000L, evaluate(remap, playheadUs = 250_000L))
        assertEquals(1_000_000L, evaluate(remap, playheadUs = 500_000L))
        assertEquals(1_000_000L, evaluate(remap, playheadUs = 900_000L))
    }

    @Test
    fun `evaluator constant rate 0_5x forward maps half span`() {
        val remap = TimeRemapSpec.ConstantRate(0.5f)
        assertEquals(250_000L, evaluate(remap, playheadUs = 500_000L))
        assertEquals(500_000L, evaluate(remap, playheadUs = 1_000_000L))
    }

    @Test
    fun `evaluator reversed 1x walks backward from sourceOutUs to sourceInUs`() {
        val remap = TimeRemapSpec.ConstantRate(1f)
        assertEquals(1_000_000L, evaluate(remap, reversed = true, playheadUs = 0L))
        assertEquals(500_000L, evaluate(remap, reversed = true, playheadUs = 500_000L))
        assertEquals(0L, evaluate(remap, reversed = true, playheadUs = 1_000_000L))
    }

    @Test
    fun `evaluator reversed 2x walks backward at double speed and clamps at sourceInUs`() {
        val remap = TimeRemapSpec.ConstantRate(2f)
        assertEquals(500_000L, evaluate(remap, reversed = true, playheadUs = 250_000L))
        assertEquals(0L, evaluate(remap, reversed = true, playheadUs = 500_000L))
        assertEquals(0L, evaluate(remap, reversed = true, playheadUs = 1_000_000L))
    }

    @Test
    fun `evaluator freeze frame sourceOutUs equals sourceInUs returns sourceInUs`() {
        val remaps =
            listOf(
                TimeRemapSpec.ConstantRate(2f),
                TimeRemapSpec.VelocityBezierCurve(
                    KeyframeCurve(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 2f))),
                ),
            )
        for (remap in remaps) {
            for (reversed in listOf(false, true)) {
                val result =
                    AudioTimeRemapEvaluator.evaluateSourcePtsUs(
                        timelineInUs = 0L,
                        timelineOutUs = 1_000_000L,
                        sourceInUs = 400_000L,
                        sourceOutUs = 400_000L,
                        timeRemap = remap,
                        reversed = reversed,
                        playheadUs = 250_000L,
                    )
                assertEquals(400_000L, result)
            }
        }
    }

    @Test
    fun `evaluator velocity bezier curve integrates monotonically and matches SpeedRampIntegrator`() {
        val curve =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0.5f),
                    Keyframe(500_000L, 1f),
                    Keyframe(1_000_000L, 2f),
                ),
            )
        val remap = TimeRemapSpec.VelocityBezierCurve(curve)
        val integrator = SpeedRampIntegrator.fromCurve(curve)
        var previous = -1L
        for (step in 0..10) {
            val playheadUs = step * 100_000L
            val actual = evaluate(remap, playheadUs = playheadUs)
            val expected = integrator.sourceTimeUs(step / 10f, 1_000_000L)
            assertEquals(expected, actual)
            assertTrue(actual >= previous)
            previous = actual
        }
        assertEquals(1_000_000L, previous)
    }

    @Test
    fun `evaluator velocity bezier curve with fewer than 2 keyframes falls back to linear progress`() {
        val empty = TimeRemapSpec.VelocityBezierCurve(KeyframeCurve(emptyList()))
        val single = TimeRemapSpec.VelocityBezierCurve(KeyframeCurve(listOf(Keyframe(0L, 2f))))
        assertEquals(250_000L, evaluate(empty, playheadUs = 250_000L))
        assertEquals(750_000L, evaluate(single, playheadUs = 750_000L))
    }

    @Test
    fun `evaluator reversed velocity bezier curve mirrors sourceOutUs minus integrated offset`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 1.5f)))
        val remap = TimeRemapSpec.VelocityBezierCurve(curve)
        val integrator = SpeedRampIntegrator.fromCurve(curve)
        for (step in 0..10) {
            val expected = 1_000_000L - integrator.sourceTimeUs(step / 10f, 1_000_000L)
            assertEquals(expected, evaluate(remap, reversed = true, playheadUs = step * 100_000L))
        }
    }

    @Test
    fun `constant rate init rejects non finite or non positive rate and resampler clamps invalid rates safely`() {
        assertFailsWith<IllegalArgumentException> { TimeRemapSpec.ConstantRate(Float.NaN) }
        assertFailsWith<IllegalArgumentException> { TimeRemapSpec.ConstantRate(0f) }
        assertFailsWith<IllegalArgumentException> { TimeRemapSpec.ConstantRate(-2f) }
        assertFailsWith<IllegalArgumentException> { TimeRemapSpec.ConstantRate(Float.POSITIVE_INFINITY) }
        val input = sineFrames(512)
        for (badRate in doubleArrayOf(Double.NaN, 0.0, -1.0, Double.NEGATIVE_INFINITY)) {
            val resampler = AudioTimeRemapResampler(quality = ResampleQuality.LINEAR)
            assertEquals(512, resampler.pushStereoFrames(input, frameCount = 512))
            val out = FloatArray(256 * 2)
            assertEquals(256, resampler.resampleOut(out, maxOutFrames = 256, rate = badRate))
            for (value in out) assertTrue(value.isFinite())
        }
    }

    @Test
    fun `instantaneousRateAt returns constant rate clamped to valid bounds`() {
        fun rateFor(rate: Float): Double =
            AudioTimeRemapEvaluator.instantaneousRateAt(
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 1_000_000L,
                timeRemap = TimeRemapSpec.ConstantRate(rate),
                playheadUs = 500_000L,
            )
        assertEquals(1.0, rateFor(1f), 1e-9)
        assertEquals(2.0, rateFor(2f), 1e-9)
        assertEquals(AudioTimeRemapEvaluator.MIN_RATE, rateFor(0.01f), 1e-9)
        assertEquals(AudioTimeRemapEvaluator.MAX_RATE, rateFor(100f), 1e-9)
    }

    @Test
    fun `instantaneousRateAt tracks velocity bezier curve ramp slope`() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 2f)))
        val remap = TimeRemapSpec.VelocityBezierCurve(curve)
        val integrator = SpeedRampIntegrator.fromCurve(curve)

        fun expectedRate(playheadUs: Long): Double {
            val deltaUs = 20_000L
            val fromUs = (playheadUs - deltaUs).coerceAtLeast(0L)
            val toUs = (playheadUs + deltaUs).coerceAtMost(1_000_000L)
            val fromSource = integrator.mapProgressToSource(fromUs.toFloat() / 1_000_000f).toDouble()
            val toSource = integrator.mapProgressToSource(toUs.toFloat() / 1_000_000f).toDouble()
            return (toSource - fromSource) * 1_000_000.0 / (toUs - fromUs).toDouble()
        }

        fun rateAt(playheadUs: Long): Double =
            AudioTimeRemapEvaluator.instantaneousRateAt(
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 1_000_000L,
                timeRemap = remap,
                playheadUs = playheadUs,
            )
        val early = rateAt(100_000L)
        val middle = rateAt(500_000L)
        val late = rateAt(900_000L)
        assertEquals(expectedRate(100_000L), early, 0.05)
        assertEquals(expectedRate(500_000L), middle, 0.05)
        assertEquals(expectedRate(900_000L), late, 0.05)
        assertTrue(early < middle && middle < late)
    }

    @Test
    fun `reversed chunk push preserves stereo channel polarity without swapping L and R`() {
        val frames = 6
        val src =
            FloatArray(frames * 2) { index ->
                val frame = index / 2
                if (index % 2 == 0) (frame * 10 + 1).toFloat() else (frame * 10 + 2).toFloat()
            }
        val resampler = AudioTimeRemapResampler(quality = ResampleQuality.LINEAR)
        assertEquals(frames, resampler.pushReversedChunk(src, frames))
        assertEquals(51f, src[0])
        assertEquals(52f, src[1])
        val out = FloatArray(frames * 2)
        assertEquals(frames, resampler.resampleOut(out, maxOutFrames = frames, rate = 1.0, endOfStream = true))
        for (frame in 0 until frames) {
            val sourceFrame = frames - 1 - frame
            assertEquals((sourceFrame * 10 + 1).toFloat(), out[frame * 2])
            assertEquals((sourceFrame * 10 + 2).toFloat(), out[frame * 2 + 1])
        }
    }

    @Test
    fun `reversed 250ms chunk drains across consecutive 2048 frame blocks with zero dropped frames`() {
        val chunkFrames = 12_000
        val src =
            FloatArray(chunkFrames * 2) { index ->
                val frame = index / 2
                if (index % 2 == 0) frame.toFloat() else 100_000f + frame
            }
        val resampler = AudioTimeRemapResampler(quality = ResampleQuality.LINEAR)
        assertEquals(AudioTimeRemapResampler.DEFAULT_CAPACITY_FRAMES, resampler.freeInputFrames())
        assertEquals(chunkFrames, resampler.pushReversedChunk(src, chunkFrames))
        assertEquals(AudioTimeRemapResampler.DEFAULT_CAPACITY_FRAMES - chunkFrames, resampler.freeInputFrames())
        val block = FloatArray(2_048 * 2)
        var total = 0
        while (total < chunkFrames) {
            val endOfStream = resampler.availableInputFrames <= 2_048 + 2
            val produced = resampler.resampleOut(block, maxOutFrames = 2_048, rate = 1.0, endOfStream = endOfStream)
            assertTrue(produced > 0)
            for (frame in 0 until produced) {
                val sourceFrame = chunkFrames - 1 - (total + frame)
                assertEquals(sourceFrame.toFloat(), block[frame * 2])
                assertEquals(100_000f + sourceFrame, block[frame * 2 + 1])
            }
            total += produced
        }
        assertEquals(chunkFrames, total)
    }

    @Test
    fun `constant rate 1x passthrough reproduces input within 1e-5`() {
        val input = sineFrames(480)
        val resampler = AudioTimeRemapResampler()
        assertEquals(480, resampler.pushStereoFrames(input, frameCount = 480))
        val out = FloatArray(480 * 2)
        assertEquals(480, resampler.resampleOut(out, maxOutFrames = 480, rate = 1.0, endOfStream = true))
        for (index in input.indices) assertEquals(input[index], out[index], 1e-5f)
    }

    @Test
    fun `constant rate 2x doubles sine frequency and consumes 2x source frames`() {
        val input = sineFrames(1_024)
        val resampler = AudioTimeRemapResampler()
        assertEquals(1_024, resampler.pushStereoFrames(input, frameCount = 1_024))
        val out = FloatArray(1_024 * 2)
        val produced = resampler.resampleOut(out, maxOutFrames = 1_024, rate = 2.0, endOfStream = true)
        assertEquals(512, produced)
        assertEquals(0, resampler.availableInputFrames)
        for (frame in 0 until produced) {
            assertEquals(input[frame * 4], out[frame * 2], 1e-5f)
            assertEquals(input[frame * 4 + 1], out[frame * 2 + 1], 1e-5f)
        }
    }

    @Test
    fun `constant rate 0_5x halves sine frequency and produces 2x output frames`() {
        val input = sineFrames(512)
        val resampler = AudioTimeRemapResampler(quality = ResampleQuality.LINEAR)
        assertEquals(512, resampler.pushStereoFrames(input, frameCount = 512))
        val out = FloatArray(1_024 * 2)
        val produced = resampler.resampleOut(out, maxOutFrames = 1_024, rate = 0.5, endOfStream = true)
        assertEquals(1_024, produced)
        for (frame in 0 until 511) {
            assertEquals(input[frame * 2], out[frame * 4], 1e-5f)
            assertEquals(input[frame * 2 + 1], out[frame * 4 + 1], 1e-5f)
            val midpoint = (input[frame * 2] + input[frame * 2 + 2]) * 0.5f
            assertEquals(midpoint, out[frame * 4 + 2], 1e-5f)
        }
    }

    @Test
    fun `ramped velocity bezier resampler produces smooth increasing pitch sweep`() {
        val input = sineFrames(40_000, frequencyHz = 220.0)
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 2f)))
        val resampler = AudioTimeRemapResampler()
        assertEquals(40_000, resampler.pushStereoFrames(input, frameCount = 40_000))
        val out = FloatArray(24_000 * 2)
        val produced =
            resampler.resampleOutRamped(
                dst = out,
                maxOutFrames = 24_000,
                timelineStartUs = 0L,
                timelineInUs = 0L,
                timelineOutUs = 2_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 2_000_000L,
                timeRemap = TimeRemapSpec.VelocityBezierCurve(curve),
            )
        assertEquals(24_000, produced)
        for (value in out) assertTrue(value.isFinite())
        val earlyInterval = meanCrossingInterval(out, 0, 4_096)
        val lateInterval = meanCrossingInterval(out, 20_000, 24_000)
        assertTrue(
            lateInterval < earlyInterval * 0.75,
            "pitch should rise: early=$earlyInterval late=$lateInterval",
        )
        var maxStep = 0f
        for (frame in 1 until produced) {
            maxStep = maxOf(maxStep, abs(out[frame * 2] - out[(frame - 1) * 2]))
        }
        assertTrue(maxStep < 0.5f)
    }

    @Test
    fun `cubic vs linear resampler both sanitize NaN and Inf inputs`() {
        val dirty =
            FloatArray(256 * 2) { index ->
                when (index % 8) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    2 -> Float.NEGATIVE_INFINITY
                    else -> sin(index * 0.1).toFloat()
                }
            }
        for (quality in ResampleQuality.entries) {
            val resampler = AudioTimeRemapResampler(quality = quality)
            assertEquals(256, resampler.pushStereoFrames(dirty, frameCount = 256))
            val out = FloatArray(128 * 2)
            assertEquals(128, resampler.resampleOut(out, maxOutFrames = 128, rate = 1.0))
            for (value in out) assertTrue(value.isFinite(), "$quality produced $value")
        }
    }

    @Test
    fun `reset clears buffered frames and cursor cleanly for seek reuse`() {
        val resampler = AudioTimeRemapResampler()
        assertEquals(256, resampler.pushStereoFrames(sineFrames(256), frameCount = 256))
        val scratch = FloatArray(64 * 2)
        assertEquals(64, resampler.resampleOut(scratch, maxOutFrames = 64, rate = 0.5))
        resampler.reset()
        assertEquals(0, resampler.availableInputFrames)
        assertEquals(AudioTimeRemapResampler.DEFAULT_CAPACITY_FRAMES, resampler.freeInputFrames())
        val replacement = sineFrames(256, frequencyHz = 1_000.0)
        assertEquals(256, resampler.pushStereoFrames(replacement, frameCount = 256))
        val out = FloatArray(256 * 2)
        assertEquals(256, resampler.resampleOut(out, maxOutFrames = 256, rate = 1.0, endOfStream = true))
        for (index in replacement.indices) assertEquals(replacement[index], out[index], 1e-5f)
    }
}
