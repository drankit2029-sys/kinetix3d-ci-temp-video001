package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.ui.inspector.ExportTabContent
import com.kinetix3d.ui.inspector.MediaTabContent
import com.kinetix3d.ui.inspector.StudioMediaPoolSlot
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-034 WS-2: side-panel/media/export/permissions 48.dp targets + compact-height GLSL sheet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task034SheetA11yAndCompactHeightTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun holderWithPool(): StudioStateHolder {
        val holder = StudioStateHolder(demoProjectState())
        val asset =
            MediaAssetDescriptor(
                assetId = "asset-1",
                uri = "content://media/clip-1.mp4",
                mimeType = "video/mp4",
                sizeBytes = 1024L,
                kind = AssetKind.VIDEO,
                name = "clip-1.mp4",
            )
        holder.timeline.demoState =
            holder.timeline.demoState.copy(mediaPool = persistentMapOf(asset.assetId to asset))
        return holder
    }

    @Test
    fun `media pool slot add text clip and pool rows meet 48dp`() {
        val holder = holderWithPool()
        composeRule.setContent {
            KinetixTheme {
                StudioMediaPoolSlot(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    minTouchTarget = 48.dp,
                )
            }
        }
        composeRule.onNodeWithText("+ Add Text Clip").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNode(hasClickAction() and hasText("clip-1")).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `media tab import open pool and add text clip meet 48dp`() {
        val holder = holderWithPool()
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxWidth()) {
                    MediaTabContent(holder = holder, activeClipProvider = { null })
                }
            }
        }
        listOf("Import", "Open Media Pool", "+ Add Text Clip").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `export tab open export studio meets 48dp`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ExportTabContent(
                        holder = holder,
                        minTouchTarget = 48.dp,
                        exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                        rangeStartUs = 0L,
                        rangeEndUs = 1_000_000L,
                        rangeDurationUs = 1_000_000L,
                        originalSourcePathProvider = { null },
                        activeSourcePathProvider = { null },
                        overlaySourcePathProvider = { null },
                        overlayClipProvider = { null },
                    )
                }
            }
        }
        composeRule
            .onNodeWithText("Open Export Studio")
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `permissions hub done button meets 48dp`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.showPermissionsHubState.value = true
        composeRule.setContent {
            KinetixTheme { PermissionsHubDialog(holder = holder) }
        }
        composeRule.onNodeWithText("Done").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h360dp-420dpi")
    fun `hosted glsl sheet at compact height keeps reset and apply reachable`() {
        composeRule.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = "void main() { }",
                    onSourceChange = {},
                    onApply = {},
                    onReset = {},
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    modifier = Modifier.width(400.dp).height(200.dp),
                    sheetHosted = true,
                )
            }
        }
        composeRule.onNodeWithText("Live GLSL").assertExists()
        composeRule.onNodeWithText("Reset").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Apply").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h360dp-420dpi")
    fun `side panel glsl sheet stays unchanged at compact height`() {
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(400.dp).height(300.dp)) {
                    LiveGlslEditorSheet(
                        source = "void main() { }",
                        onSourceChange = {},
                        onApply = {},
                        onReset = {},
                        onDismiss = {},
                        onTextInputOrModalActiveChange = {},
                        sheetHosted = false,
                    )
                }
            }
        }
        composeRule.onNodeWithText("Live GLSL").assertExists()
        composeRule.onNodeWithText("Reset").assertExists()
        composeRule.onNodeWithText("Apply").assertExists()
    }
}
