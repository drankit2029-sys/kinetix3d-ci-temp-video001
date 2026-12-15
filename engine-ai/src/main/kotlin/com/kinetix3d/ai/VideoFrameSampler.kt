/*
 * Kinetix3D Studio — engine-ai
 * SAF-safe downsampled frame extraction via MediaMetadataRetriever.
 * This is the only file in the AI tracking stack that touches android.*.
 */

package com.kinetix3d.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Extracts downsampled frames (luma <= 320x180, RGB <= 256x144) from a
 * media source. On API 27+ frames are decoded at the requested scaled
 * size so full-screen bitmaps are never allocated; on API 26 the source
 * bitmap is scaled and recycled immediately. Scratch pixel buffers are
 * reused across frames and every bitmap / retriever is released in a
 * finally block.
 */
class VideoFrameSampler {
    suspend fun sampleLumaSequence(
        context: Context,
        sourcePath: String,
        startUs: Long,
        endUs: Long,
        maxFrames: Int = DEFAULT_MAX_FRAMES,
        onFrame: (timeUs: Long, frame: LumaFrameBuffer, index: Int, total: Int) -> Unit,
    ) {
        require(maxFrames > 0) { "maxFrames must be > 0, was $maxFrames" }
        require(endUs >= startUs) { "endUs ($endUs) must be >= startUs ($startUs)" }
        val times = frameTimes(startUs, endUs, maxFrames)
        val retriever = openRetriever(context, sourcePath)
        try {
            val scratch = IntArray(MAX_LUMA_WIDTH * MAX_LUMA_HEIGHT)
            times.forEachIndexed { index, timeUs ->
                currentCoroutineContext().ensureActive()
                val bitmap = scaledBitmap(retriever, timeUs, MAX_LUMA_WIDTH, MAX_LUMA_HEIGHT)
                if (bitmap != null) {
                    try {
                        onFrame(timeUs, bitmapToLuma(bitmap, scratch), index, times.size)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            retriever.release()
        }
    }

    suspend fun sampleRgbFrame(
        context: Context,
        sourcePath: String,
        timeUs: Long,
    ): RgbFrameBuffer? {
        val retriever = openRetriever(context, sourcePath)
        try {
            currentCoroutineContext().ensureActive()
            val bitmap = scaledBitmap(retriever, timeUs, MAX_RGB_WIDTH, MAX_RGB_HEIGHT) ?: return null
            try {
                val scratch = IntArray(MAX_RGB_WIDTH * MAX_RGB_HEIGHT)
                return bitmapToRgb(bitmap, scratch)
            } finally {
                bitmap.recycle()
            }
        } finally {
            retriever.release()
        }
    }

    private fun frameTimes(
        startUs: Long,
        endUs: Long,
        maxFrames: Int,
    ): List<Long> {
        if (maxFrames == 1 || startUs == endUs) return listOf(startUs)
        val span = endUs - startUs
        return List(maxFrames) { index -> startUs + span * index.toLong() / (maxFrames - 1) }
    }

    private fun openRetriever(
        context: Context,
        sourcePath: String,
    ): MediaMetadataRetriever {
        val retriever = MediaMetadataRetriever()
        try {
            if (sourcePath.startsWith("content://") || sourcePath.startsWith("file://")) {
                val uri = Uri.parse(sourcePath)
                try {
                    retriever.setDataSource(context, uri)
                } catch (failure: Exception) {
                    val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
                    if (descriptor == null) throw failure
                    descriptor.use { afd ->
                        retriever.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    }
                }
            } else {
                retriever.setDataSource(sourcePath)
            }
            return retriever
        } catch (failure: Throwable) {
            retriever.release()
            throw failure
        }
    }

    private fun scaledBitmap(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        maxWidth: Int,
        maxHeight: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            return retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                maxWidth,
                maxHeight,
            ) ?: retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                maxWidth,
                maxHeight,
            )
        }
        val source =
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
        val scaled = Bitmap.createScaledBitmap(source, maxWidth, maxHeight, true)
        if (scaled !== source) source.recycle()
        return scaled
    }

    private fun bitmapToLuma(
        bitmap: Bitmap,
        scratch: IntArray,
    ): LumaFrameBuffer {
        val width = minOf(bitmap.width, MAX_LUMA_WIDTH)
        val height = minOf(bitmap.height, MAX_LUMA_HEIGHT)
        bitmap.getPixels(scratch, 0, width, 0, 0, width, height)
        return argbToLuma(scratch, width, height)
    }

    private fun bitmapToRgb(
        bitmap: Bitmap,
        scratch: IntArray,
    ): RgbFrameBuffer {
        val width = minOf(bitmap.width, MAX_RGB_WIDTH)
        val height = minOf(bitmap.height, MAX_RGB_HEIGHT)
        bitmap.getPixels(scratch, 0, width, 0, 0, width, height)
        return argbToRgb(scratch, width, height)
    }

    internal fun argbToLuma(
        argb: IntArray,
        width: Int,
        height: Int,
        stride: Int = width,
    ): LumaFrameBuffer {
        val bytes = ByteArray(width * height)
        for (y in 0 until height) {
            val row = y * stride
            for (x in 0 until width) {
                val pixel = argb[row + x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                bytes[y * width + x] =
                    (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255).toByte()
            }
        }
        return LumaFrameBuffer(width, height, bytes)
    }

    internal fun argbToRgb(
        argb: IntArray,
        width: Int,
        height: Int,
        stride: Int = width,
    ): RgbFrameBuffer {
        val bytes = ByteArray(width * height * 3)
        for (y in 0 until height) {
            val row = y * stride
            for (x in 0 until width) {
                val pixel = argb[row + x]
                val offset = (y * width + x) * 3
                bytes[offset] = ((pixel shr 16) and 0xFF).toByte()
                bytes[offset + 1] = ((pixel shr 8) and 0xFF).toByte()
                bytes[offset + 2] = (pixel and 0xFF).toByte()
            }
        }
        return RgbFrameBuffer(width, height, bytes)
    }

    companion object {
        const val MAX_LUMA_WIDTH: Int = 320
        const val MAX_LUMA_HEIGHT: Int = 180
        const val MAX_RGB_WIDTH: Int = 256
        const val MAX_RGB_HEIGHT: Int = 144
        const val DEFAULT_MAX_FRAMES: Int = 60
    }
}
