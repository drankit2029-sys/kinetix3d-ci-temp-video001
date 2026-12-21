package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProceduralPointSystem
import com.kinetix3d.model.Vec2
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.toPersistentMap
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

@RunWith(AndroidJUnit4::class)
class Task059UiSmokeAndroidTest {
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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_059_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun v15Node(): GraphNode =
        GraphNode("v15-distribute-points-main", ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID)

    @Test
    fun v15_distribute_schema_inspector_controls() {
        var node by mutableStateOf(v15Node())
        var narrowLargeFont by mutableStateOf(false)
        rule.setContent {
            KinetixTheme {
                val content: @androidx.compose.runtime.Composable () -> Unit = {
                    OperatorInspectorPanel(
                        node = node,
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        onCommitChannels = { id, channels ->
                            node = node.copy(nodeId = id, params = (node.params + channels).toPersistentMap())
                        },
                        pluginRegistry = ProceduralPointSystem.v15Registry,
                    )
                }
                if (narrowLargeFont) {
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2.0f)) {
                        androidx.compose.foundation.layout
                            .Box(Modifier.width(320.dp)) { content() }
                    }
                } else {
                    content()
                }
            }
        }
        rule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup), useUnmergedTree = true)
            .assertExists()
        listOf("Poisson Disk", "Grid", "Path Samples", "Mesh Surface").forEach { label ->
            val chip = rule.onNode(hasText(label) and hasClickAction())
            chip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            chip.assertWidthIsAtLeast(48.dp)
            chip.assertHeightIsAtLeast(48.dp)
        }
        rule.onNode(hasText("Mesh Surface") and hasClickAction()).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(3f, node.params["mode"]?.value ?: -1f, 0f)
        rule.onNode(hasText("Mesh Surface") and hasClickAction()).assertIsSelected()
        rule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).assertExists()
        rule.onNode(hasTestTag("precision_pill") and hasContentDescription("Max Points: 2000")).assertExists()

        rule.runOnIdle { narrowLargeFont = true }
        rule.waitForIdle()
        rule.onNode(hasText("Mesh Surface") and hasClickAction()).performScrollTo().assertExists()
        rule.onNode(hasTestTag("precision_pill") and hasContentDescription("Seed: 0")).performScrollTo().performClick()
        rule.onNodeWithContentDescription("Seed value").assertExists()
        verifiedChecks += "v15_distribute_schema_inspector_controls"
    }

    @Test
    fun node_studio_math_layout_and_guards() {
        val v15 = GraphNode("v15-distribute-points-main", ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID)
        val graph = NodeGraph(nodes = listOf(v15).associateBy { it.nodeId }.toPersistentMap())
        val layout = NodeStudioMath.computeAutoLayout(graph)
        assertTrue(layout.values.all { it.x.isFinite() && it.y.isFinite() })
        val rects = NodeStudioMath.computeHeaderControlHitRects(Vec2(10f, 10f), 100f, 1f, 2f, 24f, 48f)
        val values =
            listOf(
                rects.bypassLeft,
                rects.bypassTop,
                rects.bypassRight,
                rects.bypassBottom,
                rects.deleteLeft,
                rects.deleteTop,
                rects.deleteRight,
                rects.deleteBottom,
            )
        assertTrue(values.all { it.isFinite() })
        assertTrue(rects.bypassRight >= rects.bypassLeft && rects.deleteRight >= rects.deleteLeft)
        verifiedChecks += "node_studio_math_layout_and_guards"
    }

    @Test
    fun core_v100_invariant_untouched() {
        assertEquals(14, KinetixOperatorCatalog.coreV100.size)
        assertEquals(null, KinetixOperatorCatalog.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID))
        verifiedChecks += "core_v100_invariant_untouched"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
