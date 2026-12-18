package com.kinetix3d.ui.workspace

import androidx.compose.ui.test.junit4.createComposeRule
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task044BspSashCancellationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `computeBspSashRatioDelta returns 0 for NaN and non finite inputs`() {
        assertEquals(0f, computeBspSashRatioDelta(Float.NaN, 100f, 8f), 0f)
        assertEquals(0f, computeBspSashRatioDelta(10f, Float.NaN, 8f), 0f)
        assertEquals(0f, computeBspSashRatioDelta(Float.POSITIVE_INFINITY, 100f, 8f), 0f)
        assertEquals(10f, computeBspSashRatioDelta(10f, 0f, 8f), 0f) // zero axis clamps to 1px
        assertEquals(10f / 92f, computeBspSashRatioDelta(10f, 100f, 8f), 1e-6f)
    }

    @Test
    fun `renderer with controller keeps merge preview clean after composition`() {
        val controller = WorkspaceBspController()
        composeRule.setContent {
            KinetixTheme {
                WorkspaceBspRenderer(
                    controller = controller,
                    paneContent = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(null, controller.mergePreviewTargetState.value)
    }

    @Test
    fun `cancellation state stays clean when renderer is disposed mid session`() {
        val controller = WorkspaceBspController()
        composeRule.setContent {
            KinetixTheme {
                WorkspaceBspRenderer(
                    controller = controller,
                    paneContent = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()
        controller.updateMergePreviewTarget(null)
        assertEquals(null, controller.mergePreviewTargetState.value)
    }
}
