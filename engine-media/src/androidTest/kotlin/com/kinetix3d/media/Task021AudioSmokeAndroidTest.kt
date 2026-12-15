package com.kinetix3d.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AudioBusSpec
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * TASK-021 WS-C on-device audio smoke: a synthetic AAC fixture (generated
 * in-test with MediaCodec + MediaMuxer, never a WAV) drives
 * [TimelineAudioPlayback] start -> pause -> start -> stop, [OfflineAudioMixer]
 * and the reversed [StreamingMultiTrackMixer] read path (persistent codec, no
 * per-chunk codec churn). Writes `task021_audio_metrics.json` for host-side
 * PSS verification.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task021AudioSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val outDir get() = File(context.filesDir, "task021_out").apply { mkdirs() }

    private val fixture by lazy { generateAacFixture() }

    @get:Rule
    val errorWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                errorCount++
            }
        }

    @After
    fun writeMetrics() {
        // Single-line JSON: logcat splits multi-line entries, and the AVD gate
        // parses the marker payload from one logcat line (marker_json()).
        val json =
            JSONObject()
                .put("abi_version", runCatching { KinetixAudioNative.abiVersion() }.getOrDefault(-1))
                .put("native_loaded", KinetixAudioNative.isNativeLoaded)
                .put("peak_pss_kb", peakPssKb)
                .put("errors", errorCount)
                .put("offline_frames", offlineFrames)
                .put("offline_peak", offlinePeak)
                .put("reversed_frames", reversedFrames)
                .put("reversed_peak", reversedPeak)
                .put("timeline_resumed", timelineResumed)
                .toString()
        File(outDir, "task021_audio_metrics.json").writeText(json + "\n")
        Log.i(TAG, "TASK021_AUDIO_METRICS $json")
    }

    private fun newPlan(clip: ClipMixEntry): TimelineAudioMixPlan =
        TimelineAudioMixPlan(
            listOf(TrackMixEntry("A1", "A1", AudioBusSpec(), listOf(clip))),
            MasterDspConfig(),
        )

    private fun clip(
        id: String,
        fixtureFile: File,
        timelineUs: Long,
        sourceUs: Long,
        reversed: Boolean = false,
    ): ClipMixEntry =
        ClipMixEntry(
            clipId = id,
            trackId = "A1",
            sourcePath = fixtureFile.absolutePath,
            timelineInUs = 0L,
            timelineOutUs = timelineUs,
            sourceInUs = 0L,
            sourceOutUs = sourceUs,
            reversed = reversed,
        )

    @Test
    fun a1TimelinePlaybackStartPauseStartStopDoesNotHang() {
        val plan = newPlan(clip("tone", fixture, timelineUs = 1_000_000L, sourceUs = 1_000_000L))
        val playback = TimelineAudioPlayback(plan, context)
        val callerPriority = Process.getThreadPriority(Process.myTid())
        val startedAt = System.nanoTime()
        try {
            playback.start(0L)
            assertTrue("playback must become active", waitForActive(playback))
            playback.pause()
            Thread.sleep(50L)
            assertFalse("paused playback is not active", playback.isActive())
            playback.start(250_000L)
            timelineResumed = waitForActive(playback)
            assertTrue("pause -> start must resume playback (no deadlock)", timelineResumed)
            assertEquals(
                "caller thread priority must be unchanged",
                callerPriority,
                Process.getThreadPriority(Process.myTid()),
            )
        } finally {
            playback.stop()
            peakPssKb = maxOf(peakPssKb, Debug.getPss())
        }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue("start/pause/start/stop took ${elapsedMs}ms (hang?)", elapsedMs < 15_000L)
    }

    @Test
    fun a2OfflineMixerDecodesAacFixture() {
        val mixer = OfflineAudioMixer(context = context)
        var frames = 0L
        var peak = 0f
        mixer.mixClip(
            sourcePath = fixture.absolutePath,
            rangeUs = 800_000L,
            gain = 1f,
            sourceInUs = 0L,
        ) { block ->
            frames += block.size / OFFLINE_OUTPUT_CHANNELS
            for (sample in block) {
                if (sample.isFinite()) peak = maxOf(peak, abs(sample))
            }
        }
        offlineFrames = frames
        offlinePeak = peak
        peakPssKb = maxOf(peakPssKb, Debug.getPss())
        assertTrue("offline decoded frames=$frames", frames > 0L)
        assertTrue("offline peak=$peak", peak > 0.01f)
    }

    @Test
    fun a3ReversedStreamingMixDecodesWithoutCodecChurn() {
        val entry = clip("rev", fixture, timelineUs = 1_000_000L, sourceUs = 1_000_000L, reversed = true)
        val mixer =
            StreamingMultiTrackMixer(
                newPlan(entry),
                readerFactory = { e -> MediaClipBlockReader(e, boundedFirstFrameWait = true, context = context) },
            )
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        val stepUs = StreamingMultiTrackMixer.BLOCK_FRAMES * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
        var frames = 0L
        var peak = 0f
        try {
            for (blockIndex in 0 until 24) {
                val n = mixer.renderBlock(blockIndex * stepUs, out)
                frames += n
                for (i in 0 until n * 2) {
                    if (out[i].isFinite()) peak = maxOf(peak, abs(out[i]))
                }
            }
        } finally {
            mixer.close()
            peakPssKb = maxOf(peakPssKb, Debug.getPss())
        }
        reversedFrames = frames
        reversedPeak = peak
        assertTrue("reversed frames=$frames", frames > 0L)
        assertTrue("reversed peak=$peak", peak > 0.01f)
    }

    @Test
    fun z9MetricsAndPssBudget() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss())
        assertTrue("native audio core must load on device", KinetixAudioNative.isNativeLoaded)
        assertEquals(4, KinetixAudioNative.abiVersion())
        assertEquals("no test errors may be recorded", 0, errorCount)
        assertTrue("peak PSS $peakPssKb KB must stay < 389120 KB", peakPssKb < 389_120L)
    }

    private fun waitForActive(
        playback: TimelineAudioPlayback,
        timeoutMs: Long = 5_000L,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (playback.isActive()) return true
            Thread.sleep(10L)
        }
        return playback.isActive()
    }

    /**
     * Generates a short stereo AAC .m4a in the app cache: a 440 Hz tone encoded
     * with MediaCodec and muxed with MediaMuxer (44.1 kHz source, so the decode
     * paths also exercise 44.1 -> 48 kHz resampling).
     */
    private fun generateAacFixture(): File {
        val file = File(context.cacheDir, "task021_tone.m4a")
        if (file.isFile && file.length() > 0L) return file
        file.delete()
        val sampleRate = 44_100
        val channels = 2
        val totalFrames = sampleRate * 3 / 2 // 1.5 s
        val format =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = MediaCodec.BufferInfo()
            var framesFed = 0L
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = encoder.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val buf = encoder.getInputBuffer(inIndex)
                        val ptsUs = framesFed * 1_000_000L / sampleRate
                        val frames =
                            if (buf == null) {
                                0
                            } else {
                                minOf((buf.capacity() / (channels * 2)).toLong(), totalFrames - framesFed).toInt()
                            }
                        if (buf == null || frames <= 0) {
                            encoder.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                ptsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val shorts = ShortArray(frames * channels)
                            for (f in 0 until frames) {
                                val t = (framesFed + f).toDouble() / sampleRate
                                val s = ((0.4 * sin(2.0 * PI * 440.0 * t)).toFloat() * 32767f).toInt().toShort()
                                shorts[f * 2] = s
                                shorts[f * 2 + 1] = s
                            }
                            buf.clear()
                            buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(shorts)
                            buf.position(0)
                            buf.limit(shorts.size * 2)
                            encoder.queueInputBuffer(inIndex, 0, shorts.size * 2, ptsUs, 0)
                            framesFed += frames
                        }
                    }
                }
                val outIndex = encoder.dequeueOutputBuffer(info, 10_000L)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    trackIndex = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (outIndex >= 0) {
                    val encoded = encoder.getOutputBuffer(outIndex)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (encoded != null && info.size > 0 && muxerStarted) {
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIndex, encoded, info)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        return file
    }

    private companion object {
        private const val TAG = "TASK021_AUDIO_METRICS"

        private var peakPssKb = 0L
        private var errorCount = 0
        private var offlineFrames = 0L
        private var offlinePeak = 0f
        private var reversedFrames = 0L
        private var reversedPeak = 0f
        private var timelineResumed = false
    }
}
