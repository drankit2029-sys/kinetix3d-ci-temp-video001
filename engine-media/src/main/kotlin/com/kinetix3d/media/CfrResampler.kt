/*
 * Kinetix3D Studio — :engine-media
 * Pure-JVM causal single-frame VFR->CFR resampler (no lookahead).
 */

package com.kinetix3d.media

class CfrResampler {
    sealed interface Decision {
        data object Drop : Decision

        data class Emit(
            val ptsUsList: List<Long>,
        ) : Decision
    }

    private var firstSourcePtsUs: Long = Long.MIN_VALUE
    private var cfrIndex: Long = 0L

    private fun cfrTimestampUs(
        frameIndex: Long,
        rate: Int,
    ): Long {
        val us = frameIndex.toDouble() * 1_000_000.0 / rate
        return if (us >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else Math.round(us)
    }

    fun evaluate(
        sourcePtsUs: Long,
        cfrFps: Int,
    ): Decision {
        if (firstSourcePtsUs == Long.MIN_VALUE) {
            firstSourcePtsUs = sourcePtsUs
        }
        val relPtsUs =
            if (sourcePtsUs <= firstSourcePtsUs) {
                0L
            } else {
                val delta = sourcePtsUs - firstSourcePtsUs
                if (delta < 0L) Long.MAX_VALUE else delta
            }
        val rate = cfrFps.coerceAtLeast(1)
        val frameStepUs = 1_000_000.0 / rate
        val halfStepUs = Math.round(frameStepUs / 2.0)
        val deadlineUs =
            if (relPtsUs > Long.MAX_VALUE - halfStepUs) Long.MAX_VALUE else relPtsUs + halfStepUs
        var nextCfrPtsUs = cfrTimestampUs(cfrIndex, rate)
        if (relPtsUs < nextCfrPtsUs - halfStepUs) {
            return Decision.Drop
        }
        val slots = ArrayList<Long>(2)
        while (nextCfrPtsUs <= deadlineUs && slots.size < MAX_DUPLICATE_FRAMES_PER_GAP) {
            slots.add(nextCfrPtsUs)
            if (cfrIndex < Long.MAX_VALUE) cfrIndex++
            nextCfrPtsUs = cfrTimestampUs(cfrIndex, rate)
        }
        if (slots.isEmpty()) {
            // Should not happen given the guard above, but be safe: emit next slot.
            slots.add(nextCfrPtsUs)
            if (cfrIndex < Long.MAX_VALUE) cfrIndex++
        }
        if (slots.size == MAX_DUPLICATE_FRAMES_PER_GAP && nextCfrPtsUs <= deadlineUs) {
            val fastForward = Math.round(relPtsUs / frameStepUs).coerceAtLeast(cfrIndex)
            cfrIndex = fastForward
        }
        return Decision.Emit(slots)
    }

    companion object {
        const val MAX_DUPLICATE_FRAMES_PER_GAP: Int = 10
    }
}
