package com.kinetix3d.platform.project

import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ProjectState
import com.kinetix3d.platform.api.useOrCloseOnFailure
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-027 WS-2: close-on-failure import guard and canonical archive entry keys. */
class Task027ArchiveAndImportHardeningTest {
    private class TrackingCloseable : AutoCloseable {
        var closed: Boolean = false

        override fun close() {
            closed = true
        }
    }

    private fun state(): ProjectState {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        "n1" to
                            GraphNode(
                                nodeId = "n1",
                                schemaId = "kinetix.lut.apply",
                                inputs = persistentMapOf("lut" to NodeInput.Literal("/orig/warm.cube")),
                            ),
                    ),
            )
        val clip =
            ClipNode(
                clipId = "clip1",
                trackId = "v1",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                nodeGraph = graph,
            )
        val comp =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf("clip1" to clip),
                tracks = persistentListOf(),
                transitions = persistentListOf(),
            )
        return ProjectState(
            projectId = "task027-archive",
            settings = settings,
            compositions = persistentMapOf("main" to comp),
            activeCompId = "main",
            mediaPool =
                persistentMapOf(
                    "clip.v1" to
                        MediaAssetDescriptor(
                            assetId = "clip.v1",
                            uri = "content://original/one",
                            mimeType = "video/mp4",
                            sizeBytes = 3L,
                            kind = AssetKind.VIDEO,
                        ),
                    "clip.v2" to
                        MediaAssetDescriptor(
                            assetId = "clip.v2",
                            uri = "content://original/two",
                            mimeType = "video/mp4",
                            sizeBytes = 4L,
                            kind = AssetKind.VIDEO,
                        ),
                ),
        )
    }

    @Test
    fun `useOrCloseOnFailure closes the resource when the block throws`() {
        val resource = TrackingCloseable()
        assertFailsWith<IllegalStateException> {
            useOrCloseOnFailure(resource) { throw IllegalStateException("boom") }
        }
        assertTrue(resource.closed)
    }

    @Test
    fun `useOrCloseOnFailure closes the resource on cancellation`() {
        val resource = TrackingCloseable()
        assertFailsWith<CancellationException> {
            useOrCloseOnFailure(resource) { throw CancellationException("cancelled") }
        }
        assertTrue(resource.closed)
    }

    @Test
    fun `useOrCloseOnFailure keeps the resource open on success`() {
        val resource = TrackingCloseable()
        val result = useOrCloseOnFailure(resource) { 42 }
        assertEquals(42, result)
        assertFalse(resource.closed)
    }

    @Test
    fun `resolveArchiveEntryKey prefers exact known ids then their stems`() {
        assertEquals("lut.v1", PortableProjectArchive.resolveArchiveEntryKey("lut.v1", setOf("lut.v1")))
        assertEquals("lut.v1", PortableProjectArchive.resolveArchiveEntryKey("lut.v1.cube", setOf("lut.v1")))
        assertEquals(
            "clip.v2.mp4",
            PortableProjectArchive.resolveArchiveEntryKey("clip.v2.mp4", setOf("clip.v2.mp4")),
        )
        assertEquals("extra", PortableProjectArchive.resolveArchiveEntryKey("extra.bin"))
        assertEquals("noext", PortableProjectArchive.resolveArchiveEntryKey("noext"))
    }

    @Test
    fun `stream round trip canonicalizes dot containing media ids and custom asset keys`() {
        val dir = Files.createTempDirectory("task027-archive").toFile()
        val mediaNoExtension = File(dir, "one").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val mediaMp4 = File(dir, "two.mp4").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
        val cube = File(dir, "warm.cube").apply { writeBytes("LUT_3D".toByteArray()) }
        val customKey = PortableProjectArchive.customAssetKey("main", "clip1", "n1", "lut")

        val out = ByteArrayOutputStream()
        PortableProjectArchive.exportArchiveToStream(
            projectState = state(),
            mediaSourcesByAssetId =
                mapOf(
                    "clip.v1" to FileArchiveStreamSource(mediaNoExtension),
                    "clip.v2" to FileArchiveStreamSource(mediaMp4),
                ),
            outputStream = out,
            customAssetSources = mapOf(customKey to FileArchiveStreamSource(cube)),
        )

        val imported =
            PortableProjectArchive.importArchiveFromStream(
                ByteArrayInputStream(out.toByteArray()),
                File(dir, "imported"),
            )

        // Exactly one canonical key per extracted file, even for dot-containing IDs.
        assertEquals(setOf("clip.v1", "clip.v2"), imported.extractedMediaByAssetId.keys)
        assertEquals(setOf(customKey), imported.extractedCustomAssetsByKey.keys)
        val extractedV1 = imported.extractedMediaByAssetId.getValue("clip.v1")
        val extractedV2 = imported.extractedMediaByAssetId.getValue("clip.v2")
        val pool = imported.projectState.mediaPool
        assertEquals(extractedV1.absolutePath, pool.getValue("clip.v1").uri)
        assertEquals(extractedV2.absolutePath, pool.getValue("clip.v2").uri)
        val literal =
            imported.projectState.compositions
                .getValue("main")
                .clips
                .getValue("clip1")
                .nodeGraph
                .nodes
                .getValue("n1")
                .inputs
                .getValue("lut")
        assertEquals(
            NodeInput.Literal(imported.extractedCustomAssetsByKey.getValue(customKey).absolutePath),
            literal,
        )
    }
}
