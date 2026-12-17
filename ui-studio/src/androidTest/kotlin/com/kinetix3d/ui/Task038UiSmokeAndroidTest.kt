package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimelineMarker
import com.kinetix3d.model.displayName
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-038 AVD UI smoke (API <= 36 only): the Vernier drum exposes
 * Increment/Decrement custom actions with a finite state description, and the
 * Markers / Media pool / Tags dialog rows (incl. the "Bin:" button) carry
 * distinct item-specific contentDescriptions.
 */
@RunWith(AndroidJUnit4::class)
class Task038UiSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task038_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task038_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val alpha =
        MediaAssetDescriptor(
            assetId = "asset-alpha",
            uri = "content://media/alpha.mp4",
            mimeType = "video/mp4",
            sizeBytes = 2048L,
            kind = AssetKind.VIDEO,
            width = 1920,
            height = 1080,
            binId = "default",
            tags = listOf("hero", "rough"),
            name = "alpha.mp4",
        )
    private val beta =
        alpha.copy(
            assetId = "asset-beta",
            uri = "content://media/beta.mp4",
            binId = "b-roll",
            tags = listOf("b-roll"),
            name = "beta.mp4",
        )

    private fun project(): ProjectState =
        demoProjectState().copy(
            mediaPool = persistentMapOf(alpha.assetId to alpha, beta.assetId to beta),
            markers =
                persistentListOf(
                    TimelineMarker("marker-intro", 1_000_000L, "Intro"),
                    TimelineMarker("marker-blank", 2_000_000L, ""),
                ),
        )

    private fun dialogHost(holder: StudioStateHolder) {
        composeRule.setContent {
            KinetixTheme {
                StudioDialogHost(
                    holder = holder,
                    projects = emptyList(),
                    exportStateFlow = MutableStateFlow<ExportState>(ExportState.Idle),
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    activeSourcePathProvider = { null },
                    rangeDurationUs = 0L,
                    effectiveNodeGraph = NodeGraph.passthrough(),
                    deviceProfile = null,
                )
            }
        }
    }

    private fun contentDescriptions(): List<String> =
        composeRule
            .onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.ContentDescription] }

    private fun assertDistinctExactly(expected: Collection<String>) {
        val actual = contentDescriptions()
        assertEquals(expected.sorted(), actual.sorted())
        assertTrue("dialog row contentDescriptions must stay item-specific", actual.size == actual.distinct().size)
    }

    private fun markerDescription(marker: TimelineMarker): String {
        val markerName = marker.label.ifBlank { formatSeconds(marker.ptsUs) }
        return "Delete marker $markerName"
    }

    private fun drum(
        value: Float,
        step: Float,
        label: String = "",
        onValueChange: (Float) -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                VernierDrumRoller(
                    value = value,
                    onValueChange = onValueChange,
                    label = label,
                    step = step,
                    modifier = Modifier.size(240.dp, 120.dp),
                    hapticsAndInput = NoopHapticsAndInputApiManager,
                )
            }
        }
    }

    @Test
    fun drumExposesIncrementDecrementCustomActions() {
        val initial = 10f
        val step = 2f
        val changes = mutableListOf<Float>()
        drum(value = initial, step = step, label = "FOV", onValueChange = { changes += it })
        composeRule.onNodeWithContentDescription("FOV vernier drum").assertExists()
        val node = composeRule.onNodeWithTag("vernier_drum")
        val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Increment", "Decrement"), actions.map { it.label })
        assertTrue(actions.first { it.label == "Increment" }.action())
        composeRule.waitForIdle()
        val expected = sanitizeVernierFloat(initial + step, initial)
        assertEquals(listOf(expected), changes)
        assertEquals(
            formatReadout("", expected),
            node.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        verifiedChecks += "Vernier_drum_custom_actions"
    }

    @Test
    fun drumWithNaNAndNonFiniteStepStaysFinite() {
        drum(value = Float.NaN, step = Float.NaN)
        composeRule.onNodeWithContentDescription("Vernier drum").assertExists()
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals(
            formatReadout("", sanitizeVernierFloat(Float.NaN)),
            node.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        val increment =
            node.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Increment" }
        assertTrue(increment.action())
        composeRule.waitForIdle()
        assertEquals(
            formatReadout("", sanitizeVernierFloat(sanitizeVernierFloat(Float.NaN) + 1f)),
            node.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        verifiedChecks += "Vernier_drum_nan_safe"
    }

    @Test
    fun mediaPoolRowsHaveDistinctBinContentDescriptions() {
        val holder = StudioStateHolder(initialProject = project())
        holder.showMediaState.value = true
        dialogHost(holder)
        composeRule.onNodeWithText("Media pool").assertExists()
        composeRule.onNodeWithText("Bin: ${alpha.binId}").assertExists()
        composeRule.onNodeWithText("Bin: ${beta.binId}").assertExists()
        assertDistinctExactly(
            listOf(alpha, beta).flatMap { asset ->
                listOf(
                    "Delete media ${asset.displayName()}",
                    "Add ${asset.displayName()} to timeline",
                    "Change bin for ${asset.displayName()}, current ${asset.binId}",
                    "Manage tags for ${asset.displayName()}",
                )
            },
        )
        verifiedChecks += "Media_pool_Bin_row_descriptions_distinct"
    }

    @Test
    fun markerRowsHaveDistinctContentDescriptions() {
        val initial = project()
        val holder = StudioStateHolder(initialProject = initial)
        holder.showMarkersState.value = true
        dialogHost(holder)
        composeRule.onNodeWithText("Markers").assertExists()
        assertDistinctExactly(initial.markers.map(::markerDescription))
        verifiedChecks += "Markers_row_descriptions_distinct"
    }

    @Test
    fun tagRowsHaveDistinctContentDescriptions() {
        val holder = StudioStateHolder(initialProject = project())
        holder.tagAssetIdState.value = alpha.assetId
        dialogHost(holder)
        composeRule.onNodeWithText("Tags · ${alpha.kind}").assertExists()
        assertDistinctExactly(alpha.tags.map { tag -> "Remove tag $tag from ${alpha.displayName()}" })
        verifiedChecks += "Tags_row_descriptions_distinct"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 5
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
