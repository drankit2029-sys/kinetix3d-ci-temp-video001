package com.kinetix3d.platform

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TASK-035 §2.4: pure-JVM coverage for the atomic capability cache write. The
 * target must never be torn, and the temporary file must never survive.
 */
class Task035CapabilityAtomicWritePolicyTest {
    @Test
    fun `write creates missing parent directories and leaves no temp file`() {
        val root = Files.createTempDirectory("k3d-cap-write").toFile()
        try {
            val target = File(File(root, "nested/dir"), "device_profile.pb")
            val bytes = byteArrayOf(1, 2, 3, 42, -1)

            CapabilityAtomicWritePolicy.writeAtomically(target, bytes)

            assertTrue(target.isFile)
            assertContentEquals(bytes, target.readBytes())
            assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `write atomically replaces an existing target and leaves no temp file`() {
        val root = Files.createTempDirectory("k3d-cap-replace").toFile()
        try {
            val target = File(root, "device_profile.key")
            target.writeBytes(byteArrayOf(9, 9, 9))
            val replacement = byteArrayOf(7, 6, 5, 4)

            CapabilityAtomicWritePolicy.writeAtomically(target, replacement)

            assertContentEquals(replacement, target.readBytes())
            assertFalse(File(target.parentFile, "${target.name}.tmp").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `failed move cleans the temp file and preserves the existing target`() {
        val root = Files.createTempDirectory("k3d-cap-fail").toFile()
        try {
            val target = File(root, "device_profile.pb")
            target.mkdirs()
            val sentinel = File(target, "keep.bin")
            val sentinelBytes = byteArrayOf(9, 8, 7)
            sentinel.writeBytes(sentinelBytes)

            assertFailsWith<IOException> {
                CapabilityAtomicWritePolicy.writeAtomically(target, byteArrayOf(1, 2, 3))
            }

            assertTrue(target.isDirectory)
            assertContentEquals(sentinelBytes, sentinel.readBytes())
            assertFalse(File(root, "${target.name}.tmp").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
