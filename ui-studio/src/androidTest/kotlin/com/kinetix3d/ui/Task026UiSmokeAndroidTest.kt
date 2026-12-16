package com.kinetix3d.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TASK-026 Tier-2 AVD Compose smoke (API <= 36 only): ExportStudioSheet at 360dp
 * COMPACT_LANDSCAPE keeps Start Export / Cancel clickable, initializes 720p at 24 fps,
 * renders a single Open/Share/Done row on Success, and hides the RATE badge for
 * Sequence/GIF/Audio. The SM-M366B burst runs Task026HardwareSmokeAndroidTest only.
 */
@RunWith(AndroidJUnit4::class)
class Task026UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun setSheet(
        flow: MutableStateFlow<ExportState>,
        onExport: (ExportRequest) -> Unit = {},
        onCancel: () -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalConfiguration provides
                        Configuration(LocalConfiguration.current).apply {
                            screenWidthDp = 640
                            screenHeightDp = 360
                        },
                ) {
                    ExportStudioSheet(
                        exportStateFlow = flow,
                        onExport = onExport,
                        onCancel = onCancel,
                        layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
                        projectId = "task026-avd-smoke",
                        sourcePath = "/tmp/task026-avd-smoke.mp4",
                        width = 1280,
                        height = 720,
                        fps = 24.0,
                    )
                }
            }
        }
    }

    /**
     * The sheet body sits in a nested verticalScroll viewport, so performScrollTo() only reaches
     * the nearest horizontal segmented-bar ancestor and a tab below the fold stays fully clipped
     * (a click on it is then a no-op). Scroll the content viewport itself until the target is in.
     */
    private fun scrollSheetContentTo(matcher: SemanticsMatcher) {
        val scrollable = composeRule.onNode(hasScrollAction() and hasAnyDescendant(hasText("FORMAT")))
        val scrollableNode = scrollable.fetchSemanticsNode()
        val range = scrollableNode.config[SemanticsProperties.VerticalScrollAxisRange]
        val value = range.value()
        val maxValue = range.maxValue()
        val viewportTop = scrollableNode.boundsInRoot.top
        val targetNode = composeRule.onNode(matcher).fetchSemanticsNode()
        val targetTop = targetNode.positionInRoot.y
        val delta = (targetTop - viewportTop).coerceIn(-value, maxValue - value)
        scrollable.performSemanticsAction(SemanticsActions.ScrollBy) { it.invoke(0f, delta) }
    }

    @Test
    fun compactLandscapeKeepsStartExportAndCancelClickable() {
        assertEquals(
            0.75f,
            computeExportSheetMaxHeightFraction(StudioLayoutMode.COMPACT_LANDSCAPE, 360),
            1e-4f,
        )
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        var exported: ExportRequest? = null
        var cancels = 0
        setSheet(flow, onExport = { exported = it }, onCancel = { cancels++ })
        composeRule
            .onNodeWithText("Start Export")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle {
            assertEquals(1280, exported?.width)
            assertEquals(720, exported?.height)
            assertEquals(24.0, exported?.fps ?: -1.0, 0.0)
        }
        composeRule.runOnIdle {
            flow.value = ExportState.Running(progress = 0.4f, completedFrames = 12, totalFrames = 30)
        }
        composeRule.onNodeWithText("Start Export").assertIsNotEnabled()
        composeRule
            .onNodeWithText("Cancel")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle { assertEquals(1, cancels) }
    }

    @Test
    fun initialSelectionIs720pAt24Fps() {
        setSheet(MutableStateFlow<ExportState>(ExportState.Idle))
        composeRule.onNodeWithText("720p").assertIsSelected()
        composeRule.onNodeWithText("24 fps").assertIsSelected()
        scrollSheetContentTo(hasText("30 fps"))
        composeRule.onNodeWithText("30 fps").performClick().assertIsSelected()
    }

    @Test
    fun successRendersSingleOpenShareDoneRow() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        setSheet(flow)
        composeRule.runOnIdle {
            flow.value = ExportState.Success(uri = "content://task026/out.mp4", frames = 90)
        }
        for (label in listOf("Open", "Share", "Done")) {
            composeRule.onAllNodesWithText(label).assertCountEquals(1)
            composeRule.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun rateBadgeHiddenForSequenceGifAndAudio() {
        setSheet(MutableStateFlow<ExportState>(ExportState.Idle))
        composeRule.onNodeWithText("RATE VBR").assertExists()
        for (category in listOf("Sequence", "GIF", "Audio")) {
            composeRule.onNodeWithText(category).performScrollTo().performClick()
            composeRule.onAllNodesWithText("RATE ", substring = true).assertCountEquals(0)
        }
    }
}
