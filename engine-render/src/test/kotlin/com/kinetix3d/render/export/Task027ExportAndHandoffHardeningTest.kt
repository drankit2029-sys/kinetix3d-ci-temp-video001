package com.kinetix3d.render.export

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.Stage3DAndSimSchemas
import kotlinx.collections.immutable.persistentMapOf
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-027 WS-2: offscreen handoff planning, atomic publish and Stage3D detection. */
class Task027ExportAndHandoffHardeningTest {
    private fun tempDir(): File = Files.createTempDirectory("task027-export").toFile()

    private fun stage3dGraph(): NodeGraph =
        NodeGraph(
            nodes =
                persistentMapOf(
                    "s3d" to GraphNode(nodeId = "s3d", schemaId = Stage3DAndSimSchemas.STAGE3D_ID),
                ),
        )

    private fun segment(graph: NodeGraph): VideoSegment =
        VideoSegment(
            clipId = "clip-1",
            sourcePath = "/sdcard/DCIM/original.mp4",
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

    @Test
    fun `tier3 opaque overlay plans sequential overlay`() {
        val path =
            planOffscreenReadPath(
                hasTransitionPair = false,
                hasOverlay = true,
                maxActiveDecoders = 1,
                hasAuxiliaryFbos = true,
                isOpaqueExport = true,
            )
        assertEquals(OffscreenReadPath.TIER3_OVERLAY_SEQUENTIAL, path)
    }

    @Test
    fun `tier3 non opaque overlay is rejected instead of sequential overlay`() {
        val path =
            planOffscreenReadPath(
                hasTransitionPair = false,
                hasOverlay = true,
                maxActiveDecoders = 1,
                hasAuxiliaryFbos = true,
                isOpaqueExport = false,
            )
        assertEquals(OffscreenReadPath.TIER3_ALPHA_OVERLAY_UNSUPPORTED, path)
    }

    @Test
    fun `exhausted auxiliary fbos fail loudly for transitions and tier3 overlays`() {
        assertEquals(
            OffscreenReadPath.FBO_EXHAUSTED_FAIL,
            planOffscreenReadPath(
                hasTransitionPair = true,
                hasOverlay = true,
                maxActiveDecoders = 1,
                hasAuxiliaryFbos = false,
            ),
        )
        assertEquals(
            OffscreenReadPath.FBO_EXHAUSTED_FAIL,
            planOffscreenReadPath(
                hasTransitionPair = false,
                hasOverlay = true,
                maxActiveDecoders = 1,
                hasAuxiliaryFbos = false,
            ),
        )
    }

    @Test
    fun `tier1 dual decoder overlay keeps dual slot path`() {
        val path =
            planOffscreenReadPath(
                hasTransitionPair = false,
                hasOverlay = true,
                maxActiveDecoders = 2,
                hasAuxiliaryFbos = false,
            )
        assertEquals(OffscreenReadPath.DUAL_SLOT_OVERLAY, path)
        assertEquals(
            OffscreenReadPath.DUAL_SLOT_TRANSITION,
            planOffscreenReadPath(
                hasTransitionPair = true,
                hasOverlay = true,
                maxActiveDecoders = 2,
                hasAuxiliaryFbos = true,
            ),
        )
        assertEquals(
            OffscreenReadPath.SINGLE_PASS,
            planOffscreenReadPath(
                hasTransitionPair = false,
                hasOverlay = false,
                maxActiveDecoders = 1,
                hasAuxiliaryFbos = false,
            ),
        )
    }

    @Test
    fun `publishAtomic rejects a missing partial without touching the output`() {
        val dir = tempDir()
        val output = File(dir, "export.mp4").apply { writeText("previous") }
        assertFailsWith<IllegalArgumentException> {
            ExportFilePublisher.publishAtomic(File(dir, "missing.tmp"), output)
        }
        assertEquals("previous", output.readText())
    }

    @Test
    fun `publishAtomic stages across parent directories and replaces the output`() {
        val sourceDir = tempDir()
        val targetDir = tempDir()
        val partial = File(sourceDir, "export.mp4.tmp").apply { writeText("fresh-bytes") }
        val output = File(targetDir, "export.mp4").apply { writeText("stale") }

        ExportFilePublisher.publishAtomic(partial, output)

        assertEquals("fresh-bytes", output.readText())
        assertFalse(partial.exists(), "cross-directory publish must consume the partial")
        assertTrue(
            targetDir.listFiles().orEmpty().none { it.name.contains(".staging.") },
            "staging file must not survive a successful publish",
        )
    }

    @Test
    fun `publishAtomic publishes a same directory partial cleanly`() {
        val dir = tempDir()
        val partial = File(dir, "export.mp4.tmp").apply { writeText("fresh") }
        val output = File(dir, "export.mp4")

        ExportFilePublisher.publishAtomic(partial, output)

        assertEquals("fresh", output.readText())
        assertFalse(partial.exists())
    }

    @Test
    fun `needsStage3d detects stage3d only in multi clip plan segments`() {
        val plan =
            MultiClipExportPlan(
                startUs = 0L,
                rangeUs = 1_000_000L,
                videoSegments = listOf(segment(stage3dGraph())),
                transitions = emptyList(),
                audioSegments = emptyList(),
            )
        assertTrue(needsStage3d(NodeGraph(), null, plan))
        assertFalse(needsStage3d(NodeGraph(), null, null))
        assertFalse(needsStage3d(NodeGraph(), null, plan.copy(videoSegments = listOf(segment(NodeGraph())))))
        assertTrue(needsStage3d(stage3dGraph(), null, null))
    }
}
