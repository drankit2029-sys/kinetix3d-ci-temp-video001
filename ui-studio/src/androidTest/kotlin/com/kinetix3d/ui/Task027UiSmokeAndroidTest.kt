package com.kinetix3d.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * TASK-027 Tier-2 AVD Compose smoke (API <= 36 only): TalkBack semantics and camera sync on the
 * Stage3D overlay, AudioMixerSheet compressor defaults + 48.dp targets, PresetShareCardSheet
 * compact-landscape single title, and ViewportFrameScrubber / DualModeGraphEditor accessibility.
 * The SM-M366B burst runs Task027HardwareSmokeAndroidTest only.
 */
@RunWith(AndroidJUnit4::class)
class Task027UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun SemanticsNodeInteraction.invokeCustomAction(label: String): Boolean =
        fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }.action()

    private fun assertAbsent(text: String) =
        assertTrue(composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())

    @Test
    fun stage3DOverlayExposesTalkBackAndReappliesExternalCameraAfterDrag() {
        val changed = mutableListOf<Stage3DCamera>()
        var initial by mutableStateOf(Stage3DCamera(yawDeg = 10f))
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.requiredSize(200.dp).testTag("stage_host")) {
                    Stage3DViewportOverlay(initialCamera = initial, onCameraChanged = { changed += it })
                }
            }
        }
        val node = composeRule.onNodeWithContentDescription("3D stage viewport, drag to orbit, pinch to zoom")

        fun drag() {
            node.performTouchInput {
                down(center)
                moveTo(center + Offset(-100f, 0f))
                up()
            }
            composeRule.waitForIdle()
        }
        drag()
        assertTrue(changed.isNotEmpty())
        val delta = changed.last().yawDeg - 10f
        changed.clear()
        composeRule.runOnIdle { initial = Stage3DCamera(yawDeg = 90f) }
        drag()
        assertEquals(90f + delta, changed.last().yawDeg, 0.01f)
    }

    @Test
    fun audioMixerCompressorResetsAndControlsMeet48Dp() {
        val changes = mutableListOf<AudioBusSpec>()
        composeRule.setContent {
            KinetixTheme {
                AudioMixerSheet(
                    visible = true,
                    onDismiss = {},
                    tracks = listOf(TrackNode(trackId = "t1", type = TrackType.AUDIO, name = "Dialogue")),
                    masterAudio =
                        AudioBusSpec(compressorEnabled = true, compressorThresholdDb = -5f, compressorRatio = 8f),
                    selectedClip = null,
                    onTrackMutedChange = { _, _ -> },
                    onTrackSoloChange = { _, _ -> },
                    onTrackBusChange = { _, _ -> },
                    onClipAudioChange = { _, _ -> },
                    onMasterChange = { changes += it },
                )
            }
        }
        val ratio = composeRule.onNodeWithContentDescription("Ratio: 8:1")
        assertEquals(1f..20f, ratio.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].range)
        ratio.invokeCustomAction("Reset to default")
        assertEquals(4f, changes.last().compressorRatio, 0f)
        val threshold = composeRule.onNodeWithContentDescription("Threshold: -5 dB")
        assertEquals(-60f..0f, threshold.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].range)
        threshold.invokeCustomAction("Reset to default")
        assertEquals(-18f, changes.last().compressorThresholdDb, 0f)
        composeRule.onNodeWithContentDescription("Mute Dialogue").assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Mute Dialogue").assertHeightIsAtLeast(48.dp)
        listOf("Reset", "Done").forEach { composeRule.onNodeWithText(it).assertHeightIsAtLeast(48.dp) }
    }

    @Test
    fun presetShareCardCompactLandscapeRendersSingleTitle() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalConfiguration provides
                        Configuration(LocalConfiguration.current).apply {
                            screenWidthDp = 640
                            screenHeightDp = 360
                        },
                ) {
                    PresetShareCardSheet(
                        visible = true,
                        graph = demoKernelGraph(listOf("glitch")),
                        onDismiss = {},
                        onImportPayload = {},
                        qrEncoder = { null },
                    )
                }
            }
        }
        assertEquals(1, composeRule.onAllNodesWithText("Preset share card").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Preset share card").assertExists()
    }

    @Test
    fun scrubberAndGraphEditorExposeAccessibilityContracts() {
        var seeked = -1L
        var playhead by mutableStateOf(0L)
        composeRule.setContent {
            KinetixTheme {
                Column {
                    ViewportFrameScrubber(
                        playheadUsProvider = { 1_000_000L },
                        durationUsProvider = { 10_000_000L },
                        onSeek = { seeked = it },
                        frameRate = 30f,
                    )
                    DualModeGraphEditor(
                        curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 1f))),
                        clipDurationUs = 2_000_000L,
                        playheadUsProvider = { playhead },
                    )
                }
            }
        }
        val track = composeRule.onNodeWithTag("viewport_frame_scrubber")
        track.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        val setProgress = track.fetchSemanticsNode().config[SemanticsActions.SetProgress]
        assertTrue(setProgress?.action?.invoke(0.5f) == true)
        assertTrue(abs(seeked - 5_000_000L) < 40_000L)
        composeRule
            .onNodeWithContentDescription("Previous keyframe")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Disabled, Unit))
        composeRule.onNodeWithContentDescription("Next keyframe")
        listOf("<", ">").forEach { assertAbsent(it) }
        composeRule.runOnIdle { playhead = 1_000_000L }
        composeRule
            .onNodeWithContentDescription("Next keyframe")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Disabled, Unit))
    }
}
