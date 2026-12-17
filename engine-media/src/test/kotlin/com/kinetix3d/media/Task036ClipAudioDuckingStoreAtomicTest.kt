package com.kinetix3d.media

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-036 §2.2: pure-JVM coverage for the atomic sidecar save. The temp
 * file must be unique per save, fsynced, and never leaked on failure.
 */
class Task036ClipAudioDuckingStoreAtomicTest {
    private fun tmpFiles(dir: File): List<File> = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

    @Test
    fun `save round-trips and atomically replaces an existing sidecar with no tmp left`() {
        val dir = Files.createTempDirectory("kinetix-task036-duck").toFile()
        try {
            val projectId = "project-atomic"
            val first =
                mapOf(
                    "clip-a" to ClipAudioDuckingConfig(FadeCurveType.LINEAR, AudioDuckingRole.TRIGGER, -3f),
                    "clip-b" to ClipAudioDuckingConfig(FadeCurveType.RAISED_COSINE, AudioDuckingRole.DUCKED, -18.5f),
                )
            ClipAudioDuckingStore.save(dir, projectId, first)
            assertEquals(first, ClipAudioDuckingStore.load(dir, projectId))
            val target = ClipAudioDuckingStore.fileFor(dir, projectId)
            assertTrue(target.isFile, "sidecar must exist after save")
            assertTrue(tmpFiles(dir).isEmpty(), "no .tmp file may survive a successful save")

            val second = mapOf("clip-a" to ClipAudioDuckingConfig(duckGainDb = -6f))
            ClipAudioDuckingStore.save(dir, projectId, second)
            assertEquals(second, ClipAudioDuckingStore.load(dir, projectId))
            assertTrue(tmpFiles(dir).isEmpty(), "replace must leave no .tmp behind")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `save throws and deletes the tmp file when the target cannot be replaced`() {
        val dir = Files.createTempDirectory("kinetix-task036-duck-fail").toFile()
        try {
            val projectId = "project-blocked"
            val target = ClipAudioDuckingStore.fileFor(dir, projectId)
            assertTrue(target.mkdirs(), "target directory fixture")
            File(target, "occupied.txt").writeText("x")

            assertFailsWith<Exception> {
                ClipAudioDuckingStore.save(dir, projectId, mapOf("clip-a" to ClipAudioDuckingConfig()))
            }
            assertTrue(target.isDirectory, "blocked target must be untouched")
            assertTrue(File(target, "occupied.txt").isFile)
            assertFalse(tmpFiles(dir).any(), "failed save must clean its .tmp in finally")
        } finally {
            dir.deleteRecursively()
        }
    }
}
