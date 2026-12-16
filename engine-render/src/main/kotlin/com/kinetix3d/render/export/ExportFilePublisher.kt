/*
 * Kinetix3D Studio — engine-render
 * Crash-safe publication of a finished export: a fully written partial file
 * replaces the destination atomically, staging across filesystems when needed
 * and never pre-deleting an existing good output.
 */

package com.kinetix3d.render.export

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Publishes export partials to their final path without ever losing the previous file. */
object ExportFilePublisher {
    /**
     * Atomically moves [partial] onto [outputFile]. When both live on different
     * filesystems the bytes are first copied to a sibling staging file (fsynced),
     * then moved. The existing [outputFile] is only replaced by a successful
     * move, never deleted up front.
     */
    fun publishAtomic(
        partial: File,
        outputFile: File,
    ) {
        require(partial.isFile) { "Missing export partial file: $partial" }
        require(partial.canonicalFile != outputFile.canonicalFile) { "partial and outputFile must differ" }
        outputFile.parentFile?.mkdirs()

        val sameDirectory = partial.parentFile?.canonicalFile == outputFile.parentFile?.canonicalFile
        val staged: File =
            if (sameDirectory) {
                partial
            } else {
                File(outputFile.parentFile, ".${outputFile.name}.staging.${System.nanoTime()}").also { target ->
                    try {
                        FileOutputStream(target).use { fos ->
                            partial.inputStream().use { input -> input.copyTo(fos) }
                            fos.fd.sync()
                        }
                    } catch (t: Throwable) {
                        runCatching { target.delete() }
                        throw t
                    }
                }
            }

        moveIntoPlace(staged, outputFile)
        if (staged !== partial) runCatching { partial.delete() }
    }

    /** Moves [staged] onto [outputFile], falling back to a backup/restore dance. */
    private fun moveIntoPlace(
        staged: File,
        outputFile: File,
    ) {
        if (tryMove(staged, outputFile, atomic = true)) return
        if (tryMove(staged, outputFile, atomic = false)) return
        if (!outputFile.exists()) throw IllegalStateException("Failed to publish export to $outputFile")
        val backup = File(outputFile.parentFile, "${outputFile.name}.bak.${System.nanoTime()}")
        if (!tryMove(outputFile, backup, atomic = false)) {
            throw IllegalStateException("Failed to back up export target $outputFile")
        }
        if (!tryMove(staged, outputFile, atomic = false)) {
            runCatching { tryMove(backup, outputFile, atomic = false) }
            throw IllegalStateException("Failed to publish export to $outputFile")
        }
        runCatching { backup.delete() }
    }

    private fun tryMove(
        from: File,
        to: File,
        atomic: Boolean,
    ): Boolean =
        try {
            if (atomic) {
                Files.move(
                    from.toPath(),
                    to.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } else {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (_: AtomicMoveNotSupportedException) {
            false
        } catch (_: IOException) {
            false
        }
}
