package com.kinetix3d.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-029 WS-2: export sheet controls keep >= 48.dp touch targets (Roborazzi-safe file). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task029ExportTouchTargetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun mountSheet() {
        composeRule.setContent {
            KinetixTheme {
                ExportStudioSheet(
                    exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                    onExport = {},
                    onCancel = {},
                    visible = true,
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    projectId = "p1",
                    sourcePath = "/tmp/task029.mp4",
                    width = 1280,
                    height = 720,
                    fps = 24.0,
                )
            }
        }
    }

    @Test
    fun lowRamSafeModeToggleMeets48DpTouchTarget() {
        mountSheet()
        // Scroll first: the toggle sits inside the constrained-height scroll box.
        composeRule.onNodeWithText("Low-RAM safe mode").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun exportActionButtonsMeet48DpTouchTarget() {
        mountSheet()
        composeRule.onNodeWithText("Start Export").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Cancel").assertHeightIsAtLeast(48.dp)
    }
}
