package com.kinetix3d.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-050 WS-2: audio mixer, low-RAM export progress and privacy sheet polish/a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task050SecondarySheetsA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var hostActivity: ComponentActivity? = null

    private fun unwrap(context: android.content.Context): ComponentActivity? =
        when (context) {
            is ComponentActivity -> context
            is android.content.ContextWrapper -> unwrap(context.baseContext)
            else -> null
        }

    private fun contentWidthDp(text: String): Float {
        val node = composeRule.onNodeWithText(text, substring = true).fetchSemanticsNode()
        return node.boundsInRoot.width / node.layoutInfo.density.density
    }

    @Composable
    private fun Mixer(
        tracks: List<TrackNode> = listOf(TrackNode(trackId = "t1", type = TrackType.AUDIO, name = "Dialogue")),
        onReset: () -> Unit = {},
    ) {
        KinetixTheme {
            hostActivity = unwrap(LocalContext.current)
            AudioMixerSheet(
                visible = true,
                onDismiss = {},
                tracks = tracks,
                masterAudio = AudioBusSpec(),
                selectedClip = null,
                onTrackMutedChange = { _, _ -> },
                onTrackSoloChange = { _, _ -> },
                onTrackBusChange = { _, _ -> },
                onClipAudioChange = { _, _ -> },
                onMasterChange = {},
                onReset = onReset,
            )
        }
    }

    // ---- 1. AudioMixerSheet -------------------------------------------------

    @Test
    fun `reset shows a polite banner that auto clears`() {
        var resets = 0
        composeRule.setContent { Mixer(onReset = { resets++ }) }
        composeRule.onNodeWithText("Reset").performClick()
        assertEquals(1, resets)
        val banner = composeRule.onNodeWithText("Mixer reset to defaults").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, banner.config[SemanticsProperties.LiveRegion])
        composeRule.mainClock.advanceTimeBy(2_100L)
        composeRule.onNodeWithText("Mixer reset to defaults").assertDoesNotExist()
    }

    @Test
    fun `mute toggle exposes state description and keeps 48dp target`() {
        var muted by mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme {
                AudioMixerSheet(
                    visible = true,
                    onDismiss = {},
                    tracks =
                        listOf(
                            TrackNode(trackId = "t1", type = TrackType.AUDIO, name = "Dialogue", isMuted = muted),
                        ),
                    masterAudio = AudioBusSpec(),
                    selectedClip = null,
                    onTrackMutedChange = { _, value -> muted = value },
                    onTrackSoloChange = { _, _ -> },
                    onTrackBusChange = { _, _ -> },
                    onClipAudioChange = { _, _ -> },
                    onMasterChange = {},
                )
            }
        }
        val toggle = composeRule.onNodeWithContentDescription("Mute Dialogue")
        toggle.assertHeightIsAtLeast(48.dp)
        val node = toggle.fetchSemanticsNode()
        assertEquals("Off", node.config[SemanticsProperties.StateDescription])
        assertEquals("Toggle Mute Dialogue", node.config[SemanticsActions.OnClick].label)
        toggle.performClick()
        assertEquals(
            "On",
            composeRule
                .onNodeWithContentDescription(
                    "Mute Dialogue",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
    }

    @Test
    fun `narrow 360dp at 2x font scale keeps reset and done at 48dp`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Mixer()
            }
        }
        composeRule.onNodeWithText("Reset").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Done").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `narrow 360dp at 2x font scale wraps long track names without crushing toggles`() {
        val longName = "Extremely long dialogue stem name that would crush the mixer toggles at large fonts"
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Mixer(tracks = listOf(TrackNode(trackId = "t1", type = TrackType.AUDIO, name = longName)))
            }
        }
        composeRule.onNodeWithContentDescription("Mute $longName").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Solo $longName").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `narrow 360dp at 2x font scale wraps master bus toggles with 48dp targets`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Mixer()
            }
        }
        composeRule.onNodeWithContentDescription("HPF 80 Hz").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Compressor").assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h600dp-420dpi")
    fun `wide screen caps the mixer sheet at 640dp`() {
        composeRule.setContent { Mixer() }
        val width = contentWidthDp("Import or select a clip to configure fade curve & sidechain ducking")
        assertTrue(width <= 640f, "content width $width dp exceeds the 640dp sheet cap")
    }

    // ---- 2. LowRamExportProgressScreen --------------------------------------

    @Composable
    private fun Progress(flow: MutableStateFlow<ExportState>) {
        KinetixTheme {
            hostActivity = unwrap(LocalContext.current)
            LowRamExportProgressScreen(exportStateFlow = flow, onCancel = {})
        }
    }

    @Test
    fun `progress bar exposes range info and clamps NaN`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.6f))
        composeRule.setContent { Progress(flow) }
        val bar = composeRule.onNodeWithContentDescription("Export progress").fetchSemanticsNode()
        val info = bar.config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.6f, info.current, 1e-4f)
        assertEquals(0f..1f, info.range)
        composeRule.runOnIdle { flow.value = ExportState.Running(progress = Float.NaN) }
        val nanInfo =
            composeRule
                .onNodeWithContentDescription(
                    "Export progress",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f, nanInfo.current)
        assertTrue(nanInfo.current in nanInfo.range)
    }

    @Test
    fun `status completion and cancel banner are polite live regions`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        composeRule.setContent { Progress(flow) }
        assertEquals(
            LiveRegionMode.Polite,
            composeRule.onNodeWithText("Encoding frames…").fetchSemanticsNode().config[SemanticsProperties.LiveRegion],
        )
        composeRule.runOnUiThread { assertNotNull(hostActivity).onBackPressedDispatcher.onBackPressed() }
        assertEquals(
            LiveRegionMode.Polite,
            composeRule
                .onNodeWithText(
                    "Cancel this export?",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.LiveRegion],
        )
        composeRule.runOnIdle { flow.value = ExportState.Success(uri = "content://out.mp4", frames = 12) }
        assertEquals(
            LiveRegionMode.Polite,
            composeRule.onNodeWithText("Export complete").fetchSemanticsNode().config[SemanticsProperties.LiveRegion],
        )
    }

    @Test
    fun `cancel button is visible while active and hidden in terminal states`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        composeRule.setContent { Progress(flow) }
        composeRule.onNodeWithText("Cancel").assertHeightIsAtLeast(48.dp)
        listOf(
            ExportState.Success(uri = "content://out.mp4", frames = 3),
            ExportState.Failure(message = "boom"),
            ExportState.Cancelled,
        ).forEach { terminal ->
            composeRule.runOnIdle { flow.value = terminal }
            composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        }
        composeRule.runOnIdle { flow.value = ExportState.Idle }
        composeRule.onNodeWithText("Cancel").assertExists()
    }

    @Test
    fun `narrow 360dp at 2x font scale renders success and confirm actions`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Success(uri = "content://out.mp4", frames = 12))
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Progress(flow)
            }
        }
        listOf("Open", "Share", "Done").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        }
        composeRule.runOnIdle { flow.value = ExportState.Running(progress = 0.4f) }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { assertNotNull(hostActivity).onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        listOf("Keep exporting", "Cancel export").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape renders success actions without cancel crowding`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Success(uri = "content://out.mp4", frames = 12))
        composeRule.setContent { Progress(flow) }
        listOf("Open", "Share", "Done").forEach { label ->
            composeRule.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        }
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
    }

    // ---- 3. PrivacyComplianceSheet ------------------------------------------

    private fun privacy(
        onDismiss: () -> Unit = {},
        onShare: () -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                PrivacyComplianceSheet(visible = true, onDismiss = onDismiss, onShareDiagnostics = onShare)
            }
        }
    }

    @Test
    fun `commitment titles are headings`() {
        privacy()
        listOf("Local LAN P2P Only (Zero Cloud)", "100% On-Device Processing", "User-Controlled Diagnostics")
            .forEach { title ->
                val node = composeRule.onNodeWithText(title).fetchSemanticsNode()
                assertTrue(
                    node.config.contains(SemanticsProperties.Heading),
                    "$title is not a heading",
                )
            }
    }

    @Test
    fun `share diagnostics shows a polite notice that auto clears`() {
        var shared = 0
        privacy(onShare = { shared++ })
        composeRule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().performClick()
        assertEquals(1, shared)
        val notice = composeRule.onNodeWithText("Preparing redacted diagnostics…").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, notice.config[SemanticsProperties.LiveRegion])
        composeRule.mainClock.advanceTimeBy(2_100L)
        composeRule.onNodeWithText("Preparing redacted diagnostics…").assertDoesNotExist()
    }

    @Test
    fun `close button meets 48dp and dismisses`() {
        var dismissed = 0
        privacy(onDismiss = { dismissed++ })
        composeRule.onNodeWithText("Close").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun `narrow 360dp at 2x font scale renders share and close`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                KinetixTheme {
                    PrivacyComplianceSheet(visible = true, onDismiss = {}, onShareDiagnostics = {})
                }
            }
        }
        composeRule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Close").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h600dp-420dpi")
    fun `wide screen caps the privacy sheet at 640dp`() {
        privacy()
        val width =
            contentWidthDp(
                "Kinetix3D Studio is offline-first. Your media, presets, and project files stay on this device unless you explicitly share them or start a local Wi-Fi/LAN sync.",
            )
        assertTrue(width <= 640f, "content width $width dp exceeds the 640dp sheet cap")
    }
}
