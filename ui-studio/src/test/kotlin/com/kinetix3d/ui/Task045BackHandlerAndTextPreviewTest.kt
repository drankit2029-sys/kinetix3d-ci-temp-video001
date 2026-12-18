package com.kinetix3d.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.KinetixRenderView
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.workspace.BspSplitAxis
import com.kinetix3d.ui.workspace.WorkspaceBspNode
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import com.kinetix3d.ui.workspace.defaultWorkspaceBspTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task045BackHandlerAndTextPreviewTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var hostActivity: ComponentActivity? = null
    private var backPropagated = false

    private fun Context.unwrapActivity(): ComponentActivity? =
        when (this) {
            is ComponentActivity -> this
            is ContextWrapper -> baseContext.unwrapActivity()
            else -> null
        }

    @Composable
    private fun BackProbe(holder: StudioStateHolder) {
        KinetixTheme {
            val activity = LocalContext.current.unwrapActivity()
            hostActivity = activity
            // Registered before BspBackHandlerLeaf so any enabled BackHandler wins LIFO.
            DisposableEffect(activity) {
                val callback =
                    object : OnBackPressedCallback(true) {
                        override fun handleOnBackPressed() {
                            backPropagated = true
                        }
                    }
                activity?.onBackPressedDispatcher?.addCallback(callback)
                onDispose { callback.remove() }
            }
            BspBackHandlerLeaf(holder)
        }
    }

    private fun pressBack() {
        composeRule.waitForIdle()
        composeRule.runOnUiThread { hostActivity!!.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun holderWithTextClip(text: String = "Title"): Triple<StudioStateHolder, String, String> {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), playheadUs = 0L, text = text)
        val holder = StudioStateHolder(initialProject = project)
        val clip = project.activeComposition().clips.getValue(clipId)
        val nodeId =
            clip.nodeGraph.nodes.values
                .first { it.schemaId == TextClipHelper.TEXT2D_SCHEMA_ID }
                .nodeId
        return Triple(holder, clipId, nodeId)
    }

    private fun textSource(
        holder: StudioStateHolder,
        clipId: String,
    ): com.kinetix3d.model.TextSource {
        val clip =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
        return (clip.payload as TextClipPayload).textSource
    }

    @Test
    fun defaultVerticalViewportTimelineDoesNotTrapBack() {
        val holder = StudioStateHolder(demoProjectState())
        composeRule.setContent { BackProbe(holder) }
        pressBack()
        assertTrue(backPropagated)
        assertEquals(
            WorkspacePaneType.TIMELINE,
            holder.bspController.rootState.value
                .allLeaves()
                .last()
                .type,
        )
    }

    @Test
    fun verticalMediaPoolLowerLeafInterceptsBackAndRestoresTimeline() {
        val holder = StudioStateHolder(demoProjectState())
        holder.bspController.rootState.value =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.VERTICAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                second = WorkspaceBspNode.Leaf("pane-media", WorkspacePaneType.MEDIA_POOL),
            )
        composeRule.setContent { BackProbe(holder) }
        pressBack()
        assertFalse(backPropagated)
        val types =
            holder.bspController.rootState.value
                .allLeaves()
                .map { it.type }
        assertTrue(WorkspacePaneType.TIMELINE in types && WorkspacePaneType.MEDIA_POOL !in types)
    }

    @Test
    fun horizontalRootAndNestedTabletPortraitDoNotTrapBack() {
        val holder = StudioStateHolder(demoProjectState())
        holder.bspController.rootState.value =
            WorkspaceBspNode.Split(
                splitId = "split-root",
                axis = BspSplitAxis.HORIZONTAL,
                ratio = 0.5f,
                first = WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT),
                second = WorkspaceBspNode.Leaf("pane-inspector", WorkspacePaneType.INSPECTOR_FX),
            )
        composeRule.setContent { BackProbe(holder) }
        pressBack()
        assertTrue(backPropagated)
        backPropagated = false
        holder.bspController.rootState.value = defaultWorkspaceBspTree(WorkspaceFormFactor.TABLET_PORTRAIT)
        pressBack()
        assertTrue(backPropagated)
    }

    @Test
    fun singlePaneRootDoesNotTrapBack() {
        val holder = StudioStateHolder(demoProjectState())
        holder.bspController.rootState.value =
            WorkspaceBspNode.Leaf("pane-viewport", WorkspacePaneType.VIEWPORT)
        composeRule.setContent { BackProbe(holder) }
        pressBack()
        assertTrue(backPropagated)
    }

    @Test
    fun lifoPrecedenceSplitModeThenMaximizeThenSelectedClipThenPropagate() {
        val holder = StudioStateHolder(demoProjectState())
        val controller = holder.bspController
        holder.selectedClipIdState.value = "Title"
        controller.maximizedPaneIdState.value = "pane-timeline"
        controller.splitModeActiveState.value = true
        composeRule.setContent { BackProbe(holder) }

        pressBack()
        assertFalse(controller.splitModeActiveState.value)
        assertEquals("pane-timeline", controller.maximizedPaneIdState.value)

        pressBack()
        assertNull(controller.maximizedPaneIdState.value)

        pressBack()
        assertNull(holder.selectedClipIdState.value)
        assertFalse(backPropagated)

        pressBack()
        assertTrue(backPropagated)
    }

    @Test
    fun textInspectorFontSizeSliderPreviewWritesFontSizeSp() {
        val (holder, clipId, nodeId) = holderWithTextClip()
        val source = textSource(holder, clipId)
        composeRule.setContent { KinetixTheme { TextInspectorPanel(holder, clipId, source) } }
        composeRule.onNodeWithTag("inspector_slider_text_font_size").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.25f, 0f))
        }
        composeRule.waitForIdle()
        val manager = holder.nodeGraph.transientMutationManager
        assertNotNull(manager.valueOf(OverrideKey(nodeId, "fontSizeSp")))
        assertNull(manager.valueOf(OverrideKey(nodeId, "fontSize")))
    }

    @Test
    fun commitTextSourceClearsTransientOverridesAndPushesEmptySnapshot() {
        val (holder, clipId, nodeId) = holderWithTextClip()
        val view = KinetixRenderView(RuntimeEnvironment.getApplication())
        try {
            holder.renderViewState.value = view
            holder.nodeGraph.transientMutationManager.set(OverrideKey(nodeId, "fontSizeSp"), 64f)
            view.setTransientOverrides(holder.nodeGraph.transientMutationManager.snapshot())
            commitTextSource(holder, clipId, { it.copy(fontSizeSp = 60f) })
            assertTrue(
                holder.nodeGraph.transientMutationManager
                    .snapshot()
                    .isEmpty,
            )
            val field = KinetixRenderView::class.java.getDeclaredField("transientOverrides")
            field.isAccessible = true
            assertTrue((field.get(view) as TransientOverrideMap).isEmpty)
        } finally {
            holder.renderViewState.value = null
            view.release()
        }
    }

    @Test
    fun commitTextSourceOnLockedTrackBannersAndLeavesClipUnchanged() {
        val (holder, clipId, _) = holderWithTextClip(text = "Locked source")
        val trackId =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
                .trackId
        assertTrue(holder.timeline.toggleTrackLock(trackId))
        val before =
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId)
        commitTextSource(holder, clipId, { it.copy(text = "Locked edit") })
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        assertEquals(
            before,
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue(clipId),
        )
        assertEquals("Locked source", textSource(holder, clipId).text)
    }
}
