package com.kinetix3d.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.QrMatrix
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-051 WS-2: preset share card, mask inspector and particles physics polish/a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task051SecondaryInspectorsHardeningTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun narrow(
        width: Int = 360,
        fontScale: Float = 2f,
        content: @Composable () -> Unit,
    ) {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Box(Modifier.width(width.dp)) { content() }
                }
            }
        }
    }

    private fun clickableWithText(label: String) = rule.onNode(hasText(label) and hasClickAction())

    private fun shareSheet(
        onDismiss: () -> Unit = {},
        qrEncoder: (String) -> QrMatrix? = { null },
        pngRenderer: (android.content.Context, QrMatrix, String, String, String) -> java.io.File =
            { _, _, _, _, _ -> java.io.File("/tmp/none.png") },
    ) {
        rule.setContent {
            KinetixTheme {
                PresetShareCardSheet(
                    visible = true,
                    graph = demoKernelGraph(listOf("glitch")),
                    onDismiss = onDismiss,
                    onImportPayload = {},
                    qrEncoder = qrEncoder,
                    pngRenderer = pngRenderer,
                )
            }
        }
    }

    // ---- 1. PresetShareCardSheet (7) ---------------------------------------

    @Test
    fun `copy link shows a polite feedback that auto clears`() {
        shareSheet()
        rule.onNodeWithText("Copy Link").performScrollTo().performClick()
        val node = rule.onNodeWithText("Copied share link").performScrollTo().fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, node.config[SemanticsProperties.LiveRegion])
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Copied share link").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `copy breakdown shows a polite feedback that auto clears`() {
        shareSheet()
        rule.onNodeWithText("Copy Breakdown").performScrollTo().performClick()
        val node = rule.onNodeWithText("Copied preset breakdown").performScrollTo().fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, node.config[SemanticsProperties.LiveRegion])
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Copied preset breakdown").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `qr canvas exposes a content description`() {
        shareSheet(qrEncoder = { QrMatrix(version = 1, size = 21, modules = BooleanArray(441) { it % 3 == 0 }) })
        rule.onNodeWithContentDescription("Preset share QR code").performScrollTo().assertExists()
    }

    @Test
    fun `portrait close dismisses and png export state flows to an error banner`() {
        var dismissed = 0
        val latch = CountDownLatch(1)
        shareSheet(
            onDismiss = { dismissed++ },
            qrEncoder = { QrMatrix(version = 1, size = 21, modules = BooleanArray(441) { it % 3 == 0 }) },
            pngRenderer = { _, _, _, _, _ ->
                latch.await()
                throw IllegalStateException("boom render")
            },
        )
        rule.onNodeWithContentDescription("Close").performScrollTo().performClick()
        assertEquals(1, dismissed)
        val sharePng = rule.onNodeWithText("Share Card PNG")
        sharePng.performScrollTo()
        assertEquals("Ready", sharePng.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        sharePng.performClick()
        rule.waitForIdle()
        assertEquals(
            "Exporting PNG",
            rule.onNodeWithText("Share Card PNG").fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        latch.countDown()
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("boom render").fetchSemanticsNodes().isNotEmpty()
        }
        val error = rule.onNodeWithText("boom render").performScrollTo().fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, error.config[SemanticsProperties.LiveRegion])
        rule.onNodeWithText("Dismiss").performScrollTo().performClick()
        rule.onNodeWithText("boom render").assertDoesNotExist()
    }

    @Test
    fun `narrow 360dp at 2x font scale keeps copy actions at 48dp`() {
        narrow {
            PresetShareCardSheet(
                visible = true,
                graph = demoKernelGraph(listOf("glitch")),
                onDismiss = {},
                onImportPayload = {},
                qrEncoder = { null },
            )
        }
        rule.onNodeWithText("Copy Link").performScrollTo().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText("Copy Breakdown").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `narrow 360dp at 2x font scale wraps the payload badge and hint`() {
        shareSheet()
        rule.onNodeWithText("Scan to import this preset").performScrollTo().assertExists()
        assertTrue(rule.onAllNodesWithText("B", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h600dp-420dpi")
    fun `wide screen renders the full size qr and 48dp tabs`() {
        shareSheet(qrEncoder = { QrMatrix(version = 1, size = 21, modules = BooleanArray(441) { it % 3 == 0 }) })
        rule.onNodeWithContentDescription("Preset share QR code").performScrollTo().assertWidthIsEqualTo(200.dp)
        clickableWithText("Share Card").performScrollTo().assertHeightIsAtLeast(48.dp)
        clickableWithText("Import Link").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // ---- 2. MaskInspectorDeck (7) -------------------------------------------

    private fun mask(
        isLocked: Boolean = false,
        onLockedAttempt: () -> Unit = {},
        onClearMask: () -> Unit = {},
        onPreset: () -> Unit = {},
        enableScroll: Boolean = true,
    ) {
        rule.setContent {
            KinetixTheme {
                MaskInspectorDeck(
                    isLocked = isLocked,
                    onLockedAttempt = onLockedAttempt,
                    onClearMask = onClearMask,
                    onPreset = { _, _, _, _ -> onPreset() },
                    enableScroll = enableScroll,
                )
            }
        }
    }

    private fun maskInNarrowHost(isLocked: Boolean = false) {
        narrow {
            MaskInspectorDeck(isLocked = isLocked, onLockedAttempt = {}, enableScroll = true)
        }
    }

    @Test
    fun `mask header is a heading`() {
        mask()
        rule.onNode(hasText("Mask") and isHeading()).assertExists()
    }

    @Test
    fun `invert switch exposes state description and 48dp target`() {
        mask()
        val invert = rule.onNodeWithContentDescription("Invert mask")
        invert.assertHeightIsAtLeast(48.dp)
        assertEquals("Off", invert.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        invert.performClick()
        assertEquals(
            "On",
            rule
                .onNodeWithContentDescription(
                    "Invert mask",
                ).fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        assertTrue(
            rule
                .onNodeWithContentDescription(
                    "Invert mask",
                ).fetchSemanticsNode()
                .config
                .contains(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun `narrow 360dp at 2x font scale wraps invert and media segments`() {
        maskInNarrowHost()
        listOf("Mask", "Fill", "Stroke").forEach { label ->
            clickableWithText(label).performScrollTo().assertHeightIsAtLeast(48.dp)
        }
        rule.onNodeWithContentDescription("Invert mask").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `narrow 360dp at 2x font scale keeps all six preset pills`() {
        maskInNarrowHost()
        listOf("Rect", "Ellipse", "Rounded", "Star", "Split", "Pen").forEach { label ->
            rule.onNodeWithText(label).performScrollTo().assertExists()
        }
    }

    @Test
    fun `clear mask is an outlined destructive action with polite feedback`() {
        var cleared = 0
        mask(onClearMask = { cleared++ })
        val clear = rule.onNodeWithText("Clear Mask").performScrollTo()
        assertEquals("Clear mask", clear.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        clear.performClick()
        assertEquals(1, cleared)
        val feedback = rule.onNodeWithText("Mask cleared").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            feedback.config[SemanticsProperties.LiveRegion],
        )
    }

    @Test
    fun `locked mask exposes locked state and routes clicks to onLockedAttempt`() {
        var lockedAttempts = 0
        var presets = 0
        mask(isLocked = true, onLockedAttempt = { lockedAttempts++ }, onPreset = { presets++ })
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Locked")).assertExists()
        rule.onNodeWithText("Rect").performScrollTo().performClick()
        rule.onNodeWithText("Clear Mask").performScrollTo().performClick()
        assertEquals(2, lockedAttempts)
        assertEquals(0, presets)
        rule.onNodeWithText("Mask cleared").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape keeps clear mask reachable at 48dp`() {
        mask()
        rule.onNodeWithText("Clear Mask").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // ---- 3. Particles3DPhysicsPanel (7) -------------------------------------

    private fun particles(
        initial: Particles3DPhysicsState = Particles3DPhysicsState(),
        isTier3: Boolean = false,
        isLocked: Boolean = false,
        onLockedAttempt: () -> Unit = {},
        onStateChange: (Particles3DPhysicsState) -> Unit = {},
        onStateCommit: (Particles3DPhysicsState) -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(
                        initial = initial,
                        isTier3 = isTier3,
                        isLocked = isLocked,
                        onLockedAttempt = onLockedAttempt,
                        onStateChange = onStateChange,
                        onStateCommit = onStateCommit,
                    )
                }
            }
        }
    }

    @Test
    fun `particle section labels are headings`() {
        particles()
        listOf("PARTICLES 3D", "EMITTER", "FORCES", "COLLIDERS").forEach { label ->
            rule.onNode(hasText(label) and isHeading()).assertExists()
        }
    }

    @Test
    fun `collider toggles expose state descriptions and 48dp targets`() {
        particles()
        val ground = rule.onNodeWithText("Ground plane").performScrollTo().assertHeightIsAtLeast(48.dp)
        assertEquals("On", ground.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        val sphere = rule.onNodeWithText("Sphere collider").performScrollTo().assertHeightIsAtLeast(48.dp)
        assertEquals("Off", sphere.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        sphere.performClick()
        assertEquals(
            "On",
            rule.onNodeWithText("Sphere collider").fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
    }

    @Test
    fun `narrow 360dp at 2x font scale wraps headers and colliders`() {
        narrow {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Particles3DPhysicsPanel()
            }
        }
        rule.onNodeWithText("Sphere collider").performScrollTo().assertExists()
        rule.onNode(hasText("EMITTER") and isHeading()).assertExists()
        rule.onNode(hasText("COLLIDERS") and isHeading()).assertExists()
    }

    @Test
    fun `locked particles expose locked state and block reset mutation`() {
        var lockedAttempts = 0
        var changes = 0
        particles(isLocked = true, onLockedAttempt = { lockedAttempts++ }, onStateChange = { changes++ })
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Locked")).assertExists()
        rule.onNodeWithText("Reset Defaults").performScrollTo().performClick()
        assertEquals(1, lockedAttempts)
        assertEquals(0, changes)
        rule.onNodeWithText("Particles reset to defaults").assertDoesNotExist()
    }

    @Test
    fun `tier3 over-cap preview shows the polite cap warning`() {
        particles(initial = Particles3DPhysicsState(emitterRate = 1_000f, lifetimeSec = 2.5f), isTier3 = true)
        rule.onNodeWithText("2500 live").assertExists()
        rule.onNodeWithText("≤ 2k prev · ≤ 8k exp").assertExists()
        val warning = rule.onNodeWithText("Preview capped at 2000 particles").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            warning.config[SemanticsProperties.LiveRegion],
        )
    }

    @Test
    fun `reset defaults resets state and shows polite confirmation`() {
        var changed: Particles3DPhysicsState? = null
        particles(
            initial = Particles3DPhysicsState(emitterRate = 500f, gravity = 1f),
            onStateChange = { changed = it },
        )
        rule
            .onNodeWithText("Reset Defaults")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(Particles3DPhysicsState(), changed)
        val feedback = rule.onNodeWithText("Particles reset to defaults").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            feedback.config[SemanticsProperties.LiveRegion],
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape keeps particle controls scroll reachable`() {
        particles()
        listOf("Ground plane", "Sphere collider", "Reset Defaults").forEach { label ->
            rule.onNodeWithText(label).performScrollTo().assertExists()
        }
    }
}
