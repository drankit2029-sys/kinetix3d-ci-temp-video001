package com.kinetix3d.ui

import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.ui.inspector.MattePublishPolicy
import com.kinetix3d.ui.state.ExportCoordinator
import com.kinetix3d.ui.state.ExportSnapshotPublishPolicy
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** TASK-037 WS-2: atomic .kmat/.kproj.bin publication and inspector toggle/ellipsis a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task037UiAtomicAndToggleA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val schema = KinetixOperatorCatalog.byId("kinetix.color-suite")!!

    private val scratch: File by lazy {
        File(RuntimeEnvironment.getApplication().cacheDir, "task037_ws2").apply { mkdirs() }
    }

    private fun tmpFiles(dir: File): List<File> = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

    private fun setContentWithFontScale(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            KinetixTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
            }
        }
    }

    @Composable
    private fun control(
        node: GraphNode,
        spec: InspectorControlSpec,
        onCommit: (Map<String, ParamChannel>) -> Unit,
    ) {
        InspectorControl(
            node = node,
            schema = schema,
            control = spec,
            playheadUsProvider = { 0L },
            onSelectNode = {},
            onSplineAction = {},
            onPreviewOverrides = {},
            onCommitChannels = { _, params -> onCommit(params) },
            onToggleKeyframe = { _, _, _ -> },
            onColorPickRequest = { _, _, _ -> },
            onTextInputOrModalActiveChange = {},
        )
    }

    @Test
    fun `matte publish is atomic overwrites and never leaks tmp`() {
        val dir = File(scratch, "mattes").apply { mkdirs() }
        val dest = File(dir, "clip_abcd1234.kmat")
        val first = byteArrayOf(1, 2, 3)
        assertEquals(dest.absolutePath, MattePublishPolicy.writeMatteAtomically(dest, first))
        assertTrue(dest.readBytes().contentEquals(first))
        MattePublishPolicy.writeMatteAtomically(dest, byteArrayOf(9, 8))
        assertTrue(dest.readBytes().contentEquals(byteArrayOf(9, 8)))
        assertEquals(emptyList(), tmpFiles(dir))
        val blocked =
            File(dir, "blocked.kmat").apply {
                mkdirs()
                File(this, "keep.bin").writeBytes(first)
            }
        assertFailsWith<IOException> { MattePublishPolicy.writeMatteAtomically(blocked, first) }
        assertTrue(File(blocked, "keep.bin").isFile)
        assertEquals(emptyList(), tmpFiles(dir))
    }

    @Test
    fun `snapshot publish is atomic and cleans up tmp on failure`() {
        val dir = File(scratch, "exports").apply { mkdirs() }
        val dest = File(dir, "run.kproj.bin")
        ExportSnapshotPublishPolicy.writeSnapshotAtomically(dest, byteArrayOf(4, 5, 6))
        assertTrue(dest.readBytes().contentEquals(byteArrayOf(4, 5, 6)))
        ExportSnapshotPublishPolicy.writeSnapshotAtomically(dest, byteArrayOf(7))
        assertTrue(dest.readBytes().contentEquals(byteArrayOf(7)))
        assertEquals(emptyList(), tmpFiles(dir))
        val blocked =
            File(dir, "blocked.kproj.bin").apply {
                mkdirs()
                File(this, "keep.bin").writeText("keep")
            }
        assertFailsWith<IOException> { ExportSnapshotPublishPolicy.writeSnapshotAtomically(blocked, byteArrayOf(1)) }
        assertTrue(File(blocked, "keep.bin").isFile)
        assertEquals(emptyList(), tmpFiles(dir))
    }

    @Test
    fun `withProjectSnapshot writes a decodable snapshot and returns request on failure`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val state = demoProjectState()
            val coordinator = ExportCoordinator()
            coordinator.snapshotContextProvider = { app }
            coordinator.snapshotProjectProvider = { state }
            val request = ExportRequest("/tmp/src.mp4", 0L, 1_000_000L, 1280, 720, 24.0, emptyList())
            val snapped = coordinator.withProjectSnapshot(request)
            val snapshot = File(assertNotNull(snapped.projectSnapshotPath))
            assertTrue(snapshot.isFile)
            assertEquals(state.projectId, ProjectFileCodec.decode(snapshot.readBytes()).projectId)
            assertEquals(request, snapped.copy(projectSnapshotPath = null))
            assertEquals(emptyList(), tmpFiles(app.cacheDir))
            val blocker = File(scratch, "cache_blocker").apply { writeText("not a dir") }
            val wrapper =
                object : ContextWrapper(app) {
                    override fun getCacheDir(): File = blocker
                }
            coordinator.snapshotContextProvider = { wrapper }
            val failed = coordinator.withProjectSnapshot(request)
            assertSame(request, failed)
            assertEquals(emptyList(), tmpFiles(app.cacheDir))
        }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `toggle control is toggleable 48dp and ellipsis safe at 15x font scale`() {
        var committed: Map<String, ParamChannel>? = null
        var node by mutableStateOf(GraphNode("task037_toggle", "kinetix.color-suite"))
        setContentWithFontScale(1.5f) {
            Box(Modifier.fillMaxSize()) {
                control(node, InspectorControlSpec.ToggleControl("loop", "Loop", default = false)) { params ->
                    committed = params
                    node = node.copy(params = node.params.putAll(params))
                }
            }
        }
        val toggle = composeRule.onNode(hasText("Loop") and isToggleable())
        toggle.assertIsToggleable().assertIsOff().assertHeightIsAtLeast(48.dp)
        val rootWidth = composeRule.onRoot().getBoundsInRoot().right
        val label = composeRule.onNode(hasText("Loop"), useUnmergedTree = true).getBoundsInRoot()
        val off = composeRule.onNode(hasText("Off"), useUnmergedTree = true).getBoundsInRoot()
        assertTrue(label.right <= off.left, "label $label collides with value $off")
        assertTrue(off.right <= rootWidth, "value $off overflows root width $rootWidth")
        assertTrue(off.bottom - off.top <= 48.dp, "value wrapped at 1.5x: $off")
        toggle.performClick()
        composeRule.runOnIdle { assertEquals(1f, committed?.get("loop")?.value) }
        toggle.assertIsOn()
        composeRule.onNode(hasText("On"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp")
    fun `discrete choice and color swatch are ellipsis safe with 48dp targets at 15x`() {
        var node by mutableStateOf(GraphNode("task037_choice", "kinetix.color-suite"))
        setContentWithFontScale(1.5f) {
            Column(Modifier.fillMaxSize()) {
                control(
                    node,
                    InspectorControlSpec.DiscreteChoiceControl(
                        key = "mode",
                        label = "Blend mode with a very long inspector label",
                        labels = listOf("Normal", "Multiply", "Screen", "Overlay", "Soft light"),
                        min = 0,
                        max = 4,
                        default = 0,
                    ),
                ) { params -> node = node.copy(params = node.params.putAll(params)) }
                control(
                    node,
                    InspectorControlSpec.ColorSwatchControl(
                        key = "tint",
                        label = "Tint color with a very long inspector label",
                        defaultR = 0.2f,
                        defaultG = 0.4f,
                        defaultB = 0.6f,
                        defaultA = 1f,
                    ),
                ) { params -> node = node.copy(params = node.params.putAll(params)) }
            }
        }
        listOf("Normal", "Multiply", "Screen", "Overlay", "Soft light").forEach { label ->
            composeRule
                .onNode(hasText(label) and hasClickAction())
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNode(hasText("Normal") and hasClickAction()).assertIsSelected()
        composeRule.onNode(hasText("Screen") and hasClickAction()).performClick()
        composeRule.onNode(hasText("Screen") and hasClickAction()).assertIsSelected()
        composeRule
            .onNode(hasText("#336699") and hasClickAction())
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed()
    }
}
