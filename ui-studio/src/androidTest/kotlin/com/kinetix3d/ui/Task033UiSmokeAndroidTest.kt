package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.TimelineContextualBar
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-033 AVD UI smoke (API <= 36 only): viewport recovery/empty 48.dp targets and the timeline
 * contextual bar 48.dp chips/dismiss. Uses Compose test rules only; the failure-aware
 * TestWatcher writes files/task033_out/task033_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task033UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task033_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task033_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun previewReadyHolder(): StudioStateHolder =
        StudioStateHolder(demoProjectState()).also { holder ->
            // hasPreviewBounds must be true or the error/empty overlays never render.
            holder.previewBoundsState.value = IntRect(0, 0, 1080, 600)
            holder.previewVisibleState.value = true
        }

    @Test
    fun viewportRecoveryAndEmptyActionsMeet48dp() {
        val holder = previewReadyHolder()
        val mediaError = mutableStateOf<String?>("Decoder failed")
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxSize()) {
                    StudioViewportContainer(
                        holder = holder,
                        decoderPool = null,
                        activeSourcePathProvider = { null },
                        activeCompareNodeId = null,
                        effectiveNodeGraph = NodeGraph(),
                        mediaError = mediaError.value,
                        imeVisible = false,
                        onRegisterRenderView = {},
                    )
                }
            }
        }
        composeRule.onNodeWithText("Relink Media").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Reset").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        verifiedChecks += "viewport_error_relink_reset_48dp"
        composeRule.runOnIdle { mediaError.value = null }
        composeRule
            .onNodeWithTag("empty_import_media_button", useUnmergedTree = true)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        verifiedChecks += "viewport_empty_import_48dp"
    }

    @Test
    fun contextualBarChipsAndDismissMeet48dp() {
        composeRule.setContent {
            KinetixTheme {
                TimelineContextualBar(
                    clipStartUs = 0L,
                    clipEndUs = 5_000_000L,
                    playheadUsProvider = { 2_500_000L },
                )
            }
        }
        composeRule.onNodeWithTag("contextual_clip_bar").assertHeightIsAtLeast(48.dp)
        listOf("Split", "FX", "Curve", "Mute", "Speed", "Delete").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithContentDescription("More clip actions")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Dismiss selection")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        verifiedChecks += "contextual_bar_chips_dismiss_48dp"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
