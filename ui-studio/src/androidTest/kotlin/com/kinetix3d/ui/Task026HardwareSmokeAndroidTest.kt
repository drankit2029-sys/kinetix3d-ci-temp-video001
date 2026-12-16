package com.kinetix3d.ui

import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.BeatDrainLoopPolicy
import com.kinetix3d.media.StreamingBeatAccumulator
import com.kinetix3d.media.StreamingBeatAnalyzer
import com.kinetix3d.media.StreamingBeatResult
import com.kinetix3d.ui.state.ExportCoordinator
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.round

/**
 * TASK-026 Tier-2/Tier-3 hardware-safe smoke: no Compose test rule and no UI-test framework,
 * so it runs on the AVD (API <= 36) and the SM-M366B (SDK 37). Exercises ExportCoordinator,
 * StreamingBeatAccumulator parity, BeatDrainLoopPolicy, analyzer error propagation and PSS.
 */
@RunWith(AndroidJUnit4::class)
class Task026HardwareSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val verified = mutableListOf<String>()
    private val pssLimitKb = 389120 // 380 MB
    private val sampleRate = 48_000
    private val channels = 2

    @Test
    fun hardwareSafeExportAndBeatSubsystemsStayWithinMemoryBound() {
        val coordinator = ExportCoordinator()

        fun clamp(
            w: Int,
            h: Int,
        ): Pair<Int, Int> {
            coordinator.exportWidthState.intValue = w
            coordinator.exportHeightState.intValue = h
            coordinator.clampTo1080p()
            return coordinator.exportWidthState.intValue to coordinator.exportHeightState.intValue
        }
        assertEquals(1920 to 1080, clamp(3840, 2160))
        assertEquals(1280 to 720, clamp(1280, 720))
        assertEquals(1920 to 1080, clamp(0, 2160))
        val portrait = clamp(2160, 3840)
        assertEquals(1080 to 1920, portrait)
        assertTrue(abs(portrait.first.toDouble() / portrait.second - 9.0 / 16.0) < 1e-3)
        val square = clamp(4000, 4000)
        assertEquals(1080 to 1080, square)
        assertEquals(0, square.first % 2)
        assertEquals(0, square.second % 2)
        assertEquals(1080 to 1350, clamp(2160, 2700))
        verified += "clamp_1080p_aspect"

        val odd = coordinator.buildExportRequest("src", 0, 0, 3, 1, Double.NaN, emptyList(), bitRate = 1)
        assertEquals(2, odd.width)
        assertEquals(2, odd.height)
        assertEquals(30.0, odd.fps, 0.0)
        assertEquals(100_000, odd.bitRate)
        assertEquals(1L, odd.durationUs)
        val audio =
            coordinator.buildExportRequest("src", 0, 10, 100, 50, 999.0, emptyList(), format = ExportFormat.WAV_STEM)
        assertEquals(0, audio.width)
        assertEquals(0, audio.height)
        assertEquals(240.0, audio.fps, 0.0)
        verified += "build_export_request"

        coordinator.snapshotContextProvider = { context }
        coordinator.snapshotProjectProvider = { demoProjectState() }
        val baseRequest = ExportRequest("src", 0, 1_000_000, 1280, 720, 24.0, emptyList())
        val paths =
            runBlocking {
                coordinator.withProjectSnapshot(baseRequest).projectSnapshotPath to
                    coordinator.withProjectSnapshot(baseRequest).projectSnapshotPath
            }
        val (first, second) = paths
        assertNotNull(first)
        assertNotNull(second)
        assertTrue(first != second)
        assertTrue(File(first!!).isFile)
        assertTrue(File(second!!).isFile)
        assertTrue(File(first).name.startsWith("export_snapshot_"))
        verified += "project_snapshot_unique"

        val reference = analyzeEncoding(16)
        assertTrue("reference detected no beats", reference.beatPtsUs.isNotEmpty())
        for (encoding in listOf(8, 24, 32, 4)) {
            val result = analyzeEncoding(encoding)
            assertEquals("beats differ for encoding $encoding", reference.beatPtsUs, result.beatPtsUs)
            assertEquals("bpm differs for encoding $encoding", reference.bpm, result.bpm, 0.0f)
        }
        verified += "pcm_multi_encoding_parity"

        assertEquals(250, BeatDrainLoopPolicy.MAX_IDLE_OUTPUT_CYCLES_AFTER_EOS)
        assertFalse(BeatDrainLoopPolicy.shouldBreakStalledDrain(inputDone = false, idleOutputCycles = 1_000_000))
        assertFalse(BeatDrainLoopPolicy.shouldBreakStalledDrain(inputDone = true, idleOutputCycles = 249))
        assertTrue(BeatDrainLoopPolicy.shouldBreakStalledDrain(inputDone = true, idleOutputCycles = 250))
        assertTrue(
            BeatDrainLoopPolicy.shouldBreakStalledDrain(inputDone = true, idleOutputCycles = 3, maxIdleCycles = 3),
        )
        verified += "drain_loop_policy"

        assertThrows(Throwable::class.java) { StreamingBeatAnalyzer.analyze("/nonexistent/path") }
        verified += "analyzer_error_propagation"

        val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("in-process PSS ${pssKb}KB >= ${pssLimitKb}KB (380 MB)", pssKb in 1 until pssLimitKb)
        verified += "pss_under_380_mb"
        writeMetrics(pssKb)
    }

    /** 4 s stereo click track: 10 ms 1 kHz square bursts at 0.5 amplitude every 500 ms. */
    private fun clickTrack(): FloatArray {
        val frames = sampleRate * 4
        val samples = FloatArray(frames * channels)
        val burst = sampleRate / 100
        var start = 0
        while (start < frames) {
            for (i in 0 until burst) {
                val frame = start + i
                if (frame >= frames) break
                val value = if ((i / 24) % 2 == 0) 0.5f else -0.5f
                for (c in 0 until channels) samples[frame * channels + c] = value
            }
            start += sampleRate / 2
        }
        return samples
    }

    /** Feeds 4 s of the click track through one encoding in mixed-size chunks. */
    private fun analyzeEncoding(encoding: Int): StreamingBeatResult {
        val samples = clickTrack()
        val acc = StreamingBeatAccumulator(sampleRate, channelCount = channels)
        var offset = 0
        while (offset < samples.size) {
            // 24-bit chunks stay a multiple of 3 bytes so samples never split.
            val count = minOf(if (encoding == 24) 732 else 731, samples.size - offset)
            val slice = samples.copyOfRange(offset, offset + count)
            when (encoding) {
                8 -> acc.feedInterleavedPcm8(encode8(slice), count)
                16 -> acc.feedInterleavedPcm16(encode16(slice), count)
                24 -> encode24(slice).let { acc.feedInterleavedPcm24Packed(it, it.size) }
                32 -> acc.feedInterleavedPcm32(encode32(slice), count)
                else -> acc.feedInterleavedPcmFloat(slice, count)
            }
            offset += count
        }
        return acc.finish()
    }

    private fun encode8(samples: FloatArray) =
        ByteArray(samples.size) { i -> ((samples[i] * 128f).toInt().coerceIn(-128, 127) + 128).toByte() }

    private fun encode16(samples: FloatArray) =
        ShortArray(samples.size) { i -> (samples[i] * 32768f).toInt().toShort() }

    private fun encode24(samples: FloatArray): ByteArray {
        val bytes = ByteArray(samples.size * 3)
        for (i in samples.indices) {
            val value = (samples[i] * 8_388_608f).toInt().coerceIn(-8_388_608, 8_388_607)
            bytes[i * 3] = value.toByte()
            bytes[i * 3 + 1] = (value shr 8).toByte()
            bytes[i * 3 + 2] = (value shr 16).toByte()
        }
        return bytes
    }

    private fun encode32(samples: FloatArray) =
        IntArray(samples.size) { i ->
            (samples[i] * 2_147_483_648f)
                .toLong()
                .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                .toInt()
        }

    private fun writeMetrics(pssKb: Int) {
        val outDir = File(context.filesDir, "task026_out").apply { mkdirs() }
        val metrics =
            JSONObject()
                .put("status", "PASS")
                .put("pss_mb", round(pssKb / 1024.0 * 10.0) / 10.0)
                .put("verified_checks", JSONArray(verified))
        File(outDir, "task026_metrics.json").writeText(metrics.toString())
    }
}
