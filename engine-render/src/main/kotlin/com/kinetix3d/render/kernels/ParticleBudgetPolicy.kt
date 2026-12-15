/*
 * Kinetix3D Studio — engine-render (Phase 5B Particles2D)
 * Pure-Kotlin particle budget policy. No Android/GL imports; JVM-testable.
 *
 * TIER_3: <= 4_000 preview / 15_000 export
 * TIER_2: <= 20_000 preview / 50_000 export
 * TIER_1: <= 25_000 preview / 50_000 export
 */

package com.kinetix3d.render.kernels

import com.kinetix3d.model.HardwareTier

object ParticleBudgetPolicy {
    fun maxParticles(
        tier: HardwareTier,
        export: Boolean,
    ): Int =
        when (tier) {
            HardwareTier.TIER_3 -> if (export) 15_000 else 4_000
            HardwareTier.TIER_2 -> if (export) 50_000 else 20_000
            HardwareTier.TIER_1 -> if (export) 50_000 else 25_000
        }

    fun clampCount(
        requested: Int,
        tier: HardwareTier,
        export: Boolean,
    ): Int = requested.coerceIn(0, maxParticles(tier, export))

    /**
     * Thermal-throttled budget: [thermalScale] is clamped to [0.25, 1] (non-finite -> 1)
     * so sustained previews/exports never drop below a quarter of the base budget.
     */
    fun maxParticles(
        tier: HardwareTier,
        export: Boolean,
        thermalScale: Float,
    ): Int {
        val scale = if (thermalScale.isFinite()) thermalScale.coerceIn(0.25f, 1f) else 1f
        return (maxParticles(tier, export) * scale).toInt().coerceAtLeast(1)
    }

    fun clampCount(
        requested: Int,
        tier: HardwareTier,
        export: Boolean,
        thermalScale: Float,
    ): Int = requested.coerceIn(0, maxParticles(tier, export, thermalScale))
}
