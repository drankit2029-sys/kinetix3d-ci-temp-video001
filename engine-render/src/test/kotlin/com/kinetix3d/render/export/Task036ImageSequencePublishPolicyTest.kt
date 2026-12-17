package com.kinetix3d.render.export

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-036 §2.3: pure-JVM coverage for the atomic frame publish. The final
 * file must never be deleted before a replacement is in place, and the tmp
 * file must never leak.
 */
class Task036ImageSequencePublishPolicyTest {
    @Test
    fun `atomic replace moves tmp to final with exact bytes and no tmp left`() {
        val dir = Files.createTempDirectory("kinetix-task036-publish").toFile()
        try {
            val payload = byteArrayOf(1, 2, 3, 4)
            val tmp = File(dir, "frame_00000.png.tmp").apply { writeBytes(payload) }
            val finalFile = File(dir, "frame_00000.png")

            assertTrue(ImageSequencePublishPolicy.atomicReplace(tmp, finalFile))

            assertContentEquals(payload, finalFile.readBytes())
            assertFalse(tmp.exists(), "tmp must be consumed by the publish")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic replace overwrites an existing final file with the tmp contents`() {
        val dir = Files.createTempDirectory("kinetix-task036-publish-replace").toFile()
        try {
            val finalFile = File(dir, "frame_00001.png").apply { writeText("old-frame") }
            val tmp = File(dir, "frame_00001.png.tmp").apply { writeText("new-frame") }

            assertTrue(ImageSequencePublishPolicy.atomicReplace(tmp, finalFile))

            assertEquals("new-frame", finalFile.readText())
            assertFalse(tmp.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic replace returns false cleans tmp and preserves final when the move fails`() {
        val dir = Files.createTempDirectory("kinetix-task036-publish-fail").toFile()
        try {
            val finalFile = File(dir, "frame_00002.png")
            assertTrue(finalFile.mkdirs(), "target directory fixture")
            File(finalFile, "existing.txt").writeText("keep")
            val tmp = File(dir, "frame_00002.png.tmp").apply { writeText("pending") }

            assertFalse(ImageSequencePublishPolicy.atomicReplace(tmp, finalFile))

            assertTrue(finalFile.isDirectory, "failed publish must preserve the final path")
            assertEquals("keep", File(finalFile, "existing.txt").readText())
            assertFalse(tmp.exists(), "failed publish must clean its tmp in finally")
        } finally {
            dir.deleteRecursively()
        }
    }
}
