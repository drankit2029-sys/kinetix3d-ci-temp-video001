package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.ui.state.StudioPreferencesStore
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.workspace.BspSplitAxis
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspacePaneType
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task045UiSmokeAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_045_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val lg = mutableStateOf(false)
    private var backCount = 0

    private fun pressBack() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

    private fun StudioStateHolder.setRoots(second: WorkspacePaneType) {
        val first = WorkspaceBspNode.Leaf("pane-first", WorkspacePaneType.VIEWPORT)
        val lower = WorkspaceBspNode.Leaf("pane-second", second)
        bspController.rootState.value = WorkspaceBspNode.Split("s", BspSplitAxis.VERTICAL, 0.5f, first, lower)
        rule.waitForIdle()
    }

    @Test
    fun bspBackPropagationVsVerticalLeafInterception() {
        val h = StudioStateHolder(demoProjectState())
        val callback =
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    backCount += 1
                }
            }
        rule.activity.onBackPressedDispatcher.addCallback(callback)
        rule.setContent {
            KinetixTheme { BspBackHandlerLeaf(h) }
            KinetixTheme(largeTouchTargets = lg.value) {
                PhoneLandscapeSplitLayout(
                    remember { mutableFloatStateOf(0.6f) },
                    {},
                    {},
                    LandscapeRightSegment.FX_COLOR,
                    {},
                    { _ -> },
                    { _ -> },
                    { _ -> },
                    { _ -> },
                    { _ -> },
                )
            }
        }
        pressBack()
        h.setRoots(WorkspacePaneType.MEDIA_POOL)
        pressBack()
        assertTrue(backCount == 1)
        val menu = rule.onNodeWithContentDescription("Pane menu")
        menu.assertHeightIsAtLeast(32.dp)
        assertTrue(runCatching { menu.assertHeightIsAtLeast(48.dp) }.isFailure)
        rule.runOnIdle { lg.value = true }
        menu.assertHeightIsAtLeast(48.dp)
        verifiedChecks += listOf("bsp_back_vs_vertical_leaf", "compact_controls_default_vs_large_touch_targets")
    }

    @Test
    fun appearanceLargeTouchTargetsTogglePersists() {
        rule.setContent {
            KinetixTheme {
                AppearanceSettingsCard(StudioThemeId.OBSIDIAN_PRO, {}, null, {}, Modifier, lg.value) { lg.value = it }
            }
        }
        rule.onNodeWithText("Compact studio controls (Default)").assertExists()
        rule.onAllNodes(isToggleable())[1].performClick()
        rule.onNodeWithText("48dp minimum targets (Accessibility)").assertExists()
        val store = StudioPreferencesStore.create(context.getSharedPreferences("wave045_ui_prefs", 0))
        runBlocking { store.setLargeTouchTargets(true) }
        assertTrue(runBlocking { store.loadLargeTouchTargets() }).also { verifiedChecks += "appearance_toggle" }
    }

    @Test
    fun textInspectorFontSizePreviewAndCommitClear() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val h = StudioStateHolder(initialProject = project)
        val c = project.activeComposition().clips.getValue(clipId)
        val nodes = c.nodeGraph.nodes
        val nodeId = nodes.values.first { it.schemaId == TextClipHelper.TEXT2D_SCHEMA_ID }.nodeId
        rule.setContent { KinetixTheme { TextInspectorPanel(h, clipId, (c.payload as TextClipPayload).textSource) } }
        val slider = rule.onNodeWithTag("inspector_slider_text_font_size")
        slider.performTouchInput { down(center) }
        slider.performTouchInput { moveBy(Offset(width * 0.25f, 0f)) }
        assertTrue(h.nodeGraph.transientMutationManager.valueOf(OverrideKey(nodeId, "fontSizeSp")) != null)
        slider.performTouchInput { up() }
        val snapshot = h.nodeGraph.transientMutationManager.snapshot()
        assertTrue(snapshot.isEmpty)
        verifiedChecks += "text_inspector_font_size_preview_and_commit_clear"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
