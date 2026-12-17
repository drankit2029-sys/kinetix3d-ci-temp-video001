package com.kinetix3d.media

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** TASK-043 WS-1: transcoder slot cap, PTS sanitizing and unique temp outputs. */
class Task043TranscoderAndBeatSlotCapTest {
    @Test
    fun `transcoder null buffer cap aborts to eos at 64 consecutive misses`() {
        assertEquals(64, TranscoderInputSlotPolicy.MAX_NULL_INPUT_BUFFERS)
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0, 0),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(false, -1, 63),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS_ABORT,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0, 64),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS_ABORT,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0, 100),
        )
    }

    @Test
    fun `two arg callers keep the transcoder slot contract`() {
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY,
            TranscoderInputSlotPolicy.decideSlotAction(false, 0),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS,
            TranscoderInputSlotPolicy.decideSlotAction(true, -1),
        )
        assertEquals(
            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE,
            TranscoderInputSlotPolicy.decideSlotAction(true, 8_192),
        )
    }

    @Test
    fun `sanitizePtsUs floors negative timestamps`() {
        assertEquals(0L, TranscoderInputSlotPolicy.sanitizePtsUs(-42L))
        assertEquals(0L, TranscoderInputSlotPolicy.sanitizePtsUs(Long.MIN_VALUE))
        assertEquals(999L, TranscoderInputSlotPolicy.sanitizePtsUs(999L))
    }

    @Test
    fun `createUniqueTempFile creates the parent and returns distinct files`() {
        val root = Files.createTempDirectory("kinetix-task043").toFile()
        try {
            val target = File(File(root, "nested/dir"), "proxy.mp4")
            assertFalse(target.parentFile!!.exists())
            val first = TranscoderInputSlotPolicy.createUniqueTempFile(target)
            val second = TranscoderInputSlotPolicy.createUniqueTempFile(target)
            assertTrue(target.parentFile!!.isDirectory)
            assertTrue(first.isFile && second.isFile)
            assertNotEquals(first, second)
            assertTrue(first.name.startsWith("kinetix-proxy.mp4.") && first.name.endsWith(".tmp"))
            first.delete()
            second.delete()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `unique temp file round trips through atomicReplaceFile`() {
        val root = Files.createTempDirectory("kinetix-task043").toFile()
        try {
            val target = File(root, "proxy.mp4").apply { writeText("old") }
            val temp = TranscoderInputSlotPolicy.createUniqueTempFile(target)
            temp.writeText("new")
            TranscoderInputSlotPolicy.atomicReplaceFile(temp, target)
            assertEquals("new", target.readText())
            assertFalse(temp.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
