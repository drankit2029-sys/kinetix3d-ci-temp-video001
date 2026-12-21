package com.kinetix3d.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.inspector.DeviceTabContent
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-048 WS-2: creator export/3D/share workflow polish and consumer-facing diagnostics copy. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task048CreatorWorkflowPolishTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---- 1. Pure-JVM delivery preset math ------------------------------------

    @Test
    fun `delivery presets resolve for every aspect with valid indices and dimensions`() {
        CanvasAspectPreset.entries.forEach { aspect ->
            val resolutions = exportResolutionPresetsFor(aspect)
            ExportDeliveryPreset.entries.forEach { preset ->
                val resolved =
                    resolveExportDeliveryPreset(
                        preset = preset,
                        aspectPreset = aspect,
                        isTier3 = false,
                        lowRamMode = false,
                    )
                assertEquals(preset, resolved.preset)
                assertEquals(preset.categoryIndex, resolved.categoryIndex)
                assertEquals(preset.subFormatIndex, resolved.subFormatIndex)
                assertEquals(preset.rateControlIndex, resolved.rateControlIndex)
                assertTrue(resolved.resolutionIndex in resolutions.indices, "$preset $aspect resolution")
                assertTrue(resolved.fpsIndex in ExportFpsPresets.indices, "$preset $aspect fps")
                assertEquals(preset.bitRateMbps, resolved.bitRateMbps)
                assertEquals(resolutions[resolved.resolutionIndex].width, resolved.width)
                assertEquals(resolutions[resolved.resolutionIndex].height, resolved.height)
                assertEquals(ExportFpsPresets[resolved.fpsIndex], resolved.fps)
            }
        }
    }

    @Test
    fun `tier 3 low ram mode clamps presets while tier 3 alone preserves them`() {
        listOf(ExportDeliveryPreset.YOUTUBE_1080P60, ExportDeliveryPreset.MASTER_4K).forEach { preset ->
            val clamped =
                resolveExportDeliveryPreset(
                    preset = preset,
                    aspectPreset = CanvasAspectPreset.RATIO_16_9,
                    isTier3 = true,
                    lowRamMode = true,
                )
            assertEquals(0, clamped.resolutionIndex, "$preset should clamp to 720p")
            assertTrue(clamped.fpsIndex <= 1, "$preset fps should clamp to 30")
            assertTrue(clamped.bitRateMbps <= 6f, "$preset bitrate should clamp to 6 Mbps")

            val unclamped =
                resolveExportDeliveryPreset(
                    preset = preset,
                    aspectPreset = CanvasAspectPreset.RATIO_16_9,
                    isTier3 = true,
                    lowRamMode = false,
                )
            assertEquals(preset.resolutionIndex, unclamped.resolutionIndex)
            assertEquals(preset.fpsIndex, unclamped.fpsIndex)
            assertEquals(preset.bitRateMbps, unclamped.bitRateMbps)
        }
    }

    @Test
    fun `compact share preset is 720p30 at 6 mbps and master 4k keeps aspect dimensions`() {
        val compact =
            resolveExportDeliveryPreset(
                ExportDeliveryPreset.COMPACT_SHARE,
                CanvasAspectPreset.RATIO_9_16,
                isTier3 = false,
                lowRamMode = false,
            )
        assertEquals(720, compact.width)
        assertEquals(1280, compact.height)
        assertEquals(30, compact.fps)
        assertEquals(6f, compact.bitRateMbps)

        val master =
            resolveExportDeliveryPreset(
                ExportDeliveryPreset.MASTER_4K,
                CanvasAspectPreset.RATIO_9_16,
                isTier3 = false,
                lowRamMode = false,
            )
        assertEquals(2160, master.width)
        assertEquals(3840, master.height)
    }

    // ---- 2. Export Studio quick presets -------------------------------------

    @Test
    fun `export sheet quick preset selects and manual override resets it`() {
        composeRule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
                ) {
                    Box(Modifier.width(360.dp)) {
                        ExportStudioSheet(
                            exportStateFlow = MutableStateFlow(ExportState.Idle),
                            onExport = {},
                            onCancel = {},
                            sheetHosted = false,
                            projectId = "task048",
                            sourcePath = "/tmp/task048.mp4",
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("export_preset_youtube_1080p60").performScrollTo().performClick()
        composeRule.onNodeWithTag("export_preset_youtube_1080p60").assertIsSelected()
        composeRule.onNodeWithText("720p").performScrollTo().performClick()
        composeRule.onNodeWithTag("export_preset_youtube_1080p60").assertIsNotSelected()
    }

    // ---- 3. Preset share card copy / paste -----------------------------------

    @Test
    fun `preset share card copy link shows Copied feedback and copies to clipboard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val graph = demoKernelGraph(listOf("glitch"))
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = graph,
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        composeRule.onNodeWithText("Copy Link").performScrollTo().performClick()
        composeRule.onNodeWithText("Copied", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals("Kinetix3D Studio Preset", clipboard.primaryClip?.description?.label)
    }

    @Test
    fun `preset share card paste fills import from clipboard and empty clipboard shows hint`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val graph = demoKernelGraph(listOf("glitch"))
        val shareUrl =
            (
                PresetShareCardUiHelper.buildShareCard(
                    title = "Untitled preset",
                    creatorHandle = "@kinetix_creator",
                    graph = graph,
                    useAppScheme = true,
                ) as PresetEncodeState.Ready
            ).shareUrl
        composeRule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = graph,
                    onDismiss = {},
                    onImportPayload = {},
                    qrEncoder = { null },
                )
            }
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("preset", shareUrl))
        composeRule.onNodeWithText("Import Link").performClick()
        composeRule.onNodeWithContentDescription("Preset link").assertExists()
        composeRule.onNodeWithText("Paste").performClick()
        composeRule.onNodeWithText("Import Preset").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Preset link").performTextClearance()
        clipboard.setPrimaryClip(ClipData.newPlainText("", "   "))
        composeRule.onNodeWithText("Paste").performClick()
        composeRule.onNodeWithText("Paste a Kinetix3D Studio preset link", substring = true).assertIsDisplayed()
    }

    // ---- 4. Stage 3D lens / light presets + lock guard -----------------------

    @Test
    fun `stage 3d lens and light presets commit once and honor the lock guard`() {
        val commits = mutableListOf<Stage3DInspectorState>()
        var lockedAttempts = 0
        var locked by mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Stage3DInspectorPanel(
                        isLocked = locked,
                        onLockedAttempt = { lockedAttempts++ },
                        onStateCommit = { commits += it },
                    )
                }
            }
        }
        composeRule.onNodeWithText("CAMERA").performClick()
        composeRule.onNodeWithTag("stage3d_lens_preset_50mm").performScrollTo().performClick()
        assertEquals(1, commits.size)
        assertEquals(27.0f, commits.last().fovDeg)

        composeRule.onNodeWithText("PBR LIGHT RIG").performClick()
        composeRule.onNodeWithTag("stage3d_light_preset_rim_light").performScrollTo().performClick()
        assertEquals(2, commits.size)
        assertEquals(1.45f, commits.last().rimLight)
        assertEquals(0.85f, commits.last().keyLight)

        composeRule.runOnIdle { locked = true }
        composeRule.onNodeWithTag("stage3d_lens_preset_24mm").performScrollTo().performClick()
        assertEquals(2, commits.size)
        assertEquals(1, lockedAttempts)
    }

    // ---- 5. Device tab diagnostics copy -------------------------------------

    @Test
    fun `device tab diagnostics use consumer friendly copy`() {
        composeRule.setContent {
            KinetixTheme {
                DeviceTabContent(
                    holder = StudioStateHolder(demoProjectState()),
                    deviceProfile = null,
                    renderGuard = null,
                )
            }
        }
        composeRule.onNodeWithText("Audio engine:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Android 8.0–17 · 16-bit float color pipeline").assertIsDisplayed()
        composeRule.onAllNodesWithText("rust audio core", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("minSdk 26", substring = true).assertCountEquals(0)
    }
}
