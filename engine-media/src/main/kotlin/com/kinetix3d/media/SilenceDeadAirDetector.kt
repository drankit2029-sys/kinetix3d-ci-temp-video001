/*
 * Kinetix3D Studio — engine-media
 * TASK-051 WS-1: streaming silence, breath and dead-air detector.
 *
 * Strict purity invariant: zero android.* imports. Memory is O(frameSamples)
 * scratch plus one compact summary per hop (RMS dBFS, peak dBFS, ZCR and the
 * first zero-crossing offset); raw PCM is never retained for the whole stream.
 *
 * Half-open timestamp convention: every range is [startUs, endUs) with exact
 * duration endUs - startUs. Adjacent ranges are contiguous or strictly
 * monotonic (prev.endUs <= next.startUs).
 */

package com.kinetix3d.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/** Classification of one activity segment. */
enum class AudioSegmentKind {
    SPEECH,
    SILENCE,
    BREATH,
}

/** Half-open microsecond interval [startUs, endUs). */
data class TimeRangeUs(
    val startUs: Long,
    val endUs: Long,
) {
    val durationUs: Long
        get() = (endUs - startUs).coerceAtLeast(0L)
}

/** Detector tunables; adversarial values are sanitized, never thrown. */
data class SilenceDetectorConfig(
    val sampleRateHz: Int = 48_000,
    val channelCount: Int = 1,
    val frameDurationMs: Int = 20,
    val hopDurationMs: Int = 10,
    val onsetThresholdDb: Float = -36f,
    val holdThresholdDb: Float = -42f,
    val minSilenceDurationMs: Int = 350,
    val minSpeechDurationMs: Int = 120,
    val preRollMs: Int = 90,
    val postRollMs: Int = 140,
    val detectBreaths: Boolean = true,
    val breathMinZcr: Float = 0.22f,
    val breathMinDb: Float = -55f,
    val breathMaxDb: Float = -34f,
    val maxBreathDurationMs: Int = 450,
    val zeroCrossingSearchMs: Int = 5,
    val adaptiveNoiseFloor: Boolean = true,
    val noiseFloorTauDownSec: Float = 0.2f,
    val noiseFloorTauUpSec: Float = 4.0f,
) {
    internal fun sanitized(): SilenceDetectorConfig {
        val frame = frameDurationMs.coerceIn(5, 200)
        val hold = if (holdThresholdDb.isFinite()) holdThresholdDb.coerceIn(-110f, -6f) else -42f
        val onset =
            if (onsetThresholdDb.isFinite()) {
                onsetThresholdDb.coerceIn(hold + 1f, 0f)
            } else {
                maxOf(-36f, hold + 1f).coerceAtMost(0f)
            }
        val breathMin = if (breathMinDb.isFinite()) breathMinDb.coerceIn(-110f, -10f) else -55f
        val breathMax =
            if (breathMaxDb.isFinite()) {
                breathMaxDb.coerceIn(breathMin + 1f, 0f)
            } else {
                maxOf(-34f, breathMin + 1f).coerceAtMost(0f)
            }
        return copy(
            sampleRateHz = sampleRateHz.coerceIn(8_000, 192_000),
            channelCount = channelCount.coerceIn(1, 8),
            frameDurationMs = frame,
            hopDurationMs = hopDurationMs.coerceIn(1, frame),
            holdThresholdDb = hold,
            onsetThresholdDb = onset,
            minSilenceDurationMs = minSilenceDurationMs.coerceIn(0, 10_000),
            minSpeechDurationMs = minSpeechDurationMs.coerceIn(0, 10_000),
            preRollMs = preRollMs.coerceIn(0, 1_000),
            postRollMs = postRollMs.coerceIn(0, 1_000),
            breathMinZcr = if (breathMinZcr.isFinite()) breathMinZcr.coerceIn(0.05f, 0.95f) else 0.22f,
            breathMinDb = breathMin,
            breathMaxDb = breathMax,
            maxBreathDurationMs = maxBreathDurationMs.coerceIn(20, 2_000),
            zeroCrossingSearchMs = zeroCrossingSearchMs.coerceIn(0, 25),
            noiseFloorTauDownSec =
                if (noiseFloorTauDownSec.isFinite() && noiseFloorTauDownSec > 0f) {
                    noiseFloorTauDownSec.coerceIn(0.02f, 10f)
                } else {
                    0.2f
                },
            noiseFloorTauUpSec =
                if (noiseFloorTauUpSec.isFinite() && noiseFloorTauUpSec > 0f) {
                    noiseFloorTauUpSec.coerceIn(0.1f, 30f)
                } else {
                    4.0f
                },
        )
    }
}

/** One classified segment with aggregate features over its hops. */
data class AudioActivitySegment(
    val kind: AudioSegmentKind,
    val startUs: Long,
    val endUs: Long,
    val meanRmsDbfs: Float,
    val peakDbfs: Float,
    val meanZcr: Float,
)

/** Complete cut plan: segments, kept/removed ranges and conservation totals. */
data class SilenceCutPlan(
    val segments: List<AudioActivitySegment>,
    val keptRangesUs: List<TimeRangeUs>,
    val removedRangesUs: List<TimeRangeUs>,
    val totalDurationUs: Long,
    val keptDurationUs: Long,
    val removedDurationUs: Long,
    val estimatedNoiseFloorDbfs: Float,
    val speechRatio: Float,
)

/** Streaming silence/dead-air detector; feed PCM, then [finish] for the plan. */
class SilenceDeadAirDetector(
    val config: SilenceDetectorConfig = SilenceDetectorConfig(),
) {
    private val cfg = config.sanitized()
    private val frameSamples = (cfg.sampleRateHz.toLong() * cfg.frameDurationMs / 1000L).toInt().coerceAtLeast(1)
    private val hopSamples = (cfg.sampleRateHz.toLong() * cfg.hopDurationMs / 1000L).toInt().coerceAtLeast(1)
    private val zcSearchSamples = (cfg.sampleRateHz.toLong() * cfg.zeroCrossingSearchMs / 1000L).toInt()

    private class Hop(val startSample: Long, val rmsDbfs: Float, val peakDbfs: Float, val zcr: Float, val zcOffset: Short)

    private val hops = mutableListOf<Hop>()
    private val window = FloatArray(frameSamples)
    private var windowWrite = 0
    private var windowFilled = 0
    private var sinceHop = 0
    private var totalMonoSamples = 0L
    private var nextHopStart = 0L
    private var partialSum = 0.0
    private var partialCount = 0

    /** Feeds interleaved float PCM (count is clamped to the array size). */
    fun feedPcmFloat(
        samples: FloatArray,
        count: Int = samples.size,
    ) {
        val n = count.coerceIn(0, samples.size)
        for (i in 0 until n) {
            val x = samples[i].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
            partialSum += x.toDouble()
            partialCount++
            if (partialCount == cfg.channelCount) {
                pushMono((partialSum / cfg.channelCount).toFloat())
                partialSum = 0.0
                partialCount = 0
            }
        }
    }

    /** Feeds interleaved 16-bit PCM (count is clamped to the array size). */
    fun feedPcm16(
        samples: ShortArray,
        count: Int = samples.size,
    ) {
        val n = count.coerceIn(0, samples.size)
        for (i in 0 until n) {
            val x = (samples[i].toFloat() / 32768f).coerceIn(-1f, 1f)
            partialSum += x.toDouble()
            partialCount++
            if (partialCount == cfg.channelCount) {
                pushMono((partialSum / cfg.channelCount).toFloat())
                partialSum = 0.0
                partialCount = 0
            }
        }
    }

    /** Flushes the tail hop(s) and returns the cut plan. */
    fun finish(): SilenceCutPlan {
        // Zero-pad an incomplete trailing multi-channel frame (mean of the channels seen).
        if (partialCount > 0) {
            pushMono((partialSum / partialCount).toFloat())
            partialSum = 0.0
            partialCount = 0
        }
        flushTail()
        return buildPlan()
    }

    /** Clears every hop summary, the scratch window and counters for reuse. */
    fun reset() {
        hops.clear()
        window.fill(0f)
        windowWrite = 0
        windowFilled = 0
        sinceHop = 0
        totalMonoSamples = 0L
        nextHopStart = 0L
        partialSum = 0.0
        partialCount = 0
    }

    private fun pushMono(mono: Float) {
        window[windowWrite] = mono
        windowWrite = (windowWrite + 1) % frameSamples
        if (windowFilled < frameSamples) windowFilled++
        sinceHop++
        totalMonoSamples++
        if (sinceHop >= hopSamples) {
            summarizeHop(validSamples = windowFilled)
            sinceHop = 0
            nextHopStart = totalMonoSamples
        }
    }

    private fun flushTail() {
        val remaining = totalMonoSamples - nextHopStart
        if (remaining <= 0L) return
        summarizeHop(validSamples = minOf(remaining, frameSamples.toLong()).toInt())
    }

    private fun summarizeHop(validSamples: Int) {
        if (validSamples <= 0) return
        var sumSq = 0.0
        var peak = 0f
        var crossings = 0
        var prev = 0f
        var firstCrossing = -1
        var count = 0
        for (k in 0 until validSamples) {
            val idx = (windowWrite - validSamples + k + frameSamples) % frameSamples
            val x = window[idx]
            sumSq += x.toDouble() * x.toDouble()
            if (abs(x) > peak) peak = abs(x)
            if (count > 0 && abs(prev) >= 1e-5f && abs(x) >= 1e-5f && (prev > 0f) != (x > 0f)) {
                crossings++
                if (firstCrossing < 0) firstCrossing = k
            }
            prev = x
            count++
        }
        val rms = sqrt(sumSq / validSamples).toFloat()
        val rmsDbfs = (20f * log10(maxOf(rms, 1e-6f))).coerceIn(-120f, 0f)
        val peakDbfs = (20f * log10(maxOf(peak, 1e-6f))).coerceIn(-120f, 0f)
        val zcr = crossings.toFloat() / maxOf(1, validSamples - 1).toFloat()
        hops += Hop(nextHopStart, rmsDbfs, peakDbfs, zcr.coerceIn(0f, 1f), firstCrossing.toShort())
    }

    private fun us(sample: Long): Long = sample * 1_000_000L / cfg.sampleRateHz

    private fun msUs(ms: Int): Long = ms.toLong() * 1_000L

    private fun buildPlan(): SilenceCutPlan {
        val totalUs = us(totalMonoSamples)
        if (hops.isEmpty()) {
            return SilenceCutPlan(
                segments = emptyList(),
                keptRangesUs = emptyList(),
                removedRangesUs = if (totalUs > 0L) listOf(TimeRangeUs(0L, totalUs)) else emptyList(),
                totalDurationUs = totalUs,
                keptDurationUs = 0L,
                removedDurationUs = totalUs,
                estimatedNoiseFloorDbfs = -90f,
                speechRatio = 0f,
            )
        }
        var noiseFloor = minOf(hops[0].rmsDbfs, cfg.holdThresholdDb - 6f).coerceIn(-90f, -45f)
        val margin = cfg.onsetThresholdDb - cfg.holdThresholdDb
        val dtSec = cfg.hopDurationMs / 1000f
        val active = BooleanArray(hops.size)
        var isActive = false
        for (i in hops.indices) {
            val hop = hops[i]
            val effectiveHold: Float
            val effectiveOnset: Float
            if (cfg.adaptiveNoiseFloor) {
                effectiveHold = maxOf(cfg.holdThresholdDb, noiseFloor + 6f).coerceAtMost(-6f)
                effectiveOnset = maxOf(cfg.onsetThresholdDb, effectiveHold + margin).coerceAtMost(0f)
            } else {
                effectiveHold = cfg.holdThresholdDb
                effectiveOnset = cfg.onsetThresholdDb
            }
            if (!isActive && hop.rmsDbfs >= effectiveOnset) isActive = true
            if (isActive && hop.rmsDbfs < effectiveHold) isActive = false
            active[i] = isActive
            if (cfg.adaptiveNoiseFloor) {
                if (hop.rmsDbfs < noiseFloor) {
                    val alpha = 1f - exp(-dtSec / cfg.noiseFloorTauDownSec)
                    noiseFloor = (noiseFloor + alpha * (hop.rmsDbfs - noiseFloor)).coerceIn(-90f, -45f)
                } else if (hop.rmsDbfs < effectiveOnset) {
                    val alpha = 1f - exp(-dtSec / cfg.noiseFloorTauUpSec)
                    noiseFloor = (noiseFloor + alpha * (hop.rmsDbfs - noiseFloor)).coerceIn(-90f, -45f)
                }
            }
        }
        val filtered = filterRuns(active)
        val kinds = classifyRuns(filtered)
        val segments = buildSegments(kinds, totalUs)
        val kept = buildKept(kinds, totalUs)
        val removed = complement(kept, totalUs)
        val keptDuration = kept.sumOf { it.durationUs }
        val removedDuration = removed.sumOf { it.durationUs }
        return SilenceCutPlan(
            segments = segments,
            keptRangesUs = kept,
            removedRangesUs = removed,
            totalDurationUs = totalUs,
            keptDurationUs = keptDuration,
            removedDurationUs = removedDuration,
            estimatedNoiseFloorDbfs = noiseFloor,
            speechRatio = if (totalUs > 0L) (keptDuration.toFloat() / totalUs.toFloat()).coerceIn(0f, 1f) else 0f,
        )
    }

    private fun isBreathHop(hop: Hop): Boolean =
        hop.rmsDbfs in cfg.breathMinDb..cfg.breathMaxDb &&
            hop.zcr >= cfg.breathMinZcr &&
            hop.rmsDbfs < cfg.onsetThresholdDb

    private fun runDurationMs(
        startHop: Int,
        endHopExclusive: Int,
    ): Int = (endHopExclusive - startHop) * cfg.hopDurationMs

    private fun filterRuns(active: BooleanArray): BooleanArray {
        val result = active.copyOf()
        repeat(3) {
            var changed = false
            val runs = runsOf(result)
            runs.forEach { (state, start, end) ->
                val durationMs = runDurationMs(start, end)
                if (state) {
                    if (durationMs < cfg.minSpeechDurationMs) {
                        for (k in start until end) result[k] = false
                        changed = true
                    }
                } else if (start > 0 && end < result.size && durationMs < cfg.minSilenceDurationMs) {
                    for (k in start until end) result[k] = true
                    changed = true
                }
            }
            if (!changed) return@repeat
        }
        return result
    }

    private fun classifyRuns(filtered: BooleanArray): List<Pair<AudioSegmentKind, IntRange>> {
        val out = mutableListOf<Pair<AudioSegmentKind, IntRange>>()
        runsOf(filtered).forEach { (isSpeech, start, end) ->
            if (isSpeech) {
                out += AudioSegmentKind.SPEECH to (start until end)
                return@forEach
            }
            if (!cfg.detectBreaths) {
                out += AudioSegmentKind.SILENCE to (start until end)
                return@forEach
            }
            var cursor = start
            var k = start
            while (k < end) {
                if (isBreathHop(hops[k])) {
                    var breathEnd = k
                    while (breathEnd < end && isBreathHop(hops[breathEnd])) breathEnd++
                    val durationMs = runDurationMs(k, breathEnd)
                    if (durationMs in cfg.hopDurationMs..cfg.maxBreathDurationMs) {
                        if (k > cursor) out += AudioSegmentKind.SILENCE to (cursor until k)
                        out += AudioSegmentKind.BREATH to (k until breathEnd)
                        cursor = breathEnd
                    }
                    k = breathEnd
                } else {
                    k++
                }
            }
            if (cursor < end) out += AudioSegmentKind.SILENCE to (cursor until end)
        }
        return out
    }

    private fun buildSegments(
        kinds: List<Pair<AudioSegmentKind, IntRange>>,
        totalUs: Long,
    ): List<AudioActivitySegment> =
        kinds.map { (kind, range) ->
            var sumRms = 0.0
            var peak = -120f
            var sumZcr = 0.0
            var count = 0
            for (k in range) {
                val hop = hops[k]
                sumRms += hop.rmsDbfs
                if (hop.peakDbfs > peak) peak = hop.peakDbfs
                sumZcr += hop.zcr
                count++
            }
            val startUs = us(hops[range.first].startSample)
            val endUs = if (range.last + 1 < hops.size) us(hops[range.last + 1].startSample) else totalUs
            AudioActivitySegment(
                kind = kind,
                startUs = startUs,
                endUs = endUs,
                meanRmsDbfs = if (count > 0) (sumRms / count).toFloat() else -120f,
                peakDbfs = peak,
                meanZcr = if (count > 0) (sumZcr / count).toFloat() else 0f,
            )
        }

    private fun buildKept(
        kinds: List<Pair<AudioSegmentKind, IntRange>>,
        totalUs: Long,
    ): List<TimeRangeUs> {
        val zcTimes =
            hops.mapNotNull { hop ->
                if (hop.zcOffset >= 0) us(hop.startSample + hop.zcOffset.toLong()) else null
            }
        val raw =
            kinds.filter { it.first == AudioSegmentKind.SPEECH }.map { (_, range) ->
                val startUs = us(hops[range.first].startSample)
                val endUs = if (range.last + 1 < hops.size) us(hops[range.last + 1].startSample) else totalUs
                TimeRangeUs(
                    (startUs - msUs(cfg.preRollMs)).coerceIn(0L, totalUs),
                    (endUs + msUs(cfg.postRollMs)).coerceIn(0L, totalUs),
                )
            }
        val snapUs = msUs(cfg.zeroCrossingSearchMs)
        val snapped =
            raw.map { range ->
                if (snapUs <= 0L || zcTimes.isEmpty()) return@map range
                // Clamped edges stay at the stream bounds; only interior boundaries snap.
                val start = if (range.startUs == 0L) 0L else nearestZc(zcTimes, range.startUs, snapUs) ?: range.startUs
                val end = if (range.endUs == totalUs) totalUs else nearestZc(zcTimes, range.endUs, snapUs) ?: range.endUs
                if (start < end && start >= 0L && end <= totalUs) TimeRangeUs(start, end) else range
            }.sortedBy { it.startUs }
        val coalesced = mutableListOf<TimeRangeUs>()
        snapped.forEach { range ->
            val last = coalesced.lastOrNull()
            if (last != null && range.startUs <= last.endUs) {
                coalesced[coalesced.size - 1] = TimeRangeUs(last.startUs, maxOf(last.endUs, range.endUs))
            } else {
                coalesced += range
            }
        }
        return coalesced.filter { it.endUs > it.startUs }
    }

    private fun nearestZc(
        times: List<Long>,
        boundaryUs: Long,
        snapUs: Long,
    ): Long? = times.filter { abs(it - boundaryUs) <= snapUs }.minByOrNull { abs(it - boundaryUs) }

    private fun complement(
        kept: List<TimeRangeUs>,
        totalUs: Long,
    ): List<TimeRangeUs> {
        val removed = mutableListOf<TimeRangeUs>()
        var cursor = 0L
        kept.forEach { range ->
            if (range.startUs > cursor) removed += TimeRangeUs(cursor, range.startUs)
            cursor = maxOf(cursor, range.endUs)
        }
        if (cursor < totalUs) removed += TimeRangeUs(cursor, totalUs)
        return removed.filter { it.endUs > it.startUs }
    }

    private fun runsOf(states: BooleanArray): List<Triple<Boolean, Int, Int>> {
        val runs = mutableListOf<Triple<Boolean, Int, Int>>()
        var k = 0
        while (k < states.size) {
            val state = states[k]
            var end = k
            while (end < states.size && states[end] == state) end++
            runs += Triple(state, k, end)
            k = end
        }
        return runs
    }

    companion object {
        /** Streams float chunks from [chunkProvider] until null, honoring cooperative cancellation. */
        suspend fun analyzeFloatStream(
            sampleRateHz: Int = 48_000,
            channelCount: Int = 1,
            config: SilenceDetectorConfig =
                SilenceDetectorConfig(
                    sampleRateHz = sampleRateHz,
                    channelCount = channelCount,
                ),
            chunkProvider: suspend () -> FloatArray?,
        ): SilenceCutPlan {
            val resolved = config.copy(sampleRateHz = sampleRateHz, channelCount = channelCount).sanitized()
            val detector = SilenceDeadAirDetector(resolved)
            while (true) {
                currentCoroutineContext().ensureActive()
                val chunk = chunkProvider() ?: break
                detector.feedPcmFloat(chunk)
                currentCoroutineContext().ensureActive()
            }
            return detector.finish()
        }
    }
}
