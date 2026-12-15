package com.kinetix3d.render.export

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.BlendModeMapper
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-016 WS-A: EXP-01..10 pure-JVM hardening tests (22 total). */
class Task016ExportHardeningTest {
    private fun squaredRgbDistance(
        a: Int,
        b: Int,
    ): Int {
        val dr = ((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)
        val dg = ((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db
    }

    private fun modeIdOf(kind: TransitionKind): String =
        when (kind) {
            TransitionKind.CROSS_DISSOLVE -> "copy_background"
            TransitionKind.WHIP_PAN_BLUR -> "directional_motion"
            TransitionKind.ZOOM_SPIN -> "radial_spin"
            TransitionKind.GLITCH_SLICE -> "wave_slice_tear"
            TransitionKind.LUMA_WIPE -> "luma"
            TransitionKind.FLASH_BLOOM -> "optical_mip"
            TransitionKind.RGB_SPLIT_CUT -> "rgb_split"
            TransitionKind.PAGE_PEEL -> "page_peel"
        }

    private fun transitionOverlap(kind: TransitionKind): TransitionOverlap =
        TransitionOverlap(
            transitionId = "t-${kind.name}",
            outgoingClipId = "a",
            incomingClipId = "b",
            cutUs = 500_000L,
            outputStartUs = 0L,
            outputEndUs = 1_000_000L,
            timelineStartUs = 0L,
            timelineEndUs = 1_000_000L,
            handlePolicy = HandlePolicy.OVERLAP_HANDLES,
            alignment = 0.5f,
            durationUs = 1_000_000L,
            nodeGraph =
                NodeGraph(
                    nodes =
                        persistentMapOf(
                            "fx" to GraphNode(nodeId = "fx", schemaId = "kinetix.transition", modeId = modeIdOf(kind)),
                        ),
                ),
        )

    private fun exportClip(
        id: String,
        inUs: Long,
        outUs: Long,
        trackId: String = "V1",
        trackOrder: Int = 1,
    ): ExportClipSource =
        ExportClipSource(
            clipId = id,
            sourcePath = "/sdcard/DCIM/original_$id.mp4",
            timelineInUs = inUs,
            timelineOutUs = outUs,
            trackId = trackId,
            trackOrder = trackOrder,
        )

    private fun tempDir(): File =
        java.nio.file.Files
            .createTempDirectory("task016-export")
            .toFile()

    private fun readShortLe(
        bytes: ByteArray,
        offset: Int,
    ): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    @Test
    fun `EXP-01 median cut quantizer preserves dominant color weights across 512 colors`() {
        val dominant = 0xFF2C2896.toInt()
        val background = IntArray(511) { i -> (0xFF shl 24) or (((i * 37) and 0xFF) shl 8) or ((i * 91) and 0xFF) }
        val dominantFrame = IntArray(10_000) { dominant }
        val palette =
            MedianCutQuantizer.quantize(
                frames = listOf(dominantFrame, background),
                pixelsPerFrame = dominantFrame.size + background.size,
                maxColors = 8,
            )
        val closest = palette.minOf { squaredRgbDistance(it, dominant) }
        assertTrue(closest <= 100, "dominant color must survive (closest sq-dist=$closest)")
    }

    @Test
    fun `EXP-01 median cut quantizer palette average favors high count color over single outlier`() {
        val high = 0xFF2C2896.toInt()
        val outliers = intArrayOf(0xFF46C0A4.toInt(), 0xFF921494.toInt(), 0xFF17C0CC.toInt())
        val frame = IntArray(10_003) { i -> if (i < 10_000) high else outliers[i - 10_000] }
        val palette = MedianCutQuantizer.quantize(listOf(frame), frame.size, maxColors = 2)
        val closest = palette.minOf { squaredRgbDistance(it, high) }
        assertTrue(closest <= 100, "high-count color must dominate its box average (closest=$closest)")
    }

    @Test
    fun `EXP-02 muxer gate markTrackUnavailable unblocks video start when audio unavailable`() {
        val gate = ExportMuxerGate().apply { expect(video = true, audio = true) }
        assertEquals(MuxerStartDecision.WAIT, gate.onTrackAdded(MuxTrackKind.VIDEO, 0))
        assertFalse(gate.isStarted())
        assertEquals(MuxerStartDecision.START, gate.markTrackUnavailable(MuxTrackKind.AUDIO))
        gate.markStarted()
        assertTrue(gate.canWrite(MuxTrackKind.VIDEO))
        assertFalse(gate.canWrite(MuxTrackKind.AUDIO))
        assertTrue(gate.isTrackUnavailable(MuxTrackKind.AUDIO))
        assertFalse(gate.isTrackUnavailable(MuxTrackKind.VIDEO))
    }

    @Test
    fun `EXP-02 muxer gate markTrackUnavailable after start returns ALREADY_STARTED`() {
        val gate = ExportMuxerGate().apply { expect(video = true, audio = true) }
        gate.onTrackAdded(MuxTrackKind.VIDEO, 0)
        gate.markTrackUnavailable(MuxTrackKind.AUDIO)
        gate.markStarted()
        assertEquals(MuxerStartDecision.ALREADY_STARTED, gate.markTrackUnavailable(MuxTrackKind.AUDIO))
        assertEquals(MuxerStartDecision.ALREADY_STARTED, gate.markTrackUnavailable(MuxTrackKind.VIDEO))
        assertFalse(gate.hasTrack(MuxTrackKind.AUDIO))
    }

    @Test
    fun `EXP-02 muxer gate prevents duplicate track add after started`() {
        val gate = ExportMuxerGate().apply { expect(video = true, audio = true) }
        gate.onTrackAdded(MuxTrackKind.VIDEO, 0)
        gate.markTrackUnavailable(MuxTrackKind.AUDIO)
        gate.markStarted()
        // Mirror of ExportMuxerController's addTrack guard: never after start,
        // never for an already-unavailable track.
        val mayAddAudio =
            !gate.hasTrack(MuxTrackKind.AUDIO) && !gate.isStarted() && !gate.isTrackUnavailable(MuxTrackKind.AUDIO)
        assertFalse(mayAddAudio)
        assertEquals(MuxerStartDecision.ALREADY_STARTED, gate.onTrackAdded(MuxTrackKind.AUDIO, 1))
        assertFalse(gate.hasTrack(MuxTrackKind.AUDIO))
        assertEquals(0, gate.trackIndex(MuxTrackKind.VIDEO))
    }

    @Test
    fun `EXP-02 muxer gate tracks unavailable per kind and resets on expect`() {
        val gate = ExportMuxerGate().apply { expect(video = true, audio = true) }
        assertEquals(MuxerStartDecision.WAIT, gate.markTrackUnavailable(MuxTrackKind.AUDIO))
        assertTrue(gate.isTrackUnavailable(MuxTrackKind.AUDIO))
        assertFalse(gate.isTrackUnavailable(MuxTrackKind.VIDEO))
        // Re-declaring expectations resets both unavailable flags.
        gate.expect(video = true, audio = true)
        assertFalse(gate.isTrackUnavailable(MuxTrackKind.AUDIO))
        assertFalse(gate.isTrackUnavailable(MuxTrackKind.VIDEO))
        assertEquals(MuxerStartDecision.WAIT, gate.markTrackUnavailable(MuxTrackKind.VIDEO))
        assertEquals(MuxerStartDecision.START, gate.onTrackAdded(MuxTrackKind.AUDIO, 0))
    }

    @Test
    fun `EXP-03 all eight transition kinds have monotonic mixAlpha from 0 to 1`() {
        for (kind in TransitionKind.entries) {
            val overlap = transitionOverlap(kind)
            val samples =
                listOf(0L, 100_000L, 250_000L, 400_000L, 500_000L, 600_000L, 750_000L, 900_000L, 1_000_000L)
                    .map { TransitionPlanEvaluator.evaluate(overlap, it).mixAlpha }
            assertEquals(0f, samples.first(), "start $kind")
            assertEquals(1f, samples.last(), "end $kind")
            for (i in 1 until samples.size) {
                assertTrue(samples[i] >= samples[i - 1], "$kind mixAlpha must be non-decreasing")
            }
        }
    }

    @Test
    fun `EXP-03 peak transitions keep midPeak effect, mixAlpha reaches 1, FLASH_BLOOM call continuous at midpoint`() {
        val peakKinds =
            listOf(
                TransitionKind.WHIP_PAN_BLUR,
                TransitionKind.ZOOM_SPIN,
                TransitionKind.GLITCH_SLICE,
                TransitionKind.RGB_SPLIT_CUT,
            )
        for (kind in peakKinds) {
            val overlap = transitionOverlap(kind)
            val mid = TransitionPlanEvaluator.evaluate(overlap, 500_000L)
            assertEquals(1f, mid.effectIntensity, 1e-4f, "$kind midPeak effect")
            assertEquals(0.5f, mid.mixAlpha, 1e-4f, "$kind mid mix")
            val end = TransitionPlanEvaluator.evaluate(overlap, 1_000_000L)
            assertEquals(1f, end.mixAlpha, 1e-4f, "$kind end mix")
            assertEquals(0f, end.effectIntensity, 1e-4f, "$kind end effect")
        }
        val flash = transitionOverlap(TransitionKind.FLASH_BLOOM)
        val before = resolveCompositeCall(TransitionPlanEvaluator.evaluate(flash, 499_000L))
        val atMid = resolveCompositeCall(TransitionPlanEvaluator.evaluate(flash, 500_000L))
        assertFalse(before.swapBaseAndOverlay)
        assertTrue(before.opacity > 0.99f)
        assertTrue(atMid.swapBaseAndOverlay)
        assertTrue(atMid.opacity > 0.99f)
        assertEquals(BlendModeMapper.MODE_ADD, atMid.blendMode)
        val start = resolveCompositeCall(TransitionPlanEvaluator.evaluate(flash, 0L))
        assertEquals(0f, start.opacity, 1e-4f)
        assertFalse(start.swapBaseAndOverlay)
        val end = resolveCompositeCall(TransitionPlanEvaluator.evaluate(flash, 1_000_000L))
        assertEquals(0f, end.opacity, 1e-4f)
        assertTrue(end.swapBaseAndOverlay)
    }

    @Test
    fun `EXP-03 cross dissolve luma wipe and page peel keep linear mixAlpha`() {
        for (kind in listOf(TransitionKind.CROSS_DISSOLVE, TransitionKind.LUMA_WIPE, TransitionKind.PAGE_PEEL)) {
            val overlap = transitionOverlap(kind)
            for (t in listOf(0L, 250_000L, 500_000L, 750_000L, 1_000_000L)) {
                val params = TransitionPlanEvaluator.evaluate(overlap, t)
                assertEquals(params.progress, params.mixAlpha, 1e-6f, "$kind @ $t")
            }
        }
    }

    @Test
    fun `EXP-04 rate control mode CQ VBR CBR map to expected Android bitrate modes`() {
        assertEquals(0, RateControlMode.BITRATE_MODE_CQ)
        assertEquals(1, RateControlMode.BITRATE_MODE_VBR)
        assertEquals(2, RateControlMode.BITRATE_MODE_CBR)
        assertEquals(RateControlMode.BITRATE_MODE_CQ, RateControlMode.CRF.toBitrateMode())
        assertEquals(RateControlMode.BITRATE_MODE_VBR, RateControlMode.VBR.toBitrateMode())
        assertEquals(RateControlMode.BITRATE_MODE_CBR, RateControlMode.CBR.toBitrateMode())
    }

    @Test
    fun `EXP-06 cut boundary ranged export omits dangling transition overlap when outgoing absent`() {
        val clips = listOf(exportClip("a", 0L, 2_000_000L), exportClip("b", 2_000_000L, 4_000_000L))
        val transition = CutTransition("t1", "a", "b", durationUs = 400_000L)
        // Window [2.1s, 3.0s] intersects the overlap tail but not clip a.
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 2_100_000L, rangeUs = 900_000L)
        assertEquals(listOf("b"), plan.videoSegments.map { it.clipId })
        assertTrue(plan.transitions.isEmpty(), "dangling outgoing must be omitted")
    }

    @Test
    fun `EXP-06 cut boundary ranged export omits dangling transition overlap when incoming absent`() {
        val clips = listOf(exportClip("a", 0L, 2_000_000L), exportClip("b", 2_000_000L, 4_000_000L))
        val transition = CutTransition("t1", "a", "b", durationUs = 400_000L)
        // Window [1.0s, 1.9s] intersects the overlap head but not clip b.
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 1_000_000L, rangeUs = 900_000L)
        assertEquals(listOf("a"), plan.videoSegments.map { it.clipId })
        assertTrue(plan.transitions.isEmpty(), "dangling incoming must be omitted")
    }

    @Test
    fun `EXP-06 cut boundary ranged export keeps V2 overlay active when transition absent`() {
        val clips =
            listOf(
                exportClip("a", 0L, 2_000_000L),
                exportClip("b", 2_000_000L, 4_000_000L),
                exportClip("v2", 0L, 4_000_000L, trackId = "V2", trackOrder = 2),
            )
        val transition = CutTransition("t1", "a", "b", durationUs = 400_000L)
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 2_100_000L, rangeUs = 900_000L)
        assertTrue(plan.transitions.isEmpty())
        val ordered =
            MultiClipExportTimeline
                .activeSegmentsAt(plan, 100_000L)
                .sortedWith(compareBy({ it.trackOrder }, { it.timelineStartUs }, { it.clipId }))
        assertEquals(listOf("b", "v2"), ordered.map { it.clipId })
        assertEquals("v2", resolveOverlaySegment(transitionPair = null, ordered = ordered)?.clipId)
    }

    @Test
    fun `EXP-06 full overlap inside ranged export retains both transition participants`() {
        val clips = listOf(exportClip("a", 0L, 2_000_000L), exportClip("b", 2_000_000L, 4_000_000L))
        val transition = CutTransition("t1", "a", "b", durationUs = 500_000L, alignment = 0.5f)
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 1_800_000L, rangeUs = 400_000L)
        val overlap = plan.transitions.single()
        assertEquals("a", overlap.outgoingClipId)
        assertEquals("b", overlap.incomingClipId)
        val active = MultiClipExportTimeline.activeSegmentsAt(plan, 200_000L)
        assertEquals(setOf("a", "b"), active.map { it.clipId }.toSet())
    }

    @Test
    fun `EXP-07 fromProjectState preserves timeRemap nodeGraph blendMode trackOrder and freezeFrame`() {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        val remap = TimeRemapSpec.ConstantRate(2f)
        val clipGraph = NodeGraph(nodes = persistentMapOf("fx" to GraphNode(nodeId = "fx", schemaId = "kinetix.color")))
        val freeze =
            ClipNode(
                clipId = "freeze",
                trackId = "V2",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                sourceInUs = 500_000L,
                sourceOutUs = 500_000L,
                assetId = "asset-1",
                timeRemap = remap,
                nodeGraph = clipGraph,
                blendMode = BlendMode.MULTIPLY,
            )
        val normal =
            ClipNode(
                clipId = "normal",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 1_000_000L,
                assetId = "asset-1",
            )
        val comp =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf("freeze" to freeze, "normal" to normal),
                tracks = persistentListOf(TrackNode("V2", TrackType.VIDEO), TrackNode("V1", TrackType.VIDEO)),
            )
        val state =
            ProjectState(
                projectId = "p",
                settings = settings,
                compositions = persistentMapOf("main" to comp),
                activeCompId = "main",
                mediaPool =
                    persistentMapOf(
                        "asset-1" to
                            MediaAssetDescriptor(
                                assetId = "asset-1",
                                uri = "/sdcard/DCIM/original.mp4",
                                mimeType = "video/mp4",
                                sizeBytes = 1L,
                                kind = AssetKind.VIDEO,
                                width = 1920,
                                height = 1080,
                            ),
                    ),
            )
        val plan = MultiClipExportTimeline.fromProjectState(state, startUs = 0L, rangeUs = 1_000_000L)
        val freezeSeg = plan.videoSegments.single { it.clipId == "freeze" }
        assertEquals(remap, freezeSeg.timeRemap)
        assertEquals(clipGraph, freezeSeg.nodeGraph)
        assertEquals(BlendMode.MULTIPLY, freezeSeg.blendMode)
        // Canonical V<n> order despite the top-to-bottom [V2, V1] UI list.
        assertEquals(2, freezeSeg.trackOrder)
        assertEquals(1, plan.videoSegments.single { it.clipId == "normal" }.trackOrder)
        assertTrue(freezeSeg.isFreezeFrame)
    }

    @Test
    fun `EXP-08 streaming GIF downscales oversized reused pixel buffer without skipping scale`() {
        val srcW = 1440
        val srcH = 810
        val exact = IntArray(srcW * srcH)
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        for (y in 0 until srcH) {
            for (x in 0 until srcW) exact[y * srcW + x] = if (x < srcW / 2) red else blue
        }
        // ExportForegroundService reuses one buffer larger than the source frame.
        val reused = IntArray(srcW * srcH + 4096)
        System.arraycopy(exact, 0, reused, 0, exact.size)

        fun encode(buffer: IntArray): ByteArray {
            val stream = ByteArrayOutputStream()
            val written =
                GifExporter().encodeStreaming(
                    width = srcW,
                    height = srcH,
                    frameCount = 1,
                    fps = 10,
                    outputStream = stream,
                    frameProvider = { buffer },
                )
            assertEquals(1, written)
            return stream.toByteArray()
        }
        val exactBytes = encode(exact)
        val reusedBytes = encode(reused)
        assertEquals("GIF89a", String(exactBytes, 0, 6, Charsets.US_ASCII))
        // The oversized reused buffer must produce the same 1280x720 downscale
        // as an exactly-sized buffer; skipping the scale yields different pixels.
        assertTrue(exactBytes.contentEquals(reusedBytes), "oversized reused buffer must be downscaled identically")
        assertEquals(1280, readShortLe(exactBytes, 6))
        assertEquals(720, readShortLe(exactBytes, 8))
    }

    @Test
    fun `EXP-08 streaming GIF output matches batch encode dimensions and valid GIF89a header`() {
        val frames =
            List(3) { i ->
                IntArray(32 * 32) { j -> if ((j + i * 7) % 3 == 0) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
            }
        val batch = GifExporter().encode(frames, 32, 32, fps = 10.0)
        val stream = ByteArrayOutputStream()
        val written = GifExporter().encodeStreaming(32, 32, 3, 10, stream, frameProvider = { frames[it] })
        assertEquals(3, written)
        val bytes = stream.toByteArray()
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals(batch.width, readShortLe(bytes, 6))
        assertEquals(batch.height, readShortLe(bytes, 8))
        assertEquals(0x3B.toByte(), bytes.last())
    }

    @Test
    fun `EXP-09 exportWithWriter late cancellation reports cancelled true and leaves zero files`() {
        val dir = tempDir()
        try {
            var calls = 0
            val result =
                ImageSequenceExporter.exportWithWriter(
                    outputDir = dir,
                    frameCount = 5,
                    format = ImageSequenceFormat.PNG,
                    // Cancellation flips only after the 4th frame was written.
                    isCancelled = { calls >= 4 },
                    writeFrameToFile = { _, tmp ->
                        calls++
                        tmp.writeText("frame-$calls")
                        true
                    },
                )
            assertTrue(result.cancelled)
            assertFalse(result.failed)
            assertEquals(0, result.framesWritten)
            assertTrue(result.files.isEmpty())
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `EXP-09 ImageSequenceExporter exportWithWriter distinguishes io failure from cancellation via failed flag`() {
        val dir = tempDir()
        try {
            val result =
                ImageSequenceExporter.exportWithWriter(
                    outputDir = dir,
                    frameCount = 4,
                    format = ImageSequenceFormat.PNG,
                ) { index, tmp ->
                    tmp.writeText("partial-$index")
                    index != 2
                }
            assertFalse(result.cancelled)
            assertTrue(result.failed)
            assertEquals(0, result.framesWritten)
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `EXP-09 ImageSequenceExporter exportWithWriter zero frameCount succeeds with empty list and not cancelled`() {
        val dir = tempDir()
        try {
            val result =
                ImageSequenceExporter.exportWithWriter(dir, 0, ImageSequenceFormat.PNG) { _, _ ->
                    error("writer must not run for zero frames")
                }
            assertFalse(result.cancelled)
            assertFalse(result.failed)
            assertEquals(0, result.framesWritten)
            assertTrue(result.files.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `EXP-10 ExportRangePolicy frameCount rounds fractional durations accurately without off by one`() {
        // 999_999 us @ 30 fps = 29.99997 frames: truncation dropped one.
        assertEquals(30, ExportRangePolicy.frameCount(999_999L, 30.0))
        // 1_000_000 us @ 29.97 fps = 29.97 frames: truncation dropped one.
        assertEquals(30, ExportRangePolicy.frameCount(1_000_000L, 29.97))
        assertEquals(15, ExportRangePolicy.frameCount(500_000L, 30.0))
    }

    @Test
    fun `EXP-10 ExportRangePolicy frameCount preserves exact 60 frames for 2s at 30fps and minimum 1`() {
        assertEquals(60, ExportRangePolicy.frameCount(2_000_000L, 30.0))
        assertEquals(1, ExportRangePolicy.frameCount(0L, 30.0))
        assertEquals(1, ExportRangePolicy.frameCount(1L, 30.0))
        assertEquals(1, ExportRangePolicy.frameCount(10_000L, 1.0))
    }
}
