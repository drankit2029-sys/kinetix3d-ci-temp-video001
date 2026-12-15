package com.kinetix3d.render.export

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.OfflineAudioMixer
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream

/**
 * TASK-016 on-device export smoke: real [HardwareExportSession] multi-clip H.264 +
 * WHIP_PAN_BLUR transition + AAC muxing, CQ/VBR fallback, streaming GIF over a reused
 * oversized pixel buffer from [OffscreenDagFrameReader], and image-sequence cancel
 * cleanup. Fixtures land in `files/task016`; exports and `task016_metrics.json` land in
 * `files/task016_out` for host ffprobe proof and the < 380 MB PSS gate.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class Task016ExportSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureDir get() = File(context.filesDir, "task016")
    private val outDir get() = File(context.filesDir, "task016_out").apply { mkdirs() }
    private val clipA get() = File(fixtureDir, "clip_a.mp4")
    private val clipB get() = File(fixtureDir, "clip_b.mp4")

    private val profile =
        DeviceCapabilityProfile(
            tier = HardwareTier.TIER_3,
            maxHwDecoders = 2,
            supportsRgba16f = false,
            supportsAhbZeroCopy = false,
            maxTextureSize = 4096,
            safeVramBudgetMb = 18,
            decodeMatrix = emptyMap(),
        )
    private val comp = CompSettings(width = 640, height = 360, fps = 30.0)

    @Before
    fun requireFixtures() {
        assertTrue("missing fixture: $clipA", clipA.isFile)
        assertTrue("missing fixture: $clipB", clipB.isFile)
        samplePss()
    }

    private fun samplePss() {
        peakPssKb = maxOf(peakPssKb, Debug.getPss().toLong())
    }

    private fun assertPlayableVideo(file: File) {
        assertTrue("missing export: $file", file.isFile && file.length() > 0L)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoTracks = 0
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith("video/")) videoTracks++
            }
            assertTrue("no video track in $file", videoTracks > 0)
        } finally {
            extractor.release()
        }
    }

    private fun transitionGraph(name: String): NodeGraph = BuiltInTransitions.all.first { it.name == name }.graph

    private fun tmpLeftovers(): Int = outDir.listFiles { file -> file.name.endsWith(".tmp") }?.size ?: 0

    private fun le16(
        bytes: ByteArray,
        offset: Int,
    ): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun solidBitmap(color: Int): Bitmap =
        Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    /** Minimal V1 project over clip_a for the offscreen reader (EXP-07). */
    private fun readerState(
        width: Int,
        height: Int,
    ): ProjectState {
        val settings = CompSettings(width = width, height = height, fps = 30.0)
        val clip =
            ClipNode(
                clipId = "a",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 2_000_000L,
                assetId = "asset-a",
            )
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf("a" to clip),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
            )
        val asset =
            MediaAssetDescriptor(
                assetId = "asset-a",
                uri = clipA.absolutePath,
                mimeType = "video/mp4",
                sizeBytes = clipA.length(),
                kind = AssetKind.VIDEO,
            )
        return ProjectState(
            projectId = "task016-smoke",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
            mediaPool = persistentMapOf("asset-a" to asset),
        )
    }

    @Test
    fun s1_multiclip_transition() {
        val target = File(outDir, "multiclip_transition.mp4")
        val plan =
            MultiClipExportTimeline.plan(
                clips =
                    listOf(
                        ExportClipSource(
                            clipId = "a",
                            sourcePath = clipA.absolutePath,
                            timelineInUs = 0L,
                            timelineOutUs = 2_000_000L,
                            trackId = "V1",
                        ),
                        ExportClipSource(
                            clipId = "b",
                            sourcePath = clipB.absolutePath,
                            timelineInUs = 2_000_000L,
                            timelineOutUs = 4_000_000L,
                            trackId = "V1",
                        ),
                    ),
                transitions =
                    listOf(
                        CutTransition(
                            transitionId = "whip",
                            outgoingClipId = "a",
                            incomingClipId = "b",
                            durationUs = 500_000L,
                            nodeGraph = transitionGraph(BuiltInTransitions.WHIP_PAN_BLUR),
                        ),
                    ),
                startUs = 0L,
                rangeUs = 3_000_000L,
            )
        val audioClips =
            plan.audioSegments.map {
                AudioClipSource(
                    clipId = it.clipId,
                    sourcePath = it.sourcePath,
                    timelineInUs = it.timelineStartUs,
                    timelineOutUs = it.timelineEndUs,
                    sourceInUs = it.sourceStartUs,
                    sourceOutUs = it.sourceEndUs,
                )
            }
        val result =
            HardwareExportSession(
                sourcePath = clipA.absolutePath,
                graph = NodeGraph.passthrough(),
                comp = comp,
                profile = profile,
                outputFile = target,
                durationUs = 3_000_000L,
                multiClipPlan = plan,
                audioClips = audioClips,
                audioMixer = OfflineAudioMixer(context = context),
            ).export()
        samplePss()
        assertEquals("exact 90 frames for 3 s at 30 fps", 90, result.frames)
        assertTrue("non-empty MP4", target.isFile && target.length() > 0L)
        assertTrue("muxed audio frames=${result.audioFrames}", result.audioFrames > 0)
        assertEquals("leftover .tmp files", 0, tmpLeftovers())
        multiclipFrames = result.frames
        multiclipAudioFrames = result.audioFrames
    }

    @Test
    fun s2_cq_fallback() {
        val target = File(outDir, "cq_fallback.mp4")
        val result =
            HardwareExportSession(
                sourcePath = clipA.absolutePath,
                graph = NodeGraph.passthrough(),
                comp = comp,
                profile = profile,
                outputFile = target,
                durationUs = 1_000_000L,
                rateControl = RateControlMode.CRF,
            ).export()
        samplePss()
        assertEquals(30, result.frames)
        assertPlayableVideo(target)
        cqFrames = result.frames
    }

    @Test
    fun s3_streaming_reused_buf_gif() {
        val target = File(outDir, "streaming_reused_buf.gif")
        val frameW = 1440
        val frameH = 810
        // ExportForegroundService reuses one oversized pixel buffer per frame.
        val reused = IntArray(frameW * frameH + 4096)
        val reader = OffscreenDagFrameReader(readerState(frameW, frameH), profile, frameW, frameH)
        try {
            val bitmap = checkNotNull(reader.readFrame(500_000L)) { "OffscreenDagFrameReader returned no frame" }
            bitmap.getPixels(reused, 0, frameW, 0, 0, frameW, frameH)
        } finally {
            reader.close()
        }
        val written =
            FileOutputStream(target).use { out ->
                GifExporter().encodeStreaming(
                    width = frameW,
                    height = frameH,
                    frameCount = 5,
                    fps = 10,
                    outputStream = out,
                    frameProvider = { index ->
                        // Same oversized buffer every frame; only the content changes.
                        reused[0] = 0xFF000000.toInt() or (index * 0x102030)
                        reused
                    },
                )
            }
        samplePss()
        val bytes = target.readBytes()
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals("written frames", 5, written)
        assertEquals("clamped width", 1280, le16(bytes, 6))
        assertEquals("clamped height", 720, le16(bytes, 8))
        gifFrames = written
        gifBytes = bytes.size
    }

    @Test
    fun s4_img_seq_cancel() {
        val pngDir = File(outDir, "img_seq")
        pngDir.deleteRecursively()
        val pngs =
            ImageSequenceExporter.export(
                outputDir = pngDir,
                frameCount = 5,
                format = ImageSequenceFormat.PNG,
                frameProvider = { index -> solidBitmap(0xFF000000.toInt() or (index * 0x101010)) },
            )
        samplePss()
        assertEquals(5, pngs.framesWritten)
        assertFalse("unexpected failure: ${pngs.failed}", pngs.failed)
        assertEquals(5, pngs.files.count { it.isFile && it.length() > 0L })

        val cancelDir = File(outDir, "img_seq_cancel")
        cancelDir.deleteRecursively()
        var provided = 0
        val cancelled =
            ImageSequenceExporter.export(
                outputDir = cancelDir,
                frameCount = 5,
                format = ImageSequenceFormat.PNG,
                isCancelled = { provided >= 2 },
                frameProvider = { index ->
                    provided++
                    solidBitmap(0xFF000000.toInt() or (index * 0x101010))
                },
            )
        samplePss()
        assertTrue("mid-run cancel not latched", cancelled.cancelled)
        assertEquals(0, cancelled.framesWritten)
        val leftovers = cancelDir.listFiles { file -> file.name.endsWith(".tmp") || file.name.endsWith(".png") }
        assertEquals("cancel leftovers", 0, leftovers?.size ?: 0)
        pngFrames = pngs.framesWritten
        cancelLeftovers = leftovers?.size ?: 0
    }

    @Test
    fun s5_metrics() {
        samplePss()
        val json =
            """
            {
              "multiclip_frames": $multiclipFrames,
              "multiclip_audio_frames": $multiclipAudioFrames,
              "cq_frames": $cqFrames,
              "gif_frames": $gifFrames,
              "gif_bytes": $gifBytes,
              "png_frames": $pngFrames,
              "cancel_leftovers": $cancelLeftovers,
              "peak_pss_kb": $peakPssKb
            }
            """.trimIndent()
        File(outDir, "task016_metrics.json").writeText(json + "\n")
        assertEquals(90, multiclipFrames)
        assertTrue(multiclipAudioFrames > 0)
        assertTrue(gifFrames > 0)
        assertEquals(0, cancelLeftovers)
    }

    private companion object {
        private var peakPssKb = 0L
        private var multiclipFrames = 0
        private var multiclipAudioFrames = 0
        private var cqFrames = 0
        private var gifFrames = 0
        private var gifBytes = 0
        private var pngFrames = 0
        private var cancelLeftovers = 0
    }
}
