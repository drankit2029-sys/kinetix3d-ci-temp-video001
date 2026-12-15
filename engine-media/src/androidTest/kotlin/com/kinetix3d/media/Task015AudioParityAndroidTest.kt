package com.kinetix3d.media

import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TimeRemapSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.abs

/**
 * TASK-015 on-device audio parity: real MediaCodec + [MediaClipBlockReader] +
 * [StreamingMultiTrackMixer] + [WavStemWriter] across 9 scenarios. Fixtures are
 * pushed to `files/task015` by scripts/verify_task_015_avd.sh; WAV stems and
 * `task015_metrics.json` land in `files/task015_out` for host-side spectral,
 * ebur128 and PSS verification.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task015AudioParityAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureDir get() = File(context.filesDir, "task015")
    private val outDir get() = File(context.filesDir, "task015_out").apply { mkdirs() }
    private val chirp get() = File(fixtureDir, "chirp_48k.mp4")
    private val eqTone get() = File(fixtureDir, "eq_tone_48k.mp4")

    private data class Rendered(
        val peak: Float,
        val momentaryLufs: Float,
        val shortTermLufs: Float,
        val integratedLufs: Float,
    )

    @Before
    fun requireFixtures() {
        assertTrue("missing fixture: $chirp", chirp.isFile)
        assertTrue("missing fixture: $eqTone", eqTone.isFile)
    }

    private fun clip(
        id: String,
        file: File,
        timelineUs: Long,
        sourceUs: Long = 3_000_000L,
        remap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        reversed: Boolean = false,
    ): ClipMixEntry =
        ClipMixEntry(
            clipId = id,
            trackId = "A1",
            sourcePath = file.absolutePath,
            timelineInUs = 0L,
            timelineOutUs = timelineUs,
            sourceInUs = 0L,
            sourceOutUs = sourceUs,
            reversed = reversed,
            timeRemap = remap,
        )

    private fun newMixer(
        clip: ClipMixEntry,
        bus: AudioBusSpec = AudioBusSpec(),
    ): StreamingMultiTrackMixer =
        StreamingMultiTrackMixer(
            TimelineAudioMixPlan(listOf(TrackMixEntry("A1", "A1", bus, listOf(clip))), MasterDspConfig.fromBus(bus)),
            readerFactory = { entry ->
                MediaClipBlockReader(entry, boundedFirstFrameWait = true, context = context)
            },
        )

    private fun blocksFor(durationUs: Long): Int =
        (durationUs / (StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / 48_000L)).toInt() + 2

    /** Renders [count] blocks from [fromBlock], optionally writing PCM, returns peak. */
    private fun renderBlocks(
        mixer: StreamingMultiTrackMixer,
        writer: WavStemWriter?,
        fromBlock: Int,
        count: Int,
    ): Float {
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        var peak = 0f
        for (block in fromBlock until fromBlock + count) {
            val frames = mixer.renderBlock(block * stepUs, out)
            for (i in 0 until frames * 2) peak = maxOf(peak, abs(out[i]))
            writer?.writeSamples(out, 0, frames * 2)
        }
        return peak
    }

    private fun closeMixer(mixer: StreamingMultiTrackMixer) {
        peakPssKb = maxOf(peakPssKb, Debug.getPss())
        mixer.close()
        peakPssKb = maxOf(peakPssKb, Debug.getPss())
    }

    private fun renderToFile(
        name: String,
        entry: ClipMixEntry,
        durationUs: Long,
        bus: AudioBusSpec = AudioBusSpec(),
    ): Rendered {
        val mixer = newMixer(entry, bus)
        val writer = WavStemWriter(File(outDir, name), sampleRate = 48_000, channels = 2)
        val peak = renderBlocks(mixer, writer, 0, blocksFor(durationUs))
        val vu = mixer.vuSnapshot()
        closeMixer(mixer)
        writer.finish()
        return Rendered(peak, vu.momentaryLufs, vu.shortTermLufs, vu.integratedLufs)
    }

    @Test
    fun s1_forward_1x() {
        val r = renderToFile("forward_1x.wav", clip("fwd", chirp, 3_000_000L), 3_000_000L)
        assertTrue("forward_1x silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s2_reversed_1x() {
        val r = renderToFile("reversed_1x.wav", clip("rev", chirp, 3_000_000L, reversed = true), 3_000_000L)
        assertTrue("reversed_1x silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s3_forward_2x() {
        val entry = clip("f2x", chirp, 1_500_000L, remap = TimeRemapSpec.ConstantRate(2f))
        val r = renderToFile("forward_2x.wav", entry, 1_500_000L)
        assertTrue("forward_2x silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s4_slow_05x() {
        val entry = clip("s05", chirp, 3_000_000L, remap = TimeRemapSpec.ConstantRate(0.5f))
        val r = renderToFile("slow_05x.wav", entry, 3_000_000L)
        assertTrue("slow_05x silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s5_ramp_bezier() {
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 0.5f), Keyframe(1_000_000L, 2.0f)))
        val entry = clip("ramp", chirp, 2_000_000L, remap = TimeRemapSpec.VelocityBezierCurve(curve))
        val r = renderToFile("ramp_bezier.wav", entry, 2_000_000L)
        assertTrue("ramp_bezier silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s6_seek_reversed() {
        val mixer = newMixer(clip("srev", chirp, 3_000_000L, reversed = true))
        renderBlocks(mixer, null, 0, 1)
        mixer.seekToUs(0L)
        seekReversedZeroPeak = renderBlocks(mixer, null, 0, 1)
        assertTrue("seek reversed zero peak=$seekReversedZeroPeak", seekReversedZeroPeak > 0.05f)
        mixer.seekToUs(1_000_000L)
        val writer = WavStemWriter(File(outDir, "seek_reversed.wav"), sampleRate = 48_000, channels = 2)
        val peak = renderBlocks(mixer, writer, 0, blocksFor(2_000_000L))
        closeMixer(mixer)
        writer.finish()
        assertTrue("seek_reversed silent peak=$peak", peak > 0.05f)
    }

    @Test
    fun s7_seek_forward() {
        val mixer = newMixer(clip("sfwd", chirp, 3_000_000L))
        renderBlocks(mixer, null, 0, 1)
        mixer.seekToUs(1_000_000L)
        val writer = WavStemWriter(File(outDir, "seek_forward.wav"), sampleRate = 48_000, channels = 2)
        seekForwardPeak = renderBlocks(mixer, writer, 0, blocksFor(1_500_000L))
        closeMixer(mixer)
        writer.finish()
        assertTrue("seek_forward wedged after seek (NEW-01) peak=$seekForwardPeak", seekForwardPeak > 0.05f)
    }

    @Test
    fun s8_eq_flat() {
        val r = renderToFile("eq_flat.wav", clip("eqf", eqTone, 3_000_000L), 3_000_000L)
        assertTrue("eq_flat silent peak=${r.peak}", r.peak > 0.05f)
    }

    @Test
    fun s9_eq_lufs_metrics() {
        val bus = AudioBusSpec(eqLowDb = 6f, eqHighDb = -6f)
        val r = renderToFile("eq_lufs.wav", clip("eql", eqTone, 3_000_000L), 3_000_000L, bus)
        assertTrue("native audio core must load on device", KinetixAudioNative.isNativeLoaded)
        assertEquals(4, KinetixAudioNative.abiVersion())
        assertTrue("momentary=${r.momentaryLufs}", r.momentaryLufs.isFinite() && r.momentaryLufs in -40f..0f)
        assertTrue("shortTerm=${r.shortTermLufs}", r.shortTermLufs.isFinite() && r.shortTermLufs in -40f..0f)
        assertTrue("integrated=${r.integratedLufs}", r.integratedLufs.isFinite() && r.integratedLufs in -40f..0f)
        eqLufsIntegrated = r.integratedLufs
        writeMetrics()
    }

    private fun writeMetrics() {
        val json =
            """
            {
              "abi_version": ${KinetixAudioNative.abiVersion()},
              "seek_reversed_zero_peak": $seekReversedZeroPeak,
              "seek_forward_peak": $seekForwardPeak,
              "eq_lufs_integrated": $eqLufsIntegrated,
              "peak_pss_kb": $peakPssKb
            }
            """.trimIndent()
        File(outDir, "task015_metrics.json").writeText(json + "\n")
    }

    private companion object {
        private var peakPssKb = 0L
        private var seekReversedZeroPeak = 0f
        private var seekForwardPeak = 0f
        private var eqLufsIntegrated = 0f
    }
}
