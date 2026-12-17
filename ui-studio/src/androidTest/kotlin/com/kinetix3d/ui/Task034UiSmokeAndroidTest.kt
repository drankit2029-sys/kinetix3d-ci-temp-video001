package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.ui.inspector.ExportTabContent
import com.kinetix3d.ui.inspector.MediaTabContent
import com.kinetix3d.ui.inspector.StudioMediaPoolSlot
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/** TASK-034 AVD UI smoke (API <= 36 only): 48.dp targets and the hosted GLSL sheet footer. */
@RunWith(AndroidJUnit4::class)
class Task034UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task034_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task034_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun holderWithPool(): StudioStateHolder {
        val holder = StudioStateHolder(demoProjectState())
        val asset =
            MediaAssetDescriptor(
                assetId = "asset-1",
                uri = "content://media/clip-1.mp4",
                mimeType = "video/mp4",
                sizeBytes = 1024L,
                kind = AssetKind.VIDEO,
            )
        holder.timeline.demoState = holder.timeline.demoState.copy(mediaPool = persistentMapOf(asset.assetId to asset))
        return holder
    }

    @Test
    fun mediaPoolSlotTargetsMeet48dp() {
        val holder = holderWithPool()
        composeRule.setContent {
            KinetixTheme {
                StudioMediaPoolSlot(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    minTouchTarget = 48.dp,
                )
            }
        }
        composeRule.onNodeWithText("+ Add Text Clip").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("clip-1").assertHeightIsAtLeast(48.dp)
        verifiedChecks += "media_pool_slot_48dp"
    }

    @Test
    fun mediaTabTargetsMeet48dp() {
        val holder = holderWithPool()
        composeRule.setContent {
            KinetixTheme {
                MediaTabContent(holder = holder, activeClipProvider = { null })
            }
        }
        listOf("Import", "Open Media Pool", "+ Add Text Clip").forEach { label ->
            composeRule.onNodeWithText(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "media_tab_48dp"
    }

    @Test
    fun exportTabAndPermissionsHubMeet48dp() {
        val holder = StudioStateHolder(demoProjectState())
        holder.showPermissionsHubState.value = true
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ExportTabContent(
                        holder = holder,
                        minTouchTarget = 48.dp,
                        exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                        rangeStartUs = 0L,
                        rangeEndUs = 1_000_000L,
                        rangeDurationUs = 1_000_000L,
                        originalSourcePathProvider = { null },
                        activeSourcePathProvider = { null },
                        overlaySourcePathProvider = { null },
                        overlayClipProvider = { null },
                    )
                    PermissionsHubDialog(holder = holder)
                }
            }
        }
        composeRule
            .onNodeWithText("Open Export Studio")
            .performScrollTo()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Done").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        verifiedChecks += "export_tab_48dp"
        verifiedChecks += "permissions_hub_done_48dp"
    }

    @Test
    fun hostedGlslSheetShowsResetAndApplyAtCompactHeight() {
        composeRule.setContent {
            KinetixTheme {
                LiveGlslEditorSheet(
                    source = "void main() { }",
                    onSourceChange = {},
                    onApply = {},
                    onReset = {},
                    onDismiss = {},
                    onTextInputOrModalActiveChange = {},
                    modifier = Modifier.height(200.dp),
                    sheetHosted = true,
                )
            }
        }
        composeRule.onNodeWithText("Reset").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Apply").performScrollTo().assertIsDisplayed()
        verifiedChecks += "hosted_glsl_sheet_reset_apply"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
