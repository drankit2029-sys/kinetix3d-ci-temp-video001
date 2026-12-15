/*
 * Kinetix3D Studio — :engine-media
 * ITU-R BS.1770-4 loudness metering (48 kHz), 4x true-peak and target-LUFS
 * normalization helpers. Zero heap allocation in the hot path: every buffer
 * and filter state is preallocated in the constructor.
 */

package com.kinetix3d.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * ITU-R BS.1770-4 stereo loudness meter: K-weighting (double precision
 * DF-II transposed), 400 ms momentary, 3 s short-term, gated integrated LUFS
 * with an O(1) 801-bin histogram, sample peak and 4x oversampled true peak.
 *
 * [process] is allocation-free in steady state.
 */
class LufsLoudnessMeter(
    sampleRateHz: Int = 48_000,
) {
    companion object {
        const val SILENCE_LUFS: Float = -120f
        const val TARGET_YOUTUBE_LUFS: Float = -14.0f
        const val TARGET_PODCAST_LUFS: Float = -16.0f
        const val TARGET_BROADCAST_LUFS: Float = -23.0f

        private const val LUFS_OFFSET = -0.691
        private const val ABSOLUTE_GATE_LUFS = -70.0
        private const val RELATIVE_GATE_LU = -10.0
        private const val HIST_MIN_LUFS = -70.0
        private const val HIST_BIN_WIDTH = 0.1
        private const val HIST_BINS = 801
        private const val SUB_BLOCKS = 30
        private const val TRUE_PEAK_PHASES = 4
        private const val TRUE_PEAK_TAPS = 12

        // ITU-R BS.1770-4 Annex 1 K-weighting coefficients at 48 kHz.
        private const val S1_B0 = 1.53512485958697
        private const val S1_B1 = -2.69169618940638
        private const val S1_B2 = 1.19839281085285
        private const val S1_A1 = -1.69065929318241
        private const val S1_A2 = 0.73248077421585
        private const val S2_B0 = 1.0
        private const val S2_B1 = -2.0
        private const val S2_B2 = 1.0
        private const val S2_A1 = -1.99004745483398
        private const val S2_A2 = 0.99007225036621

        /** 4-phase, 12-tap windowed-sinc polyphase interpolation bank. */
        private val TRUE_PEAK_COEFFS: Array<DoubleArray> = buildTruePeakCoeffs()

        private fun buildTruePeakCoeffs(): Array<DoubleArray> {
            val proto = DoubleArray(TRUE_PEAK_PHASES * TRUE_PEAK_TAPS)
            val center = (proto.size - 1) / 2.0
            for (n in proto.indices) {
                val t = (n - center) / TRUE_PEAK_PHASES
                val sinc = if (abs(t) < 1e-9) 1.0 else sin(PI * t) / (PI * t)
                val window = 0.54 - 0.46 * cos(2.0 * PI * n / (proto.size - 1).toDouble())
                proto[n] = sinc * window
            }
            return Array(TRUE_PEAK_PHASES) { phase ->
                val taps = DoubleArray(TRUE_PEAK_TAPS) { k -> proto[k * TRUE_PEAK_PHASES + phase] }
                val sum = taps.sum()
                for (k in taps.indices) taps[k] /= sum
                taps
            }
        }

        /** Gain in dB to reach [targetLufs]; 0 dB for silence/non-finite input, clamped to [maxCutDb, maxBoostDb]. */
        fun normalizationGainDb(
            measuredIntegratedLufs: Float,
            targetLufs: Float,
            maxBoostDb: Float = 12f,
            maxCutDb: Float = -24f,
        ): Float {
            if (!measuredIntegratedLufs.isFinite() || !targetLufs.isFinite() || measuredIntegratedLufs <= -70f) {
                return 0f
            }
            return (targetLufs - measuredIntegratedLufs).coerceIn(maxCutDb, maxBoostDb)
        }

        /** Linear gain factor matching [normalizationGainDb]. */
        fun normalizationGainLinear(
            measuredIntegratedLufs: Float,
            targetLufs: Float,
            maxBoostDb: Float = 12f,
            maxCutDb: Float = -24f,
        ): Float = 10f.pow(normalizationGainDb(measuredIntegratedLufs, targetLufs, maxBoostDb, maxCutDb) / 20f)

        private fun meanSquareToLufs(meanSquare: Double): Float =
            if (meanSquare > 0.0 && meanSquare.isFinite()) {
                (LUFS_OFFSET + 10.0 * log10(meanSquare)).toFloat()
            } else {
                SILENCE_LUFS
            }

        private fun linearToDbfs(linear: Float): Float =
            if (linear > 1e-6f && linear.isFinite()) (20f * log10(linear.toDouble())).toFloat() else SILENCE_LUFS
    }

    private val hopFrames: Int = (sampleRateHz / 10).coerceAtLeast(1)
    private val stage1Z = Array(2) { DoubleArray(2) }
    private val stage2Z = Array(2) { DoubleArray(2) }
    private val hopSumSq = DoubleArray(2)
    private val subBlockEnergies = DoubleArray(SUB_BLOCKS)
    private val histCounts = IntArray(HIST_BINS)
    private val histEnergySum = DoubleArray(HIST_BINS)
    private val truePeakDelay = Array(2) { DoubleArray(TRUE_PEAK_TAPS) }

    private var hopFill = 0
    private var hopIndex = 0
    private var totalHops = 0L
    private var absGatedCount = 0L
    private var absGatedEnergySum = 0.0
    private var truePeakPos = 0

    /** Last 400 ms K-weighted loudness, or [SILENCE_LUFS] before 4 hops. */
    var momentaryLufs: Float = SILENCE_LUFS
        private set

    /** Last 3 s K-weighted loudness, or [SILENCE_LUFS] before 4 hops. */
    var shortTermLufs: Float = SILENCE_LUFS
        private set

    /** Gated integrated loudness (absolute -70 LUFS gate + relative -10 LU gate). */
    val integratedLufs: Float
        get() = computeIntegratedLufs()

    var samplePeakLinear: Float = 0f
        private set

    val samplePeakDbfs: Float
        get() = linearToDbfs(samplePeakLinear)

    var truePeakLinear: Float = 0f
        private set

    val truePeakDbfs: Float
        get() = linearToDbfs(truePeakLinear)

    /** Processes interleaved [samples]; [channels] is clamped to 1..2. Non-finite samples count as 0. */
    fun process(
        samples: FloatArray,
        frameCount: Int,
        channels: Int = 2,
    ) {
        val ch = channels.coerceIn(1, 2)
        val frames = minOf(frameCount.coerceAtLeast(0), samples.size / ch)
        for (frame in 0 until frames) {
            for (c in 0 until ch) {
                val raw = samples[frame * ch + c]
                val x = if (raw.isFinite()) raw.toDouble() else 0.0
                val z1 = stage1Z[c]
                val y1 = S1_B0 * x + z1[0]
                z1[0] = S1_B1 * x - S1_A1 * y1 + z1[1]
                z1[1] = S1_B2 * x - S1_A2 * y1
                val z2 = stage2Z[c]
                val y2 = S2_B0 * y1 + z2[0]
                z2[0] = S2_B1 * y1 - S2_A1 * y2 + z2[1]
                z2[1] = S2_B2 * y1 - S2_A2 * y2
                hopSumSq[c] += y2 * y2
                accumulatePeaks(c, x.toFloat())
            }
            truePeakPos++
            if (truePeakPos == TRUE_PEAK_TAPS) truePeakPos = 0
            hopFill++
            if (hopFill >= hopFrames) {
                finishHop()
                hopFill = 0
                hopSumSq[0] = 0.0
                hopSumSq[1] = 0.0
            }
        }
    }

    private fun accumulatePeaks(
        channel: Int,
        sample: Float,
    ) {
        val magnitude = abs(sample)
        if (magnitude > samplePeakLinear) samplePeakLinear = magnitude
        val delay = truePeakDelay[channel]
        delay[truePeakPos] = sample.toDouble()
        for (phase in 0 until TRUE_PEAK_PHASES) {
            val taps = TRUE_PEAK_COEFFS[phase]
            var acc = 0.0
            var idx = truePeakPos
            for (k in 0 until TRUE_PEAK_TAPS) {
                acc += taps[k] * delay[idx]
                idx--
                if (idx < 0) idx = TRUE_PEAK_TAPS - 1
            }
            val magnitude2 = abs(acc)
            if (magnitude2 > truePeakLinear) truePeakLinear = magnitude2.toFloat()
        }
    }

    private fun finishHop() {
        val energy = (hopSumSq[0] + hopSumSq[1]) / hopFrames
        subBlockEnergies[hopIndex] = energy
        hopIndex++
        if (hopIndex == SUB_BLOCKS) hopIndex = 0
        totalHops++
        if (totalHops < 4L) return
        var moment = 0.0
        var idx = hopIndex
        for (i in 0 until 4) {
            idx--
            if (idx < 0) idx = SUB_BLOCKS - 1
            moment += subBlockEnergies[idx]
        }
        moment /= 4.0
        momentaryLufs = meanSquareToLufs(moment)
        val shortCount = minOf(totalHops, SUB_BLOCKS.toLong()).toInt()
        var shortSum = 0.0
        idx = hopIndex
        for (i in 0 until shortCount) {
            idx--
            if (idx < 0) idx = SUB_BLOCKS - 1
            shortSum += subBlockEnergies[idx]
        }
        shortTermLufs = meanSquareToLufs(shortSum / shortCount)
        val blockLufs = meanSquareToLufs(moment).toDouble()
        if (blockLufs > ABSOLUTE_GATE_LUFS) {
            val bin = ((blockLufs - HIST_MIN_LUFS) / HIST_BIN_WIDTH).toInt().coerceIn(0, HIST_BINS - 1)
            histCounts[bin]++
            histEnergySum[bin] += moment
            absGatedCount++
            absGatedEnergySum += moment
        }
    }

    private fun computeIntegratedLufs(): Float {
        if (absGatedCount == 0L) return SILENCE_LUFS
        val ungated = LUFS_OFFSET + 10.0 * log10(absGatedEnergySum / absGatedCount)
        val relativeThreshold = ungated + RELATIVE_GATE_LU
        var relCount = 0L
        var relEnergy = 0.0
        for (bin in 0 until HIST_BINS) {
            val count = histCounts[bin]
            if (count == 0) continue
            val binCenter = HIST_MIN_LUFS + (bin + 0.5) * HIST_BIN_WIDTH
            if (binCenter >= relativeThreshold) {
                relCount += count
                relEnergy += histEnergySum[bin]
            }
        }
        if (relCount == 0L) return ungated.toFloat()
        return meanSquareToLufs(relEnergy / relCount)
    }

    /** Clears windows, gates, peaks and filter state for seek reuse. */
    fun reset() {
        for (c in 0 until 2) {
            stage1Z[c].fill(0.0)
            stage2Z[c].fill(0.0)
            truePeakDelay[c].fill(0.0)
        }
        hopSumSq.fill(0.0)
        subBlockEnergies.fill(0.0)
        histCounts.fill(0)
        histEnergySum.fill(0.0)
        hopFill = 0
        hopIndex = 0
        totalHops = 0L
        absGatedCount = 0L
        absGatedEnergySum = 0.0
        truePeakPos = 0
        samplePeakLinear = 0f
        truePeakLinear = 0f
        momentaryLufs = SILENCE_LUFS
        shortTermLufs = SILENCE_LUFS
    }
}
