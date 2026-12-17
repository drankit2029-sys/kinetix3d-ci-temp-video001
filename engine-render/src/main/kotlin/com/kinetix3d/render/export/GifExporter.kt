/*
 * Kinetix3D Studio — engine-render
 * Phase 6B GIF89a exporter. 100% pure Kotlin (no android.*), JVM-testable.
 *
 * Median-cut 256-color palette + LZW encoder (see MedianCutQuantizer /
 * GifLzwEncoder). Output is bounded to <= 720p (1280x720) and <= 24 fps;
 * larger requests are clamped by [GifLimits].
 */

package com.kinetix3d.render.export

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Hard GIF bounds. */
object GifLimits {
    const val MAX_WIDTH: Int = 1280
    const val MAX_HEIGHT: Int = 720
    const val MAX_PIXELS: Int = MAX_WIDTH * MAX_HEIGHT
    const val MAX_FPS: Double = 24.0
    const val MAX_COLORS: Int = 256

    /** Clamp dims preserving aspect to the 720p box (never upscales). */
    fun clampSize(
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val scale = minOf(1.0, MAX_WIDTH.toDouble() / w, MAX_HEIGHT.toDouble() / h)
        return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
    }

    fun clampFps(fps: Double): Double = if (fps.isFinite()) fps.coerceIn(1.0, MAX_FPS) else 12.0

    /** GIF frame delay in hundredths of a second (min 2 for browser compatibility). */
    fun delayHundredths(fps: Double): Int = max(2, (100.0 / clampFps(fps)).roundToInt())
}

/** A quantized GIF frame: 8-bit palette indices, row-major. */
data class IndexedGifFrame(
    val width: Int,
    val height: Int,
    val indices: ByteArray,
)

/** Encoded GIF result. */
data class GifEncodeResult(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val fps: Double,
    val frameCount: Int,
    val paletteSize: Int,
    val clampedFromWidth: Int,
    val clampedFromHeight: Int,
) {
    val wasClamped: Boolean
        get() = width != clampedFromWidth || height != clampedFromHeight

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * Pure-Kotlin GIF89a writer. Feed ARGB frames (`0xAARRGGBB`) with
 * [encode]; the palette is derived once from all frames via median cut.
 */
class GifExporter(
    maxColors: Int = GifLimits.MAX_COLORS,
) {
    private val maxColors: Int = maxColors.coerceIn(2, 256)

    /**
     * Encode [frames] (each `width * height` ARGB ints) into GIF89a bytes.
     * Size is clamped to <= 720p and fps to <= 24.
     */
    fun encode(
        frames: List<IntArray>,
        width: Int,
        height: Int,
        fps: Double = 12.0,
        loop: Boolean = true,
    ): GifEncodeResult {
        require(width > 0 && height > 0) { "frame size must be positive" }
        require(frames.isNotEmpty()) { "at least one frame is required" }
        frames.forEach { frame ->
            require(frame.size.toLong() >= width.toLong() * height.toLong()) { "frame shorter than width*height" }
        }

        val (w, h) = GifLimits.clampSize(width, height)
        val clampedFrames =
            if (w == width && h == height) {
                frames
            } else {
                frames.map { downscale(it, width, height, w, h) }
            }
        val clampedFps = GifLimits.clampFps(fps)

        winCheck(w, h)

        val palette = MedianCutQuantizer.quantize(clampedFrames, w * h, maxColors)
        val indexed =
            clampedFrames.map { frame ->
                IndexedGifFrame(w, h, MedianCutQuantizer.mapToIndices(frame, w * h, palette))
            }

        val bytes = GifWriter().write(indexed, palette, clampedFps, loop)
        return GifEncodeResult(
            bytes = bytes,
            width = w,
            height = h,
            fps = clampedFps,
            frameCount = indexed.size,
            paletteSize = palette.size,
            clampedFromWidth = width,
            clampedFromHeight = height,
        )
    }

    /**
     * Bounded-RAM streaming GIF encode (TASK-P0D §3.4): pass 1 samples up to
     * 16 evenly spaced frames downscaled to <=160px for one global palette;
     * pass 2 pulls one frame at a time into reused buffers and streams LZW
     * to [outputStream]. Returns frames written. Peak delta stays < 64 MB.
     */
    fun encodeStreaming(
        width: Int,
        height: Int,
        frameCount: Int,
        fps: Int,
        outputStream: java.io.OutputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int) -> Unit = {},
        frameProvider: (Int) -> IntArray?,
    ): Int {
        require(width > 0 && height > 0) { "frame size must be positive" }
        require(frameCount > 0) { "frameCount must be positive" }
        val (w, h) = GifLimits.clampSize(width, height)
        val clampedFps = GifLimits.clampFps(fps.toDouble())
        winCheck(w, h)

        // Pass 1: global palette from <=16 evenly spaced downscaled samples.
        val sampleCount = minOf(16, frameCount)
        val samples = ArrayList<IntArray>(sampleCount)
        val sampleScale =
            minOf(160.0 / w.coerceAtLeast(1), 160.0 / h.coerceAtLeast(1), 1.0)
        val sampleW = max(1, (w * sampleScale).toInt())
        val sampleH = max(1, (h * sampleScale).toInt())
        for (s in 0 until sampleCount) {
            if (isCancelled()) return 0
            val index = if (sampleCount == 1) 0 else s * (frameCount - 1) / (sampleCount - 1)
            val frame = frameProvider(index) ?: continue
            require(frame.size.toLong() >= width.toLong() * height.toLong()) { "frame shorter than width*height" }
            val clamped = if (w == width && h == height) frame else downscale(frame, width, height, w, h)
            samples.add(
                if (sampleW == w &&
                    sampleH == h
                ) {
                    clamped.copyOf()
                } else {
                    downscale(clamped, w, h, sampleW, sampleH)
                },
            )
        }
        val palette =
            if (samples.isEmpty()) {
                intArrayOf(0xFF000000.toInt())
            } else {
                MedianCutQuantizer.quantize(samples, sampleW * sampleH, maxColors)
            }
        samples.clear()

        // Pass 2: stream frames one at a time.
        val writer = GifWriter()
        val paletteBits = writer.paletteBits(palette.size)
        val tableSize = 1 shl paletteBits
        val out = java.io.BufferedOutputStream(outputStream, 64 * 1024)

        fun writeAscii(text: String) {
            for (c in text) out.write(c.code)
        }

        fun writeShortLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        writeAscii("GIF89a")
        writeShortLe(w)
        writeShortLe(h)
        out.write((1 shl 7) or (7 shl 4) or (paletteBits - 1))
        out.write(0)
        out.write(0)
        for (i in 0 until tableSize) {
            val c = if (i < palette.size) palette[i] else 0xFF000000.toInt()
            out.write((c ushr 16) and 0xFF)
            out.write((c ushr 8) and 0xFF)
            out.write(c and 0xFF)
        }
        // Netscape loop extension.
        out.write(0x21)
        out.write(0xFF)
        out.write(0x0B)
        writeAscii("NETSCAPE2.0")
        out.write(0x03)
        out.write(0x01)
        writeShortLe(0)
        out.write(0x00)

        val delay = GifLimits.delayHundredths(clampedFps)
        val frameScratch = IntArray(w * h)
        var indexScratch = ByteArray(w * h)
        var written = 0
        for (index in 0 until frameCount) {
            if (isCancelled()) break
            val src = frameProvider(index) ?: break
            require(src.size.toLong() >= width.toLong() * height.toLong()) { "frame shorter than width*height" }
            val frame =
                when {
                    w == width && h == height -> {
                        src
                    }

                    // EXP-08: a reused oversized pixel buffer must still be
                    // downscaled (>= not ==) into the reused scratch frame.
                    src.size >= width * height -> {
                        downscaleInto(src, width, height, w, h, frameScratch)
                        frameScratch
                    }

                    else -> {
                        src
                    }
                }
            if (indexScratch.size < w * h) {
                // Grow-once scratch; encodeStreaming reuses it across frames.
                indexScratch = ByteArray(w * h)
            }
            MedianCutQuantizer.mapToIndicesInto(frame, w * h, palette, indexScratch)
            val indices = indexScratch
            // Graphic Control Extension.
            out.write(0x21)
            out.write(0xF9)
            out.write(0x04)
            out.write(0x04)
            writeShortLe(delay)
            out.write(0)
            out.write(0x00)
            // Image Descriptor.
            out.write(0x2C)
            writeShortLe(0)
            writeShortLe(0)
            writeShortLe(w)
            writeShortLe(h)
            out.write(0)
            val minCodeSize = max(2, paletteBits)
            out.write(minCodeSize)
            val compressed = LzwEncoder(minCodeSize).encode(indices)
            var offset = 0
            while (offset < compressed.size) {
                val len = min(255, compressed.size - offset)
                out.write(len)
                out.write(compressed, offset, len)
                offset += len
            }
            out.write(0)
            written++
            onProgress(written)
        }
        out.write(0x3B)
        out.flush()
        return written
    }

    private fun winCheck(
        w: Int,
        h: Int,
    ) {
        require(w <= GifLimits.MAX_WIDTH && h <= GifLimits.MAX_HEIGHT) { "GIF size ${w}x$h exceeds 720p bound" }
        require(w.toLong() * h.toLong() <= GifLimits.MAX_PIXELS.toLong()) { "GIF pixel count exceeds 720p bound" }
    }

    private fun downscale(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): IntArray {
        val out = IntArray(dstW * dstH)
        downscaleInto(src, srcW, srcH, dstW, dstH, out)
        return out
    }

    /** Zero-alloc box-average downscale writing directly into [dst]. */
    private fun downscaleInto(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        dst: IntArray,
    ) {
        for (y in 0 until dstH) {
            val y0 = y * srcH / dstH
            val y1 = max(y0 + 1, (y + 1) * srcH / dstH)
            for (x in 0 until dstW) {
                val x0 = x * srcW / dstW
                val x1 = max(x0 + 1, (x + 1) * srcW / dstW)
                var a = 0L
                var r = 0L
                var g = 0L
                var b = 0L
                var n = 0
                for (sy in y0 until min(y1, srcH)) {
                    for (sx in x0 until min(x1, srcW)) {
                        val c = src[sy * srcW + sx]
                        a += (c ushr 24) and 0xFF
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                }
                if (n == 0) {
                    dst[y * dstW + x] = src[(y0.coerceIn(0, srcH - 1)) * srcW + x0.coerceIn(0, srcW - 1)]
                } else {
                    dst[y * dstW + x] =
                        (((a / n).toInt() and 0xFF) shl 24) or
                        (((r / n).toInt() and 0xFF) shl 16) or
                        (((g / n).toInt() and 0xFF) shl 8) or
                        ((b / n).toInt() and 0xFF)
                }
            }
        }
    }
}
