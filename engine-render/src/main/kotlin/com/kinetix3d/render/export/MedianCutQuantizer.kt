/*
 * Kinetix3D Studio — engine-render
 * Median-cut color quantization for the pure-Kotlin GIF89a exporter.
 * No android.*: JVM-testable.
 */

package com.kinetix3d.render.export

import kotlin.math.max
import kotlin.math.min

/** Median-cut color quantization over ARGB pixels. */
object MedianCutQuantizer {
    /** Cap on distinct colors tracked (memory bound on photographic frames). */
    const val MAX_UNIQUE_COLORS: Int = 32_768

    /** Cap on the per-frame nearest-color cache (bounded-RAM streaming GIF). */
    const val MAX_COLOR_CACHE: Int = 32_768

    /**
     * Returns a palette of <= [maxColors] ARGB entries (opaque; alpha folded
     * into the color). Deterministic ordering by first split sequence.
     */
    fun quantize(
        frames: List<IntArray>,
        pixelsPerFrame: Int,
        maxColors: Int = 256,
    ): IntArray {
        val histogram = HashMap<Int, Int>()
        for (frame in frames) {
            val limit = min(frame.size, pixelsPerFrame)
            var i = 0
            while (i < limit) {
                val argb = frame[i]
                // Fully transparent pixels map to a single entry.
                val key = if ((argb ushr 24) == 0) 0 else (argb or (0xFF shl 24))
                val existing = histogram[key]
                if (existing != null) {
                    histogram[key] = existing + 1
                } else if (histogram.size < MAX_UNIQUE_COLORS) {
                    histogram[key] = 1
                }
                i++
            }
        }
        if (histogram.isEmpty()) return intArrayOf(0xFF000000.toInt())

        val colors = histogram.keys.toIntArray()
        val counts = IntArray(colors.size) { histogram.getValue(colors[it]) }
        if (colors.size <= maxColors) return colors

        data class Box(
            val from: Int,
            val to: Int,
            val range: Long,
            val channel: Int,
        )

        fun boxRange(
            from: Int,
            to: Int,
        ): Pair<Long, Int> {
            var rMin = Int.MAX_VALUE
            var rMax = Int.MIN_VALUE
            var gMin = Int.MAX_VALUE
            var gMax = Int.MIN_VALUE
            var bMin = Int.MAX_VALUE
            var bMax = Int.MIN_VALUE
            for (i in from until to) {
                val c = colors[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                rMin = min(rMin, r)
                rMax = max(rMax, r)
                gMin = min(gMin, g)
                gMax = max(gMax, g)
                bMin = min(bMin, b)
                bMax = max(bMax, b)
            }
            val rRange = (rMax - rMin).toLong()
            val gRange = (gMax - gMin).toLong()
            val bRange = (bMax - bMin).toLong()
            val (bestRange, channel) =
                when {
                    rRange >= gRange && rRange >= bRange -> rRange to 16
                    gRange >= bRange -> gRange to 8
                    else -> bRange to 0
                }
            // Weight channel range by perceptual importance.
            val weighted = bestRange * if (channel == 8) 2L else 1L
            return weighted to channel
        }

        val boxes = ArrayList<Box>()
        val firstRange = boxRange(0, colors.size)
        boxes.add(Box(0, colors.size, firstRange.first, firstRange.second))

        while (boxes.size < maxColors) {
            // Pick splittable box with largest range.
            var bestIndex = -1
            var bestRange = -1L
            for ((idx, box) in boxes.withIndex()) {
                if (box.to - box.from > 1 && box.range > bestRange) {
                    bestRange = box.range
                    bestIndex = idx
                }
            }
            if (bestIndex < 0) break
            val box = boxes.removeAt(bestIndex)
            // Sort slice by box channel then split at weighted median.
            val indices = (box.from until box.to).toMutableList()
            val channelShift = box.channel
            indices.sortBy { (colors[it] ushr channelShift) and 0xFF }
            // Reorder colors+counts in lockstep for the slice (EXP-01): a count
            // left attached to the wrong color corrupts both the median split
            // weights and the count-weighted palette averages.
            val sortedColors = IntArray(indices.size) { colors[indices[it]] }
            val sortedCounts = IntArray(indices.size) { counts[indices[it]] }
            for (i in indices.indices) {
                colors[box.from + i] = sortedColors[i]
                counts[box.from + i] = sortedCounts[i]
            }

            var total = 0L
            for (i in box.from until box.to) total += counts[i]
            var acc = 0L
            var split = box.from + 1
            for (i in box.from until box.to - 1) {
                acc += counts[i]
                if (acc * 2 >= total) {
                    split = i + 1
                    break
                }
            }
            split = split.coerceIn(box.from + 1, box.to - 1)
            val rangeA = boxRange(box.from, split)
            val rangeB = boxRange(split, box.to)
            boxes.add(Box(box.from, split, rangeA.first, rangeA.second))
            boxes.add(Box(split, box.to, rangeB.first, rangeB.second))
        }

        // Palette = count-weighted average of each box.
        val palette = IntArray(boxes.size)
        for ((idx, box) in boxes.withIndex()) {
            var a = 0L
            var r = 0L
            var g = 0L
            var b = 0L
            var n = 0L
            for (i in box.from until box.to) {
                val c = colors[i]
                val w = counts[i].toLong()
                a += ((c ushr 24) and 0xFF) * w
                r += ((c ushr 16) and 0xFF) * w
                g += ((c ushr 8) and 0xFF) * w
                b += (c and 0xFF) * w
                n += w
            }
            if (n == 0L) {
                palette[idx] = 0xFF000000.toInt()
            } else {
                palette[idx] =
                    (((a / n).toInt() and 0xFF) shl 24) or
                    (((r / n).toInt() and 0xFF) shl 16) or
                    (((g / n).toInt() and 0xFF) shl 8) or
                    ((b / n).toInt() and 0xFF)
            }
        }
        return palette
    }

    /** Map ARGB [pixels] to nearest palette indices (cached per color). */
    fun mapToIndices(
        pixels: IntArray,
        pixelCount: Int,
        palette: IntArray,
    ): ByteArray {
        val out = ByteArray(pixelCount)
        mapToIndicesInto(pixels, pixelCount, palette, out)
        return out
    }

    /** Bounded-RAM variant writing into a caller-owned reused buffer. */
    fun mapToIndicesInto(
        pixels: IntArray,
        pixelCount: Int,
        palette: IntArray,
        out: ByteArray,
    ) {
        val cache = HashMap<Int, Int>()
        val limit = min(pixelCount, pixels.size)
        for (i in 0 until limit) {
            val argb = pixels[i]
            val key = if ((argb ushr 24) == 0) 0 else (argb or (0xFF shl 24))
            // Bounded cache (TASK-P0D PSS): noisy frames must not grow the
            // per-frame color cache without limit (heap PSS spike).
            val cached = cache[key]
            val index =
                if (cached != null) {
                    cached
                } else {
                    val computed = nearestIndex(key, palette)
                    if (cache.size < MAX_COLOR_CACHE) cache[key] = computed
                    computed
                }
            out[i] = index.toByte()
        }
    }

    private fun nearestIndex(
        argb: Int,
        palette: IntArray,
    ): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        var best = 0
        var bestDist = Long.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val dr = r - ((c ushr 16) and 0xFF)
            val dg = g - ((c ushr 8) and 0xFF)
            val db = b - (c and 0xFF)
            // Weighted Euclidean (perceptual-ish).
            val dist = dr.toLong() * dr * 3 + dg.toLong() * dg * 6 + db.toLong() * db
            if (dist < bestDist) {
                bestDist = dist
                best = i
            }
        }
        return best
    }
}
