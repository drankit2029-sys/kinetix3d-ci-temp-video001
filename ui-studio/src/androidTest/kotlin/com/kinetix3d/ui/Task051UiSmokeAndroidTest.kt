package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.QrMatrix
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-051 WS-2: dedicated Wave-051 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies the preset share card copy/QR affordances, the mask inspector flow and lock
 * guard, and the particles physics caps with the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task051UiSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_051_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clickableWithText(label: String) = rule.onNode(hasText(label) and hasClickAction())

    @Test
    fun preset_share_card_copy_and_qr_a11y() {
        rule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { QrMatrix(version = 1, size = 21, modules = BooleanArray(441) { it % 3 == 0 }) },
                    pngRenderer = { _, _, _, _, _ -> java.io.File("/tmp/none.png") },
                )
            }
        }
        rule.onNodeWithContentDescription("Preset share QR code").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Copy Link").performScrollTo().performClick()
        rule.onNodeWithText("Copied share link").performScrollTo().assertExists()
        rule.onNodeWithText("Import Link").performScrollTo().performClick()
        rule.onNodeWithText("Paste").assertExists()
        verifiedChecks += "preset_share_card_copy_and_qr_a11y"
    }

    @Test
    fun mask_inspector_deck_flow_and_toggles() {
        rule.setContent {
            KinetixTheme {
                MaskInspectorDeck(onClearMask = {}, enableScroll = true)
            }
        }
        rule.onNode(hasText("Mask") and isHeading()).assertExists()
        rule.onNodeWithContentDescription("Invert mask").performScrollTo().performClick()
        clickableWithText("Fill").performScrollTo().performClick()
        rule.onNodeWithText("Clear Mask").performScrollTo().performClick()
        verifiedChecks += "mask_inspector_deck_flow_and_toggles"
    }

    @Test
    fun particles_3d_physics_panel_toggles_and_caps() {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(isTier3 = true)
                }
            }
        }
        rule.onNode(hasText("PARTICLES 3D") and isHeading()).assertExists()
        rule.onNodeWithText("≤ 2k prev · ≤ 8k exp").assertExists()
        rule.onNodeWithText("Ground plane").performScrollTo().performClick()
        rule.onNodeWithText("Sphere collider").performScrollTo().performClick()
        verifiedChecks += "particles_3d_physics_panel_toggles_and_caps"
    }

    @Test
    fun mask_inspector_locked_guard() {
        var lockedAttempts = 0
        var presets = 0
        rule.setContent {
            KinetixTheme {
                MaskInspectorDeck(
                    isLocked = true,
                    onLockedAttempt = { lockedAttempts++ },
                    onPreset = { _, _, _, _ -> presets++ },
                    enableScroll = true,
                )
            }
        }
        rule.onNodeWithText("Rect").performScrollTo().performClick()
        assertTrue("locked attempt not routed", lockedAttempts == 1)
        assertTrue("locked preset mutated state", presets == 0)
        verifiedChecks += "mask_inspector_locked_guard"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
