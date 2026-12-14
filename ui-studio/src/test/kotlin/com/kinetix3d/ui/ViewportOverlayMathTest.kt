package com.kinetix3d.ui

import com.kinetix3d.model.ClipNode
import com.kinetix3d.render.ClipTimeRemapEvaluator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-013A WS-2 §2.8: pure-JVM oracles for viewport overlay math
 * (safe zones, A/B split fraction, overlay clip PTS remap).
 */
class ViewportOverlayMathTest {
    private val eps = 1e-4f

    private fun assertDisjoint(
        a: NormalizedRect,
        b: NormalizedRect,
        name: String,
    ) {
        val ix = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0f)
        val iy = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0f)
        assertEquals(0f, ix * iy, eps, "$name overlap area must be zero")
    }

    @Test
    fun safeZoneReels_bottomAndRightBlockedRectsAreDisjoint() {
        val spec = assertNotNull(SafeZoneMath.specFor(SafeZonePreset.REELS_TIKTOK_9_16))
        val bottom = assertNotNull(spec.bottomBlockedRect)
        val right = assertNotNull(spec.rightBlockedRect)
        // Right shade stops at the primary safe bottom so the bottom-right corner
        // never receives a double-alpha shade.
        assertEquals(spec.primarySafeRect.bottom, right.bottom, eps)
        assertTrue(right.bottom <= bottom.top, "right.bottom ${right.bottom} <= bottom.top ${bottom.top}")
        assertDisjoint(bottom, right, "reels")
    }

    @Test
    fun safeZoneShorts_bottomAndRightBlockedRectsAreDisjoint() {
        val spec = assertNotNull(SafeZoneMath.specFor(SafeZonePreset.SHORTS_9_16))
        val bottom = assertNotNull(spec.bottomBlockedRect)
        val right = assertNotNull(spec.rightBlockedRect)
        assertEquals(spec.primarySafeRect.bottom, right.bottom, eps)
        assertTrue(right.bottom <= bottom.top, "right.bottom ${right.bottom} <= bottom.top ${bottom.top}")
        assertDisjoint(bottom, right, "shorts")
    }

    @Test
    fun safeZoneOff_returnsNullSpec() {
        assertNull(SafeZoneMath.specFor(SafeZonePreset.OFF))
    }

    @Test
    fun computeSplitFraction_clampsToMinMaxAndHandlesZeroWidth() {
        assertEquals(SPLIT_FRACTION_MIN, computeSplitFraction(0f, 1000f), eps)
        assertEquals(SPLIT_FRACTION_MIN, computeSplitFraction(-500f, 1000f), eps)
        assertEquals(SPLIT_FRACTION_MAX, computeSplitFraction(1000f, 1000f), eps)
        assertEquals(SPLIT_FRACTION_MAX, computeSplitFraction(5000f, 1000f), eps)
        assertEquals(0.5f, computeSplitFraction(500f, 1000f), eps)
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(500f, 0f), eps)
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(500f, Float.NaN), eps)
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(Float.NaN, 1000f), eps)
        // initialFraction sync path uses the same NaN-safe clamp
        assertEquals(SPLIT_FRACTION_DEFAULT, clampSplitFraction(Float.NaN), eps)
        assertEquals(SPLIT_FRACTION_MAX, clampSplitFraction(2f), eps)
    }

    @Test
    fun overlayPtsRemap_reversedClipCountsBackwardFromSourceOut() {
        val clip =
            ClipNode(
                clipId = "overlay-reversed",
                trackId = "V2",
                timelineInUs = 1_000_000L,
                timelineOutUs = 3_000_000L,
                sourceInUs = 0L,
                sourceOutUs = 2_000_000L,
                reversed = true,
            )
        assertEquals(2_000_000L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 1_000_000L))
        assertEquals(1_000_000L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 2_000_000L))
        assertEquals(0L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 3_000_000L))
    }

    @Test
    fun overlayPtsRemap_freezeFrameLocksSourcePts() {
        val clip =
            ClipNode(
                clipId = "overlay-freeze",
                trackId = "V2",
                timelineInUs = 0L,
                timelineOutUs = 2_000_000L,
                sourceInUs = 500_000L,
                sourceOutUs = 500_000L,
            )
        assertEquals(500_000L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 0L))
        assertEquals(500_000L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 1_000_000L))
        assertEquals(500_000L, ClipTimeRemapEvaluator.evaluateSourcePtsUs(clip, 2_000_000L))
    }
}
