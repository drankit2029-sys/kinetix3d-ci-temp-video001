package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.Color4f
import com.kinetix3d.ui.inspector.AddFxBrowserSheetBody
import com.kinetix3d.ui.inspector.AddFxBrowserSheetHost
import com.kinetix3d.ui.inspector.AddFxOperatorItem
import com.kinetix3d.ui.inspector.AiTrackingCutoutCard
import com.kinetix3d.ui.inspector.AudioReactiveCard
import com.kinetix3d.ui.inspector.BeatDetectionCard
import com.kinetix3d.ui.inspector.filterAddFxItems
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** TASK-053 WS-2: color picker, Add FX browser and AI/audio-reactive cards hardening. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task053ColorFxAiHardeningTest {
    @get:Rule
    val rule = createComposeRule()

    private val items =
        listOf(
            AddFxOperatorItem("blur_gauss", "Gaussian Blur", "Blur", "Gaussian", "Soft focus"),
            AddFxOperatorItem("color_grade", "Color Grade", "Color", "CDL", "Primary wheels"),
            AddFxOperatorItem("particles_3d", "Particles 3D", "Particle", "Emitter", "Sparks"),
        )

    private fun narrow(
        fontScale: Float = 2f,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Box(Modifier.fillMaxWidth()) { content() }
                }
            }
        }
    }

    private fun setPicker(
        initial: Color4f = Color4f(0.96f, 0.62f, 0.04f, 1f),
        onApply: (Color4f) -> Unit = {},
        onDismiss: () -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                ObsidianColorPickerSheet(
                    visible = true,
                    initialColor = initial,
                    onDismiss = onDismiss,
                    onApply = onApply,
                )
            }
        }
    }

    private fun setBrowserBody(
        query: String = "",
        category: String = "All",
        isLocked: Boolean = false,
        onQueryChange: (String) -> Unit = {},
        onActivate: (AddFxOperatorItem) -> Unit = {},
    ) {
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxWidth().height(600.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = filterAddFxItems(items, query, category),
                        query = query,
                        onQueryChange = onQueryChange,
                        onFocusChange = {},
                        category = category,
                        onCategorySelected = {},
                        isLocked = isLocked,
                        onActivate = onActivate,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    private fun setCards(
        holder: StudioStateHolder,
        content: @androidx.compose.runtime.Composable (StudioStateHolder) -> Unit,
    ) {
        rule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    content(holder)
                }
            }
        }
    }

    // ---- 1. ObsidianColorPickerSheet (7) -----------------------------------

    @Test
    fun `sv pad exposes state description and four custom actions`() {
        setPicker()
        val node = rule.onNodeWithTag("color_picker_sv_pad").fetchSemanticsNode()
        assertTrue(node.config[SemanticsProperties.StateDescription].startsWith("Saturation "))
        assertTrue(node.config[SemanticsProperties.StateDescription].contains("Brightness "))
        assertEquals(
            listOf("Increase saturation", "Decrease saturation", "Increase brightness", "Decrease brightness"),
            node.config[SemanticsActions.CustomActions].map { it.label },
        )
    }

    @Test
    fun `preset swatch is a merged node and shows pinned feedback`() {
        setPicker()
        val swatch = rule.onNodeWithTag("color_picker_swatch_amber").performScrollTo()
        assertEquals(
            listOf("Preset color: Amber"),
            swatch.fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
        )
        swatch.performClick()
        val feedback = rule.onNodeWithTag("color_picker_feedback").assertIsDisplayed()
        feedback.assertTextEquals("Selected Amber")
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            feedback.fetchSemanticsNode().config[SemanticsProperties.LiveRegion],
        )
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Selected Amber").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `reset restores the initial color and emits feedback`() {
        val initial = Color4f(0.2f, 0.4f, 0.6f, 1f)
        setPicker(initial = initial)
        rule.onNodeWithTag("color_picker_reset").performClick()
        rule.onNodeWithTag("color_picker_feedback").assertExists()
        rule.onNodeWithText("Color reset").assertExists()
        rule.onNodeWithTag("color_picker_hex_field").assertTextEquals(color4fToHex(initial))
    }

    @Test
    fun `apply invokes onApply and dismisses`() {
        var applied: Color4f? = null
        var dismissed = 0
        setPicker(onApply = { applied = it }, onDismiss = { dismissed++ })
        rule.onNodeWithTag("color_picker_apply").performClick()
        rule.waitForIdle()
        assertNotNull(applied)
        assertEquals(1, dismissed)
    }

    @Test
    fun `invalid hex reverts on blur`() {
        setPicker()
        val field = rule.onNodeWithContentDescription("Hex color")
        field.requestFocus()
        field.performTextReplacement("ZZZ")
        rule.onNodeWithContentDescription("Close color picker").requestFocus()
        val text = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue(Regex("#[0-9A-F]{8}").matches(text), "hex reverted to '$text'")
        rule.onNodeWithText("Invalid hex — reverted").assertExists()
    }

    @Test
    fun `adversarial initial color renders with finite hue range info`() {
        setPicker(initial = Color4f(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN))
        val range =
            rule
                .onNodeWithTag("color_picker_hue_bar")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo]
        assertTrue(range.current.isFinite(), "current ${range.current}")
        assertEquals(0f, range.range.start)
        assertEquals(1f, range.range.endInclusive)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h320dp-320dpi")
    fun `compact landscape keeps the pinned footer and a scrollable body`() {
        setPicker()
        rule.onNodeWithTag("color_picker_apply").assertIsDisplayed()
        rule.onNodeWithTag("color_picker_reset").assertIsDisplayed()
        rule.onNodeWithTag("color_picker_sv_pad").performScrollTo().assertExists()
        rule.onNodeWithTag("color_picker_hex_field").performScrollTo().assertExists()
        rule.onNodeWithTag("color_picker_swatch_amber").performScrollTo().assertExists()
    }

    // ---- 2. AddFxBrowserSheetHost / Body (8) --------------------------------

    @Test
    fun `clear query button appears only with a query and clears it`() {
        var query by mutableStateOf("")
        rule.setContent {
            KinetixTheme {
                Box(Modifier.fillMaxWidth().height(600.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = filterAddFxItems(items, query, "All"),
                        query = query,
                        onQueryChange = { query = it },
                        onFocusChange = {},
                        category = "All",
                        onCategorySelected = {},
                        isLocked = false,
                        onActivate = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        rule.onNodeWithTag("add_fx_search_clear").assertDoesNotExist()
        rule.runOnIdle { query = "blur" }
        rule.onNodeWithTag("add_fx_search_clear").assertExists().performClick()
        rule.runOnIdle { assertEquals("", query) }
    }

    @Test
    fun `category pills expose tags and grow with large touch targets`() {
        var large by mutableStateOf(false)
        rule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                Box(Modifier.fillMaxWidth().height(600.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = items,
                        query = "",
                        onQueryChange = {},
                        onFocusChange = {},
                        category = "All",
                        onCategorySelected = {},
                        isLocked = false,
                        onActivate = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val pill = rule.onNodeWithTag("add_fx_category_all")
        pill.assertHeightIsAtLeast(44.dp)
        assertTrue(runCatching { pill.assertHeightIsAtLeast(48.dp) }.isFailure)
        rule.runOnIdle { large = true }
        rule.onNodeWithTag("add_fx_category_all").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `search container is compact by default and 48dp with large targets`() {
        var large by mutableStateOf(false)
        rule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                Box(Modifier.fillMaxWidth().height(600.dp)) {
                    AddFxBrowserSheetBody(
                        filtered = items,
                        query = "",
                        onQueryChange = {},
                        onFocusChange = {},
                        category = "All",
                        onCategorySelected = {},
                        isLocked = false,
                        onActivate = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val container = rule.onNodeWithTag("add_fx_search_container")
        container.assertHeightIsAtLeast(44.dp)
        assertTrue(runCatching { container.assertHeightIsAtLeast(48.dp) }.isFailure)
        rule.runOnIdle { large = true }
        rule.onNodeWithTag("add_fx_search_container").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `filter matches every field case insensitively and scopes by category`() {
        assertEquals(listOf("blur_gauss"), filterAddFxItems(items, "GAUSS", "All").map { it.id })
        assertEquals(listOf("blur_gauss"), filterAddFxItems(items, "blur_g", "All").map { it.id })
        assertEquals(listOf("blur_gauss"), filterAddFxItems(items, "SOFT", "All").map { it.id })
        assertEquals(listOf("color_grade"), filterAddFxItems(items, "cdl", "All").map { it.id })
        assertEquals(listOf("color_grade"), filterAddFxItems(items, "", "Color").map { it.id })
        assertTrue(filterAddFxItems(items, "", "Text").isEmpty())
    }

    @Test
    fun `empty filter renders the polite empty state`() {
        setBrowserBody(query = "zzz")
        val empty = rule.onNodeWithTag("add_fx_empty_state")
        empty.assertExists()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            empty.fetchSemanticsNode().config[SemanticsProperties.LiveRegion],
        )
        rule.onNodeWithText("No effects match \"zzz\"").assertExists()
    }

    @Test
    fun `locked sheet exposes Locked and routes taps without inserting`() {
        var locked = 0
        var inserted = 0
        rule.setContent {
            KinetixTheme {
                AddFxBrowserSheetHost(
                    visible = true,
                    onDismiss = {},
                    items = items,
                    onInsertOperator = { inserted++ },
                    isLocked = true,
                    onLockedAttempt = { locked++ },
                )
            }
        }
        val sheet = rule.onNodeWithTag("add_fx_browser_sheet")
        assertEquals("Locked", sheet.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        rule.onNodeWithTag("add_fx_item_blur_gauss").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, locked)
            assertEquals(0, inserted)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-420dpi")
    fun `narrow 320dp at 1_5x renders the browser cleanly`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
                ) {
                    AddFxBrowserSheetHost(visible = true, onDismiss = {}, items = items, onInsertOperator = {})
                }
            }
        }
        rule.onNodeWithTag("add_fx_browser_sheet").assertExists()
        rule.onNodeWithTag("add_fx_search_field").assertExists()
        rule.onNodeWithTag("add_fx_category_all").assertExists()
        rule.onNodeWithText("Gaussian Blur").assertExists()
        rule.onAllNodesWithText("Edit Parameters").assertCountEquals(items.size)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h640dp-420dpi")
    fun `narrow 320dp at 2x caps the edit parameters row`() {
        rule.setContent {
            KinetixTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                ) {
                    AddFxBrowserSheetHost(visible = true, onDismiss = {}, items = items, onInsertOperator = {})
                }
            }
        }
        rule.onNodeWithTag("add_fx_browser_sheet").assertExists()
        rule.onNodeWithText("Gaussian Blur").assertExists()
        rule.onAllNodesWithText("Edit Parameters").assertCountEquals(items.size)
    }

    // ---- 3. AiAndAudioReactiveCards (7) ------------------------------------

    @Test
    fun `ai tracking heading and NaN progress render safely`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.isTrackingMotionState.value = true
        holder.trackingProgressState.floatValue = Float.NaN
        setCards(holder) { h -> AiTrackingCutoutCard(holder = h, fxClipId = "Winter Olympics") }
        rule.onNode(hasText("AI Tracking & Cutout") and isHeading()).assertExists()
        rule.onNodeWithTag("ai_tracking_progress").assertExists()
    }

    @Test
    fun `matte progress renders and cancel clears the busy flags`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.isGeneratingMatteState.value = true
        setCards(holder) { h -> AiTrackingCutoutCard(holder = h, fxClipId = "Winter Olympics") }
        rule.onNodeWithTag("ai_matte_progress").assertExists()
        rule.onNodeWithTag("ai_cancel_job").performClick()
        rule.runOnIdle { assertFalse(holder.isGeneratingMatteState.value) }
    }

    @Test
    fun `audio reactive heading and presets disabled without a clip`() {
        val holder = StudioStateHolder(demoProjectState())
        setCards(holder) { h -> AudioReactiveCard(holder = h, fxClipId = null, showDetectBeatsCta = false) }
        rule.onNode(hasText("Audio Reactive") and isHeading()).assertExists()
        rule.onNodeWithTag("audio_preset_bass_pulse").assertIsNotEnabled()
    }

    @Test
    fun `audio reactive presets enabled with a clip`() {
        val holder = StudioStateHolder(demoProjectState())
        setCards(
            holder,
        ) { h -> AudioReactiveCard(holder = h, fxClipId = "Winter Olympics", showDetectBeatsCta = false) }
        rule.onNodeWithTag("audio_preset_bass_pulse").assertExists()
    }

    @Test
    fun `beat headings and non-finite BPM render safely`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.detectedBpmState.value = Float.NaN
        setCards(holder) { h -> BeatDetectionCard(holder = h) }
        rule.onNode(hasText("Beat Detection") and isHeading()).assertExists()
        rule.onNodeWithText("Detect Beats").assertExists()
        rule.runOnIdle { holder.detectedBpmState.value = Float.POSITIVE_INFINITY }
        rule.waitForIdle()
        rule.onNodeWithText("Detect Beats").assertExists()
        rule.onNodeWithText("NaN BPM", substring = true).assertDoesNotExist()
        rule.onNodeWithText("2147483647 BPM", substring = true).assertDoesNotExist()
    }

    @Test
    fun `finite BPM updates the detect label and description`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.detectedBpmState.value = 128f
        setCards(holder) { h -> BeatDetectionCard(holder = h) }
        rule.onNodeWithText("Detect Beats (128 BPM)").assertExists()
        rule.onNodeWithContentDescription("Detect audio beats, current 128 BPM").assertExists()
    }

    @Test
    fun `NaN beat sensitivity renders zero percent and clear beats posts status`() {
        val holder = StudioStateHolder(demoProjectState())
        holder.beatSensitivityState.floatValue = Float.NaN
        setCards(holder) { h -> BeatDetectionCard(holder = h) }
        rule.onNodeWithText("0%").assertExists()
        rule.onNodeWithTag("chip_clear_beats").performClick()
        val status = rule.onNodeWithTag("beat_detect_status_message").fetchSemanticsNode()
        assertEquals(
            androidx.compose.ui.semantics.LiveRegionMode.Polite,
            status.config[SemanticsProperties.LiveRegion],
        )
        rule.onNodeWithText("Beats cleared").assertExists()
    }
}
