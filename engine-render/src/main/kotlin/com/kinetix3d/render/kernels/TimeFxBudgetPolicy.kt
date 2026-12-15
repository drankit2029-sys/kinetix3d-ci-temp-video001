/*
 * Kinetix3D Studio — engine-render (Phase 5B)
 * Pure-Kotlin VRAM budget for temporal effects (TimeFX ring buffer + datamosh).
 * No Android/GL imports; JVM-testable.
 *
 * TIER_3: max 4 slots,  <= 480x270  RGBA8 (<= 2.07 MB total)
 * TIER_2: max 8 slots,  <= 640x360  RGBA8 (<= 7.37 MB total)
 * TIER_1: max 12 slots, <= 960x540  RGBA8
 * Export: (exportBudgetBytes / frameBytes).coerceIn(1, 32)
 */

package com.kinetix3d.render.kernels

import com.kinetix3d.model.HardwareTier

object TimeFxBudgetPolicy {
    const val RGBA8_BYTES_PER_PIXEL: Int = 4

    data class SlotBudget(
        val maxSlots: Int,
        val maxWidth: Int,
        val maxHeight: Int,
    ) {
        val maxFrameBytes: Long get() = maxWidth.toLong() * maxHeight.toLong() * RGBA8_BYTES_PER_PIXEL
        val maxTotalBytes: Long get() = maxSlots.toLong() * maxFrameBytes
    }

    /** Per-tier slot cap + per-frame resolution cap. */
    fun forTier(tier: HardwareTier): SlotBudget =
        when (tier) {
            HardwareTier.TIER_3 -> SlotBudget(maxSlots = 4, maxWidth = 480, maxHeight = 270)
            HardwareTier.TIER_2 -> SlotBudget(maxSlots = 8, maxWidth = 640, maxHeight = 360)
            HardwareTier.TIER_1 -> SlotBudget(maxSlots = 12, maxWidth = 960, maxHeight = 540)
        }

    /** Overflow-safe RGBA8 frame size; saturates at [Long.MAX_VALUE] for adversarial dimensions. */
    fun frameBytes(
        width: Int,
        height: Int,
    ): Long {
        val w = width.toLong().coerceAtLeast(1L)
        val h = height.toLong().coerceAtLeast(1L)
        val pixels = if (w > Long.MAX_VALUE / h) Long.MAX_VALUE else w * h
        return if (pixels > Long.MAX_VALUE / RGBA8_BYTES_PER_PIXEL) {
            Long.MAX_VALUE
        } else {
            pixels * RGBA8_BYTES_PER_PIXEL
        }
    }

    /**
     * Number of temporal slots for [tier].
     * Preview uses [SlotBudget.maxSlots]; export uses (exportBudgetBytes / frameBytes).coerceIn(1, 32).
     */
    fun maxSlots(
        tier: HardwareTier,
        export: Boolean,
        width: Int,
        height: Int,
        exportBudgetBytes: Long = 0L,
    ): Int {
        val budget = forTier(tier)
        // clamp frame size to per-tier resolution cap
        val w = width.coerceIn(1, budget.maxWidth)
        val h = height.coerceIn(1, budget.maxHeight)
        if (!export) return budget.maxSlots
        val fb = frameBytes(w, h)
        val raw = if (fb > 0L && exportBudgetBytes > 0L) exportBudgetBytes / fb else budget.maxSlots.toLong()
        return raw.coerceIn(1L, 32L).toInt()
    }

    /** Clamp a frame to the per-tier resolution cap. */
    fun clampFrame(
        tier: HardwareTier,
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        val budget = forTier(tier)
        return width.coerceIn(1, budget.maxWidth) to height.coerceIn(1, budget.maxHeight)
    }
}
