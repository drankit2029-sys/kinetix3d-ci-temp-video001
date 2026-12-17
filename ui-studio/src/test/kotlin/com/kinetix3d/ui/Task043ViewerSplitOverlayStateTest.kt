package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-043 WS-2: ViewerSplitOverlay fraction state survives restoration and never leaks a drag. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043ViewerSplitOverlayStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var lastReported: Float? = null

    private fun widthPx(width: Dp): Float = with(composeRule.density) { width.toPx() }

    private fun touchDrag(
        startFraction: Float,
        width: Dp,
        deltaPx: Float,
        finish: Boolean = true,
    ) {
        val x = startFraction * widthPx(width)
        composeRule.onNodeWithTag("split_host").performTouchInput {
            down(Offset(x, 100f))
            moveTo(Offset(x + deltaPx, 100f))
            if (finish) up()
        }
    }

    @Test
    fun `compute and clamp split fraction handle NaN and zero width`() {
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(Float.NaN, 1000f))
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(100f, Float.NaN))
        assertEquals(
            SPLIT_FRACTION_DEFAULT,
            computeSplitFraction(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(100f, 0f))
        assertEquals(SPLIT_FRACTION_DEFAULT, computeSplitFraction(100f, -10f))
        assertEquals(SPLIT_FRACTION_MIN, clampSplitFraction(0f))
        assertEquals(SPLIT_FRACTION_MAX, clampSplitFraction(1f))
        assertEquals(SPLIT_FRACTION_DEFAULT, clampSplitFraction(Float.NaN))
        assertEquals(SPLIT_FRACTION_DEFAULT, clampSplitFraction(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `dragged fraction survives state restoration without being clobbered`() {
        val width = 300.dp
        val restore = StateRestorationTester(composeRule)
        restore.setContent {
            KinetixTheme {
                Box(Modifier.width(width).height(300.dp).testTag("split_host")) {
                    ViewerSplitOverlay(
                        onSplitFractionChanged = { lastReported = it },
                        initialFraction = 0.5f,
                    )
                }
            }
        }
        touchDrag(startFraction = 0.5f, width = width, deltaPx = 250f)
        val dragged = assertNotNull(lastReported, "drag never reported a fraction")
        assertTrue(dragged > 0.6f, "drag did not move the split far enough: $dragged")

        restore.emulateSavedInstanceStateRestore()

        lastReported = null
        touchDrag(startFraction = dragged, width = width, deltaPx = 80f)
        val afterRestore = assertNotNull(lastReported, "handle was not at the restored fraction $dragged")
        assertTrue(afterRestore >= dragged, "restored fraction was clobbered: $afterRestore < $dragged")
    }

    @Test
    fun `explicit initial fraction change updates the split when not dragging`() {
        val width = 300.dp
        var initial by mutableStateOf(0.5f)
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(width).height(300.dp).testTag("split_host")) {
                    ViewerSplitOverlay(
                        onSplitFractionChanged = { lastReported = it },
                        initialFraction = initial,
                    )
                }
            }
        }
        composeRule.runOnIdle { initial = 0.8f }
        composeRule.waitForIdle()

        lastReported = null
        touchDrag(startFraction = 0.8f, width = width, deltaPx = 60f)
        val reported = assertNotNull(lastReported, "handle was not moved to the new initial fraction")
        assertTrue(reported > 0.8f, "reported $reported is not past the new initial fraction")
    }

    @Test
    fun `resize mid drag does not leak the dragging flag`() {
        var width by mutableStateOf(300.dp)
        var initial by mutableStateOf(0.5f)
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(width).height(300.dp).testTag("split_host")) {
                    ViewerSplitOverlay(
                        onSplitFractionChanged = { lastReported = it },
                        initialFraction = initial,
                    )
                }
            }
        }
        // Start a drag but keep the pointer down across the resize.
        val x = 0.5f * widthPx(300.dp)
        composeRule.onNodeWithTag("split_host").performTouchInput {
            down(Offset(x, 100f))
            moveTo(Offset(x + 120f, 100f))
        }
        composeRule.runOnIdle { width = 200.dp }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("split_host").performTouchInput { up() }

        // A leaked isDragging would make LaunchedEffect ignore this explicit change.
        composeRule.runOnIdle { initial = 0.9f }
        composeRule.waitForIdle()
        lastReported = null
        touchDrag(startFraction = 0.9f, width = width, deltaPx = 60f)
        assertNotNull(lastReported, "initialFraction change was ignored after a resize mid-drag")
    }
}
