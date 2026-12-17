package com.kinetix3d.ui

import android.app.Activity
import android.os.Looper
import android.os.StrictMode
import android.os.StrictMode.ThreadPolicy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals

/** TASK-032: unpinned shell/inspector 48.dp targets (Tests 1-5) + render-view autoload (Tests 6-7). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w640dp-h320dp")
class Task032ShellAndInspectorA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun sidePanel(
        holder: StudioStateHolder,
        modifier: Modifier,
        layoutMode: StudioLayoutMode,
        exportStateFlow: MutableStateFlow<ExportState> = MutableStateFlow<ExportState>(ExportState.Idle),
    ) {
        StudioSidePanel(
            modifier = modifier,
            showDeckTabs = false,
            holder = holder,
            layoutMode = layoutMode,
            deviceProfile = null,
            renderGuard = null,
            exportStateFlow = exportStateFlow,
            minTouchTarget = 44.dp,
            activeClipProvider = { null },
            rangeStartUs = 0L,
            rangeEndUs = 0L,
            rangeDurationUs = 0L,
            originalSourcePathProvider = { null },
            activeSourcePathProvider = { null },
            overlaySourcePathProvider = { null },
            overlayClipProvider = { null },
        )
    }

    @Test
    fun `landscape sub bar segments dropdown and pane menu meet 48dp`() {
        val fraction = mutableFloatStateOf(0.56f)
        composeRule.setContent {
            KinetixTheme {
                PhoneLandscapeSplitLayout(
                    splitFractionState = fraction,
                    onSplitFractionChange = { fraction.floatValue = it },
                    onResetSplitFraction = {},
                    activeSegment = LandscapeRightSegment.TIMELINE,
                    onSelectSegment = {},
                    previewSlot = { _ -> },
                    timelineSlot = { _ -> },
                    fxInspectorSlot = { _ -> },
                    audioMixerSlot = { _ -> },
                    topBarSlot = { mod -> Box(mod.testTag("task032_shell_topbar")) },
                )
            }
        }
        composeRule.onNodeWithTag("task032_shell_topbar").assertHeightIsAtLeast(48.dp)
        LandscapeRightSegment.entries.forEach { segment ->
            composeRule
                .onNodeWithContentDescription(segment.fullLabel)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithContentDescription("Pane menu")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        // Narrow right pane -> DROPDOWN tier; the trigger stays 48.dp.
        composeRule.runOnIdle { fraction.floatValue = 0.68f }
        composeRule
            .onNodeWithContentDescription("Active pane: Timeline")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `compact portrait top bar is 48dp with compact chrome`() {
        composeRule.setContent {
            KinetixTheme {
                CompactPortraitShell(
                    compactChrome = true,
                    compactPortraitChrome = true,
                    focusMode = StudioFocusMode.BALANCED,
                    previewSlot = { _ -> },
                    timelineSlot = { _ -> },
                    topBarSlot = { mod -> Box(mod.testTag("task032_portrait_topbar")) },
                )
            }
        }
        composeRule.onNodeWithTag("task032_portrait_topbar").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `toggle control row is 48dp and toggles state on click`() {
        var committed: Map<String, ParamChannel>? = null
        var node by mutableStateOf(GraphNode("task032_toggle", "kinetix.follow-path"))
        val schema = KinetixOperatorCatalog.byId("kinetix.follow-path")!!
        composeRule.setContent {
            KinetixTheme {
                InspectorControl(
                    node = node,
                    schema = schema,
                    control = InspectorControlSpec.ToggleControl("loop", "Loop", default = false),
                    playheadUsProvider = { 0L },
                    onSelectNode = {},
                    onSplineAction = {},
                    onPreviewOverrides = {},
                    onCommitChannels = { _, params -> committed = params },
                    onToggleKeyframe = { _, _, _ -> },
                    onColorPickRequest = { _, _, _ -> },
                    onTextInputOrModalActiveChange = {},
                )
            }
        }
        composeRule.onNodeWithText("Loop").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.runOnIdle { assertEquals(1f, committed?.get("loop")?.value) }
        composeRule.runOnIdle {
            node = node.copy(params = persistentMapOf("loop" to ParamChannel.constant(1f)))
        }
        composeRule.onNodeWithText("Loop").performClick()
        composeRule.runOnIdle { assertEquals(0f, committed?.get("loop")?.value) }
    }

    @Test
    @Config(qualifiers = "w600dp-h841dp")
    fun `medium foldable side panel chunks tabs to 48dp at narrow width`() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent {
            KinetixTheme {
                sidePanel(
                    holder = holder,
                    modifier = Modifier.width(240.dp).fillMaxHeight(),
                    layoutMode = StudioLayoutMode.MEDIUM_FOLDABLE,
                )
            }
        }
        listOf("FX", "Media", "Export", "Device", "Audio").forEach { label ->
            composeRule.onAllNodesWithText(label)[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `expanded desktop side panel export leaf and color look meet 48dp`() {
        val holder = StudioStateHolder(demoProjectState())
        val exportFlow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        var showPanel by mutableStateOf(true)
        composeRule.setContent {
            KinetixTheme {
                if (showPanel) {
                    sidePanel(
                        holder = holder,
                        modifier = Modifier.fillMaxSize(),
                        layoutMode = StudioLayoutMode.EXPANDED_DESKTOP,
                        exportStateFlow = exportFlow,
                    )
                } else {
                    Column(Modifier.fillMaxSize()) {
                        ExportActionLeaf(
                            exportStateFlow = exportFlow,
                            minTouchTarget = 48.dp,
                            exportLabel = "Export",
                            onExport = {},
                            onImport = {},
                            onCancelExport = {},
                            onOpenExport = {},
                        )
                        ColorLookRow(activeLook = null, onSelect = {}, onUndo = {}, minTouchTarget = 48.dp)
                    }
                }
            }
        }
        listOf("FX", "Media", "Export", "Device", "Audio").forEach { label ->
            composeRule.onAllNodesWithText(label)[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        composeRule.runOnIdle { showPanel = false }
        composeRule.onNodeWithText("Cancel").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { exportFlow.value = ExportState.Success("content://task032", 12) }
        composeRule.onNodeWithText("Open").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        listOf("Cine Dusk", "Halation", "Arctic", "Noir 35", "Undo").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `render view construction with fixture autoload is disk-read free`() {
        val builder = ThreadPolicy.Builder().detectDiskReads()
        try {
            KinetixRenderView.allowTestFixtureAutoload = true
            StrictMode.setThreadPolicy(builder.penaltyDeath().build())
            KinetixRenderView(org.robolectric.RuntimeEnvironment.getApplication()).release()
        } finally {
            StrictMode.setThreadPolicy(ThreadPolicy.LAX)
            KinetixRenderView.allowTestFixtureAutoload = false
        }
    }

    @Test
    fun `render view release cancels the pending background fixture lookup`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val fixture = java.io.File(context.getExternalFilesDir(null), "kinetix-test.png")
        fixture.parentFile?.mkdirs()
        fixture.createNewFile()
        val blocking = BlockingDispatcher()
        try {
            KinetixRenderView.autoloadDispatcher = blocking
            KinetixRenderView.allowTestFixtureAutoload = true
            val view = KinetixRenderView(context)
            val controller = Robolectric.buildActivity(Activity::class.java)
            controller.create().get().setContentView(view)
            view.release()
            blocking.pending.forEach { it.run() }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val field = KinetixRenderView::class.java.getDeclaredField("currentSourcePath")
            field.isAccessible = true
            kotlin.test.assertNull(field.get(view), "cancelled lookup must not apply a source path")
        } finally {
            KinetixRenderView.autoloadDispatcher = Dispatchers.IO
            KinetixRenderView.allowTestFixtureAutoload = false
        }
    }

    private class BlockingDispatcher : CoroutineDispatcher() {
        val pending = mutableListOf<Runnable>()

        override fun dispatch(
            c: CoroutineContext,
            b: Runnable,
        ) = run { pending += b }
    }
}
