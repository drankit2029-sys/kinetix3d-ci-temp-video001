package com.kinetix3d.platform.project

import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.InMemoryWalJournal
import com.kinetix3d.model.Mutation
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectMutationCodec
import com.kinetix3d.model.ProjectReducer
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.WalJournal
import com.kinetix3d.platform.wal.AndroidWalJournal
import com.kinetix3d.platform.wal.WalCloseState
import com.kinetix3d.platform.wal.requireSupportedWalSchema
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-018 WS-A: WAL close race, seq durability, project-id validation, archive caps & zlib lifecycle. */
class Task018PersistenceHardeningTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    // ------------------------------------------------------------------ helpers

    private fun state(
        outUs: Long = 2_000_000L,
        projectId: String = "demo",
    ): ProjectState {
        val clip = ClipNode(clipId = "clip-1", trackId = "V1", timelineInUs = 0L, timelineOutUs = outUs)
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = persistentMapOf(clip.clipId to clip),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
            )
        return ProjectState(
            projectId = projectId,
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun withTempDir(
        prefix: String,
        block: suspend (File) -> Unit,
    ) = runBlocking {
        val directory = tempDir(prefix)
        try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun craftZip(
        target: File,
        entries: List<Pair<String, ByteArray>>,
    ) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun craftZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private class CloseCounting : Closeable {
        var closes: Int = 0

        override fun close() {
            closes++
        }
    }

    private class CloseTrackingOutputStream : ByteArrayOutputStream() {
        var closed: Boolean = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class UndeclaredSource(
        private val bytes: ByteArray,
    ) : ArchiveStreamSource {
        override val extension: String
            get() = "bin"

        override fun openInputStream() = ByteArrayInputStream(bytes)
    }

    /** In-memory journal that yields after assigning a sequence id, widening interleaving windows. */
    private class DelayingWalJournal : WalJournal {
        private val delegate = InMemoryWalJournal()

        override suspend fun append(mutation: Mutation): Long = delegate.append(mutation).also { delay(2) }

        override suspend fun readRecordsFrom(seqId: Long) = delegate.readRecordsFrom(seqId)

        override suspend fun checkpoint(keepLast: Int) = delegate.checkpoint(keepLast)

        override suspend fun lastAppliedSeq(): Long = delegate.lastAppliedSeq()

        override suspend fun markApplied(seqId: Long) = delegate.markApplied(seqId)
    }

    // --------------------------------------------------------------- WAL-01 seam

    @Test
    fun walCloseStateClosesPublishedResourceOnce() {
        val closeState = WalCloseState<CloseCounting>()
        val resource = closeState.acquire { CloseCounting() }
        assertFalse(closeState.isClosed)
        assertEquals(0, resource.closes)

        closeState.close()
        closeState.close() // idempotent: never closes twice

        assertTrue(closeState.isClosed)
        assertEquals(1, resource.closes)
        assertNull(closeState.current())
    }

    @Test
    fun walCloseStateDiscardsResourceCreatedWhileClosing() {
        val closeState = WalCloseState<CloseCounting>()
        var created: CloseCounting? = null
        // close() wins the flag while acquire() is still inside its factory
        // (same thread: the init lock is reentrant), so the fresh resource
        // must be closed by acquire() itself instead of being leaked.
        assertFailsWith<IllegalStateException> {
            closeState.acquire {
                closeState.close()
                CloseCounting().also { created = it }
            }
        }
        assertEquals(1, created?.closes)
        assertNull(closeState.current())
    }

    @Test
    fun walCloseStateRejectsAcquireAfterClose() {
        val closeState = WalCloseState<CloseCounting>()
        closeState.close()
        var factoryRan = false
        assertFailsWith<IllegalStateException> {
            closeState.acquire {
                factoryRan = true
                CloseCounting()
            }
        }
        assertFalse(factoryRan, "factory must not run after close")
    }

    // --------------------------------------------------------------- WAL-02/03 seams

    @Test
    fun walDatabaseNameForIsDeterministicAndProjectScoped() {
        assertEquals("kinetix_wal.db", AndroidWalJournal.databaseNameFor(null))
        assertEquals("kinetix_wal.db", AndroidWalJournal.databaseNameFor("  "))
        val demo = AndroidWalJournal.databaseNameFor("demo")
        assertEquals(demo, AndroidWalJournal.databaseNameFor("demo"), "stable for the same project")
        assertNotEquals(demo, AndroidWalJournal.databaseNameFor("other"), "project scoped")
        assertTrue(Regex("kinetix_wal_[0-9a-f]{16}\\.db").matches(demo), demo)
    }

    @Test
    fun inMemoryWalKeepsSequenceIdsStrictlyIncreasingAcrossCheckpoints() =
        runBlocking {
            val wal = InMemoryWalJournal()
            val ids = (0 until 5).map { wal.append(ProjectMutationCodec.replaceState(state())) }
            assertEquals(ids.sorted(), ids)
            wal.markApplied(ids.last())
            wal.checkpoint(keepLast = 0)
            // Checkpoint pruned every applied row: the next id must not be reused.
            val next = wal.append(ProjectMutationCodec.replaceState(state()))
            assertTrue(next > ids.last(), "next=$next last=${ids.last()}")
        }

    @Test
    fun walSchemaDowngradeIsRejected() {
        requireSupportedWalSchema(1, 2) // upgrade: allowed
        val error = assertFailsWith<IllegalStateException> { requireSupportedWalSchema(2, 1) }
        assertEquals("WAL schema downgrade from 2 to 1 is not supported", error.message)
    }

    // --------------------------------------------------------------- PROJ-01

    @Test
    fun validateProjectIdAcceptsSafeIds() {
        for (valid in listOf("demo", "alpha", "A.b_c-1", "a", "0", "a".repeat(128))) {
            validateProjectId(valid)
        }
    }

    @Test
    fun validateProjectIdRejectsUnsafeIds() {
        val invalidIds = listOf("", "   ", ".", "..", ".hidden", "a/b", "a\\b", "a..b", "a\u0000b", "../evil")
        val unsafeIds = listOf("a".repeat(129), "a b", "café", "a:b", "a*b", "a\nb")
        for (invalid in invalidIds + unsafeIds) {
            assertFailsWith<IllegalArgumentException>("projectId='$invalid'") { validateProjectId(invalid) }
        }
    }

    @Test
    fun projectStoreAndCatalogRejectInvalidProjectId() =
        withTempDir("kproj-id") { directory ->
            assertFailsWith<IllegalArgumentException> {
                ProjectStore(directory, InMemoryWalJournal(), "../evil")
            }
            assertFailsWith<IllegalArgumentException> { ProjectCatalog(directory).create("../evil", state()) }
            assertFalse(File(directory.parentFile, "evil.kproj").exists(), "nothing written outside directory")
            // A valid-looking id whose snapshot path is a symlink outside the directory.
            val outside = File(directory.parentFile, "outside.kproj").apply { writeText("outside") }
            try {
                Files.createSymbolicLink(File(directory, "linked.kproj").toPath(), outside.toPath())
                assertFailsWith<IllegalArgumentException> {
                    ProjectStore(directory, InMemoryWalJournal(), "linked")
                }
            } finally {
                outside.delete()
            }
        }

    // --------------------------------------------------------------- PROJ-02/03

    @Test
    fun concurrentProjectStoreMutationsKeepSnapshotAndWalConsistent() =
        withTempDir("kproj-concurrent") { directory ->
            val wal = DelayingWalJournal()
            val store = ProjectStore(directory, wal, "demo")
            val results =
                coroutineScope {
                    (0 until 24)
                        .map { index ->
                            async(Dispatchers.Default) {
                                store.recordSnapshot(state(outUs = index.toLong() + 1L)) to index
                            }
                        }.awaitAll()
                }
            val (lastSeq, lastIndex) = results.maxBy { it.first }
            // Serialized critical section: the op holding the highest sequence
            // id is also the last snapshot written and the applied watermark.
            assertEquals(lastSeq, wal.lastAppliedSeq())
            assertTrue(wal.readRecordsFrom(lastSeq).isEmpty(), "no unapplied records")
            val loadedComp = store.load()?.activeComposition()
            val loadedClip = loadedComp?.clips?.getValue("clip-1")
            assertEquals(lastIndex.toLong() + 1L, loadedClip?.timelineOutUs)
        }

    @Test
    fun recordClipUpdateCheckpointsWhenItSavesSnapshot() =
        withTempDir("kproj-throttle") { directory ->
            val wal = InMemoryWalJournal()
            repeat(100) { wal.append(ProjectMutationCodec.replaceState(state())) }
            wal.markApplied(100)
            val store = ProjectStore(directory, wal, "demo")
            val base = state()
            val composition = base.activeComposition()
            val clip = composition.clips.getValue("clip-1").copy(timelineOutUs = 1_500_000L)
            val seq =
                store.recordClipUpdate(
                    ProjectReducer.apply(base, ProjectMutationCodec.updateClip("main", clip)),
                    clip,
                )
            assertEquals(seq, wal.lastAppliedSeq(), "snapshot write marks its mutation applied")
            assertTrue(wal.readRecordsFrom(seq).isEmpty(), "checkpoint after snapshot")
            assertTrue(wal.readRecordsFrom(0).size <= 65, "WAL bounded: ${wal.readRecordsFrom(0).size}")
        }

    @Test
    fun replaceWithBackupSwapsAndRestoresOnFailure() =
        withTempDir("kproj-publish") { directory ->
            val target = File(directory, "p.kproj").apply { writeText("old") }
            val source = File(directory, "p.kproj.tmp").apply { writeText("new") }

            replaceWithBackup(source, target)
            assertEquals("new", target.readText())
            assertFalse(File(directory, "p.kproj.bak").exists(), "backup removed after success")

            // Missing source: rename fails, the previous snapshot must be restored.
            assertFailsWith<IllegalStateException> {
                replaceWithBackup(File(directory, "missing.tmp"), target)
            }
            assertEquals("new", target.readText(), "target restored from .bak")
            assertFalse(File(directory, "p.kproj.bak").exists())
        }

    // --------------------------------------------------------------- ARCH-01

    @Test
    fun streamExportFreesZlibAndLeavesCallerStreamOpen() {
        val out = CloseTrackingOutputStream()
        PortableProjectArchive.exportArchiveToStream(state(), emptyMap(), out)
        assertFalse(out.closed, "caller-owned stream must stay open")
        out.write(0)
        out.flush()
        // The central directory is complete: the zlib stream was finished and closed.
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                names.add(entry.name)
                zis.closeEntry()
            }
        }
        assertEquals(listOf(PortableProjectArchive.MANIFEST_ENTRY, PortableProjectArchive.PROJECT_ENTRY), names)
    }

    @Test
    fun streamExportEnforcesFixedSizeCapBeforeWritingAnything() {
        val out = ByteArrayOutputStream()
        assertFailsWith<IllegalArgumentException> {
            PortableProjectArchive.exportArchiveToStream(
                projectState = state(),
                mediaSourcesByAssetId = mapOf("m" to UndeclaredSource(ByteArray(8))),
                outputStream = out,
                maxUncompressedBytes = 16,
            )
        }
        assertEquals(0, out.size(), "cap is checked before the first entry is written")
    }

    @Test
    fun fileExportEnforcesLiveByteCapWhenSourceGrows() =
        withTempDir("kproj-live-cap") { directory ->
            val real = File(directory, "grow.bin").apply { writeBytes(ByteArray(100_000)) }
            // length() lies small: only a live counter can catch the real size.
            val liar =
                object : File(real.path) {
                    override fun length(): Long = 8L
                }
            assertFailsWith<IllegalArgumentException> {
                PortableProjectArchive.exportArchive(
                    projectState = state(),
                    mediaFilesByAssetId = mapOf("grow" to liar),
                    outputZip = File(directory, "out.zip"),
                    maxUncompressedBytes = 10_000L,
                )
            }
            assertFalse(File(directory, "out.zip").exists())
        }

    // --------------------------------------------------------------- ARCH-02

    @Test
    fun exportArchiveUsesUniqueTempFile() =
        withTempDir("kproj-tmp") { directory ->
            val out = File(directory, "p.kproj.zip")
            val sentinel = File(out.path + ".tmp").apply { writeText("sentinel") }
            PortableProjectArchive.exportArchive(state(), emptyMap(), out, includeMedia = false)
            assertTrue(out.isFile)
            assertEquals("sentinel", sentinel.readText(), "deterministic .tmp path is not reused")
            val leftovers = directory.listFiles()?.filter { it.name.endsWith(".tmp") } ?: emptyList()
            assertEquals(listOf(sentinel.name), leftovers.map { it.name }, "unique temp cleaned up")
        }

    @Test
    fun fileImportDeletesCreatedDirectoriesOnFailure() =
        withTempDir("kproj-dirs") { directory ->
            val zip = File(directory, "a.zip")
            craftZip(
                zip,
                listOf(
                    "sub/dir/media.bin" to ByteArray(4),
                    PortableProjectArchive.PROJECT_ENTRY to byteArrayOf(1, 2, 3),
                ),
            )
            val target = File(directory, "target")
            assertFailsWith<IllegalArgumentException> {
                PortableProjectArchive.importArchive(zip, target)
            }
            assertFalse(File(target, "sub").exists(), "created directories removed bottom-up")
        }

    @Test
    fun streamImportDeletesCreatedDirectoriesOnCancel() =
        withTempDir("kproj-stream-dirs") { directory ->
            val zipBytes =
                craftZipBytes(
                    listOf(
                        "sub/dir/big.bin" to ByteArray(200_000) { 7 },
                        PortableProjectArchive.PROJECT_ENTRY to ProjectFileCodec.encode(state()),
                    ),
                )
            val target = File(directory, "target")
            var checks = 0
            assertFailsWith<kotlinx.coroutines.CancellationException> {
                PortableProjectArchive.importArchiveFromStream(
                    inputStream = ByteArrayInputStream(zipBytes),
                    targetProjectDir = target,
                    isCancelled = { ++checks >= 6 },
                )
            }
            assertFalse(File(target, "sub").exists(), "created directories removed on cancel")
        }

    // --------------------------------------------------------------- APP-07

    @Test
    fun streamImportRebindsExtensionlessContentUriCustomAsset() =
        withTempDir("kproj-content-uri") { directory ->
            val nodeId = "n1"
            val key = PortableProjectArchive.customAssetKey("main", "clip1", nodeId, "model")
            val graph =
                NodeGraph(
                    nodes =
                        persistentMapOf(
                            nodeId to
                                GraphNode(
                                    nodeId = nodeId,
                                    schemaId = "kinetix.model.load",
                                    inputs =
                                        persistentMapOf(
                                            "model" to NodeInput.Literal("content://media/external/1234"),
                                        ),
                                ),
                        ),
                )
            val clip =
                ClipNode(
                    clipId = "clip1",
                    trackId = "V1",
                    timelineInUs = 0L,
                    timelineOutUs = 1_000_000L,
                    nodeGraph = graph,
                )
            val composition =
                CompositionGraph(
                    compositionId = "main",
                    name = "Main",
                    settings = settings,
                    clips = persistentMapOf("clip1" to clip),
                    tracks = persistentListOf(),
                )
            val projectState =
                ProjectState(
                    projectId = "content-uri",
                    settings = settings,
                    compositions = persistentMapOf("main" to composition),
                    activeCompId = "main",
                )
            val zipBytes =
                craftZipBytes(
                    listOf(
                        PortableProjectArchive.PROJECT_ENTRY to ProjectFileCodec.encode(projectState),
                        "assets/$key.bin" to byteArrayOf(1, 2, 3),
                    ),
                )
            val imported =
                PortableProjectArchive.importArchiveFromStream(
                    ByteArrayInputStream(zipBytes),
                    File(directory, "target"),
                )
            val extracted = imported.extractedCustomAssetsByKey.getValue(key)
            assertEquals(
                NodeInput.Literal(extracted.absolutePath),
                imported.projectState.compositions
                    .getValue("main")
                    .clips
                    .getValue("clip1")
                    .nodeGraph.nodes
                    .getValue(nodeId)
                    .inputs
                    .getValue("model"),
            )
        }
}
