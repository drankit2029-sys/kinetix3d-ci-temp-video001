/*
 * Kinetix3D Studio — engine-media
 * TASK-051 WS-1: pure-JVM tests for SilenceDeadAirDetector (junit4 + kotlin.test).
 */

package com.kinetix3d.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Task051SilenceDeadAirDetectorTest {
    private val rate = 48_000

    private fun samples(ms: Int): Int = rate * ms / 1000

    private fun tone(
        ms: Int,
        dbfs: Float,
        freqHz: Double = 440.0,
    ): FloatArray {
        val n = samples(ms)
        val amp = 10f.pow(dbfs / 20f)
        return FloatArray(n) { i -> (amp * sin(2.0 * PI * freqHz * i / rate)).toFloat() }
    }

    /** Alternating +/- signal whose RMS equals [dbfs] exactly (high ZCR). */
    private fun alternating(
        ms: Int,
        dbfs: Float,
    ): FloatArray {
        val n = samples(ms)
        val amp = 10f.pow(dbfs / 20f)
        return FloatArray(n) { i -> if (i % 2 == 0) amp else -amp }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(samples(ms))

    private fun constant(
        ms: Int,
        value: Float,
    ): FloatArray = FloatArray(samples(ms)) { value }

    private fun detect(
        vararg chunks: FloatArray,
        config: SilenceDetectorConfig = SilenceDetectorConfig(),
    ): SilenceCutPlan {
        val detector = SilenceDeadAirDetector(config)
        chunks.forEach { detector.feedPcmFloat(it) }
        return detector.finish()
    }

    private fun assertConservation(plan: SilenceCutPlan) {
        assertEquals(plan.totalDurationUs, plan.keptDurationUs + plan.removedDurationUs)
        assertEquals(plan.keptDurationUs, plan.keptRangesUs.sumOf { it.durationUs })
        assertEquals(plan.removedDurationUs, plan.removedRangesUs.sumOf { it.durationUs })
        val all = (plan.keptRangesUs + plan.removedRangesUs).sortedBy { it.startUs }
        var cursor = 0L
        all.forEach { range ->
            assertEquals(cursor, range.startUs, "ranges must tile the stream")
            assertTrue(range.endUs > range.startUs)
            cursor = range.endUs
        }
        assertEquals(plan.totalDurationUs, cursor)
    }

    @Test
    fun `empty input yields an empty plan`() {
        val plan = detect()
        assertEquals(0L, plan.totalDurationUs)
        assertEquals(0L, plan.keptDurationUs)
        assertEquals(0L, plan.removedDurationUs)
        assertTrue(plan.keptRangesUs.isEmpty())
        assertTrue(plan.removedRangesUs.isEmpty())
        assertEquals(0f, plan.speechRatio)
    }

    @Test
    fun `pure digital silence is fully removed`() {
        val plan = detect(silence(500))
        assertEquals(500_000L, plan.totalDurationUs)
        assertTrue(plan.keptRangesUs.isEmpty())
        assertEquals(listOf(TimeRangeUs(0L, plan.totalDurationUs)), plan.removedRangesUs)
        assertEquals(0f, plan.speechRatio)
    }

    @Test
    fun `continuous tone keeps the whole stream`() {
        val plan = detect(tone(1_000, -12f))
        assertEquals(listOf(TimeRangeUs(0L, plan.totalDurationUs)), plan.keptRangesUs)
        assertTrue(plan.removedRangesUs.isEmpty())
        assertEquals(1f, plan.speechRatio)
        assertConservation(plan)
    }

    @Test
    fun `speech dead air speech yields two kept ranges`() {
        val plan = detect(tone(300, -12f), silence(600), tone(300, -12f))
        assertEquals(2, plan.keptRangesUs.size)
        assertEquals(1, plan.removedRangesUs.size)
        assertConservation(plan)
    }

    @Test
    fun `short silence gap is bridged into one speech range`() {
        val plan = detect(tone(300, -12f), silence(200), tone(300, -12f))
        assertEquals(1, plan.keptRangesUs.size)
        assertConservation(plan)
    }

    @Test
    fun `short transient click is suppressed`() {
        val plan = detect(silence(500), tone(10, -12f), silence(500))
        assertTrue(
            plan.keptRangesUs.isEmpty(),
            "kept ${plan.keptRangesUs}",
        )
    }

    @Test
    fun `schmitt trigger hysteresis holds through the mid band`() {
        val config = SilenceDetectorConfig(adaptiveNoiseFloor = false)
        val plan =
            detect(
                alternating(300, -39f),
                tone(300, -12f),
                alternating(300, -39f),
                silence(300),
                config = config,
            )
        assertEquals(1, plan.keptRangesUs.size)
        val range = plan.keptRangesUs[0]
        assertTrue(
            abs(range.startUs - 210_000L) <= 7_000L,
            "start ${range.startUs}",
        )
        // Hysteresis keeps the range alive through the trailing -39 dBFS block (above the
        // -42 dBFS hold); the final 300 ms silence ends it, then post-roll (140 ms) applies.
        assertTrue(
            abs(range.endUs - (plan.totalDurationUs - 300_000L + 140_000L)) <= 12_000L,
            "end ${range.endUs}",
        )
    }

    @Test
    fun `pre and post roll padding expands the kept range`() {
        val audio = arrayOf(silence(500), tone(200, -12f), silence(500))
        val rolled = detect(*audio)
        val unrolled = detect(*audio, config = SilenceDetectorConfig(preRollMs = 0, postRollMs = 0))
        val withRoll = rolled.keptRangesUs.single()
        val withoutRoll = unrolled.keptRangesUs.single()
        // Relative delta: independent of the half-frame window lag at each edge.
        assertTrue(
            abs((withoutRoll.startUs - withRoll.startUs) - 90_000L) <= 2_000L,
            "pre-roll delta ${withoutRoll.startUs - withRoll.startUs}",
        )
        assertTrue(
            abs((withRoll.endUs - withoutRoll.endUs) - 140_000L) <= 2_000L,
            "post-roll delta ${withRoll.endUs - withoutRoll.endUs}",
        )
    }

    @Test
    fun `overlapping rolls are coalesced into one range`() {
        val plan = detect(tone(100, -12f), silence(150), tone(100, -12f))
        assertEquals(1, plan.keptRangesUs.size)
        assertConservation(plan)
    }

    @Test
    fun `unvoiced breath burst is classified and excluded`() {
        val plan = detect(silence(600), alternating(250, -42f), silence(600))
        assertTrue(plan.keptRangesUs.isEmpty())
        val breaths = plan.segments.filter { it.kind == AudioSegmentKind.BREATH }
        assertEquals(1, breaths.size)
        assertTrue(
            breaths[0].endUs - breaths[0].startUs in 200_000L..300_000L,
            "breath duration ${breaths[0].endUs - breaths[0].startUs}",
        )
        val silences = plan.segments.filter { it.kind == AudioSegmentKind.SILENCE }
        assertTrue(silences.isNotEmpty())
        assertConservation(plan)
    }

    @Test
    fun `breath detection can be disabled`() {
        val plan =
            detect(
                silence(600),
                alternating(250, -42f),
                silence(600),
                config = SilenceDetectorConfig(detectBreaths = false),
            )
        assertTrue(plan.segments.none { it.kind == AudioSegmentKind.BREATH })
    }

    @Test
    fun `zcr deadband ignores sub-threshold dithering`() {
        val dither = FloatArray(samples(500)) { i -> if (i % 2 == 0) 1e-6f else -1e-6f }
        val plan = detect(dither)
        val segment = plan.segments.first()
        assertEquals(0f, segment.meanZcr)
    }

    @Test
    fun `adaptive noise floor tracks down fast and up slowly`() {
        val down = detect(constant(2_000, 1e-3f), constant(2_000, 1e-4f))
        assertTrue(
            down.estimatedNoiseFloorDbfs <= -78f,
            "down floor ${down.estimatedNoiseFloorDbfs}",
        )
        val up = detect(constant(2_000, 1e-4f), constant(2_000, 1e-3f))
        assertTrue(
            up.estimatedNoiseFloorDbfs in -77f..-69f,
            "up floor ${up.estimatedNoiseFloorDbfs}",
        )
        assertTrue(down.estimatedNoiseFloorDbfs in -90f..-45f)
    }

    @Test
    fun `static thresholds used when adaptive floor is disabled`() {
        val plan = detect(alternating(600, -38f), config = SilenceDetectorConfig(adaptiveNoiseFloor = false))
        assertTrue(
            plan.keptRangesUs.isEmpty(),
            "kept ${plan.keptRangesUs}",
        )
    }

    @Test
    fun `zero crossing snap stays bounded and monotonic`() {
        val audio = { detect(silence(400), tone(300, -12f), silence(400)) }
        val snapped = audio()
        val unsnapped =
            detect(
                silence(400),
                tone(300, -12f),
                silence(400),
                config = SilenceDetectorConfig(zeroCrossingSearchMs = 0),
            )
        val a = snapped.keptRangesUs.single()
        val b = unsnapped.keptRangesUs.single()
        assertTrue(abs(a.startUs - b.startUs) <= 6_000L)
        assertTrue(abs(a.endUs - b.endUs) <= 6_000L)
        assertTrue(a.startUs < a.endUs)
        assertConservation(snapped)
    }

    @Test
    fun `pcm16 and float feeds are equivalent`() {
        val shorts = ShortArray(samples(800)) { i -> (12_000 * sin(2.0 * PI * 440.0 * i / rate)).toInt().toShort() }
        val floats = FloatArray(shorts.size) { shorts[it].toFloat() / 32768f }
        val viaShorts =
            SilenceDeadAirDetector().run {
                feedPcm16(shorts)
                finish()
            }
        val viaFloats =
            SilenceDeadAirDetector().run {
                feedPcmFloat(floats)
                finish()
            }
        assertEquals(viaFloats.keptRangesUs, viaShorts.keptRangesUs)
        assertEquals(viaFloats.speechRatio, viaShorts.speechRatio)
    }

    @Test
    fun `stereo interleaved downmix matches mono average`() {
        val mono = tone(600, -18f)
        val interleaved = FloatArray(mono.size * 2) { i -> mono[i / 2] }
        val stereo =
            SilenceDeadAirDetector(SilenceDetectorConfig(channelCount = 2)).run {
                feedPcmFloat(interleaved)
                finish()
            }
        val monoPlan =
            SilenceDeadAirDetector().run {
                feedPcmFloat(mono)
                finish()
            }
        assertEquals(monoPlan.keptRangesUs, stereo.keptRangesUs)
        assertEquals(monoPlan.speechRatio, stereo.speechRatio)
        assertEquals(monoPlan.totalDurationUs, stereo.totalDurationUs)
    }

    @Test
    fun `chunk size does not change the plan`() {
        val audio = tone(500, -12f) + silence(600) + tone(500, -12f)

        fun feed(chunk: Int): SilenceCutPlan {
            val detector = SilenceDeadAirDetector()
            var i = 0
            while (i < audio.size) {
                val n = minOf(chunk, audio.size - i)
                detector.feedPcmFloat(audio.copyOfRange(i, i + n))
                i += n
            }
            return detector.finish()
        }
        val one = feed(audio.size)
        assertEquals(one, feed(100))
        assertEquals(one, feed(4_096))
    }

    @Test
    fun `partial count ignores trailing garbage`() {
        val buffer = FloatArray(1_024) { 0.5f }
        val detector = SilenceDeadAirDetector()
        detector.feedPcmFloat(buffer, count = 256)
        val plan = detector.finish()
        assertEquals(256L * 1_000_000L / rate, plan.totalDurationUs)
    }

    @Test
    fun `non-finite samples are sanitized`() {
        val evil =
            FloatArray(2_000) { i ->
                when (i % 5) {
                    0 -> Float.NaN
                    1 -> Float.POSITIVE_INFINITY
                    2 -> Float.NEGATIVE_INFINITY
                    else -> 0.25f
                }
            }
        val plan = detect(evil)
        assertTrue(plan.estimatedNoiseFloorDbfs.isFinite())
        assertTrue(plan.speechRatio.isFinite())
        plan.segments.forEach {
            assertTrue(it.meanRmsDbfs.isFinite() && it.peakDbfs.isFinite() && it.meanZcr.isFinite())
        }
        assertConservation(plan)
    }

    @Test
    fun `adversarial config is sanitized`() {
        val config =
            SilenceDetectorConfig(
                sampleRateHz = 0,
                channelCount = -1,
                frameDurationMs = 0,
                hopDurationMs = -5,
                onsetThresholdDb = Float.NaN,
                holdThresholdDb = Float.POSITIVE_INFINITY,
                minSilenceDurationMs = -100,
                minSpeechDurationMs = -100,
                preRollMs = -5,
                postRollMs = 100_000,
                breathMinZcr = Float.NaN,
                breathMinDb = Float.NaN,
                breathMaxDb = Float.NaN,
                maxBreathDurationMs = 0,
                zeroCrossingSearchMs = -3,
                noiseFloorTauDownSec = Float.NaN,
                noiseFloorTauUpSec = -1f,
            )
        val plan = detect(tone(300, -20f), silence(200), config = config)
        assertTrue(plan.estimatedNoiseFloorDbfs.isFinite())
        assertTrue(plan.speechRatio.isFinite())
        assertConservation(plan)
    }

    @Test
    fun `reset makes the detector reusable`() {
        val audio = tone(400, -12f)
        val detector = SilenceDeadAirDetector()
        detector.feedPcmFloat(audio)
        detector.finish()
        detector.reset()
        detector.feedPcmFloat(audio)
        val second = detector.finish()
        val fresh =
            SilenceDeadAirDetector().run {
                feedPcmFloat(audio)
                finish()
            }
        assertEquals(fresh, second)
    }

    @Test
    fun `long stream keeps memory bounded and conserves durations`() {
        val detector = SilenceDeadAirDetector()
        val chunk = samples(100)
        repeat(1_300) { index ->
            val value = if ((index / 20) % 2 == 0) 0.2f else 0f
            detector.feedPcmFloat(FloatArray(chunk) { value })
        }
        val plan = detector.finish()
        assertEquals(130_000_000L, plan.totalDurationUs)
        assertConservation(plan)
    }

    @Test
    fun `analyzeFloatStream is cooperatively cancellable`() {
        runBlocking {
            val job =
                launch {
                    SilenceDeadAirDetector.analyzeFloatStream(
                        chunkProvider = {
                            yield()
                            FloatArray(480) { 0.1f }
                        },
                    )
                }
            yield()
            job.cancel()
            job.join()
            assertTrue(job.isCancelled)
        }
        var thrown = false
        try {
            runBlocking {
                withTimeout(50L) {
                    SilenceDeadAirDetector.analyzeFloatStream(
                        chunkProvider = {
                            delay(1_000L)
                            FloatArray(480)
                        },
                    )
                }
            }
        } catch (e: CancellationException) {
            thrown = true
        }
        assertTrue(
            thrown,
            "expected CancellationException",
        )
    }

    @Test
    fun `sibilant speech word is kept as speech`() {
        val plan = detect(alternating(250, -26f))
        val speech = plan.segments.filter { it.kind == AudioSegmentKind.SPEECH }
        assertTrue(speech.isNotEmpty())
        assertTrue(plan.keptRangesUs.isNotEmpty())
    }

    @Test
    fun `short clip tail frame is flushed`() {
        val plan =
            detect(
                tone(10, -12f),
                config = SilenceDetectorConfig(minSpeechDurationMs = 0),
            )
        val speech = plan.segments.filter { it.kind == AudioSegmentKind.SPEECH }
        assertTrue(
            speech.isNotEmpty(),
            "segments ${plan.segments}",
        )
        assertEquals(plan.totalDurationUs, plan.keptDurationUs)
    }
}
