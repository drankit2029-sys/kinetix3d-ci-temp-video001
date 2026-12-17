package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-041 WS-2: permission-guide overlay a11y exclusion + shell pane exclusivity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task041OverlayAndShellA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun setOverlay(state: androidx.compose.runtime.MutableState<PermissionGuideState>) {
        composeRule.setContent {
            KinetixTheme {
                PermissionGuideOverlay(
                    guideState = state,
                    onAllowPermission = {},
                    onOpenAppSettings = {},
                    onDismiss = { _, _ -> },
                )
            }
        }
    }

    private fun setShell(
        layoutMode: androidx.compose.runtime.MutableState<StudioLayoutMode>,
        workspaceMode: androidx.compose.runtime.MutableState<StudioWorkspaceMode>,
    ) {
        composeRule.setContent {
            KinetixTheme {
                StudioShellRouter(
                    layoutMode = layoutMode.value,
                    heightDp = 800,
                    focusMode = StudioFocusMode.BALANCED,
                    onToggleFocusMode = {},
                    previewSlot = { _ -> },
                    timelineSlot = { mod -> Box(mod) { Text("timeline-pane") } },
                    topBarSlot = { _ -> },
                    sidePanelSlot = { _ -> },
                    workspaceMode = workspaceMode.value,
                    nodeStudioSlot = { mod -> Box(mod) { Text("node-studio-pane") } },
                )
            }
        }
    }

    @Test
    fun `hidden permission overlay clears its subtree from semantics`() {
        setOverlay(mutableStateOf(PermissionGuideState.Hidden))
        composeRule.onNodeWithText("Export notifications").assertDoesNotExist()
        composeRule.onNodeWithText("Allow Permission").assertDoesNotExist()
        composeRule.onNodeWithText("Gallery storage").assertDoesNotExist()
    }

    @Test
    fun `visible export notification rationale and permanently denied expose content`() {
        val state = mutableStateOf(PermissionGuideState(kind = PermissionKind.EXPORT_NOTIFICATIONS))
        setOverlay(state)
        composeRule.runOnIdle {
            state.value = PermissionGuideState(PermissionKind.EXPORT_NOTIFICATIONS, PermissionPromptStage.RATIONALE)
        }
        composeRule.onNodeWithText("Export notifications").assertExists()
        composeRule.onNodeWithText("Allow Permission").assertExists()
        composeRule.onNodeWithText("Not Now").assertExists()

        composeRule.runOnIdle {
            state.value =
                PermissionGuideState(PermissionKind.EXPORT_NOTIFICATIONS, PermissionPromptStage.PERMANENTLY_DENIED)
        }
        composeRule.onNodeWithText("Open App Settings").assertExists()
        composeRule.onNodeWithText("Continue Without").assertExists()
    }

    @Test
    fun `legacy storage guide exposes its rationale and permanent denial`() {
        val state = mutableStateOf(PermissionGuideState(PermissionKind.LEGACY_STORAGE, PermissionPromptStage.RATIONALE))
        setOverlay(state)
        composeRule.onNodeWithText("Gallery storage").assertExists()
        composeRule.onNodeWithText("Not Now").assertExists()
        composeRule.runOnIdle {
            state.value = PermissionGuideState(PermissionKind.LEGACY_STORAGE, PermissionPromptStage.PERMANENTLY_DENIED)
        }
        composeRule.onNodeWithText("Open App Settings").assertExists()
        composeRule.onNodeWithText("Dismiss").assertExists()
    }

    @Test
    fun `overlay semantics follow hidden to rationale to hidden transitions`() {
        val state = mutableStateOf(PermissionGuideState.Hidden)
        setOverlay(state)
        composeRule.onNodeWithText("Allow Permission").assertDoesNotExist()
        composeRule.runOnIdle {
            state.value = PermissionGuideState(PermissionKind.EXPORT_NOTIFICATIONS, PermissionPromptStage.RATIONALE)
        }
        composeRule.onNodeWithText("Allow Permission").assertExists()
        composeRule.runOnIdle { state.value = PermissionGuideState.Hidden }
        composeRule.onNodeWithText("Allow Permission").assertDoesNotExist()
        composeRule.onNodeWithText("Export notifications").assertDoesNotExist()
    }

    @Test
    fun `timeline workspace exposes only the timeline pane`() {
        setShell(mutableStateOf(StudioLayoutMode.COMPACT_PORTRAIT), mutableStateOf(StudioWorkspaceMode.TIMELINE))
        composeRule.onNodeWithText("timeline-pane").assertExists()
        composeRule.onNodeWithText("node-studio-pane").assertDoesNotExist()
    }

    @Test
    fun `workspace panes stay mutually exclusive across all four layout modes`() {
        val layout = mutableStateOf(StudioLayoutMode.COMPACT_PORTRAIT)
        val workspace = mutableStateOf(StudioWorkspaceMode.TIMELINE)
        setShell(layout, workspace)
        StudioLayoutMode.entries.forEach { mode ->
            composeRule.runOnIdle { layout.value = mode }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("timeline-pane").assertExists()
            composeRule.onNodeWithText("node-studio-pane").assertDoesNotExist()

            composeRule.runOnIdle { workspace.value = StudioWorkspaceMode.NODE_STUDIO }
            composeRule.onNodeWithText("timeline-pane").assertDoesNotExist()
            composeRule.onNodeWithText("node-studio-pane").assertExists()

            composeRule.runOnIdle { workspace.value = StudioWorkspaceMode.TIMELINE }
            composeRule.onNodeWithText("timeline-pane").assertExists()
            composeRule.onNodeWithText("node-studio-pane").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `wide layout modes keep timeline and node studio panes exclusive`() {
        val layout = mutableStateOf(StudioLayoutMode.MEDIUM_FOLDABLE)
        val workspace = mutableStateOf(StudioWorkspaceMode.TIMELINE)
        setShell(layout, workspace)
        listOf(StudioLayoutMode.MEDIUM_FOLDABLE, StudioLayoutMode.EXPANDED_DESKTOP).forEach { mode ->
            composeRule.runOnIdle { layout.value = mode }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("timeline-pane").assertExists()
            composeRule.onNodeWithText("node-studio-pane").assertDoesNotExist()
            composeRule.runOnIdle { workspace.value = StudioWorkspaceMode.NODE_STUDIO }
            composeRule.onNodeWithText("timeline-pane").assertDoesNotExist()
            composeRule.onNodeWithText("node-studio-pane").assertExists()
            composeRule.runOnIdle { workspace.value = StudioWorkspaceMode.TIMELINE }
        }
    }
}
