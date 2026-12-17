package com.kinetix3d.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** TASK-042 WS-2: export sheet save/restore and non-finite input safety (S001-14, S001-15). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task042ExportStudioSheetStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun Sheet(
        flow: MutableStateFlow<ExportState>,
        onExport: (ExportRequest) -> Unit = {},
        visible: Boolean = true,
        projectId: String? = "p1",
        width: Int = 1280,
        height: Int = 720,
        fps: Double = 24.0,
        bitRate: Int = 12_000_000,
        inPointUs: Long = 0L,
        outPointUs: Long = 0L,
    ) {
        ExportStudioSheet(
            exportStateFlow = flow,
            onExport = onExport,
            onCancel = {},
            visible = visible,
            projectId = projectId,
            sourcePath = "/tmp/task042.mp4",
            width = width,
            height = height,
            fps = fps,
            bitRate = bitRate,
            inPointUs = inPointUs,
            outPointUs = outPointUs,
        )
    }

    @Test
    fun `state restoration preserves fps format resolution rate control bitrate low ram and range`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        val restore = StateRestorationTester(composeRule)
        restore.setContent { KinetixTheme { Sheet(flow, inPointUs = 0L, outPointUs = 2_000_000L) } }
        composeRule.onNodeWithText("720p").assertIsSelected()
        composeRule.onNodeWithText("24 fps").assertIsSelected()
        composeRule.onNodeWithText("H.265").performScrollTo().performClick()
        composeRule
            .onNodeWithText("60 fps")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule.onNodeWithText("1080p").performScrollTo().performClick()
        composeRule.onNodeWithText("CBR").performScrollTo().performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule
            .onNodeWithContentDescription("Bitrate:", substring = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(36f) }
        composeRule.onNodeWithText("Low-RAM safe mode").performScrollTo().performClick()
        composeRule
            .onNodeWithText("In–Out Range")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }

        restore.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("H.265").assertIsSelected()
        composeRule.onNodeWithText("60 fps").assertIsSelected()
        composeRule.onNodeWithText("1080p").assertIsSelected()
        composeRule.onNodeWithText("CBR").assertIsSelected()
        composeRule.onAllNodesWithText("36 Mbps").onFirst().assertExists()
        composeRule.onNodeWithText("ON").assertExists()
        composeRule.onNodeWithText("In–Out Range").assertIsSelected()
    }

    @Test
    fun `reopening and project switch resync prop defaults`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        var visible by mutableStateOf(true)
        var projectId by mutableStateOf("p1")
        composeRule.setContent { KinetixTheme { Sheet(flow, visible = visible, projectId = projectId) } }
        composeRule.onNodeWithText("720p").assertIsSelected()
        composeRule.onNodeWithText("24 fps").assertIsSelected()
        composeRule.onNodeWithText("GIF").performScrollTo().performClick()
        composeRule.runOnIdle { projectId = "p2" }
        composeRule.onNodeWithText("Video").assertIsSelected()
        composeRule.onNodeWithText("1080p").performScrollTo().performClick()
        composeRule
            .onNodeWithText("60 fps")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule.runOnIdle { visible = false }
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("720p").assertIsSelected()
        composeRule.onNodeWithText("24 fps").assertIsSelected()
    }

    @Test
    fun `invalid range resets selection while visible`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        var outPoint by mutableLongStateOf(2_000_000L)
        composeRule.setContent {
            KinetixTheme { Sheet(flow, inPointUs = 1_000_000L, outPointUs = outPoint) }
        }
        composeRule
            .onNodeWithText("In–Out Range")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule.onNodeWithText("In–Out Range").assertIsSelected()
        composeRule.runOnIdle { outPoint = 500_000L }
        composeRule.onNodeWithText("Full Timeline").assertIsSelected()
    }

    @Test
    fun `non-finite fps and bitrate compose safely and sanitize the request`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        var fps by mutableStateOf(Double.NaN)
        var bitRate by mutableStateOf(0)
        var exported: ExportRequest? = null
        composeRule.setContent {
            KinetixTheme { Sheet(flow, onExport = { exported = it }, fps = fps, bitRate = bitRate) }
        }
        composeRule.onNodeWithText("30 fps").assertIsSelected()
        composeRule.runOnIdle {
            fps = Double.POSITIVE_INFINITY
            bitRate = -1
        }
        composeRule.onNodeWithText("30 fps").assertIsSelected()
        composeRule.onNodeWithText("Start Export").performClick()
        composeRule.runOnIdle {
            assertEquals(30.0, exported?.fps)
            assertEquals(12_000_000, exported?.bitRate)
        }
    }

    @Test
    fun `running state with NaN progress composes safely`() {
        val flow =
            MutableStateFlow<ExportState>(
                ExportState.Running(progress = Float.NaN, completedFrames = 3, totalFrames = 10),
            )
        composeRule.setContent { KinetixTheme { Sheet(flow) } }
        composeRule.onNodeWithText("0%", substring = true).assertExists()
    }
}
