package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.QrMatrixEncoder
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** TASK-027 WS-3: Studio UX, TalkBack semantics and touch-target contracts (semantics-only, no goldens). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task027StudioUxHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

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
    fun tagsDialogDisposeClearsLatchedTextInputFocus() {
        val media = MediaAssetDescriptor("a", "/tmp/a.mp4", "video/mp4", 1, AssetKind.VIDEO)
        val pool = persistentMapOf("a" to media)
        val holder = StudioStateHolder(initialProject = demoProjectState().copy(mediaPool = pool))
        holder.tagAssetIdState.value = "asset-1"
        holder.textInputFocusedRawState.value = true
        composeRule.setContent {
            KinetixTheme {
                StudioDialogHost(
                    holder = holder,
                    projects = emptyList(),
                    exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    activeSourcePathProvider = { null },
                    rangeDurationUs = 0L,
                    effectiveNodeGraph = NodeGraph.passthrough(),
                    deviceProfile = null,
                )
            }
        }
        composeRule.onNodeWithText("Tags · VIDEO")
        composeRule.runOnIdle { holder.tagAssetIdState.value = null }
        assertFalse(holder.textInputFocusedRawState.value)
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
        val ratioInfo = ratio.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(1f..20f, ratioInfo.range)
        ratio.invokeCustomAction("Reset to default")
        assertEquals(4f, changes.last().compressorRatio, 0f)
        val threshold = composeRule.onNodeWithContentDescription("Threshold: -5 dB")
        val thresholdInfo = threshold.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(-60f..0f, thresholdInfo.range)
        threshold.invokeCustomAction("Reset to default")
        assertEquals(-18f, changes.last().compressorThresholdDb, 0f)
        composeRule.onNodeWithContentDescription("Mute Dialogue").assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Mute Dialogue").assertHeightIsAtLeast(48.dp)
        listOf("Reset", "Done").forEach { composeRule.onNodeWithText(it).assertHeightIsAtLeast(48.dp) }
    }

    @Test
    @Config(qualifiers = "w412dp-h360dp-420dpi")
    fun presetShareCardCompactRendersSingleTitleAndReportsMissingQr() {
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        assertEquals(1, composeRule.onAllNodesWithText("Preset share card").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Share Card PNG").performScrollTo().performClick()
        composeRule.onNodeWithText("QR code is not ready to export")
    }

    @Test
    fun presetShareCardDismissCancelsActivePngExport() {
        val gate = CountDownLatch(1)
        val calls = AtomicInteger(0)
        var visible by mutableStateOf(true)
        val matrix = QrMatrixEncoder.encode("https://kx3d.app/p/v1/task027")
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = visible,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { matrix },
                    pngRenderer = { ctx, _, _, _, _ ->
                        calls.incrementAndGet()
                        gate.await()
                        File(ctx.cacheDir, "task027_card.png").apply { writeText("png") }
                    },
                )
            }
        }
        composeRule.onNodeWithText("Share Card PNG").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { calls.get() == 1 }
        composeRule.runOnIdle { visible = false }
        gate.countDown()
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("Share Card PNG").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { calls.get() == 2 }
    }

    @Test
    fun textInspectorAndMaskInvertExposeTalkBackSemantics() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        val toggles = mutableListOf<Boolean>()
        composeRule.setContent {
            KinetixTheme {
                Column {
                    MaskInspectorDeck(onInvertToggle = { toggles += it })
                    TextInspectorPanel(holder = holder, clipId = "missing-clip", source = TextSource(text = "Hello"))
                }
            }
        }
        composeRule.onNodeWithContentDescription("Title text")
        val invert = composeRule.onNodeWithContentDescription("Invert mask")
        invert.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        invert.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
        invert.performClick()
        assertEquals(listOf(true), toggles)
        // Merged descendants: the label text lives on the same switch node.
        composeRule
            .onNodeWithText("Invert On")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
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
        track.assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Frame scrubber")))
        val setProgress = track.fetchSemanticsNode().config[SemanticsActions.SetProgress]
        assertTrue(setProgress?.action?.invoke(0.5f) == true)
        assertTrue(kotlin.math.abs(seeked - 5_000_000L) < 40_000L)
        composeRule
            .onNodeWithContentDescription("Previous keyframe")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Disabled, Unit))
        composeRule
            .onNodeWithContentDescription("Next keyframe")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Disabled))
        listOf("<", ">").forEach { assertAbsent(it) }
        composeRule.runOnIdle { playhead = 1_000_000L }
        composeRule
            .onNodeWithContentDescription("Next keyframe")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Disabled, Unit))
    }

    @Test
    fun colorPickerRestoresValidHexOnBlurAfterInvalidInput() {
        composeRule.setContent {
            KinetixTheme {
                ObsidianColorPickerSheet(
                    visible = true,
                    initialColor = Color4f(0.85f, 0.25f, 0.1f, 1f),
                    onDismiss = {},
                    onApply = {},
                )
            }
        }
        val field = composeRule.onNodeWithContentDescription("Hex color")
        field.requestFocus()
        field.performTextReplacement("zzzzzz")
        // Move focus away deterministically; a Button click does not clear TextField focus in Compose.
        composeRule.onNodeWithContentDescription("Close color picker").requestFocus()
        val text = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue("hex was <$text>", text.startsWith("#"))
        assertFalse(text.contains("zzzzzz"))
    }
}
