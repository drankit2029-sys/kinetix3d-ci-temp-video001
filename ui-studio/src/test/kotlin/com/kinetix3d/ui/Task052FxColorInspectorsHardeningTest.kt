package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.ui.inspector.ColorWheelDefaults
import com.kinetix3d.ui.inspector.ColorWheelsSection
import com.kinetix3d.ui.inspector.FxTabExtras
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-052 WS-2: FX stack, color wheels and FX tab extras responsive/a11y hardening. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task052FxColorInspectorsHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    private val wheels =
        listOf(
            ColorWheelDefaults.lift,
            ColorWheelDefaults.gamma,
            ColorWheelDefaults.gain,
        )

    private fun narrow(
        fontScale: Float = 2f,
        content: @Composable () -> Unit,
    ) {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Box(Modifier.width(360.dp)) { content() }
                }
            }
        }
    }

    private fun newHolder(): StudioStateHolder = StudioStateHolder(demoProjectState())

    private fun clipGraph(
        holder: StudioStateHolder,
        clipId: String = "Winter Olympics",
    ): NodeGraph =
        holder.timeline.demoState
            .activeComposition()
            .clips
            .getValue(clipId)
            .nodeGraph

    private fun setFxPanel(holder: StudioStateHolder) {
        val graph = clipGraph(holder)
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
                }
            }
        }
    }

    // ---- 1. ClipFxStackPanel ----------------------------------------------

    @Test
    fun `fx stack header is a heading and keeps the six dp start padding`() {
        val holder = newHolder()
        setFxPanel(holder)
        rule.onNode(hasText("FX Stack", substring = true) and isHeading()).assertExists()
        assertEquals(6.dp, ClipFxStackTitleStartPadding)
    }

    @Test
    fun `add effect keeps the compact target and grows with large touch targets`() {
        var large by mutableStateOf(false)
        val holder = newHolder()
        val graph = clipGraph(holder)
        rule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
            }
        }
        val add = rule.onNodeWithContentDescription("+ Add Effect")
        add.assertHeightIsAtLeast(36.dp)
        assertTrue(runCatching { add.assertHeightIsAtLeast(48.dp) }.isFailure)
        rule.runOnIdle { large = true }
        add.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `narrow two x font scale wraps the toolbar`() {
        val holder = newHolder()
        val graph = clipGraph(holder)
        narrow {
            ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
        }
        rule.onNodeWithContentDescription("+ Add Effect").assertExists()
        rule.onNodeWithText("+ Add Effect").assertExists()
        rule.onNodeWithText("+ Text").assertExists()
        rule.onNodeWithContentDescription("Copy FX").assertExists()
        rule.onNodeWithContentDescription("Paste FX").assertExists()
    }

    @Test
    fun `copy and paste fx emit polite feedback that auto clears`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        holder.timeline.updateClipNodeGraph("Winter Olympics", demoKernelGraph(listOf("glitch")), "fx added")
        setFxPanel(holder)
        rule.onNodeWithContentDescription("Copy FX").performClick()
        val copied = rule.onNodeWithText("Copied", substring = true).fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            copied.config[SemanticsProperties.LiveRegion],
        )
        rule.runOnIdle {
            holder.timeline.updateClipNodeGraph("Winter Olympics", NodeGraph(), "cleared")
        }
        rule.onNodeWithContentDescription("Paste FX").performClick()
        rule.onNodeWithText("Pasted FX").assertExists()
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Pasted FX").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `locked track exposes Locked and blocks paste and blend mutation`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        holder.timeline.toggleTrackLock("V1")
        setFxPanel(holder)
        rule.onNode(hasStateDescription("Locked")).assertExists()
        rule.onNodeWithContentDescription("Paste FX").performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithText("Blend Mode").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Blend mode: Screen").performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithText("Blend: Screen").assertDoesNotExist()
    }

    @Test
    fun `blend mode chip updates the blend and emits feedback`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        setFxPanel(holder)
        rule.onNodeWithText("Blend Mode").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Blend mode: Screen").performScrollTo().performClick()
        rule.onNodeWithText("Blend: Screen").assertExists()
        assertEquals(
            com.kinetix3d.model.BlendMode.SCREEN,
            holder.timeline.demoState
                .activeComposition()
                .clips
                .getValue("Winter Olympics")
                .blendMode,
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape keeps fx stack and blend mode scroll reachable`() {
        setFxPanel(newHolder())
        rule.onNodeWithText("FX Stack", substring = true).assertExists()
        rule.onNodeWithText("Blend Mode").performScrollTo().assertExists()
    }

    // ---- 2. ColorWheelsSection --------------------------------------------

    private fun setWheels(
        initialWheelIndex: Int = 1,
        isLocked: Boolean = false,
        onLockedAttempt: () -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ColorWheelsSection(
                        nodeId = "wheel-node",
                        wheels = wheels,
                        initialWheelIndex = initialWheelIndex,
                        isLocked = isLocked,
                        onLockedAttempt = onLockedAttempt,
                    )
                }
            }
        }
    }

    @Test
    fun `one x exposes a zero chrome Color Wheels heading`() {
        setWheels()
        rule.onNode(hasContentDescription("Color Wheels") and isHeading()).assertExists()
        rule.onNodeWithText("Color Wheels").assertDoesNotExist()
    }

    @Test
    fun `two x renders the Color Wheels header and active wheel status`() {
        narrow {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                ColorWheelsSection(nodeId = "wheel-node", wheels = wheels)
            }
        }
        rule.onNode(hasText("Color Wheels") and isHeading()).assertIsDisplayed()
        rule.onNodeWithText("Gamma · Active").assertIsDisplayed()
    }

    @Test
    fun `two x segmented bar keeps all wheels on screen with 48dp targets`() {
        narrow {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                ColorWheelsSection(nodeId = "wheel-node", wheels = wheels, minTouchTarget = 48.dp)
            }
        }
        listOf("Lift", "Gamma", "Gain").forEach { label ->
            rule.onNodeWithText(label).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun `locked wheel exposes Locked and blocks the reset action`() {
        var lockedAttempts = 0
        setWheels(initialWheelIndex = 0, isLocked = true, onLockedAttempt = { lockedAttempts++ })
        rule.onNode(hasContentDescription("Color Wheels") and hasStateDescription("Locked")).assertExists()
        val wheel = rule.onNodeWithTag("color_wheel_lift").fetchSemanticsNode()
        assertEquals("Locked", wheel.config[SemanticsProperties.StateDescription])
        rule.runOnIdle {
            wheel.config[SemanticsActions.CustomActions].first { it.label == "Reset lift" }.action()
        }
        assertEquals(1, lockedAttempts)
        rule.onNodeWithText("Lift wheel reset").assertDoesNotExist()
    }

    @Test
    fun `master reset emits polite feedback that auto clears`() {
        setWheels()
        rule.onNodeWithContentDescription("Reset Gamma Master").performScrollTo().performClick()
        val feedback = rule.onNodeWithText("Gamma wheel reset").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            feedback.config[SemanticsProperties.LiveRegion],
        )
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Gamma wheel reset").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `readout row stays finite at two x font scale`() {
        narrow {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                ColorWheelsSection(nodeId = "wheel-node", wheels = wheels)
            }
        }
        rule.onNodeWithTag("color_wheel_readout_gamma").assertExists()
        rule.onNodeWithText("R").assertExists()
        rule.onNodeWithText("G").assertExists()
        rule.onNodeWithText("B").assertExists()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape uses the 112dp wheel`() {
        setWheels()
        rule.onNodeWithTag("color_wheel_gamma").assertWidthIsEqualTo(112.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h600dp-420dpi")
    fun `wide screen renders the switcher canvas and master slider`() {
        setWheels()
        listOf("Lift", "Gamma", "Gain").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNodeWithTag("color_wheel_gamma").assertExists()
        rule.onNodeWithContentDescription("Reset Gamma Master").assertExists()
    }

    // ---- 3. FxTabExtras ----------------------------------------------------

    private fun setExtras(
        holder: StudioStateHolder = newHolder(),
        minTouchTarget: androidx.compose.ui.unit.Dp = 48.dp,
    ) {
        val graph = clipGraph(holder)
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    FxTabExtras(
                        holder = holder,
                        effectiveNodeGraph = graph,
                        activeClipProvider = { null },
                        layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                        minTouchTarget = minTouchTarget,
                    )
                }
            }
        }
    }

    @Test
    fun `narrow two x font scale wraps the trackpad and presets pills`() {
        val holder = newHolder()
        val graph = clipGraph(holder)
        narrow {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                FxTabExtras(
                    holder = holder,
                    effectiveNodeGraph = graph,
                    activeClipProvider = { null },
                    layoutMode = StudioLayoutMode.COMPACT_PORTRAIT,
                    minTouchTarget = 48.dp,
                )
            }
        }
        rule.onNodeWithContentDescription("Open OmniTrackpad").assertExists()
        rule.onNodeWithContentDescription("Open Presets").assertExists()
    }

    @Test
    fun `timing card heading and expand collapse state`() {
        setExtras()
        rule.onNode(hasText("Clip Timing & Transition", substring = true) and isHeading()).assertExists()
        val header = rule.onNode(hasContentDescription("Clip timing and transition", substring = true))
        header.performScrollTo()
        assertEquals("Collapsed", header.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        header.performClick()
        assertEquals(
            "Expanded",
            rule
                .onNode(hasContentDescription("Clip timing and transition", substring = true))
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
    }

    @Test
    fun `reverse chip emits polite feedback that auto clears`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        setExtras(holder)
        rule
            .onNode(
                hasContentDescription("Clip timing and transition", substring = true),
            ).performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Reverse clip playback").performScrollTo().performClick()
        val feedback = rule.onNodeWithText("Clip playback toggled").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            feedback.config[SemanticsProperties.LiveRegion],
        )
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Clip playback toggled").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `freeze frame chip emits polite feedback`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        setExtras(holder)
        rule
            .onNode(
                hasContentDescription("Clip timing and transition", substring = true),
            ).performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Insert freeze frame").performScrollTo().performClick()
        rule.onNodeWithText("Freeze frame inserted").assertExists()
    }

    @Test
    fun `locked timing card guards reverse and freeze`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        holder.timeline.toggleTrackLock("V1")
        setExtras(holder)
        assertTrue(rule.onAllNodes(hasStateDescription("Locked")).fetchSemanticsNodes().isNotEmpty())
        rule
            .onNode(
                hasContentDescription("Clip timing and transition", substring = true),
            ).performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Reverse clip playback").performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithContentDescription("Insert freeze frame").performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithText("Clip playback toggled").assertDoesNotExist()
        rule.onNodeWithText("Freeze frame inserted").assertDoesNotExist()
    }

    @Test
    fun `locked transition chip posts the unlock banner without feedback`() {
        val holder = newHolder()
        holder.timeline.commitMove("Logo", 6_000_000L)
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        holder.timeline.toggleTrackLock("V2")
        setExtras(holder)
        rule
            .onNode(
                hasContentDescription("Clip timing and transition", substring = true),
            ).performScrollTo()
            .performClick()
        val chip = rule.onAllNodes(hasContentDescription("Transition:", substring = true)).onFirst()
        chip.performScrollTo().performClick()
        assertEquals("Unlock track to edit", holder.statusBannerEventState.value?.message)
        rule.onNodeWithText("Transition: ${BuiltInTransitions.all.first().name}").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape keeps timing controls reachable`() {
        val holder = newHolder()
        holder.timeline.selectedClipIdState.value = "Winter Olympics"
        setExtras(holder)
        rule.onNodeWithContentDescription("Open OmniTrackpad").assertExists()
        rule.onNodeWithContentDescription("Open Presets").assertExists()
        rule
            .onNode(
                hasContentDescription("Clip timing and transition", substring = true),
            ).performScrollTo()
            .performClick()
        rule.onNodeWithContentDescription("Reverse clip playback").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Insert freeze frame").performScrollTo().assertExists()
    }
}
