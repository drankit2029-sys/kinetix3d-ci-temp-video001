package com.kinetix3d.render.export

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-042 WS-1 (S001-06): non-finite/<= 0 source FPS must never reach the probe or the choice. */
class Task042ExportCodecSelectorFpsTest {
    private fun profile(
        tier: HardwareTier,
        largeMemoryClassMb: Int,
    ): DeviceCapabilityProfile =
        DeviceCapabilityProfile(
            tier = tier,
            maxHwDecoders = 4,
            supportsRgba16f = true,
            supportsAhbZeroCopy = true,
            maxTextureSize = 8192,
            safeVramBudgetMb = 32,
            decodeMatrix = emptyMap(),
            largeMemoryClassMb = largeMemoryClassMb,
        )

    private val eightGb = profile(HardwareTier.TIER_1, 8192)
    private val tier3 = profile(HardwareTier.TIER_3, 192)

    private fun selectWithFps(
        fps: Double,
        seen: MutableList<Double>,
        profile: DeviceCapabilityProfile = eightGb,
    ): ExportCodecChoice =
        ExportCodecSelector.select(
            ExportCodecRequest(1920, 1080, fps, profile),
            probe = { _, _, _, probedFps, _, _, _ ->
                seen.add(probedFps)
                true
            },
        )

    @Test
    fun `nan source fps sanitizes to 30 in probe and choice`() {
        val seen = mutableListOf<Double>()
        val choice = selectWithFps(Double.NaN, seen)
        assertEquals(30.0, choice.fps)
        assertTrue(seen.isNotEmpty())
        assertTrue(seen.all { it.isFinite() && it == 30.0 })
    }

    @Test
    fun `infinite zero and negative fps sanitize to 30 clamped by the ceiling`() {
        for (raw in listOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0, -24.0)) {
            val seen = mutableListOf<Double>()
            val choice = selectWithFps(raw, seen)
            assertEquals(30.0, choice.fps, "raw=$raw")
            assertTrue(seen.isNotEmpty() && seen.all { it == 30.0 }, "raw=$raw")
        }
        val seenTier3 = mutableListOf<Double>()
        assertEquals(30.0, selectWithFps(Double.NaN, seenTier3, tier3).fps)
        assertTrue(seenTier3.all { it.isFinite() && it == 30.0 })
    }

    @Test
    fun `finite fps clamps into one to ceiling`() {
        assertEquals(24.0, selectWithFps(24.0, mutableListOf()).fps)
        assertEquals(60.0, selectWithFps(60.0, mutableListOf()).fps)
        assertEquals(60.0, selectWithFps(240.0, mutableListOf()).fps)
        assertEquals(1.0, selectWithFps(0.5, mutableListOf()).fps)
        assertEquals(24.0, selectWithFps(24.0, mutableListOf(), tier3).fps)
    }

    @Test
    fun `fallback rung path keeps fps finite`() {
        val choice =
            ExportCodecSelector.select(
                ExportCodecRequest(1920, 1080, Double.NaN, eightGb),
                probe = { _, _, _, _, _, _, _ -> false },
            )
        assertEquals(30.0, choice.fps)
        assertTrue(choice.fps.isFinite())
        assertTrue(choice.rungLabel.startsWith("vbr-fallback"))
    }
}
