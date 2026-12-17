package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineContextualBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** TASK-033 WS-2: viewport recovery/empty 48.dp targets + timeline contextual bar 48.dp. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task033ViewportAndTimelineA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun Viewport(
        holder: StudioStateHolder,
        mediaError: String?,
        activeSourcePath: () -> String? = { null },
    ) {
        StudioViewportContainer(
            holder = holder,
            decoderPool = null,
            activeSourcePathProvider = activeSourcePath,
            activeCompareNodeId = null,
            effectiveNodeGraph = NodeGraph(),
            mediaError = mediaError,
            imeVisible = false,
            onRegisterRenderView = {},
        )
    }

    private fun previewReadyHolder(): StudioStateHolder =
        StudioStateHolder(demoProjectState()).also { holder ->
            // hasPreviewBounds must be true or the error/empty overlays never render.
            holder.previewBoundsState.value = IntRect(0, 0, 1080, 600)
            holder.previewVisibleState.value = true
        }

    private fun timelineProject(): TimelineProjectUi =
        TimelineProjectUi(
            name = "Task033",
            durationUs = 12_000_000L,
            tracks =
                listOf(
                    TimelineTrackUi(
                        name = "V1",
                        type = "VIDEO",
                        clips =
                            listOf(
                                TimelineClipUi(
                                    id = "v1a",
                                    label = "Interview",
                                    startUs = 0L,
                                    durationUs = 4_000_000L,
                                    color = Color(0xFF5E9EFF),
                                    isVideo = true,
                                ),
                            ),
                    ),
                ),
        )

    @Composable
    private fun Panel(
        modifier: Modifier = Modifier,
        contextualBarMinTouchTarget: Dp? = null,
    ) {
        KinetixTheme {
            if (contextualBarMinTouchTarget == null) {
                // Default parameter path: contextualBarMinTouchTarget stays 44.dp.
                TimelinePanel(
                    project = timelineProject(),
                    playheadUsProvider = { 1_000_000L },
                    onPlayheadChange = {},
                    isPlaying = false,
                    onPlayingChange = {},
                    selectedClipId = "v1a",
                    onSelectClip = {},
                    modifier = modifier,
                )
            } else {
                TimelinePanel(
                    project = timelineProject(),
                    playheadUsProvider = { 1_000_000L },
                    onPlayheadChange = {},
                    isPlaying = false,
                    onPlayingChange = {},
                    selectedClipId = "v1a",
                    onSelectClip = {},
                    contextualBarMinTouchTarget = contextualBarMinTouchTarget,
                    modifier = modifier,
                )
            }
        }
    }

    @Test
    fun `viewport recovery actions meet 48dp on media error`() {
        val holder = previewReadyHolder()
        composeRule.setContent {
            KinetixTheme { Viewport(holder = holder, mediaError = "Decoder failed") }
        }
        composeRule.onNodeWithText("Relink Media").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Reset").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `viewport empty state import action meets 48dp`() {
        val holder = previewReadyHolder()
        composeRule.setContent {
            KinetixTheme { Viewport(holder = holder, mediaError = null, activeSourcePath = { null }) }
        }
        composeRule
            .onNodeWithTag("empty_import_media_button", useUnmergedTree = true)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `contextual bar default chips and dismiss meet 48dp`() {
        composeRule.setContent {
            KinetixTheme {
                TimelineContextualBar(
                    clipStartUs = 0L,
                    clipEndUs = 5_000_000L,
                    playheadUsProvider = { 2_500_000L },
                )
            }
        }
        composeRule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(48.dp)
        listOf("Split", "FX", "Curve", "Mute", "Speed", "Delete").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithContentDescription("More clip actions")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Dismiss selection")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `timeline panel 48dp contextual bar stays visible at compact height`() {
        // 200.dp container forces overlayContextualBar (maxHeight < 240.dp).
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxWidth().height(200.dp)) {
                    Panel(modifier = Modifier.fillMaxSize(), contextualBarMinTouchTarget = 48.dp)
                }
            }
        }
        composeRule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Dismiss selection")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `timeline panel default contextual bar preserves 44dp baseline`() {
        composeRule.setContent {
            KinetixTheme { Panel(modifier = Modifier.fillMaxSize()) }
        }
        composeRule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(44.dp)
        // Dismiss box is exactly minTouchTarget: default must stay at the 44.dp Roborazzi baseline.
        composeRule
            .onNodeWithContentDescription("Dismiss selection")
            .assertWidthIsEqualTo(44.dp)
            .assertHeightIsEqualTo(44.dp)
    }
}
