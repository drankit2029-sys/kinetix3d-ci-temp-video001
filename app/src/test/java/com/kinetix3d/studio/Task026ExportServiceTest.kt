package com.kinetix3d.studio

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pure-JVM coverage for TASK-026 WS-3: generation-gated export state publishing
 * ([ExportRunGate]) and cache-contained snapshot deletion ([deleteSnapshotSafely]).
 * Never instantiates ExportForegroundService, so no unmocked android.* calls are made.
 */
class Task026ExportServiceTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private fun writeSnapshot(
        dir: File,
        name: String = "export_snapshot_p1_1.kproj.bin",
    ): File = File(dir, name).apply { writeText("snapshot") }

    @Test
    fun staleGenerationCannotPublishFailureOverNewerGeneration() {
        val gate = ExportRunGate()
        val published = mutableListOf<String>()

        fun publishFailure(generation: Long) {
            if (gate.isCurrent(generation)) published.add("Failure@$generation")
        }

        val gen1 = gate.begin()
        publishFailure(gen1)
        val gen2 = gate.begin()
        publishFailure(gen1) // stale: must be dropped
        publishFailure(gen2)

        assertEquals(listOf("Failure@$gen1", "Failure@$gen2"), published)
        assertEquals(2L, gen2)
    }

    @Test
    fun latestStartedRunIsTheOnlyCurrentGeneration() {
        val gate = ExportRunGate()
        val first = gate.begin()
        val second = gate.begin()
        val third = gate.begin()

        assertFalse(gate.isCurrent(first))
        assertFalse(gate.isCurrent(second))
        assertTrue(gate.isCurrent(third))
    }

    @Test
    fun recordStartIdTracksNewestStartId() {
        val gate = ExportRunGate()
        gate.recordStartId(7)
        gate.recordStartId(11)

        assertEquals(11, gate.latestStartId)
    }

    @Test
    fun deletesSnapshotInsideCacheDir() {
        val cacheDir = tempDir.newFolder("cache")
        val snapshot = writeSnapshot(cacheDir)

        assertTrue(deleteSnapshotSafely(snapshot.absolutePath, cacheDir))
        assertFalse(snapshot.exists())
    }

    @Test
    fun nullBlankAndMissingPathsAreNoOps() {
        val cacheDir = tempDir.newFolder("cache")

        assertFalse(deleteSnapshotSafely(null, cacheDir))
        assertFalse(deleteSnapshotSafely("", cacheDir))
        assertFalse(deleteSnapshotSafely("   ", cacheDir))
        assertFalse(
            deleteSnapshotSafely(File(cacheDir, "export_snapshot_missing.bin").absolutePath, cacheDir),
        )
    }

    @Test
    fun refusesNonSnapshotFileInsideCacheDir() {
        val cacheDir = tempDir.newFolder("cache")
        val other = File(cacheDir, "kinetix-export-1.mp4").apply { writeText("keep") }

        assertFalse(deleteSnapshotSafely(other.absolutePath, cacheDir))
        assertTrue(other.exists())
    }

    @Test
    fun refusesSnapshotOutsideCacheDir() {
        val cacheDir = tempDir.newFolder("cache")
        val outsideDir = tempDir.newFolder("outside")
        val outside = writeSnapshot(outsideDir)

        assertFalse(deleteSnapshotSafely(outside.absolutePath, cacheDir))
        assertTrue(outside.exists())
    }

    @Test
    fun refusesDotDotTraversalOutOfCacheDir() {
        val cacheDir = tempDir.newFolder("cache")
        val outsideDir = tempDir.newFolder("outside")
        val outside = writeSnapshot(outsideDir)
        val traversal = File(cacheDir, "../outside/${outside.name}").path

        assertFalse(deleteSnapshotSafely(traversal, cacheDir))
        assertTrue(outside.exists())
    }

    @Test
    fun refusesDirectoryNamedLikeSnapshot() {
        val cacheDir = tempDir.newFolder("cache")
        val dir = File(cacheDir, "export_snapshot_dir.kproj.bin").apply { mkdirs() }

        assertFalse(deleteSnapshotSafely(dir.absolutePath, cacheDir))
        assertTrue(dir.isDirectory)
    }
}
