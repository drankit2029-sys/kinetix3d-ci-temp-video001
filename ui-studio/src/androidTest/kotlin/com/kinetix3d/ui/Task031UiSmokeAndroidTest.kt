package com.kinetix3d.ui

import android.content.res.Configuration
import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-031 AVD UI smoke (API <= 36 only): PresetManagerOverlayHost outer controls
 * ("Share / Import Card", "Close presets", "Close") and StarterTemplateGallerySheet
 * ("Starter Templates", 48.dp "Use Template") across compact portrait/landscape and
 * MEDIUM_FOLDABLE. Uses Compose test rules only; the failure-aware TestWatcher writes
 * files/task031_out/task031_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task031UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
                val outDir = File(context.filesDir, "task031_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task031_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Composable
    private fun Screen(
        widthDp: Int,
        heightDp: Int,
        content: @Composable () -> Unit,
    ) {
        KinetixTheme {
            CompositionLocalProvider(
                LocalConfiguration provides
                    Configuration(LocalConfiguration.current).apply {
                        screenWidthDp = widthDp
                        screenHeightDp = heightDp
                    },
            ) { content() }
        }
    }

    private fun backDismiss() {
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun presetManagerOuterControlsAcrossFormFactors() {
        val show = mutableStateOf(true)
        val layout = mutableStateOf(StudioLayoutMode.COMPACT_PORTRAIT)
        val screen = mutableStateOf(411 to 915)
        composeRule.setContent {
            val (widthDp, heightDp) = screen.value
            Screen(widthDp, heightDp) {
                val holder = remember { StudioStateHolder(demoProjectState()) }
                PresetManagerOverlayHost(
                    layoutMode = layout.value,
                    show = show.value,
                    onDismiss = { show.value = false },
                    holder = holder,
                    nodeGraph = holder.nodeGraph,
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.onNodeWithText("Share / Import Card").assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithContentDescription("Close presets").assertIsDisplayed().assertHasClickAction()
        verifiedChecks += "preset_compact_portrait_outer_controls"
        screen.value = 640 to 320
        layout.value = StudioLayoutMode.COMPACT_LANDSCAPE
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Share / Import Card").assertIsDisplayed().assertHasClickAction()
        composeRule
            .onNodeWithContentDescription("Close presets")
            .assertIsDisplayed()
            .assertHasClickAction()
            .performClick()
        composeRule.waitForIdle()
        assertFalse(show.value)
        composeRule.onNodeWithTag("sheet_preset_manager").assertDoesNotExist()
        verifiedChecks += "preset_compact_landscape_outer_controls"
        show.value = true
        screen.value = 674 to 841
        layout.value = StudioLayoutMode.MEDIUM_FOLDABLE
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_preset_manager").assertExists()
        composeRule.onNodeWithText("Close").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithText("Close").performClick()
        composeRule.waitForIdle()
        assertFalse(show.value)
        composeRule.onNodeWithTag("sheet_preset_manager").assertDoesNotExist()
        verifiedChecks += "preset_medium_foldable_dialog_close_48dp"
    }

    @Test
    fun starterTemplatesVisibleAndDismissibleAcrossFormFactors() {
        val visible = mutableStateOf(true)
        val screen = mutableStateOf(411 to 915)
        composeRule.setContent {
            val (widthDp, heightDp) = screen.value
            Screen(widthDp, heightDp) {
                StarterTemplateGallerySheet(
                    visibleState = visible,
                    onSelectTemplate = {},
                    onDismiss = { visible.value = false },
                )
            }
        }
        val configs =
            listOf(
                Triple(411, 915, "portrait"),
                Triple(640, 320, "compact_landscape"),
                Triple(674, 841, "medium_foldable"),
            )
        for ((widthDp, heightDp, label) in configs) {
            visible.value = true
            screen.value = widthDp to heightDp
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Starter Templates").assertIsDisplayed()
            composeRule.onAllNodesWithText("Use Template")[0].performScrollTo().assertHeightIsAtLeast(48.dp)
            backDismiss()
            assertFalse(visible.value)
            verifiedChecks += "starter_templates_${label}_visible_dismissible"
        }
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 6
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
