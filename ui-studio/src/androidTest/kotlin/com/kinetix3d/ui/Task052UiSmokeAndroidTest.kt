package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.FxTabExtras
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-052: dedicated Wave-052 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies FX stack copy/paste/blend, color-wheel reset feedback, timing-card actions
 * and the locked-track guards with the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task052UiSmokeAndroidTest {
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
                peakPssKb =
                    maxOf(peakPssKb, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss)
                        .coerceAtLeast(1)
                if (peakPssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val json =
                    JSONObject().put(
                        "status",
                        if (hasFailure ||
                            verifiedChecks.size < EXPECTED_CHECKS
                        ) {
                            "FAIL"
                        } else {
                            "PASS"
                        },
                    )
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_052_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val wheels =
        listOf(
            ColorWheelDefaults.lift,
            ColorWheelDefaults.gamma,
            ColorWheelDefaults.gain,
        )

    private fun holder(): StudioStateHolder = StudioStateHolder(demoProjectState())

    private fun graphOf(holder: StudioStateHolder): NodeGraph =
        holder.timeline.demoState
            .activeComposition()
            .clips
            .getValue("Winter Olympics")
            .nodeGraph

    @Test
    fun clip_fx_stack_toolbar_and_blend_chip() {
        val holder = holder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        holder.timeline.updateClipNodeGraph("Winter Olympics", demoKernelGraph(listOf("glitch")), "fx added")
        val graph = graphOf(holder)
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
                }
            }
        }
        rule.onNode(hasText("FX Stack", substring = true) and isHeading()).assertExists()
        rule.onNodeWithContentDescription("Copy FX").performClick()
        rule.onNodeWithText("Copied", substring = true).assertExists()
        rule.runOnIdle { holder.timeline.updateClipNodeGraph("Winter Olympics", NodeGraph(), "cleared") }
        rule.onNodeWithContentDescription("Paste FX").performClick()
        rule.onNodeWithText("Pasted FX").assertExists()
        rule.onNodeWithText("Blend Mode").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Blend mode: Screen").performScrollTo().performClick()
        rule.onNodeWithText("Blend: Screen").assertExists()
        verifiedChecks += "clip_fx_stack_toolbar_and_blend_chip"
    }

    @Test
    fun color_wheels_heading_and_reset_feedback() {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ColorWheelsSection(nodeId = "smoke-wheel", wheels = wheels)
                }
            }
        }
        rule.onNode(hasContentDescription("Color Wheels") and isHeading()).assertExists()
        rule.onNodeWithText("Lift").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Reset Lift Master").performScrollTo().performClick()
        rule.onNodeWithText("Lift wheel reset").assertExists()
        verifiedChecks += "color_wheels_heading_and_reset_feedback"
    }

    @Test
    fun fx_tab_extras_timing_card_and_reverse() {
        val holder = holder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        val graph = graphOf(holder)
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    FxTabExtras(
                        holder = holder,
                        effectiveNodeGraph = graph,
                        activeClipProvider = { null },
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        rule.onNodeWithContentDescription("Open OmniTrackpad").assertExists()
        rule.onNodeWithContentDescription("Open Presets").assertExists()
        rule
            .onNode(hasContentDescription("Clip timing and transition", substring = true))
            .performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Reverse clip playback").performScrollTo().performClick()
        rule.onNodeWithText("Clip playback toggled").assertExists()
        verifiedChecks += "fx_tab_extras_timing_card_and_reverse"
    }

    @Test
    fun locked_track_guards_on_fx_and_timing() {
        val holder = holder()
        holder.timeline.toggleTrackLock("V1")
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        val graph = graphOf(holder)
        var lockedAttempts = 0
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
                    ColorWheelsSection(
                        nodeId = "smoke-wheel",
                        wheels = wheels,
                        isLocked = true,
                        onLockedAttempt = { lockedAttempts++ },
                    )
                    FxTabExtras(
                        holder = holder,
                        effectiveNodeGraph = graph,
                        activeClipProvider = { null },
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        rule.onAllNodes(hasStateDescription("Locked")).assertCountEquals(4)
        rule.onNodeWithContentDescription("Paste FX").performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithText("Blend Mode").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Blend mode: Screen").performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule
            .onNode(hasContentDescription("Clip timing and transition", substring = true))
            .performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Reverse clip playback").performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.runOnIdle {
            rule
                .onNodeWithTag("color_wheel_gamma")
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
                .first { it.label == "Reset gamma" }
                .action()
        }
        assertEquals(1, lockedAttempts)
        rule.onNodeWithText("Pasted FX").assertDoesNotExist()
        rule.onNodeWithText("Blend: Screen").assertDoesNotExist()
        rule.onNodeWithText("Clip playback toggled").assertDoesNotExist()
        assertTrue(rule.onAllNodes(hasText("wheel reset", substring = true)).fetchSemanticsNodes().isEmpty())
        verifiedChecks += "locked_track_guards_on_fx_and_timing"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
