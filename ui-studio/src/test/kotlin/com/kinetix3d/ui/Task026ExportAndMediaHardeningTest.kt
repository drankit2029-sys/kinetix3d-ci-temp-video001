package com.kinetix3d.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kinetix3d.media.AudioEnvelope
import com.kinetix3d.media.ThreeBandEnvelope
import com.kinetix3d.ui.state.AudioReactiveEnvelopes
import com.kinetix3d.ui.state.ExportCoordinator
import com.kinetix3d.ui.state.MediaImportCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-026 WS-2: export sheet/coordinator, beat-detect preservation and import job ownership. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task026ExportAndMediaHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Composable
    private fun Sheet(
        flow: MutableStateFlow<ExportState>,
        onExport: (ExportRequest) -> Unit = {},
        visible: Boolean = true,
        layoutMode: StudioLayoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
        projectId: String? = "p1",
        width: Int = 1280,
        height: Int = 720,
        fps: Double = 24.0,
        inPointUs: Long = 0L,
        outPointUs: Long = 0L,
    ) {
        ExportStudioSheet(
            exportStateFlow = flow,
            onExport = onExport,
            onCancel = {},
            visible = visible,
            layoutMode = layoutMode,
            projectId = projectId,
            sourcePath = "/tmp/task026.mp4",
            width = width,
            height = height,
            fps = fps,
            inPointUs = inPointUs,
            outPointUs = outPointUs,
        )
    }

    private fun idleMainUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(condition(), "condition not met")
    }

    // ---------------- ExportStudioSheet ----------------

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h360dp-420dpi")
    fun `compact landscape sheet is taller and keeps actions visible`() {
        assertEquals(0.75f, computeExportSheetMaxHeightFraction(StudioLayoutMode.COMPACT_LANDSCAPE, 360))
        assertEquals(0.75f, computeExportSheetMaxHeightFraction(StudioLayoutMode.COMPACT_PORTRAIT, 400))
        assertEquals(0.55f, computeExportSheetMaxHeightFraction(StudioLayoutMode.COMPACT_PORTRAIT, 915))
        val idle = MutableStateFlow<ExportState>(ExportState.Idle)
        var exported: ExportRequest? = null
        composeRule.setContent {
            KinetixTheme {
                Sheet(
                    flow = idle,
                    onExport = { exported = it },
                    layoutMode = StudioLayoutMode.COMPACT_LANDSCAPE,
                )
            }
        }
        composeRule.onNodeWithText("Start Export").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Start Export").performClick()
        composeRule.runOnIdle {
            assertEquals(1280, exported?.width)
            assertEquals(720, exported?.height)
        }
    }

    @Test
    fun `sheet syncs props on reopen gates rate badge and dedups success actions`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Idle)
        var visible by mutableStateOf(true)
        var width by mutableStateOf(1280)
        var height by mutableStateOf(720)
        var fps by mutableStateOf(24.0)
        var projectId by mutableStateOf("p1")
        var inPoint by mutableStateOf(0L)
        var outPoint by mutableStateOf(0L)
        var exported: ExportRequest? = null
        composeRule.setContent {
            KinetixTheme {
                Sheet(
                    flow = flow,
                    onExport = { exported = it },
                    visible = visible,
                    projectId = projectId,
                    width = width,
                    height = height,
                    fps = fps,
                    inPointUs = inPoint,
                    outPointUs = outPoint,
                )
            }
        }
        composeRule.onNodeWithText("720p").assertIsSelected()
        composeRule.onNodeWithText("24 fps").assertIsSelected()
        composeRule.onNodeWithText("RATE VBR").assertExists()
        for (category in listOf("Sequence", "GIF", "Audio")) {
            composeRule.onNodeWithText(category).performClick()
            composeRule.onAllNodesWithText("RATE ", substring = true).assertCountEquals(0)
        }
        composeRule.onNodeWithText("Video").performClick()
        composeRule.onNodeWithText("In–Out Range").performClick()
        composeRule.onNodeWithText("Start Export").performClick()
        composeRule.runOnIdle { assertEquals(false, exported?.inOutRangeEnabled) }
        composeRule.runOnIdle {
            inPoint = 1_000L
            outPoint = 2_000L
        }
        composeRule.onNodeWithText("In–Out Range").performClick()
        composeRule.onNodeWithText("Start Export").performClick()
        composeRule.runOnIdle {
            assertEquals(true, exported?.inOutRangeEnabled)
            assertEquals(1_000L, exported?.durationUs)
        }
        composeRule.runOnIdle {
            visible = false
            width = 1920
            height = 1080
            fps = 30.0
            outPoint = 500L
        }
        composeRule.runOnIdle { visible = true }
        composeRule.onNodeWithText("1080p").assertIsSelected()
        composeRule.onNodeWithText("30 fps").assertIsSelected()
        // rangeIndex was reset by the invalid range; a later valid range must not resurrect it.
        composeRule.runOnIdle { outPoint = 2_000L }
        composeRule.onNodeWithText("Start Export").performClick()
        composeRule.runOnIdle { assertEquals(false, exported?.inOutRangeEnabled) }
        composeRule.runOnIdle { projectId = "p2" }
        composeRule.onNodeWithText("H.264").assertExists()
        composeRule.runOnIdle { flow.value = ExportState.Success(uri = "content://task026/out.mp4", frames = 90) }
        composeRule.onAllNodesWithText("Open").assertCountEquals(1)
        composeRule.onAllNodesWithText("Share").assertCountEquals(1)
        composeRule.onAllNodesWithText("Done").assertCountEquals(1)
    }

    // ---------------- ExportCoordinator ----------------

    @Test
    fun `clampTo1080p preserves aspect and buildExportRequest clamps invalid values`() {
        val coordinator = ExportCoordinator()
        fun clamp(w: Int, h: Int): Pair<Int, Int> {
            coordinator.exportWidthState.intValue = w
            coordinator.exportHeightState.intValue = h
            coordinator.clampTo1080p()
            return coordinator.exportWidthState.intValue to coordinator.exportHeightState.intValue
        }
        assertEquals(1080 to 1920, clamp(2160, 3840)) // 9:16 4K
        assertEquals(1080 to 1080, clamp(4000, 4000)) // 1:1
        assertEquals(1080 to 1350, clamp(2160, 2700)) // 4:5
        assertEquals(1920 to 1080, clamp(3840, 2160)) // 16:9
        assertEquals(1280 to 720, clamp(1280, 720)) // never upscale
        assertEquals(1920 to 1080, clamp(0, 2160))
        assertEquals(1920 to 1080, clamp(-4, 100))
        val odd = coordinator.buildExportRequest("s", 0, 0, 3, 1, Double.NaN, emptyList(), bitRate = 1)
        assertEquals(2, odd.width)
        assertEquals(2, odd.height)
        assertEquals(30.0, odd.fps)
        assertEquals(100_000, odd.bitRate)
        assertEquals(1L, odd.durationUs)
        val audio =
            coordinator.buildExportRequest("s", 0, 10, 100, 50, 999.0, emptyList(), format = ExportFormat.WAV_STEM)
        assertEquals(0, audio.width)
        assertEquals(0, audio.height)
        assertEquals(240.0, audio.fps)
        assertEquals(6, coordinator.buildExportRequest("s", 0, 10, 7, 5, 24.0, emptyList()).width)
    }

    @Test
    fun `withProjectSnapshot writes a unique path per run`() =
        runBlocking {
            val coordinator = ExportCoordinator()
            coordinator.snapshotContextProvider = { RuntimeEnvironment.getApplication() }
            coordinator.snapshotProjectProvider = { demoProjectState() }
            val request = ExportRequest("/tmp/x.mp4", 0, 1_000_000, 1280, 720, 24.0, emptyList())
            val first = coordinator.withProjectSnapshot(request).projectSnapshotPath
            val second = coordinator.withProjectSnapshot(request).projectSnapshotPath
            assertNotNull(first)
            assertNotNull(second)
            assertTrue(first != second)
            assertTrue(File(first).isFile)
            assertTrue(File(second).isFile)
            assertTrue(File(first).name.startsWith("export_snapshot_"))
        }

    // ---------------- StudioStateHolder beat detection ----------------

    @Test
    fun `beat detection preserves markers and bands on failure and rethrows cancellation`() {
        val app = RuntimeEnvironment.getApplication()
        val holder = StudioStateHolder(initialProject = demoProjectState())
        holder.mediaImport.activeMediaPathState.value = "/tmp/task026-beat.mp4"
        holder.beatMarkersUsState.value = listOf(100L, 200L)
        val envelope = AudioEnvelope(hopUs = 1L, values = floatArrayOf(0.5f))
        val bands = AudioReactiveEnvelopes(ThreeBandEnvelope(envelope, envelope, envelope), envelope)
        holder.audioBandsState.value = bands
        holder.beatAnalyzer = { _, _, _, _ -> throw IllegalStateException("decode boom") }
        holder.launchBeatDetection(CoroutineScope(Dispatchers.Main), app)
        val failed = holder.beatDetectJob
        idleMainUntil { failed?.isCompleted == true }
        assertFalse(failed?.isCancelled ?: true)
        assertEquals(listOf(100L, 200L), holder.beatMarkersUsState.value)
        assertEquals(bands, holder.audioBandsState.value)
        assertTrue(holder.beatDetectStatusMessageState.value.contains("decode boom"))
        holder.beatAnalyzer = { _, _, _, _ -> throw CancellationException("cancelled by test") }
        holder.launchBeatDetection(CoroutineScope(Dispatchers.Main), app)
        val cancelled = holder.beatDetectJob
        idleMainUntil { cancelled?.isCompleted == true }
        assertTrue(cancelled?.isCancelled == true)
        assertEquals(listOf(100L, 200L), holder.beatMarkersUsState.value)
        assertEquals(bands, holder.audioBandsState.value)
        assertEquals("Beat detection cancelled", holder.beatDetectStatusMessageState.value)
    }

    // ---------------- MediaImportCoordinator job ownership ----------------

    @Test
    fun `failed imports clear batch and single job ownership`() {
        val app = RuntimeEnvironment.getApplication()
        val coordinator = MediaImportCoordinator(null)
        coordinator.context = app
        coordinator.scope = CoroutineScope(Dispatchers.Main)
        val uri = Uri.parse("content://com.kinetix3d.task026/missing.mp4")
        coordinator.handleImportUris(listOf(uri))
        idleMainUntil { !coordinator.hasActiveBatchProxyJob }
        assertFalse(coordinator.hasActiveBatchProxyJob)
        coordinator.handleImportUri(uri)
        idleMainUntil { !coordinator.hasActiveSingleImportJob }
        assertFalse(coordinator.hasActiveSingleImportJob)
    }
}
