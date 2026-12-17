package com.kinetix3d.ui

import android.content.res.Configuration
import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.workspace.BspSizeDp
import com.kinetix3d.ui.workspace.BspSplitModeOverlay
import com.kinetix3d.ui.workspace.WorkspaceBspController
import com.kinetix3d.ui.workspace.WorkspaceFormFactor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.round

/**
 * TASK-035 AVD UI smoke (API <= 36 only): the 360.dp PrecisionValuePill StudioDialog (IME-closed
 * body scroll reachability, unconditional BasicTextField focus + Done, conditional outer-scroll
 * check), opt-in 48.dp inspector targets and BSP split-mode cancel targets.
 */
@RunWith(AndroidJUnit4::class)
class Task035UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task035_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task035_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun precisionPillDialogAt360DpKeepsKeypadAndActionsReachable() {
        val imeBottomPx = AtomicInteger(0)
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalConfiguration provides
                        Configuration(LocalConfiguration.current).apply { screenHeightDp = 360 },
                ) {
                    val density = LocalDensity.current
                    imeBottomPx.set(WindowInsets.ime.getBottom(density))
                    Column {
                        PrecisionValuePill(label = "Opacity", valueText = "0.500")
                        PrecisionValuePill(label = "Gain", valueText = "1.250", showLabel = false)
                    }
                }
            }
        }
        composeRule.onNodeWithText("0.500").performClick()
        // IME closed: the 122.4.dp body scroll container keeps keypad keys and OK/Cancel reachable.
        listOf("7", "0", ".", "-", "CLR").forEach { key ->
            composeRule.onNodeWithText(key).performScrollTo().assertIsDisplayed()
        }
        listOf("OK", "Cancel").forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }
        // VALUE_ONLY pill exposes the merged "$label: $valueText" semantics.
        composeRule.onNodeWithContentDescription("Gain: 1.250").assertExists()
        verifiedChecks += "dialog_360_ime_closed_reachable"
        // Focus + IME Done are exercised unconditionally.
        composeRule.onNodeWithContentDescription("Opacity value").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Opacity value").assertIsFocused()
        // Outer dialogScrollModifier reachability only when the AVD actually shows the IME.
        if (runCatching { composeRule.waitUntil(5_000) { imeBottomPx.get() > 0 } }.isSuccess) {
            composeRule.onNodeWithText("CLR").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("OK").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed()
            verifiedChecks += "dialog_ime_outer_scroll_reachable"
        }
        composeRule.onNodeWithContentDescription("Opacity value").performImeAction()
        composeRule.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test
    fun optInInspectorTargetsMeet48Dp() {
        composeRule.setContent {
            KinetixTheme {
                Column {
                    ColorWheelsSection(
                        nodeId = "node-1",
                        wheels = listOf(ColorWheelDefaults.lift, ColorWheelDefaults.gamma, ColorWheelDefaults.gain),
                        minTouchTarget = 48.dp,
                    )
                    InspectorParamSlider(
                        pointerKey = "exposure",
                        tagKey = "exposure",
                        label = "Exposure",
                        valueText = "0.50",
                        min = 0f,
                        max = 1f,
                        currentValue = 0.5f,
                        isInt = false,
                        defaultValue = 0.5f,
                        showReset = true,
                        showPrecisionInput = true,
                        showKeyframe = true,
                        onCommit = {},
                        onReset = {},
                        onToggleKeyframe = {},
                        minTouchTarget = 48.dp,
                    )
                }
            }
        }
        listOf("Lift", "Gamma", "Gain").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        val pill = composeRule.onNode(hasContentDescription("Exposure: 0.50") and hasClickAction())
        pill.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        listOf("Reset Exposure", "Toggle keyframe for Exposure").forEach { desc ->
            composeRule.onNodeWithContentDescription(desc).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "inspector_opt_in_48dp"
    }

    @Test
    fun bspSplitModeCancelMeets48DpAcrossFormFactors() {
        val controller = WorkspaceBspController(WorkspaceFormFactor.PHONE_LANDSCAPE)
        composeRule.setContent {
            KinetixTheme {
                BspSplitModeOverlay(
                    root = controller.rootState.value,
                    controller = controller,
                    containerSizeDp = BspSizeDp(widthDp = 915f, heightDp = 412f),
                    minTouchTarget = 48.dp,
                )
            }
        }
        val cancel = composeRule.onNodeWithContentDescription("Cancel split mode")
        cancel.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.runOnIdle { controller.formFactorState.value = WorkspaceFormFactor.COMPACT_PORTRAIT }
        cancel.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        verifiedChecks += "bsp_cancel_48dp_both_form_factors"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
