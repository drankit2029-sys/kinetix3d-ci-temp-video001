package com.kinetix3d.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.InMemoryWalJournal
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.ui.state.ExportCoordinator
import com.kinetix3d.ui.state.ExportRestorePolicy
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-045 WS-2: cancellation-safe restore, NaN-safe color picker, mixer toggle a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task045ExportRestoreColorAndMixerA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun hasOnClickLabel(label: String): SemanticsMatcher =
        SemanticsMatcher("OnClick label == $label") { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config[SemanticsActions.OnClick].label == label
        }

    private fun newStore(dir: File): ProjectStore = ProjectStore(dir, InMemoryWalJournal(), "task045-project")

    @Test
    fun `restore policy rethrows cancellation`() {
        assertFailsWith<CancellationException> {
            ExportRestorePolicy.recover<Unit>({ throw CancellationException("cancelled") }) { }
        }
    }

    @Test
    fun `restore policy rethrows errors`() {
        assertFailsWith<OutOfMemoryError> {
            ExportRestorePolicy.recover<Unit>({ throw OutOfMemoryError("oom") }) { }
        }
    }

    @Test
    fun `restore policy maps recoverable exceptions to a failure message`() {
        val message =
            ExportRestorePolicy.recover({ throw IOException("disk gone") }) { e ->
                ExportRestorePolicy.failureMessage(e)
            }
        assertEquals("restore failed: disk gone", message)
    }

    @Test
    fun `restoreProject saves a fresh project when no snapshot exists`() {
        val dir = tempFolder.newFolder("restore-not-found")
        val holder = StudioStateHolder(demoProjectState())
        val message =
            runBlocking {
                ExportCoordinator().restoreProject(newStore(dir), holder.timeline, holder.mediaImport)
            }
        assertEquals("new project saved", message)
        assertTrue(File(dir, "task045-project.kproj").isFile)
    }

    @Test
    fun `restoreProject loads a valid snapshot`() {
        val dir = tempFolder.newFolder("restore-valid")
        val store = newStore(dir)
        val holder = StudioStateHolder(demoProjectState())
        val message =
            runBlocking {
                store.save(demoProjectState())
                ExportCoordinator().restoreProject(store, holder.timeline, holder.mediaImport)
            }
        assertEquals("restored demo", message)
    }

    @Test
    fun `restoreProject reports corrupt snapshots instead of not-found`() {
        val dir = tempFolder.newFolder("restore-corrupt")
        File(dir, "task045-project.kproj").writeText("not a project snapshot")
        val holder = StudioStateHolder(demoProjectState())
        val coordinator = ExportCoordinator()
        val message =
            runBlocking {
                coordinator.restoreProject(newStore(dir), holder.timeline, holder.mediaImport)
            }
        assertEquals("corrupt project recovered", message)
        assertTrue(coordinator.corruptProjectNoticeState.value?.contains("corrupt") == true)
    }

    @Test
    fun `restoreProject rethrows cancellation instead of resetting the project`() {
        val dir = tempFolder.newFolder("restore-cancel")
        val holder = StudioStateHolder(demoProjectState())
        val coordinator = ExportCoordinator()
        runBlocking {
            var outcome: Result<String>? = null
            val job = Job()
            val scope = CoroutineScope(coroutineContext + job)
            val deferred =
                scope.async(start = CoroutineStart.UNDISPATCHED) {
                    val restored =
                        try {
                            Result.success(
                                coordinator.restoreProject(newStore(dir), holder.timeline, holder.mediaImport),
                            )
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                    outcome = restored
                }
            job.cancel()
            deferred.join()
            assertTrue(outcome?.exceptionOrNull() is CancellationException, "outcome=$outcome")
            assertFalse(File(dir, "task045-project.kproj").exists())
        }
    }

    @Test
    fun `color picker renders NaN and infinite channels as a finite hex`() {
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
    }

    @Test
    fun `color helpers stay finite for non-finite input`() {
        val bad = Color4f(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)
        val hsv = hsvFromColor4f(bad)
        assertTrue(hsv.h.isFinite() && hsv.s.isFinite() && hsv.v.isFinite() && hsv.a.isFinite())
        val round = color4fFromHsv(HsvColor(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN))
        assertTrue(listOf(round.r, round.g, round.b, round.a).all { it.isFinite() })
        val compose = composeColorToCompose(bad)
        assertTrue(
            compose.red.isFinite() && compose.green.isFinite() && compose.blue.isFinite() && compose.alpha.isFinite(),
        )
        assertEquals("#00000000", color4fToHex(bad))
    }

    @Test
    fun `mixer toggle exposes button semantics and preserves inner text`() {
        var tracks by mutableStateOf(listOf(TrackNode(trackId = "A1", type = TrackType.AUDIO, name = "Audio 1")))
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
        composeRule.runOnIdle {
            tracks = listOf(TrackNode(trackId = "A1", type = TrackType.AUDIO, name = "Audio 1", isMuted = true))
        }
        composeRule.onNodeWithText("M").assertIsSelected()
    }
}
