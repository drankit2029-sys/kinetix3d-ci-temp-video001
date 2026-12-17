package com.kinetix3d.media

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-034 §2.3/§2.4: pure-JVM coverage for the transcoder input-slot policy,
 * the atomic proxy output replace, and the beat analyzer's shared slot policy.
 */
class Task034TranscoderAndBeatSlotTest {
    @Test
    fun `slot action reclaims a missing buffer and only eos on a real eof sample`() {
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(hasBuffer = false, sampleSize = 0),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(hasBuffer = false, sampleSize = -1),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS,
            TranscoderInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = -1),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE,
            TranscoderInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = 0),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE,
            TranscoderInputSlotPolicy.decideSlotAction(hasBuffer = true, sampleSize = 8192),
        )
    }

    @Test
    fun `atomic replace swaps an existing target with the temp contents`() {
        val dir = Files.createTempDirectory("kinetix-task034").toFile()
        try {
            val target = File(dir, "proxy.mp4").apply { writeText("old-bytes") }
            val temp = File(dir, "proxy.mp4.tmp").apply { writeText("new-bytes") }

            TranscoderInputSlotPolicy.atomicReplaceFile(temp, target)

            assertEquals("new-bytes", target.readText())
            assertFalse(temp.exists(), "temp file must be gone after a successful replace")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic replace cleans up temp and preserves the target when the move fails`() {
        val dir = Files.createTempDirectory("kinetix-task034").toFile()
        try {
            // A non-empty directory target cannot be replaced by a file.
            val target = File(dir, "blocked").apply { mkdirs() }
            File(target, "child.txt").writeText("keep")
            val temp = File(dir, "proxy.mp4.tmp").apply { writeText("new-bytes") }

            assertFailsWith<IOException> { TranscoderInputSlotPolicy.atomicReplaceFile(temp, target) }

            assertFalse(temp.exists(), "temp file must be deleted after a failed move")
            assertTrue(File(target, "child.txt").exists(), "existing target contents must be preserved")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic replace rethrows for a missing temp file without touching the target`() {
        val dir = Files.createTempDirectory("kinetix-task034").toFile()
        try {
            val target = File(dir, "proxy.mp4").apply { writeText("old-bytes") }
            val temp = File(dir, "missing.tmp")

            assertFailsWith<IOException> { TranscoderInputSlotPolicy.atomicReplaceFile(temp, target) }

            assertEquals("old-bytes", target.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
