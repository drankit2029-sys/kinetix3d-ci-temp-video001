/*
 * Kinetix3D Studio — engine-render
 * Phase 6B image-sequence export (PNG / WebP), NewApi-Safe for minSdk 26.
 *
 * Every frame is written to a `.tmp` sibling and atomically renamed on
 * success; cancellation deletes all partial `.tmp` files in `finally`
 * (0 leftovers).
 *
 * WebP: `Bitmap.CompressFormat.WEBP_LOSSY` / `WEBP_LOSSLESS` are API 30, so
 * they are isolated inside an `@RequiresApi(R)` helper gated by
 * `Build.VERSION.SDK_INT >= Build.VERSION_CODES.R`. On API 26–29 we fall back
 * to the deprecated `Bitmap.CompressFormat.WEBP` (see lint.xml:6).
 */

package com.kinetix3d.render.export

import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Image sequence container. */
enum class ImageSequenceFormat {
    PNG,
    WEBP_LOSSY,
    WEBP_LOSSLESS,
    ;

    val extension: String
        get() =
            when (this) {
                PNG -> "png"
                WEBP_LOSSY, WEBP_LOSSLESS -> "webp"
            }

    /** True when the format needs a runtime API-level gate. */
    val requiresApi30: Boolean get() = this != PNG
}

/** Result of an image-sequence export. */
data class ImageSequenceResult(
    val directory: File,
    val framesWritten: Int,
    val files: List<File>,
    val cancelled: Boolean,
    /** True when a frame write/rename failed (distinct from cancellation). */
    val failed: Boolean = false,
)

/**
 * TASK-036 §2.3: atomic frame publish that never deletes the final file
 * before the replacement is in place. Pure Kotlin/JVM (no android.*).
 */
object ImageSequencePublishPolicy {
    /** Replaces [finalFile] with [tmpFile]; returns false on any move/I/O failure. */
    fun atomicReplace(
        tmpFile: File,
        finalFile: File,
    ): Boolean {
        try {
            return runCatching {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmpFile.toPath(),
                        finalFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }.isSuccess
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }
}

object ImageSequenceExporter {
    /**
     * Export [frames] as numbered PNG/WebP files into [outputDir].
     * [frameProvider] is called per index; returning null stops early.
     * Atomic `.tmp` rename per frame; cancel cleanup in `finally`.
     */
    fun export(
        outputDir: File,
        frameCount: Int,
        format: ImageSequenceFormat,
        baseName: String = "frame",
        quality: Int = 90,
        isCancelled: () -> Boolean = { false },
        frameProvider: (index: Int) -> Bitmap?,
    ): ImageSequenceResult =
        exportWithWriter(outputDir, frameCount, format, baseName, isCancelled) { index, tmpFile ->
            val bitmap = frameProvider(index) ?: return@exportWithWriter null
            writeFrame(bitmap, tmpFile, format, quality)
        }

    /**
     * Pure-JVM seam owning the frame loop, `.tmp` atomic rename, cancelled vs
     * failed tracking, and `finally` cleanup. [writeFrameToFile] returns true
     * on success, false on I/O failure, or null when the frame provider
     * returned null (stop without cancelling).
     */
    internal fun exportWithWriter(
        outputDir: File,
        frameCount: Int,
        format: ImageSequenceFormat,
        baseName: String = "frame",
        isCancelled: () -> Boolean = { false },
        writeFrameToFile: (index: Int, tmpFile: File) -> Boolean?,
    ): ImageSequenceResult {
        outputDir.mkdirs()
        val written = ArrayList<File>()
        val pendingTmp = ArrayList<File>()
        var cancelled = false
        var failed = false
        try {
            for (index in 0 until frameCount) {
                if (isCancelled()) {
                    cancelled = true
                    break
                }
                val finalFile = File(outputDir, "%s_%05d.%s".format(baseName, index, format.extension))
                val tmpFile = File(outputDir, finalFile.name + ".tmp")
                pendingTmp.add(tmpFile)
                val ok = writeFrameToFile(index, tmpFile) ?: break
                if (!ok) {
                    failed = true
                    break
                }
                if (!ImageSequencePublishPolicy.atomicReplace(tmpFile, finalFile)) {
                    failed = true
                    break
                }
                pendingTmp.remove(tmpFile)
                written.add(finalFile)
            }
        } finally {
            // Cleanup: delete any partial .tmp files (cancel or failure).
            pendingTmp.forEach { runCatching { it.delete() } }
            // Latch a late cancellation observed only in finally.
            if (!cancelled && isCancelled()) cancelled = true
            if (cancelled || failed) {
                // Do not leave a half-written sequence behind.
                written.forEach { runCatching { it.delete() } }
                written.clear()
            }
        }
        return ImageSequenceResult(outputDir, written.size, written, cancelled, failed)
    }

    /** Write one bitmap to [file] (a `.tmp` path). */
    fun writeFrame(
        bitmap: Bitmap,
        file: File,
        format: ImageSequenceFormat,
        quality: Int,
    ): Boolean =
        runCatching {
            val compressed =
                FileOutputStream(file).use { out ->
                    val ok = compress(bitmap, format, quality.coerceIn(0, 100), out)
                    if (ok) {
                        out.flush()
                        out.fd.sync()
                    }
                    ok
                }
            compressed && file.length() > 0L
        }.getOrDefault(false)

    private fun compress(
        bitmap: Bitmap,
        format: ImageSequenceFormat,
        quality: Int,
        out: FileOutputStream,
    ): Boolean =
        when (format) {
            ImageSequenceFormat.PNG -> {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            ImageSequenceFormat.WEBP_LOSSY, ImageSequenceFormat.WEBP_LOSSLESS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    compressWebpApi30(bitmap, format, quality, out)
                } else {
                    @Suppress("DEPRECATION")
                    val legacy = Bitmap.CompressFormat.WEBP
                    @Suppress("DEPRECATION")
                    bitmap.compress(legacy, quality, out)
                }
            }
        }

    /**
     * API 30+ WebP helper. `WEBP_LOSSY` / `WEBP_LOSSLESS` constants live only
     * in this `@RequiresApi(R)` method so lint's NewApi check stays green.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun compressWebpApi30(
        bitmap: Bitmap,
        format: ImageSequenceFormat,
        quality: Int,
        out: FileOutputStream,
    ): Boolean {
        val compressFormat =
            if (format == ImageSequenceFormat.WEBP_LOSSLESS) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                Bitmap.CompressFormat.WEBP_LOSSY
            }
        return bitmap.compress(compressFormat, quality, out)
    }
}
