/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D)
 * Pure-Kotlin range selector for per-character/word/line text animation.
 * ZERO android.* imports: safe for JVM unit tests and any thread.
 *
 * weight w_i in [0, 1] per unit from selectorStart / selectorEnd / selectorOffset,
 * ramp/ease, and staggerMode:
 *   0 = FORWARD  (reading-order stagger)
 *   1 = RANDOM   (deterministic seeded hash stagger, O(N log N) rank precompute)
 *   2 = INDEX    (raw index stagger)
 */

package com.kinetix3d.render.text

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Per-unit animated transform emitted by [TextRangeSelector]. */
data class CharTransform(
    val opacity: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val trackingOffset: Float = 0f,
)

/** What a "unit" is when computing per-unit weights. */
typealias TextRangeMode = com.kinetix3d.model.TextRangeMode

object TextRangeSelector {
    const val STAGGER_FORWARD: Int = 0
    const val STAGGER_RANDOM: Int = 1
    const val STAGGER_INDEX: Int = 2

    /** A contiguous [start, end) slice of the source string. */
    data class UnitRange(
        val start: Int,
        val end: Int,
        val text: String,
    )

    /** Split [text] into units for [mode]; empty/blank input yields an empty list. */
    fun splitUnits(
        text: String,
        mode: TextRangeMode,
    ): List<UnitRange> {
        if (text.isEmpty()) return emptyList()
        return when (mode) {
            TextRangeMode.CHARACTER -> {
                // Per-character (UTF-16) units; surrogate pairs stay together.
                val out = ArrayList<UnitRange>()
                var i = 0
                while (i < text.length) {
                    val next =
                        if (Character.isHighSurrogate(text[i]) && i + 1 < text.length &&
                            Character.isLowSurrogate(text[i + 1])
                        ) {
                            i + 2
                        } else {
                            i + 1
                        }
                    out += UnitRange(i, next, text.substring(i, next))
                    i = next
                }
                out
            }

            TextRangeMode.WORD -> {
                val out = ArrayList<UnitRange>()
                var i = 0
                while (i < text.length) {
                    // skip whitespace
                    while (i < text.length && text[i].isWhitespace()) i++
                    if (i >= text.length) break
                    val start = i
                    while (i < text.length && !text[i].isWhitespace()) i++
                    out += UnitRange(start, i, text.substring(start, i))
                }
                out
            }

            TextRangeMode.LINE -> {
                val out = ArrayList<UnitRange>()
                var start = 0
                var i = 0
                while (i < text.length) {
                    if (text[i] == '\n') {
                        out += UnitRange(start, i, text.substring(start, i))
                        i++
                        start = i
                    } else {
                        i++
                    }
                }
                out += UnitRange(start, text.length, text.substring(start))
                out
            }
        }
    }

    /**
     * Weight w_i in [0,1] for unit [index] of [count].
     * Non-finite selector inputs are sanitized; a single unit is evaluated at
     * position 0.5 against [selectorStart, selectorEnd] (+ ramp).
     */
    fun weight(
        index: Int,
        count: Int,
        selectorStart: Float,
        selectorEnd: Float,
        selectorOffset: Float,
        staggerMode: Int = STAGGER_FORWARD,
        seed: Int = 0,
        rampWidth: Float = 0f,
    ): Float {
        if (count <= 0) return 1f
        val ranks = if (staggerMode == STAGGER_RANDOM) randomRanks(count, seed) else null
        return weightAt(
            index = index,
            count = count,
            selectorStart = finiteOr(selectorStart, 0f),
            selectorEnd = finiteOr(selectorEnd, 1f),
            selectorOffset = finiteOr(selectorOffset, 0f),
            staggerMode = staggerMode,
            rampWidth = finiteOr(rampWidth, 0f),
            ranks = ranks,
        )
    }

    private fun weightAt(
        index: Int,
        count: Int,
        selectorStart: Float,
        selectorEnd: Float,
        selectorOffset: Float,
        staggerMode: Int,
        rampWidth: Float,
        ranks: IntArray?,
    ): Float {
        val s = selectorStart + selectorOffset
        val e = selectorEnd + selectorOffset
        val lo = min(s, e)
        val hi = max(s, e)
        val rw = max(rampWidth, 1e-6f)
        if (count == 1) {
            // Single unit: evaluate its midpoint against the shifted range.
            return rangeWeight(0.5f, lo, hi, rw)
        }
        val n = count.toFloat()
        val pos =
            when (staggerMode) {
                STAGGER_RANDOM -> (ranks?.getOrNull(index) ?: 0).toFloat() / (n - 1f)
                STAGGER_INDEX -> index.toFloat() / n
                else -> index.toFloat() / (n - 1f) // FORWARD reading order
            }.coerceIn(0f, 1f)
        return rangeWeight(pos, lo, hi, rw)
    }

    /** Smooth ramp weight for a normalized [pos] inside/outside [lo, hi] with ramp [rw]. */
    private fun rangeWeight(
        pos: Float,
        lo: Float,
        hi: Float,
        rw: Float,
    ): Float {
        val width = hi - lo
        if (width <= 1e-6f) {
            // hard step at a single point
            return if (pos >= lo - 1e-6f && pos <= hi + 1e-6f) 1f else 0f
        }
        // ramp/ease: smoothstep inside [lo-rw, hi+rw]
        val t =
            when {
                pos <= lo - rw -> 0f
                pos >= hi + rw -> 0f
                pos < lo -> (pos - (lo - rw)) / rw
                pos > hi -> ((hi + rw) - pos) / rw
                else -> 1f
            }.coerceIn(0f, 1f)
        return smoothstep(t)
    }

    /** Per-unit weights for [text] split by [mode]. */
    fun weights(
        text: String,
        mode: TextRangeMode,
        selectorStart: Float = 0f,
        selectorEnd: Float = 1f,
        selectorOffset: Float = 0f,
        staggerMode: Int = STAGGER_FORWARD,
        seed: Int = 0,
        rampWidth: Float = 0f,
    ): List<Float> {
        val units = splitUnits(text, mode)
        if (units.isEmpty()) return emptyList()
        val n = units.size
        val ranks = if (staggerMode == STAGGER_RANDOM) randomRanks(n, seed) else null
        val s = finiteOr(selectorStart, 0f)
        val e = finiteOr(selectorEnd, 1f)
        val off = finiteOr(selectorOffset, 0f)
        val rw = finiteOr(rampWidth, 0f)
        return units.indices.map { i ->
            weightAt(i, n, s, e, off, staggerMode, rw, ranks)
        }
    }

    /**
     * Per-unit [CharTransform]s. Effect amounts scale by weight w_i:
     * identity at w=0, full effect at w=1. Empty input -> empty list.
     */
    fun transforms(
        text: String,
        mode: TextRangeMode = TextRangeMode.CHARACTER,
        selectorStart: Float = 0f,
        selectorEnd: Float = 1f,
        selectorOffset: Float = 0f,
        staggerMode: Int = STAGGER_FORWARD,
        seed: Int = 0,
        rampWidth: Float = 0f,
        opacityTarget: Float = 1f,
        offsetXTarget: Float = 0f,
        offsetYTarget: Float = 0f,
        scaleTarget: Float = 1f,
        trackingTarget: Float = 0f,
    ): List<CharTransform> {
        val ws = weights(text, mode, selectorStart, selectorEnd, selectorOffset, staggerMode, seed, rampWidth)
        return ws.map { w ->
            CharTransform(
                opacity = lerp(1f, opacityTarget, w),
                offsetX = lerp(0f, offsetXTarget, w),
                offsetY = lerp(0f, offsetYTarget, w),
                scale = lerp(1f, scaleTarget, w),
                trackingOffset = lerp(0f, trackingTarget, w),
            )
        }
    }

    /** Per-CHARACTER [CharTransform]s; every character inherits its unit's weight. */
    fun charTransforms(
        text: String,
        mode: TextRangeMode = TextRangeMode.CHARACTER,
        selectorStart: Float = 0f,
        selectorEnd: Float = 1f,
        selectorOffset: Float = 0f,
        staggerMode: Int = STAGGER_FORWARD,
        seed: Int = 0,
        rampWidth: Float = 0f,
        opacityTarget: Float = 1f,
        offsetXTarget: Float = 0f,
        offsetYTarget: Float = 0f,
        scaleTarget: Float = 1f,
        trackingTarget: Float = 0f,
    ): List<CharTransform> {
        if (text.isEmpty()) return emptyList()
        val units = splitUnits(text, mode)
        val n = units.size
        if (n == 0) return emptyList()
        val ranks = if (staggerMode == STAGGER_RANDOM) randomRanks(n, seed) else null
        val s = finiteOr(selectorStart, 0f)
        val e = finiteOr(selectorEnd, 1f)
        val off = finiteOr(selectorOffset, 0f)
        val rw = finiteOr(rampWidth, 0f)
        val unitWeights =
            units.indices.map { i ->
                weightAt(i, n, s, e, off, staggerMode, rw, ranks)
            }
        // Map each character index to its unit's weight; characters outside any
        // unit (e.g. spaces in WORD mode) stay at 0.
        val perChar = FloatArray(text.length) { 0f }
        for ((ui, u) in units.withIndex()) {
            val w = unitWeights[ui]
            for (c in u.start until u.end) perChar[c] = w
        }
        // surrogate pairs share weight
        var i = 0
        val out = ArrayList<CharTransform>(text.length)
        while (i < text.length) {
            val next =
                if (Character.isHighSurrogate(text[i]) && i + 1 < text.length &&
                    Character.isLowSurrogate(text[i + 1])
                ) {
                    i + 2
                } else {
                    i + 1
                }
            val w = perChar[i]
            out +=
                CharTransform(
                    opacity = lerp(1f, opacityTarget, w),
                    offsetX = lerp(0f, offsetXTarget, w),
                    offsetY = lerp(0f, offsetYTarget, w),
                    scale = lerp(1f, scaleTarget, w),
                    trackingOffset = lerp(0f, trackingTarget, w),
                )
            i = next
        }
        return out
    }

    // ---- deterministic seeded hash stagger ----

    /**
     * Inverse permutation of the deterministic hash order: `ranks[i]` is the
     * position of unit [i] in the shuffle. Computed once in O(N log N).
     */
    internal fun randomRanks(
        count: Int,
        seed: Int,
    ): IntArray {
        if (count <= 0) return IntArray(0)
        val order = IntArray(count) { it }.sortedBy { hash01(seed, it) }
        val inv = IntArray(count)
        order.forEachIndexed { rank, idx -> inv[idx] = rank }
        return inv
    }

    /** Stagger position in [0,1] for [index], deterministically shuffled by [seed]. */
    fun seededStaggerPosition(
        index: Int,
        count: Int,
        seed: Int,
    ): Float {
        if (count <= 1) return 0.5f
        val ranks = randomRanks(count, seed)
        val rank = ranks.getOrElse(index.coerceIn(0, count - 1)) { 0 }
        return rank.toFloat() / (count - 1f)
    }

    /** Deterministic hash -> [0,1). */
    fun hash01(
        seed: Int,
        value: Int,
    ): Float {
        var h = seed * 0x9E3779B1.toInt() xor (value * 0x85EBCA77.toInt())
        h = h xor (h ushr 16)
        h *= 0x7FEB352D
        h = h xor (h ushr 15)
        h *= 0x846CA68B.toInt()
        h = h xor (h ushr 16)
        // map to [0,1)
        return ((h.toLong() and 0xFFFFFFFFL).toFloat() / 4294967296.0f).coerceIn(0f, 0.9999999f)
    }

    private fun finiteOr(
        value: Float,
        fallback: Float,
    ): Float = if (value.isFinite()) value else fallback

    private fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun lerp(
        a: Float,
        b: Float,
        t: Float,
    ): Float = a + (b - a) * t.coerceIn(0f, 1f)

    /** Exposed for completeness; not required by rendering. */
    @Suppress("unused")
    fun approxEquals(
        a: Float,
        b: Float,
        eps: Float = 1e-4f,
    ): Boolean = abs(a - b) <= eps || floor(a * 10000f) == floor(b * 10000f)
}
