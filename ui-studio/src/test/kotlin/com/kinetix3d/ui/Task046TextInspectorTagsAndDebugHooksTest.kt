package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextClipPayload
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.workspace.WorkspacePaneType
import com.kinetix3d.ui.workspace.allLeaves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task046TextInspectorTagsAndDebugHooksTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun debugAutomationConfigNewFieldDefaultsAreSafe() {
        val cfg = DebugAutomationConfig()
        assertNull(cfg.addText2d)
        assertFalse(cfg.splitAtPlayhead)
        assertNull(cfg.trimEndUs)
        assertNull(cfg.importArchivePath)
    }

    @Test
    fun debugAutomationConfigNewFieldRoundTrip() {
        val cfg =
            DebugAutomationConfig(
                addText2d = "Title",
                splitAtPlayhead = true,
                trimEndUs = 3_000_000L,
                importArchivePath = "/tmp/x.kproj.zip",
            )
        assertEquals("Title", cfg.addText2d)
        assertTrue(cfg.splitAtPlayhead)
        assertEquals(3_000_000L, cfg.trimEndUs)
        assertEquals("/tmp/x.kproj.zip", cfg.importArchivePath)
    }

    @Test
    fun openGraphEditorAndNodeStudioSwapBspPanes() {
        val holder = StudioStateHolder(demoProjectState())
        val graph =
            demoProjectState()
                .activeComposition()
                .clips.values
                .first()
                .nodeGraph
        val cfg = mutableStateOf<DebugAutomationConfig?>(null)
        composeRule.setContent {
            KinetixTheme {
                StudioDebugAutomationEffect(
                    holder = holder,
                    debugAutomation = cfg.value,
                    effectiveNodeGraph = graph,
                    overlayClipProvider = { null },
                    overlaySourcePathProvider = { null },
                )
            }
        }
        composeRule.runOnIdle {
            holder.showPortraitSheetState.value = true
            holder.showLandscapeFxDrawerState.value = true
            cfg.value = DebugAutomationConfig(openGraphEditor = true)
        }
        composeRule.waitForIdle()
        assertTrue(
            holder.bspController.rootState.value
                .allLeaves()
                .any { it.type == WorkspacePaneType.CURVE_EDITOR },
        )
        assertFalse(holder.showPortraitSheetState.value)
        assertFalse(holder.showLandscapeFxDrawerState.value)
        composeRule.runOnIdle { cfg.value = DebugAutomationConfig(openNodeStudio = true) }
        composeRule.waitForIdle()
        assertEquals(StudioWorkspaceMode.NODE_STUDIO, holder.workspaceModeState.value)
        assertTrue(
            holder.bspController.rootState.value
                .allLeaves()
                .any { it.type == WorkspacePaneType.NODE_STUDIO },
        )
        assertFalse(holder.showPortraitSheetState.value)
        assertFalse(holder.showLandscapeFxDrawerState.value)
    }

    @Test
    fun splitAndTrimHooksMutateTimelineDeterministically() {
        val holder = StudioStateHolder(demoProjectState())
        val graph =
            demoProjectState()
                .activeComposition()
                .clips.values
                .first()
                .nodeGraph
        val beforeCount =
            holder.timeline.demoState
                .activeComposition()
                .clips.size
        val cfg = mutableStateOf<DebugAutomationConfig?>(null)
        composeRule.setContent {
            KinetixTheme {
                StudioDebugAutomationEffect(
                    holder = holder,
                    debugAutomation = cfg.value,
                    effectiveNodeGraph = graph,
                    overlayClipProvider = { null },
                    overlaySourcePathProvider = { null },
                )
            }
        }
        composeRule.runOnIdle {
            holder.selectedClipIdState.value = "Winter Olympics"
            holder.playheadUsState.longValue = 4_000_000L
            cfg.value = DebugAutomationConfig(splitAtPlayhead = true, trimEndUs = 5_000_000L)
        }
        composeRule.waitForIdle()
        val comp = holder.timeline.demoState.activeComposition()
        assertEquals(beforeCount + 1, comp.clips.size)
        val selected = holder.selectedClipIdState.value
        assertNotNull(selected)
        assertEquals(5_000_000L, comp.clips.getValue(selected!!).timelineOutUs)
    }

    @Test
    fun textInspectorPanelExposesDeterministicTags() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        composeRule.setContent {
            KinetixTheme {
                val clip =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .getValue(clipId)
                TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
            }
        }
        listOf(
            "text_inspector_panel",
            "text_inspector_title_input",
            "text_font_chip_sans",
            "text_chip_bold",
            "text_chip_italic",
            "text_alignment_bar",
            "text_color_row_fill",
            "text_chip_background",
        ).forEach { tag -> composeRule.onNodeWithTag(tag).assertExists() }
    }

    @Test
    fun textInspectorBoldItalicToggleUpdatesTextSource() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        composeRule.setContent {
            KinetixTheme {
                val clip =
                    holder.timeline.demoState
                        .activeComposition()
                        .clips
                        .getValue(clipId)
                TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
            }
        }
        composeRule.onNodeWithTag("text_chip_bold").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(textSourceOf(holder, clipId).bold)
        composeRule.onNodeWithTag("text_chip_italic").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(textSourceOf(holder, clipId).italic)
    }

    @Test
    fun textInspectorBackgroundToggleRevealsColorRow() {
        val (project, clipId) = TextClipHelper.createTextClip(demoProjectState(), 0L, "Title")
        val holder = StudioStateHolder(initialProject = project)
        composeRule.setContent {
            KinetixTheme {
                // Vertical scroll harness so the off-screen background card is reachable.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val clip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips
                            .getValue(clipId)
                    TextInspectorPanel(holder, clipId, (clip.payload as TextClipPayload).textSource)
                }
            }
        }
        assertNull(textSourceOf(holder, clipId).backgroundColor)
        composeRule.onNodeWithTag("text_chip_background").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNotNull(textSourceOf(holder, clipId).backgroundColor)
        composeRule.onNodeWithTag("text_color_row_background").assertExists()
    }

    @Test
    fun ktlintPassesOnTask046KotlinFiles() {
        val root =
            generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").isFile }
        Assume.assumeTrue("repo root not found", root != null)
        val home = System.getProperty("user.home")
        val candidates =
            listOf(
                File(home, ".cache/check-on-phone/ktlint-1.8.0"),
                File("/usr/local/bin/ktlint"),
            )
        val ktlint = candidates.firstOrNull { it.canExecute() }
        Assume.assumeTrue("ktlint-1.8.0 not available on this host", ktlint != null)
        val files =
            listOf(
                "app/src/main/java/com/kinetix3d/studio/MainActivity.kt",
                "app/src/main/java/com/kinetix3d/studio/KinetixApplication.kt",
                "app/src/test/java/com/kinetix3d/studio/Task046DebugAutomationParserTest.kt",
                "ui-studio/src/main/kotlin/com/kinetix3d/ui/KinetixStudioApp.kt",
                "ui-studio/src/main/kotlin/com/kinetix3d/ui/StudioDebugAndShortcuts.kt",
                "ui-studio/src/main/kotlin/com/kinetix3d/ui/TextInspectorPanel.kt",
                "ui-studio/src/test/kotlin/com/kinetix3d/ui/Task046TextInspectorTagsAndDebugHooksTest.kt",
            ).filter { File(root!!, it).isFile }
        val process =
            ProcessBuilder(
                listOf(ktlint!!.absolutePath) + files,
            ).directory(root).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals("ktlint violations:\n$output", 0, process.waitFor())
    }

    private fun textSourceOf(
        holder: StudioStateHolder,
        clipId: String,
    ) = (
        holder.timeline.demoState
            .activeComposition()
            .clips
            .getValue(clipId)
            .payload as TextClipPayload
    ).textSource
}
