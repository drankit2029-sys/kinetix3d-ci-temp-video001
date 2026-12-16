package com.kinetix3d.ui

import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaFormat
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioFormatDecodeHelper
import com.kinetix3d.media.StreamingTimelineAssembler
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.platform.project.FileArchiveStreamSource
import com.kinetix3d.platform.project.PortableProjectArchive
import com.kinetix3d.render.export.ExportFilePublisher
import com.kinetix3d.render.export.MultiClipExportPlan
import com.kinetix3d.render.export.VideoSegment
import com.kinetix3d.render.export.needsStage3d
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.round

/**
 * TASK-027 hardware smoke: no Compose test rule and no UI-test framework (AVD API <= 36, SM-M366B
 * SDK 37): PCM decode, assembler overlap, atomic publish, dot-ID archive, Stage3D, MediaFormat.
 */
@RunWith(AndroidJUnit4::class)
class Task027HardwareSmokeAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val verified = mutableListOf<String>()
    private val pssLimitKb = 389120 // 380 MB

    @Test
    fun hardwareSafeAudioExportArchiveAndStage3dChecksStayWithinMemoryBound() {
        decodePcm()
        assemblerOverlap()
        publishAtomic()
        archiveRoundTrip()
        stage3dDetection()
        mediaFormatProbe()
        val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("in-process PSS ${pssKb}KB >= ${pssLimitKb}KB (380 MB)", pssKb in 1 until pssLimitKb)
        writeMetrics(pssKb)
    }

    private fun decodePcm() {
        val pcm = byteArrayOf(0, 0x40, 0, 0x80.toByte(), 0xFF.toByte(), 0x7F)
        val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder())
        assertArrayEquals(
            floatArrayOf(0.5f, -1f, 32_767f / 32_768f),
            AudioFormatDecodeHelper.decodePcmBytesToFloats(buffer, 0, pcm.size, 2),
            1e-6f,
        )
        val floats = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder())
        floatArrayOf(0.5f, Float.NaN, Float.POSITIVE_INFINITY, 2f).forEach { floats.putFloat(it) }
        floats.flip()
        assertArrayEquals(
            floatArrayOf(0.5f, 0f, 0f, 1f),
            AudioFormatDecodeHelper.decodePcmBytesToFloats(floats, 0, 16, 4),
            0f,
        )
        verified += "pcm_decode_16bit_float32_sanitized"
    }

    private fun assemblerOverlap() {
        val chunks = ArrayList<FloatArray>()
        val asm = StreamingTimelineAssembler(48_000, 64) { chunks += it.copyOf() }
        asm.beginSegment(0L, 1_000L)
        asm.acceptSegmentBlock(stereo(1_000, 0.8f, -0.6f))
        asm.endSegment()
        asm.beginSegment(940L, 300L)
        asm.acceptSegmentBlock(stereo(300, 0.35f, 0.15f))
        asm.endSegment()
        asm.finish(1_240L)
        assertEquals(1_240L, asm.emittedTimelineFrames)
        val flat = FloatArray(chunks.sumOf { it.size })
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, flat, pos, chunk.size)
            pos += chunk.size
        }
        for (frame in 120 until 940) {
            assertTrue("L @$frame = ${flat[frame * 2]}", flat[frame * 2] > 0f)
            assertTrue("R @$frame = ${flat[frame * 2 + 1]}", flat[frame * 2 + 1] < 0f)
        }
        verified += "assembler_overlap_sync_stereo"
    }

    private fun stereo(
        frames: Int,
        left: Float,
        right: Float,
    ) = FloatArray(frames * 2) { if (it % 2 == 0) left else right }

    private fun publishAtomic() {
        val root = File(context.cacheDir, "task027_publish").apply { deleteRecursively() }
        root.mkdirs()
        val existing = File(root, "export.mp4").apply { writeText("previous") }
        assertThrows(IllegalArgumentException::class.java) {
            ExportFilePublisher.publishAtomic(File(root, "missing.tmp"), existing)
        }
        assertEquals("previous", existing.readText())
        val sourceDir = File(root, "source").apply { mkdirs() }
        val targetDir = File(root, "target").apply { mkdirs() }
        val partial = File(sourceDir, "export.mp4.tmp").apply { writeText("fresh-bytes") }
        val output = File(targetDir, "export.mp4").apply { writeText("stale") }
        ExportFilePublisher.publishAtomic(partial, output)
        assertEquals("fresh-bytes", output.readText())
        assertFalse(partial.exists())
        assertTrue(targetDir.listFiles().orEmpty().none { it.name.contains(".staging.") })
        val sameDirOutput = File(targetDir, "same.mp4")
        ExportFilePublisher.publishAtomic(
            File(targetDir, "same.mp4.tmp").apply { writeText("same-dir") },
            sameDirOutput,
        )
        assertEquals("same-dir", sameDirOutput.readText())
        verified += "publish_atomic_guard_cross_dir"
    }

    private fun archiveRoundTrip() {
        val dir = File(context.cacheDir, "task027_archive").apply { deleteRecursively() }
        dir.mkdirs()
        val one = File(dir, "one").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val two = File(dir, "two.mp4").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
        val state =
            demoProjectState().copy(
                mediaPool =
                    persistentMapOf(
                        "clip.v1" to MediaAssetDescriptor("clip.v1", "content://one", "video/mp4", 3L, AssetKind.VIDEO),
                        "clip.v2" to MediaAssetDescriptor("clip.v2", "content://two", "video/mp4", 4L, AssetKind.VIDEO),
                    ),
            )
        val out = ByteArrayOutputStream()
        PortableProjectArchive.exportArchiveToStream(
            projectState = state,
            mediaSourcesByAssetId =
                mapOf("clip.v1" to FileArchiveStreamSource(one), "clip.v2" to FileArchiveStreamSource(two)),
            outputStream = out,
        )
        val imported =
            PortableProjectArchive.importArchiveFromStream(
                ByteArrayInputStream(out.toByteArray()),
                File(dir, "imported"),
            )
        assertEquals(setOf("clip.v1", "clip.v2"), imported.extractedMediaByAssetId.keys)
        val pool = imported.projectState.mediaPool
        for (id in listOf("clip.v1", "clip.v2")) {
            val extractedPath = imported.extractedMediaByAssetId.getValue(id).absolutePath
            assertEquals(extractedPath, pool.getValue(id).uri)
        }
        verified += "archive_dot_id_round_trip"
    }

    private fun stage3dDetection() {
        val s3d = Stage3DAndSimSchemas.STAGE3D_ID
        val stage = NodeGraph(nodes = persistentMapOf("s3d" to GraphNode(nodeId = "s3d", schemaId = s3d)))

        fun segment(graph: NodeGraph) =
            VideoSegment(
                clipId = "c1",
                sourcePath = "/sdcard/original.mp4",
                timelineStartUs = 0L,
                timelineEndUs = 1_000_000L,
                outputStartUs = 0L,
                outputEndUs = 1_000_000L,
                sourceStartUs = 0L,
                sourceEndUs = 1_000_000L,
                sourceWidth = 1920,
                sourceHeight = 1080,
                reversed = false,
                trackId = "V1",
                nodeGraph = graph,
            )
        val plan = MultiClipExportPlan(0L, 1_000_000L, listOf(segment(stage)), emptyList(), emptyList())
        assertTrue(needsStage3d(NodeGraph(), null, plan))
        assertFalse(needsStage3d(NodeGraph(), null, plan.copy(videoSegments = listOf(segment(NodeGraph())))))
        verified += "needs_stage3d_multiclip"
    }

    private fun mediaFormatProbe() {
        val format = MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2)
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, AudioFormatDecodeHelper.resolvePcmEncoding(format))
        assertEquals(
            AudioFormat.ENCODING_PCM_FLOAT,
            AudioFormatDecodeHelper.resolvePcmEncoding(AudioFormat.ENCODING_PCM_FLOAT),
        )
        val minBuffer =
            AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        assertTrue(minBuffer > 0)
        verified += "mediaformat_pcm_encoding_audiotrack"
    }

    private fun writeMetrics(pssKb: Int) {
        verified += "pss_under_380_mb"
        val outDir = File(context.filesDir, "task027_out").apply { mkdirs() }
        val metrics =
            JSONObject()
                .put("status", "PASS")
                .put("pss_mb", round(pssKb / 1024.0 * 10.0) / 10.0)
                .put("verified_checks", JSONArray(verified))
        File(outDir, "task027_metrics.json").writeText(metrics.toString())
    }
}
