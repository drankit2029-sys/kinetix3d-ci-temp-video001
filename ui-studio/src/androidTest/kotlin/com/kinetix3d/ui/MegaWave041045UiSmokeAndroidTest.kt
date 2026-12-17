package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.KinetixPluginRegistry
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.OperatorSearchIndex
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.inspector.Stage3dParticlesGlslSection
import com.kinetix3d.ui.inspector.StudioMediaPoolSlot
import com.kinetix3d.ui.state.StatusBannerEvent
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * MEGA-WAVE-041-045 consolidated AVD UI smoke (API <= 36): the 18 WS-2 a11y
 * and resilience checks from §4.1 in one [createComposeRule] suite without
 * the UI-test framework. The failure-aware TestWatcher writes
 * files/wave_041_045_out/wave_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class MegaWave041045UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, OUT_DIR_NAME).apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config[SemanticsActions.OnClick].label == label
        }

    private fun setShell(
        layoutMode: MutableState<StudioLayoutMode>,
        workspaceMode: MutableState<StudioWorkspaceMode>,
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

    private fun setMediaPool(
        width: Dp,
        height: Dp,
    ) {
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
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.width(width).height(height)) {
                    StudioMediaPoolSlot(Modifier.fillMaxSize(), holder, 48.dp)
                }
            }
        }
    }

    private fun assertMediaPoolRow() {
        composeRule
            .onNodeWithText("clip-1")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Preview clip-1"))
    }

    @Test
    fun permissionOverlaySemanticsFollowVisibility() {
        val state = mutableStateOf(PermissionGuideState.Hidden)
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
        composeRule.onNodeWithText("Export notifications").assertDoesNotExist()
        composeRule.onNodeWithText("Allow Permission").assertDoesNotExist()
        verifiedChecks += "permission_overlay_hidden_clears_a11y"
        composeRule.runOnIdle {
            state.value = PermissionGuideState(PermissionKind.EXPORT_NOTIFICATIONS, PermissionPromptStage.RATIONALE)
        }
        composeRule.onNodeWithText("Export notifications").assertExists()
        composeRule.onNodeWithText("Allow Permission").assertExists()
        verifiedChecks += "permission_overlay_visible_exposes_a11y"
    }

    @Test
    fun shellWorkspacePanesStayMutuallyExclusive() {
        val workspace = mutableStateOf(StudioWorkspaceMode.TIMELINE)
        setShell(mutableStateOf(StudioLayoutMode.COMPACT_PORTRAIT), workspace)
        composeRule.onNodeWithText("timeline-pane").assertExists()
        composeRule.onNodeWithText("node-studio-pane").assertDoesNotExist()
        verifiedChecks += "shell_timeline_mode_hides_node_studio_a11y"
        composeRule.runOnIdle { workspace.value = StudioWorkspaceMode.NODE_STUDIO }
        composeRule.onNodeWithText("timeline-pane").assertDoesNotExist()
        composeRule.onNodeWithText("node-studio-pane").assertExists()
        verifiedChecks += "shell_node_studio_mode_hides_timeline_a11y"
    }

    @Test
    fun statusBannerExposesA11yDismissAnd48dpAt360() {
        val banner = mutableStateOf<StatusBannerEvent?>(StatusBannerEvent(seq = 1L, message = "Saved"))
        composeRule.setContent {
            KinetixTheme { Box(Modifier.size(360.dp)) { StudioStatusBanner(bannerEventState = banner) } }
        }
        composeRule
            .onNodeWithText("Saved")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(hasOnClickLabel("Dismiss status message"))
        verifiedChecks += "status_banner_compact_360dp"
        composeRule.onNodeWithText("Saved").performClick()
        composeRule.onNodeWithText("Saved").assertDoesNotExist()
        verifiedChecks += "status_banner_a11y_and_dismiss"
    }

    @Test
    fun mediaPoolSlotExposesPreviewLabelAnd48dp() {
        setMediaPool(360.dp, 800.dp)
        assertMediaPoolRow()
        verifiedChecks += "media_pool_slot_a11y_48dp"
    }

    @Test
    fun mediaPoolSlotSurvivesLandscape360h() {
        setMediaPool(840.dp, 360.dp)
        assertMediaPoolRow()
        verifiedChecks += "media_pool_slot_landscape_360h"
    }

    @Test
    fun maskActionsExposeLabels() {
        composeRule.setContent { KinetixTheme { MaskInspectorDeck() } }
        composeRule.onNodeWithText("Clear Mask").assert(hasOnClickLabel("Clear mask"))
        composeRule.onNodeWithText("Rect").assert(hasOnClickLabel("Apply Rect mask preset"))
        composeRule.onNodeWithText("Pen").assert(hasOnClickLabel("Open polygon pen tool"))
        verifiedChecks += "mask_clear_and_presets_a11y"
    }

    @Test
    fun textChipsAndColorRowsExposeA11y() {
        val holder = StudioStateHolder(demoProjectState())
        val source = mutableStateOf(TextSource("Hello"))
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    TextInspectorPanel(holder = holder, clipId = "Title", source = source.value)
                }
            }
        }
        composeRule
            .onNodeWithContentDescription("Bold")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Toggle Bold"))
        composeRule.onNodeWithContentDescription("Italic").assert(hasOnClickLabel("Toggle Italic"))
        verifiedChecks += "text_chips_bold_italic_a11y_48dp"
        composeRule.onNodeWithText("Fill Color").assert(hasOnClickLabel("Edit Fill Color"))
        assertEquals(0f, safeChannel(Float.NaN))
        assertEquals(1f, safeChannel(2f))
        verifiedChecks += "text_color_row_nan_safe_a11y"
    }

    @Test
    fun inspectorsStayReachableAt360dp() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.size(360.dp).verticalScroll(rememberScrollState())) {
                    TextInspectorPanel(holder = holder, clipId = "Title", source = TextSource("Hello"))
                }
            }
        }
        composeRule.onNodeWithText("Shadow Blur").performScrollTo().assertExists()
        verifiedChecks += "inspectors_compact_360dp"
    }

    @Test
    fun precisionPillExposesEditAndKeypadLabels() {
        composeRule.setContent { KinetixTheme { PrecisionValuePill(label = "Opacity", valueText = "50") } }
        composeRule.onNodeWithText("Opacity").assert(hasOnClickLabel("Edit Opacity")).performClick()
        composeRule.onNodeWithText("OK").assertExists()
        composeRule.onNode(hasOnClickLabel("Clear value")).assertExists()
        composeRule.onNode(hasOnClickLabel("Toggle sign")).assertExists()
        composeRule.onNode(hasOnClickLabel("Enter 7")).assertExists()
        verifiedChecks += "precision_pill_edit_a11y"
    }

    @Test
    fun operatorSearchRowExposesInsertLabel() {
        composeRule.setContent {
            KinetixTheme {
                OperatorDeepSearchSheet(
                    searchIndex = OperatorSearchIndex(KinetixPluginRegistry.default),
                    onInsertOperator = { _, _ -> },
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    modifier = Modifier.fillMaxSize(),
                    visible = true,
                    sheetHosted = false,
                )
            }
        }
        composeRule.onNodeWithContentDescription("Operator search field").performTextInput("blur")
        composeRule.onNode(hasOnClickLabel("Insert Blur")).assertExists()
        verifiedChecks += "operator_search_row_a11y"
    }

    @Test
    fun stage3dSubtabsMeet48dpWithSwitchLabels() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize()) {
                    Stage3dParticlesGlslSection(
                        holder = holder,
                        effectiveNodeGraph = NodeGraph.passthrough(),
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        isTier3 = true,
                        activeClipProvider = { null },
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        composeRule
            .onNodeWithContentDescription("3D Stage")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to 3D Stage"))
        composeRule
            .onNodeWithContentDescription("Particles")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to Particles"))
        composeRule
            .onNodeWithContentDescription("GLSL")
            .assertHeightIsAtLeast(48.dp)
            .assert(hasOnClickLabel("Switch to GLSL"))
        verifiedChecks += "stage3d_glsl_subtabs_48dp"
    }

    @Test
    fun colorPickerRendersNonFiniteChannelsSafely() {
        composeRule.setContent {
            KinetixTheme {
                ObsidianColorPickerSheet(
                    visible = true,
                    initialColor = Color4f(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN),
                    onDismiss = {},
                    onApply = {},
                )
            }
        }
        composeRule.onAllNodesWithText("#000000FF").onFirst().assertExists()
        composeRule.onNodeWithText("Reset").performClick()
        composeRule.onAllNodesWithText("#000000FF").onFirst().assertExists()
        verifiedChecks += "color_picker_nan_safe"
    }

    @Test
    fun audioMixerToggleExposesA11yAndKeepsText() {
        val tracks = listOf(TrackNode(trackId = "A1", type = TrackType.AUDIO, name = "Audio 1"))
        composeRule.setContent {
            KinetixTheme {
                AudioMixerSheet(
                    visible = true,
                    onDismiss = {},
                    tracks = tracks,
                    masterAudio = AudioBusSpec(),
                    selectedClip = null,
                    onTrackMutedChange = { _, _ -> },
                    onTrackSoloChange = { _, _ -> },
                    onTrackBusChange = { _, _ -> },
                    onClipAudioChange = { _, _ -> },
                    onMasterChange = {},
                )
            }
        }
        composeRule
            .onNodeWithText("M")
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(hasOnClickLabel("Toggle Mute Audio 1"))
            .assertIsNotSelected()
        composeRule.onNodeWithText("S").assert(hasOnClickLabel("Toggle Solo Audio 1"))
        verifiedChecks += "audio_mixer_toggle_a11y"
        composeRule.onNodeWithText("M").assertExists()
        composeRule.onNodeWithText("S").assertExists()
        verifiedChecks += "audio_mixer_toggle_preserves_text"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 18
        const val OUT_DIR_NAME = "wave_041_045_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
