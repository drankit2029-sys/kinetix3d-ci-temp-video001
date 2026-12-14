package com.kinetix3d.ui.workspace

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-013A WS-2 §2.7 Hotfix B numerical oracles: the sash ratio delta must be
 * computed against the parent split container's axis size, never the 32.dp
 * sash corridor itself (which collapsed `available` to 1 px).
 */
class WorkspaceBspSashMathTest {
    private val eps = 1e-5f

    @Test
    fun computeBspSashRatioDelta_positiveDragDividesByAvailableTrack() {
        assertEquals(
            100f / 916f,
            computeBspSashRatioDelta(deltaPx = 100f, containerAxisPx = 1000f, sashTouchPx = 84f),
            eps,
        )
    }

    @Test
    fun computeBspSashRatioDelta_negativeDragReturnsNegativeRatioDelta() {
        assertEquals(
            -100f / 916f,
            computeBspSashRatioDelta(deltaPx = -100f, containerAxisPx = 1000f, sashTouchPx = 84f),
            eps,
        )
    }

    @Test
    fun computeBspSashRatioDelta_zeroTinyOrNonFiniteContainerSafelyClamps() {
        // container <= sash: available clamps to 1 px, no divide-by-zero and no sign flip.
        assertEquals(10f, computeBspSashRatioDelta(10f, 0f, 84f), eps)
        assertEquals(-10f, computeBspSashRatioDelta(-10f, 0f, 84f), eps)
        assertEquals(10f, computeBspSashRatioDelta(10f, 50f, 84f), eps)
        // non-finite inputs are inert.
        assertEquals(0f, computeBspSashRatioDelta(Float.NaN, 1000f, 84f), eps)
        assertEquals(0f, computeBspSashRatioDelta(10f, Float.POSITIVE_INFINITY, 84f), eps)
        assertEquals(0f, computeBspSashRatioDelta(10f, 1000f, Float.NaN), eps)
    }
}
