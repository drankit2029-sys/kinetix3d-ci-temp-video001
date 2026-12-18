package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.platform.project.ProjectSummary
import com.kinetix3d.render.TransformCurveKeys
import com.kinetix3d.ui.inspector.AddFxBrowserSheetHost
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelRgb
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.colorWheelRgbFor
import com.kinetix3d.ui.screenshots.ScreenshotSurface
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceBspRenderer
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.classifyWorkspaceFormFactor
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * TASK-023 WS-2 hardening contracts for :ui-studio accessibility, touch targets,
 * IME/scroll behavior and composition-rect null safety. Semantics-only Compose
 * tests (no goldens are recorded here).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task023UiAccessibilityHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun asset(id: String) =
        MediaAssetDescriptor(
            assetId = id,
            uri = "/tmp/$id.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1024,
            kind = AssetKind.VIDEO,
            durationUs = 2_000_000L,
        )

    private fun projectWithMedia(): ProjectState =
        demoProjectState().copy(mediaPool = persistentMapOf("asset-1" to asset("asset-1")))

    private fun dialogHost(
        holder: StudioStateHolder,
        projects: List<ProjectSummary> = emptyList(),
    ) {
        composeRule.setContent {
            KinetixTheme {
                StudioDialogHost(
                    holder = holder,
                    projects = projects,
                    exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    activeSourcePathProvider = { null },
                    rangeDurationUs = 0L,
                    effectiveNodeGraph = NodeGraph.passthrough(),
                    deviceProfile = null,
                )
            }
        }
    }

    private fun SemanticsNodeInteraction.customActionLabels(): List<String> =
        fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }

    private fun SemanticsNodeInteraction.invokeCustomAction(label: String): Boolean {
        val action = fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }
        return action.action()
    }

    private fun SemanticsNodeInteraction.assertMinTouchTarget(
        minWidth: Dp,
        minHeight: Dp,
    ) {
        assertWidthIsAtLeast(minWidth)
        assertHeightIsAtLeast(minHeight)
    }

    // ------------------------------------------------------------------
    // A11Y-01: color wheel TalkBack semantics + custom actions
    // ------------------------------------------------------------------

    @Test
    fun colorWheelExposesSemanticsAndAllNudgeActions() {
        val previews = mutableListOf<ColorWheelRgb>()
        var commits = 0
        composeRule.setContent {
            KinetixTheme {
                ColorWheelsSection(
                    nodeId = "n1",
                    wheels = listOf(ColorWheelDefaults.lift),
                    initialWheelIndex = 0,
                    onPreview = { _, value -> previews += value },
                    onCommit = { _, _ -> commits++ },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Lift color wheel").assertExists()
        val wheel = composeRule.onNodeWithTag("color_wheel_lift")
        wheel.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "X 50%, Y 50%"))
        assertEquals(
            listOf("Reset lift", "Shift right", "Shift left", "Shift up", "Shift down"),
            wheel.customActionLabels(),
        )
        wheel.invokeCustomAction("Shift right")
        wheel.invokeCustomAction("Shift up")
        wheel.invokeCustomAction("Reset lift")
        assertEquals(3, commits)
        assertEquals(3, previews.size)
        val wheelDefault = ColorWheelDefaults.lift
        assertEquals(colorWheelRgbFor(0.55f, 0.5f, wheelDefault.default, wheelDefault.range), previews[0])
        assertEquals(colorWheelRgbFor(0.5f, 0.45f, wheelDefault.default, wheelDefault.range), previews[1])
        assertEquals(colorWheelRgbFor(0.5f, 0.5f, wheelDefault.default, wheelDefault.range), previews[2])
    }

    @Test
    fun lockedColorWheelReportsLockedStateAndLockedAttempts() {
        var locked = 0
        var previews = 0
        composeRule.setContent {
            KinetixTheme {
                ColorWheelsSection(
                    nodeId = "n1",
                    wheels = listOf(ColorWheelDefaults.lift),
                    initialWheelIndex = 0,
                    isLocked = true,
                    onPreview = { _, _ -> previews++ },
                    onLockedAttempt = { locked++ },
                )
            }
        }
        val wheel = composeRule.onNodeWithTag("color_wheel_lift")
        wheel.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Locked"))
        wheel.invokeCustomAction("Shift left")
        wheel.invokeCustomAction("Reset lift")
        assertEquals(2, locked)
        assertEquals(0, previews)
    }

    // ------------------------------------------------------------------
    // A11Y-02: keyframe nav / toggle semantics
    // ------------------------------------------------------------------

    @Test
    fun trackpadKeyframeStripHidesRawGlyphsAndLabelsKeyframe() {
        val transform =
            TransformBlock(
                curves = mapOf(TransformCurveKeys.POS_X to KeyframeCurve(listOf(Keyframe(0L, 0f)))),
            )
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    initialTransform = transform,
                    playheadUsProvider = { 0L },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Previous keyframe").assertExists()
        composeRule.onNodeWithContentDescription("Next keyframe").assertExists()
        composeRule.onNodeWithText("<").assertDoesNotExist()
        composeRule.onNodeWithText(">").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Toggle keyframe for opacity").assertExists()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Remove keyframe")),
        )
        composeRule.onNodeWithTag("trackpad_strip_keyframe").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On keyframe"),
        )
    }

    @Test
    fun graphEditorCurveToggleMergesKeyTextIntoButtonNode() {
        composeRule.setContent {
            KinetixTheme {
                DualModeGraphEditor(
                    curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 1f))),
                    clipDurationUs = 2_000_000L,
                    playheadUsProvider = { 500_000L },
                )
            }
        }
        composeRule.onNodeWithContentDescription("Previous keyframe").assertExists()
        composeRule.onNodeWithContentDescription("Next keyframe").assertExists()
        composeRule.onNodeWithText("<").assertDoesNotExist()
        composeRule.onNodeWithText(">").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Add keyframe").assertExists()
        composeRule.onNodeWithTag("curve_key_toggle").assert(hasText("+ Key"))
    }

    // ------------------------------------------------------------------
    // TOUCH-01: BSP switcher chip + landscape sub-bar targets
    // ------------------------------------------------------------------

    @Test
    fun bspPaneSwitcherChipMeetsTouchTargetAndRole() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.STANDARD_PORTRAIT)
        val leaf =
            controller.rootState.value
                .allLeaves()
                .first()
        composeRule.setContent {
            KinetixTheme {
                Row(Modifier.fillMaxWidth().padding(4.dp)) {
                    com.kinetix3d.ui.workspace.BspPaneSwitcherChip(
                        leaf = leaf,
                        controller = controller,
                        headerHeight = 44.dp,
                    )
                }
            }
        }
        val chip = composeRule.onNodeWithContentDescription("Switch pane")
        chip.assertMinTouchTarget(minWidth = 44.dp, minHeight = 44.dp)
        chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    private fun landscapeShell(
        width: Dp,
        largeTouchTargets: Boolean = false,
    ) {
        val fraction = mutableFloatStateOf(0.6f)
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = largeTouchTargets) {
                Box(Modifier.requiredSize(width, 412.dp)) {
                    PhoneLandscapeSplitLayout(
                        splitFractionState = fraction,
                        onSplitFractionChange = {},
                        onResetSplitFraction = {},
                        activeSegment = LandscapeRightSegment.FX_COLOR,
                        onSelectSegment = {},
                        previewSlot = { _ -> },
                        timelineSlot = { _ -> },
                        fxInspectorSlot = { _ -> },
                        audioMixerSlot = { _ -> },
                        topBarSlot = { _ -> },
                    )
                }
            }
        }
    }

    @Test
    fun landscapeSubBarFullTabsKeepsTouchTargetsAndRoles() {
        landscapeShell(width = 1000.dp)
        LandscapeRightSegment.entries.forEach { segment ->
            val pill = composeRule.onNodeWithContentDescription(segment.fullLabel)
            pill.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            // TASK-045 §3.3: compact 32.dp default; 48.dp only via Accessibility opt-in.
            pill.assertMinTouchTarget(minWidth = 32.dp, minHeight = 32.dp)
        }
        val more = composeRule.onNodeWithContentDescription("Pane menu")
        more.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        more.assertMinTouchTarget(minWidth = 32.dp, minHeight = 32.dp)
    }

    @Test
    fun landscapeSubBarDropdownKeepsTouchTargets() {
        landscapeShell(width = 420.dp)
        val trigger = composeRule.onNodeWithContentDescription("Active pane: FX & Color")
        trigger.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        trigger.assertMinTouchTarget(minWidth = 32.dp, minHeight = 32.dp)
        composeRule.onNodeWithContentDescription("Pane menu").assertMinTouchTarget(32.dp, 32.dp)
    }

    @Test
    fun landscapeSubBarFullTabsKeeps48dpWhenLargeTouchTargetsOptedIn() {
        landscapeShell(width = 1000.dp, largeTouchTargets = true)
        LandscapeRightSegment.entries.forEach { segment ->
            val pill = composeRule.onNodeWithContentDescription(segment.fullLabel)
            pill.assertMinTouchTarget(minWidth = 48.dp, minHeight = 44.dp)
        }
        composeRule.onNodeWithContentDescription("Pane menu").assertMinTouchTarget(48.dp, 44.dp)
    }

    @Test
    fun landscapeSubBarDropdownKeeps48dpWhenLargeTouchTargetsOptedIn() {
        landscapeShell(width = 420.dp, largeTouchTargets = true)
        val trigger = composeRule.onNodeWithContentDescription("Active pane: FX & Color")
        trigger.assertMinTouchTarget(minWidth = 48.dp, minHeight = 44.dp)
        composeRule.onNodeWithContentDescription("Pane menu").assertMinTouchTarget(48.dp, 44.dp)
    }

    // ------------------------------------------------------------------
    // TOUCH-01: all 7 workspace + all 6 studio form-factor buckets @1.5x
    // ------------------------------------------------------------------

    @Test
    fun bspAndStudioFormFactorsRenderAtFontScale15WithoutClipping() {
        val workspaceSizes =
            mapOf(
                WorkspaceFormFactor.COMPACT_PORTRAIT to (320.dp to 568.dp),
                WorkspaceFormFactor.STANDARD_PORTRAIT to (412.dp to 915.dp),
                WorkspaceFormFactor.PHONE_LANDSCAPE to (720.dp to 400.dp),
                WorkspaceFormFactor.FOLDABLE_UNFOLDED to (700.dp to 800.dp),
                WorkspaceFormFactor.TABLET_PORTRAIT to (900.dp to 1000.dp),
                WorkspaceFormFactor.TABLET_LANDSCAPE to (1000.dp to 700.dp),
                WorkspaceFormFactor.DESKTOP_EXPANDED to (1440.dp to 900.dp),
            )
        val studioSizes =
            mapOf(
                StudioFormFactor.COMPACT_PORTRAIT to (320.dp to 568.dp),
                StudioFormFactor.STANDARD_PORTRAIT to (412.dp to 915.dp),
                StudioFormFactor.PHONE_LANDSCAPE to (720.dp to 400.dp),
                StudioFormFactor.FOLDABLE_UNFOLDED to (700.dp to 800.dp),
                StudioFormFactor.TABLET_LANDSCAPE to (1000.dp to 700.dp),
                StudioFormFactor.DESKTOP_EXPANDED to (1440.dp to 900.dp),
            )
        workspaceSizes.forEach { (formFactor, size) ->
            assertEquals(
                formFactor,
                classifyWorkspaceFormFactor(size.first.value.toInt(), size.second.value.toInt()),
            )
        }
        studioSizes.forEach { (formFactor, size) ->
            assertEquals(
                formFactor,
                classifyStudioFormFactor(size.first.value.toInt(), size.second.value.toInt()),
            )
        }
        val controllers = WorkspaceFormFactor.entries.associateWith { WorkspaceBspController(it) }
        var current by mutableStateOf(WorkspaceFormFactor.COMPACT_PORTRAIT)
        var size by mutableStateOf(320.dp to 568.dp)
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) {
                Box(Modifier.requiredSize(size.first, size.second)) {
                    BspWorkspaceShell(
                        topBarSlot = { mod -> Box(mod.height(44.dp)) },
                        bspContentSlot = { mod ->
                            WorkspaceBspRenderer(
                                controller = controllers.getValue(current),
                                modifier = mod,
                            ) { leaf, paneMod ->
                                Box(paneMod.testTag("pane_${leaf.paneId}"))
                            }
                        },
                    )
                }
            }
        }
        val assertPanesHaveSize = { label: String ->
            controllers.getValue(current).rootState.value.allLeaves().forEach { leaf ->
                val node = composeRule.onNodeWithTag("pane_${leaf.paneId}").fetchSemanticsNode()
                assertTrue("$label ${leaf.paneId} width was ${node.size.width}", node.size.width > 0)
                assertTrue("$label ${leaf.paneId} height was ${node.size.height}", node.size.height > 0)
            }
        }
        workspaceSizes.forEach { (formFactor, dims) ->
            composeRule.runOnIdle {
                current = formFactor
                size = dims
            }
            composeRule.waitForIdle()
            assertPanesHaveSize("Workspace $formFactor")
        }
        studioSizes.forEach { (formFactor, dims) ->
            composeRule.runOnIdle {
                current = formFactor.toWorkspaceFormFactor()
                size = dims
            }
            composeRule.waitForIdle()
            assertPanesHaveSize("Studio $formFactor")
        }
    }

    // ------------------------------------------------------------------
    // IME-01 / SCROLL-01 / TOUCH-01: dialogs
    // ------------------------------------------------------------------

    @Test
    fun projectsDialogRowKeeps48DpButtonTarget() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.showProjectsState.value = true
        val summary = ProjectSummary("p1", "My Project", File("/tmp/p1.kproj"), 0L, 2048L)
        dialogHost(holder, projects = listOf(summary))
        val row = composeRule.onNodeWithText("My Project", useUnmergedTree = true).onParent()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        row.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun ossLicensesDialogHasSingleScrollableBody() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.showOssLicensesState.value = true
        dialogHost(holder)
        composeRule.onNodeWithText("Open Source Licenses").assertExists()
        val scrollables =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
                .fetchSemanticsNodes()
        assertEquals("expected exactly one scrollable body (no nested scroll)", 1, scrollables.size)
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-420dpi")
    fun tagsDialogOnPhoneLandscapeCapsBodyHeight() {
        val holder = StudioStateHolder(initialProject = projectWithMedia())
        holder.tagAssetIdState.value = "asset-1"
        dialogHost(holder)
        composeRule.onNodeWithText("Tags · VIDEO").assertExists()
        composeRule.onNodeWithText("Add").assertExists()
        composeRule.onNodeWithText("Close").assertExists()
        val maxBodyPx =
            with(composeRule.density) {
                // 0.34f of the 412.dp landscape screen height, plus 1.dp rounding slack.
                ((412f * 0.34f).dp + 1.dp).roundToPx()
            }
        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy))
            .fetchSemanticsNodes()
            .forEach { node ->
                assertTrue(
                    "scrollable body ${node.size.height}px exceeds cap ${maxBodyPx}px",
                    node.size.height <= maxBodyPx,
                )
            }
    }

    // ------------------------------------------------------------------
    // FONT-01: Add FX mode badge survives 1.5x font scale
    // ------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun addFxBrowserKeepsModeBadgeVisibleAtFontScale15() {
        composeRule.setContent {
            ScreenshotSurface(themeId = StudioThemeId.OBSIDIAN_PRO, fontScale = 1.5f) {
                AddFxBrowserSheetHost(
                    visible = true,
                    onDismiss = {},
                    items =
                        listOf(
                            AddFxOperatorItem(
                                id = "blur",
                                displayName = "Gaussian Directional Blur",
                                category = "Blur",
                                modeBadge = "Gaussian",
                                summary = "Soft optical blur",
                            ),
                        ),
                    onInsertOperator = {},
                )
            }
        }
        val badge = composeRule.onNodeWithText("Gaussian").fetchSemanticsNode()
        assertTrue("mode badge was clipped to width ${badge.size.width}", badge.size.width > 0)
    }

    // ------------------------------------------------------------------
    // TOUCH-03: AudioEqStrip switch semantics
    // ------------------------------------------------------------------

    @Test
    fun audioEqStripExposesSwitchSemanticsAndMergedLabels() {
        val holder = StudioStateHolder(initialProject = demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                AudioEqStrip(holder)
            }
        }
        val mute = composeRule.onNodeWithContentDescription("Master audio mute")
        mute.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        mute.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState(false)))
        mute.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Active"))
        mute.assertMinTouchTarget(minWidth = 48.dp, minHeight = 48.dp)
        composeRule.onNodeWithText("Master").assertDoesNotExist()
        composeRule.onNodeWithText("Reset EQ").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Reset EQ").assertMinTouchTarget(48.dp, 48.dp)
        mute.performClick()
        assertTrue(holder.playback.mutedState.value)
        composeRule
            .onNodeWithContentDescription("Master audio mute")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Muted"))
    }
}

private fun StudioFormFactor.toWorkspaceFormFactor(): WorkspaceFormFactor =
    when (this) {
        StudioFormFactor.COMPACT_PORTRAIT -> WorkspaceFormFactor.COMPACT_PORTRAIT
        StudioFormFactor.STANDARD_PORTRAIT -> WorkspaceFormFactor.STANDARD_PORTRAIT
        StudioFormFactor.PHONE_LANDSCAPE -> WorkspaceFormFactor.PHONE_LANDSCAPE
        StudioFormFactor.FOLDABLE_UNFOLDED -> WorkspaceFormFactor.FOLDABLE_UNFOLDED
        StudioFormFactor.TABLET_LANDSCAPE -> WorkspaceFormFactor.TABLET_LANDSCAPE
        StudioFormFactor.DESKTOP_EXPANDED -> WorkspaceFormFactor.DESKTOP_EXPANDED
    }
