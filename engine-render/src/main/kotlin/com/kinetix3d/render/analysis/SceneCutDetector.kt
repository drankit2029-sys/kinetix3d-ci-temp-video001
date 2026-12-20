/*
 * Kinetix3D Studio — engine-render
 * TASK-050 WS-1: pure-JVM scene cut & dissolve transition detector with a
 * memory-bounded streaming API.
 *
 * Strict purity invariant: zero android.* imports. Luma extraction uses the
 * same Rec.709 weights as kernels/ColorAndTimeKernels.kt (0.2126 / 0.7152 /
 * 0.0722). Per frame only a compact descriptor (~512 B at defaults) is kept:
 * a normalized luma histogram plus spatial block means and the timestamp.
 * Raw frame buffers are never retained.
 */

package com.kinetix3d.render.analysis

import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Kind of detected transition. */
enum class CutType {
    HARD_CUT,
    DISSOLVE_TRANSITION,
}

/** Tunables for [SceneCutDetector]; adversarial values are sanitized, never thrown. */
data class SceneCutConfig(
    val gridCols: Int = 4,
    val gridRows: Int = 4,
    val histogramBins: Int = 32,
    val sampleStride: Int = 2,
    val adaptiveWindowRadius: Int = 8,
    val thresholdMultiplier: Float = 2.5f,
    val minHardCutScore: Float = 0.25f,
    val minShotDurationUs: Long = 500_000L,
    val suppressFlashFrames: Boolean = true,
    val flashLookaheadFrames: Int = 2,
    val dissolveThreshold: Float = 0.14f,
    val dissolveMinFrames: Int = 4,
) {
    internal fun sanitized(): SceneCutConfig =
        copy(
            gridCols = gridCols.coerceIn(2, 16),
            gridRows = gridRows.coerceIn(2, 16),
            histogramBins = histogramBins.coerceIn(16, 256),
            sampleStride = sampleStride.coerceAtLeast(1),
            adaptiveWindowRadius = adaptiveWindowRadius.coerceIn(2, 32),
            thresholdMultiplier = if (thresholdMultiplier.isFinite()) thresholdMultiplier.coerceAtLeast(1.0f) else 2.5f,
            minHardCutScore =
                if (minHardCutScore.isFinite() && minHardCutScore > 0f) minHardCutScore.coerceAtMost(1.0f) else 0.25f,
            minShotDurationUs = minShotDurationUs.coerceAtLeast(0L),
            flashLookaheadFrames = flashLookaheadFrames.coerceIn(1, 4),
            dissolveThreshold =
                if (dissolveThreshold.isFinite() && dissolveThreshold > 0f) {
                    dissolveThreshold.coerceAtMost(1.0f)
                } else {
                    0.14f
                },
            dissolveMinFrames = dissolveMinFrames.coerceAtLeast(2),
        )
}

/** One accepted transition. */
data class SceneCutEvent(
    val frameIndex: Int,
    val timestampUs: Long,
    val cutType: CutType,
    val score: Float,
    val histogramDistance: Float,
    val blockLumaDistance: Float,
    val adaptiveThreshold: Float,
    val transitionStartFrame: Int = frameIndex,
    val transitionEndFrame: Int = frameIndex,
)

/** Contiguous shot range covering frames [startFrame, endFrame]. */
data class ShotSegment(
    val shotIndex: Int,
    val startFrame: Int,
    val endFrame: Int,
    val startTimestampUs: Long,
    val endTimestampUs: Long,
)

/** Full analysis output for one sequence. */
data class SceneCutAnalysisResult(
    val frameCount: Int,
    val cuts: List<SceneCutEvent>,
    val shots: List<ShotSegment>,
    val frameScores: List<Float>,
)

/** Streaming scene cut detector; see the file header for the purity and memory invariants. */
class SceneCutDetector(
    config: SceneCutConfig = SceneCutConfig(),
) {
    private val cfg = config.sanitized()

    private data class FrameDescriptor(
        val histogram: FloatArray,
        val blockMeans: FloatArray,
        val timestampUs: Long?,
    )

    private val descriptors = mutableListOf<FrameDescriptor>()

    /**
     * Pushes one RGBA8888 frame. Frames are assumed opaque or premultiplied:
     * the alpha byte at offset + 3 is ignored and alpha is never unpremultiplied.
     */
    fun pushRgba8888(
        rgbaBytes: ByteArray,
        width: Int,
        height: Int,
        timestampUs: Long? = null,
        rowStrideBytes: Int = width * 4,
    ) {
        val hist = FloatArray(cfg.histogramBins)
        val blockSums = DoubleArray(cfg.gridCols * cfg.gridRows)
        val blockCounts = IntArray(blockSums.size)
        var total = 0
        if (width > 0 && height > 0 && rowStrideBytes.toLong() >= width.toLong() * 4L) {
            val size = rgbaBytes.size.toLong()
            rowLoop@ for (y in 0 until height step cfg.sampleStride) {
                val rowBase = y.toLong() * rowStrideBytes.toLong()
                if (rowBase + 4L > size) break
                var x = 0
                while (x < width) {
                    val offset = rowBase + x.toLong() * 4L
                    if (offset + 4L > size) break@rowLoop
                    val i = offset.toInt()
                    val r = (rgbaBytes[i].toInt() and 0xFF) / 255f
                    val g = (rgbaBytes[i + 1].toInt() and 0xFF) / 255f
                    val b = (rgbaBytes[i + 2].toInt() and 0xFF) / 255f
                    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                    val bin = (luma * (cfg.histogramBins - 1)).roundToInt().coerceIn(0, cfg.histogramBins - 1)
                    hist[bin] += 1f
                    val blockIdx = blockIndex(x, y, width, height)
                    blockSums[blockIdx] += luma.toDouble()
                    blockCounts[blockIdx]++
                    total++
                    x += cfg.sampleStride
                }
            }
        }
        descriptors += buildDescriptor(hist, blockSums, blockCounts, total, timestampUs)
    }

    /** Pushes one 8-bit luma frame. */
    fun pushLuma8(
        lumaBytes: ByteArray,
        width: Int,
        height: Int,
        timestampUs: Long? = null,
        rowStrideBytes: Int = width,
    ) {
        val hist = FloatArray(cfg.histogramBins)
        val blockSums = DoubleArray(cfg.gridCols * cfg.gridRows)
        val blockCounts = IntArray(blockSums.size)
        var total = 0
        if (width > 0 && height > 0 && rowStrideBytes.toLong() >= width.toLong()) {
            val size = lumaBytes.size.toLong()
            rowLoop@ for (y in 0 until height step cfg.sampleStride) {
                val rowBase = y.toLong() * rowStrideBytes.toLong()
                if (rowBase + 1L > size) break
                var x = 0
                while (x < width) {
                    val offset = rowBase + x.toLong()
                    if (offset + 1L > size) break@rowLoop
                    val luma = (lumaBytes[offset.toInt()].toInt() and 0xFF) / 255f
                    val bin = (luma * (cfg.histogramBins - 1)).roundToInt().coerceIn(0, cfg.histogramBins - 1)
                    hist[bin] += 1f
                    val blockIdx = blockIndex(x, y, width, height)
                    blockSums[blockIdx] += luma.toDouble()
                    blockCounts[blockIdx]++
                    total++
                    x += cfg.sampleStride
                }
            }
        }
        descriptors += buildDescriptor(hist, blockSums, blockCounts, total, timestampUs)
    }

    /** Analyses all pushed frames and returns cuts, shots and per-frame scores. */
    fun finish(
        frameIntervalUs: Long = 33_333L,
        shouldCancel: () -> Boolean = { false },
    ): SceneCutAnalysisResult {
        if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
        val n = descriptors.size
        if (n == 0) return SceneCutAnalysisResult(0, emptyList(), emptyList(), emptyList())
        val safeInterval = frameIntervalUs.coerceAtLeast(1L)
        val timestamps = normalizeTimestamps(safeInterval)
        if (n == 1) {
            return SceneCutAnalysisResult(
                1,
                emptyList(),
                listOf(ShotSegment(0, 0, 0, timestamps[0], timestamps[0])),
                listOf(0f),
            )
        }
        val scores = FloatArray(n)
        val histDistances = FloatArray(n)
        val blockDistances = FloatArray(n)
        for (i in 1 until n) {
            val dHist = histogramDistance(descriptors[i - 1].histogram, descriptors[i].histogram)
            val dBlock = blockDistance(descriptors[i - 1].blockMeans, descriptors[i].blockMeans)
            histDistances[i] = dHist
            blockDistances[i] = dBlock
            scores[i] = (0.55f * dHist + 0.45f * dBlock).coerceIn(0f, 1f)
        }
        val thresholds = FloatArray(n)
        for (i in 1 until n) {
            if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
            thresholds[i] = adaptiveThreshold(scores, i)
        }
        val accepted = BooleanArray(n)
        val cuts = mutableListOf<SceneCutEvent>()
        var lastCutTimestampUs = timestamps[0]
        var i = 1
        while (i < n) {
            if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
            if (scores[i] >= thresholds[i]) {
                var suppressed = false
                if (cfg.suppressFlashFrames) {
                    for (k in 1..cfg.flashLookaheadFrames) {
                        if (i + k >= n) break
                        if (combinedScore(i - 1, i + k) < cfg.minHardCutScore) {
                            suppressed = true
                            i += k
                            break
                        }
                    }
                }
                if (!suppressed && timestamps[i] - lastCutTimestampUs >= cfg.minShotDurationUs) {
                    accepted[i] = true
                    cuts +=
                        SceneCutEvent(
                            frameIndex = i,
                            timestampUs = timestamps[i],
                            cutType = CutType.HARD_CUT,
                            score = scores[i],
                            histogramDistance = histDistances[i],
                            blockLumaDistance = blockDistances[i],
                            adaptiveThreshold = thresholds[i],
                        )
                    lastCutTimestampUs = timestamps[i]
                }
            }
            i++
        }
        detectDissolves(
            scores,
            thresholds,
            histDistances,
            blockDistances,
            timestamps,
            accepted,
            cuts,
            lastCutTimestampUs,
            shouldCancel,
        )
        val sortedCuts = cuts.sortedBy { it.frameIndex }
        return SceneCutAnalysisResult(n, sortedCuts, segmentShots(sortedCuts, timestamps), scores.toList())
    }

    /** Clears every accumulated descriptor and the frame counter for reuse. */
    fun reset() {
        descriptors.clear()
    }

    /** Batch RGBA8888 convenience entrypoint; resets state first. */
    fun detectRgba8888(
        frames: List<ByteArray>,
        width: Int,
        height: Int,
        timestampsUs: List<Long>? = null,
        frameIntervalUs: Long = 33_333L,
        rowStrideBytes: Int = width * 4,
        shouldCancel: () -> Boolean = { false },
    ): SceneCutAnalysisResult {
        reset()
        val safeInterval = frameIntervalUs.coerceAtLeast(1L)
        frames.forEachIndexed { i, frame ->
            if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
            pushRgba8888(
                frame,
                width,
                height,
                timestampsUs?.getOrNull(i) ?: (i.toLong() * safeInterval),
                rowStrideBytes,
            )
        }
        return finish(frameIntervalUs, shouldCancel)
    }

    /** Batch Luma8 convenience entrypoint; resets state first. */
    fun detectLuma8(
        frames: List<ByteArray>,
        width: Int,
        height: Int,
        timestampsUs: List<Long>? = null,
        frameIntervalUs: Long = 33_333L,
        rowStrideBytes: Int = width,
        shouldCancel: () -> Boolean = { false },
    ): SceneCutAnalysisResult {
        reset()
        val safeInterval = frameIntervalUs.coerceAtLeast(1L)
        frames.forEachIndexed { i, frame ->
            if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
            pushLuma8(frame, width, height, timestampsUs?.getOrNull(i) ?: (i.toLong() * safeInterval), rowStrideBytes)
        }
        return finish(frameIntervalUs, shouldCancel)
    }

    private fun blockIndex(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): Int {
        val bx = ((x.toLong() * cfg.gridCols) / width).toInt().coerceIn(0, cfg.gridCols - 1)
        val by = ((y.toLong() * cfg.gridRows) / height).toInt().coerceIn(0, cfg.gridRows - 1)
        return by * cfg.gridCols + bx
    }

    private fun buildDescriptor(
        hist: FloatArray,
        blockSums: DoubleArray,
        blockCounts: IntArray,
        total: Int,
        timestampUs: Long?,
    ): FrameDescriptor {
        if (total > 0) {
            for (k in hist.indices) hist[k] /= total
        }
        val blockMeans =
            FloatArray(blockSums.size) { k ->
                if (blockCounts[k] > 0) (blockSums[k] / blockCounts[k]).toFloat() else 0f
            }
        return FrameDescriptor(hist, blockMeans, timestampUs)
    }

    private fun normalizeTimestamps(safeInterval: Long): LongArray {
        val out = LongArray(descriptors.size)
        for (i in descriptors.indices) {
            val raw = descriptors[i].timestampUs ?: (i.toLong() * safeInterval)
            out[i] = if (i == 0) raw else maxOf(raw, out[i - 1])
        }
        return out
    }

    private fun histogramDistance(
        a: FloatArray,
        b: FloatArray,
    ): Float {
        var bc = 0f
        var aSum = 0f
        var bSum = 0f
        for (k in a.indices) {
            aSum += a[k]
            bSum += b[k]
            bc += sqrt(maxOf(0f, a[k] * b[k]))
        }
        if (aSum <= 0f && bSum <= 0f) return 0f
        return sqrt(maxOf(0f, 1f - bc)).coerceIn(0f, 1f)
    }

    private fun blockDistance(
        a: FloatArray,
        b: FloatArray,
    ): Float {
        if (a.isEmpty()) return 0f
        var sum = 0f
        for (k in a.indices) sum += abs(a[k] - b[k])
        return (sum / a.size).coerceIn(0f, 1f)
    }

    private fun combinedScore(
        a: Int,
        b: Int,
    ): Float {
        val dHist = histogramDistance(descriptors[a].histogram, descriptors[b].histogram)
        val dBlock = blockDistance(descriptors[a].blockMeans, descriptors[b].blockMeans)
        return (0.55f * dHist + 0.45f * dBlock).coerceIn(0f, 1f)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2f else sorted[mid]
    }

    private fun adaptiveThreshold(
        scores: FloatArray,
        i: Int,
    ): Float {
        val lo = maxOf(1, i - cfg.adaptiveWindowRadius)
        val hi = minOf(scores.size - 1, i + cfg.adaptiveWindowRadius)
        val window = (lo..hi).filter { it != i }.map { scores[it] }
        if (window.isEmpty()) return cfg.minHardCutScore
        val localMedian = median(window)
        val mad = median(window.map { abs(it - localMedian) })
        return maxOf(cfg.minHardCutScore, localMedian + cfg.thresholdMultiplier * mad)
    }

    private fun detectDissolves(
        scores: FloatArray,
        thresholds: FloatArray,
        histDistances: FloatArray,
        blockDistances: FloatArray,
        timestamps: LongArray,
        accepted: BooleanArray,
        cuts: MutableList<SceneCutEvent>,
        lastCutTimestampUs: Long,
        shouldCancel: () -> Boolean,
    ) {
        val n = scores.size
        var lastCutTs = lastCutTimestampUs
        var j = 1
        while (j < n) {
            if (shouldCancel()) throw CancellationException("Scene cut detection cancelled")
            if (scores[j] >= cfg.dissolveThreshold && !accepted[j]) {
                var end = j
                while (end + 1 < n && scores[end + 1] >= cfg.dissolveThreshold && !accepted[end + 1]) end++
                val length = end - j + 1
                val start = j
                if (length >= cfg.dissolveMinFrames && start - 1 >= 0) {
                    val netChange = combinedScore(start - 1, end)
                    var cumulative = 0f
                    var monotonic = true
                    for (k in 0 until length) {
                        cumulative = combinedScore(start - 1, start + k)
                        if (k > 0 && cumulative + 1e-4f < combinedScore(start - 1, start + k - 1)) monotonic = false
                    }
                    val withinCooldown = timestamps[start] - lastCutTs >= cfg.minShotDurationUs
                    if (netChange >= cfg.minHardCutScore && monotonic && withinCooldown) {
                        accepted[start] = true
                        cuts +=
                            SceneCutEvent(
                                frameIndex = start,
                                timestampUs = timestamps[start],
                                cutType = CutType.DISSOLVE_TRANSITION,
                                score = scores[start],
                                histogramDistance = histDistances[start],
                                blockLumaDistance = blockDistances[start],
                                adaptiveThreshold = thresholds[start],
                                transitionStartFrame = start,
                                transitionEndFrame = end,
                            )
                        lastCutTs = timestamps[start]
                    }
                }
                j = end + 1
            } else {
                j++
            }
        }
    }

    private fun segmentShots(
        cuts: List<SceneCutEvent>,
        timestamps: LongArray,
    ): List<ShotSegment> {
        val n = timestamps.size
        val shots = mutableListOf<ShotSegment>()
        var start = 0
        var shotIndex = 0
        for (cut in cuts) {
            val end = cut.frameIndex - 1
            if (end >= start) {
                shots += ShotSegment(shotIndex++, start, end, timestamps[start], timestamps[end])
            }
            start = cut.frameIndex
        }
        if (start <= n - 1) {
            shots += ShotSegment(shotIndex, start, n - 1, timestamps[start], timestamps[n - 1])
        }
        return shots
    }
}
