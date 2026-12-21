package com.kinetix3d.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.ui.inspector.PreCompInspectorCard
import com.kinetix3d.ui.state.PreCompCrumb
import com.kinetix3d.ui.state.PreCompNavResult
import com.kinetix3d.ui.state.PreCompNavigationState
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.timeline.PreCompBreadcrumbBar
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * TASK-061 WS-2: navigation stack, breadcrumb bar and pre-comp inspector card
 * (semantics-only Compose tests, no goldens recorded).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task061PreCompUiAndNavTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun project(
        vararg comps: Pair<String, String>,
        active: String,
    ): ProjectState {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        var compositions = persistentMapOf<String, CompositionGraph>()
        comps.forEach { (id, name) ->
            compositions =
                compositions.put(
                    id,
                    CompositionGraph(compositionId = id, name = name, settings = settings),
                )
        }
        return ProjectState(
            projectId = "test",
            settings = settings,
            compositions = compositions,
            activeCompId = active,
        )
    }

    private fun crumbs(count: Int): List<PreCompCrumb> =
        List(count) { index -> PreCompCrumb("comp-$index", "Composition $index") }

    private fun mountBreadcrumb(
        entries: List<PreCompCrumb>,
        scrollState: ScrollState = ScrollState(0),
        largeTouchTargets: Boolean = false,
        fontScale: Float = 1f,
        rtl: Boolean = false,
        onBackClick: () -> Unit = {},
        onCrumbClick: (Int) -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = largeTouchTargets) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    PreCompBreadcrumbBar(
                        entries = entries,
                        onBackClick = onBackClick,
                        onCrumbClick = onCrumbClick,
                        modifier = Modifier.fillMaxWidth(),
                        scrollState = scrollState,
                    )
                }
            }
        }
    }

    private fun mountCard(
        clipId: String = "clip-1",
        targetCompId: String = "comp-sub",
        targetCompName: String? = "Sub Comp",
        nestedClipCount: Int = 3,
        durationUs: Long = 3_723_456L,
        nestingDepth: Int = 2,
        collapseTransformations: Boolean = false,
        isTargetMissing: Boolean = false,
        cycleOrDepthWarning: String? = null,
        isLocked: Boolean = false,
        onToggleCollapse: (Boolean) -> Unit = {},
        onEnterSubComp: () -> Unit = {},
        onUnpackPreComp: () -> Unit = {},
        onLockedAttempt: () -> Unit = {},
        onRemoveClip: (() -> Unit)? = null,
        enableScroll: Boolean = true,
        largeTouchTargets: Boolean = false,
        fontScale: Float = 1f,
        outerScroll: Boolean = false,
    ) {
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = largeTouchTargets) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .then(
                                    if (outerScroll) {
                                        Modifier.verticalScroll(rememberScrollState())
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        PreCompInspectorCard(
                            clipId = clipId,
                            targetCompId = targetCompId,
                            targetCompName = targetCompName,
                            nestedClipCount = nestedClipCount,
                            durationUs = durationUs,
                            nestingDepth = nestingDepth,
                            collapseTransformations = collapseTransformations,
                            isTargetMissing = isTargetMissing,
                            cycleOrDepthWarning = cycleOrDepthWarning,
                            isLocked = isLocked,
                            onToggleCollapse = onToggleCollapse,
                            onEnterSubComp = onEnterSubComp,
                            onUnpackPreComp = onUnpackPreComp,
                            onLockedAttempt = onLockedAttempt,
                            onRemoveClip = onRemoveClip,
                            enableScroll = enableScroll,
                        )
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.config(): SemanticsConfiguration = fetchSemanticsNode().config

    private fun stateDescriptionOf(tag: String): String? =
        composeRule.onNodeWithTag(tag).config().getOrNull(SemanticsProperties.StateDescription)

    private fun onClickLabelOf(tag: String): String? =
        composeRule
            .onNodeWithTag(tag)
            .config()
            .getOrNull(SemanticsActions.OnClick)
            ?.label

    private fun contentDescriptionsOf(tag: String): List<String> =
        composeRule.onNodeWithTag(tag).config()[SemanticsProperties.ContentDescription]

    private fun textOf(tag: String): String =
        composeRule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .config()[SemanticsProperties.Text]
            .joinToString("") { it.text }

    private fun textLayoutOf(tag: String): TextLayoutResult {
        val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
        val results = mutableListOf<TextLayoutResult>()
        action?.invoke(results)
        return results.firstOrNull() ?: error("no text layout for $tag")
    }

    private fun SemanticsNodeInteraction.assertHeightIsAtMost(max: Dp) {
        val heightPx = fetchSemanticsNode().boundsInRoot.height
        val maxPx = with(composeRule.density) { max.toPx() }
        assertTrue(heightPx <= maxPx + 1f, "height $heightPx px exceeds $maxPx px")
    }

    // ------------------------------------------------------------------
    // PreCompNavigationState
    // ------------------------------------------------------------------

    @Test
    fun `navigation starts at root with depth zero`() {
        val nav = PreCompNavigationState(rootCompId = "root", rootLabel = "Root Comp")
        assertEquals(listOf(PreCompCrumb("root", "Root Comp")), nav.entries)
        assertEquals("root", nav.currentCompId)
        assertFalse(nav.isNested)
        assertEquals(0, nav.depth)
    }

    @Test
    fun `navigation enters sub comp and falls back to comp id for blank label`() {
        val nav = PreCompNavigationState("root")
        val result = nav.enterSubComp("sub", "  ", knownCompIds = setOf("root", "sub"))
        assertEquals(PreCompNavResult.ENTERED, result)
        assertEquals("sub", nav.currentCompId)
        assertTrue(nav.isNested)
        assertEquals(1, nav.depth)
        assertEquals(PreCompCrumb("sub", "sub"), nav.entries.last())
    }

    @Test
    fun `navigation rejects a comp already in the stack`() {
        val nav = PreCompNavigationState("root")
        assertEquals(
            PreCompNavResult.ENTERED,
            nav.enterSubComp("sub", "Sub", knownCompIds = setOf("root", "sub")),
        )
        assertEquals(
            PreCompNavResult.ALREADY_IN_STACK_CYCLE,
            nav.enterSubComp("sub", "Sub", knownCompIds = setOf("root", "sub")),
        )
        assertEquals(2, nav.entries.size)
    }

    @Test
    fun `navigation enforces max depth`() {
        val nav = PreCompNavigationState("root")
        assertEquals(
            PreCompNavResult.ENTERED,
            nav.enterSubComp("a", "A", knownCompIds = setOf("root", "a"), maxDepth = 1),
        )
        assertEquals(
            PreCompNavResult.MAX_DEPTH_EXCEEDED,
            nav.enterSubComp("b", "B", knownCompIds = setOf("root", "a", "b"), maxDepth = 1),
        )
        assertEquals(1, nav.depth)
    }

    @Test
    fun `navigation rejects blank or unknown comp`() {
        val nav = PreCompNavigationState("root")
        assertEquals(PreCompNavResult.MISSING_COMP, nav.enterSubComp(" ", "Blank", knownCompIds = setOf("root")))
        assertEquals(PreCompNavResult.MISSING_COMP, nav.enterSubComp("ghost", "Ghost", knownCompIds = setOf("root")))
        assertEquals(1, nav.entries.size)
    }

    @Test
    fun `navigation pops jumps and resets`() {
        val nav = PreCompNavigationState("root")
        nav.enterSubComp("a", "A", knownCompIds = setOf("root", "a"))
        nav.enterSubComp("b", "B", knownCompIds = setOf("root", "a", "b"))
        assertEquals(2, nav.depth)
        assertFalse(nav.jumpToIndex(2))
        assertTrue(nav.jumpToIndex(0))
        assertEquals(listOf("root"), nav.entries.map { it.compId })
        assertFalse(nav.popToParent())
        nav.enterSubComp("a", "A", knownCompIds = setOf("root", "a"))
        assertTrue(nav.popToParent())
        assertEquals("root", nav.currentCompId)
        nav.resetToRoot("fresh", "Fresh")
        assertEquals(listOf(PreCompCrumb("fresh", "Fresh")), nav.entries)
    }

    @Test
    fun `navigation reconciles with project and prunes missing entries`() {
        val nav = PreCompNavigationState("root", "Root")
        nav.enterSubComp("a", "A", knownCompIds = setOf("root", "a"))
        nav.enterSubComp("b", "B", knownCompIds = setOf("root", "a", "b"))
        nav.reconcileWithProject(
            project("root" to "Root Renamed", "a" to "A Renamed", "other" to "Other", active = "other"),
        )
        assertEquals(
            listOf(PreCompCrumb("root", "Root Renamed"), PreCompCrumb("a", "A Renamed")),
            nav.entries,
        )
        nav.reconcileWithProject(project("other" to "Other", active = "other"))
        assertEquals(listOf(PreCompCrumb("other", "Other")), nav.entries)
    }

    // ------------------------------------------------------------------
    // PreCompBreadcrumbBar
    // ------------------------------------------------------------------

    @Test
    fun `breadcrumb is hidden for a single root entry`() {
        mountBreadcrumb(crumbs(1))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("precomp_back_button").assertDoesNotExist()
    }

    @Test
    fun `breadcrumb active crumb is current and not clickable`() {
        mountBreadcrumb(crumbs(2))
        val active = composeRule.onNodeWithTag("precomp_crumb_1")
        active.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current"))
        active.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))
        assertTrue(contentDescriptionsOf("precomp_crumb_1").contains("Composition 1"))
        composeRule
            .onNodeWithTag("precomp_crumb_0")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun `breadcrumb ancestor crumb and back button invoke callbacks`() {
        var backs = 0
        val crumbClicks = mutableListOf<Int>()
        mountBreadcrumb(crumbs(3), onBackClick = { backs++ }, onCrumbClick = { crumbClicks += it })
        composeRule.onNodeWithTag("precomp_back_button").performClick()
        composeRule.onNodeWithTag("precomp_crumb_0").performSemanticsAction(SemanticsActions.OnClick) { it() }
        composeRule.onNodeWithTag("precomp_crumb_1").performSemanticsAction(SemanticsActions.OnClick) { it() }
        assertEquals(1, backs)
        assertEquals(listOf(0, 1), crumbClicks)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `breadcrumb auto scrolls to active crumb and exposes overflow cues`() {
        val scrollState = ScrollState(0)
        var entries by mutableStateOf(crumbs(5))
        composeRule.setContent {
            KinetixTheme {
                PreCompBreadcrumbBar(
                    entries = entries,
                    onBackClick = {},
                    onCrumbClick = {},
                    scrollState = scrollState,
                )
            }
        }
        composeRule.waitForIdle()
        val prevMax = scrollState.maxValue
        assertTrue(prevMax > 0, "expected overflow at depth 4, maxValue=$prevMax")
        assertEquals(scrollState.maxValue, scrollState.value)
        entries = crumbs(6)
        composeRule.waitForIdle()
        assertTrue(scrollState.value > prevMax, "value=${scrollState.value} prevMax=$prevMax")
        assertEquals(scrollState.maxValue, scrollState.value)
        composeRule.onNodeWithTag("precomp_breadcrumb_overflow_cue").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(44.dp)
        composeRule.runOnIdle { scrollState.dispatchRawDelta(-scrollState.value.toFloat()) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("precomp_breadcrumb_trailing_overflow_cue").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_overflow_cue").assertDoesNotExist()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(44.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `breadcrumb respects large touch targets`() {
        mountBreadcrumb(crumbs(6), largeTouchTargets = true)
        composeRule.onNodeWithTag("precomp_back_button").assertHeightIsEqualTo(48.dp)
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(56.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `breadcrumb survives font scale two`() {
        mountBreadcrumb(crumbs(6), fontScale = 2f)
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(56.dp)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `breadcrumb survives font scale one and a half`() {
        mountBreadcrumb(crumbs(6), fontScale = 1.5f)
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(56.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `breadcrumb renders on compact phone portrait`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(44.dp)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `breadcrumb renders on compact landscape`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(44.dp)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `breadcrumb renders on compact landscape with large touch targets`() {
        mountBreadcrumb(crumbs(6), largeTouchTargets = true)
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(56.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-420dpi")
    fun `breadcrumb renders on wide landscape`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w720dp-h840dp-420dpi")
    fun `breadcrumb renders on small foldable`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `breadcrumb renders on tablet landscape`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-160dpi")
    fun `breadcrumb renders on mid tablet`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `breadcrumb renders on desktop expanded`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-160dpi")
    fun `breadcrumb renders on large desktop`() {
        mountBreadcrumb(crumbs(6))
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `breadcrumb renders rtl with cues back button and ancestor clicks`() {
        val scrollState = ScrollState(0)
        var backs = 0
        val crumbClicks = mutableListOf<Int>()
        mountBreadcrumb(
            crumbs(6),
            scrollState = scrollState,
            rtl = true,
            onBackClick = { backs++ },
            onCrumbClick = { crumbClicks += it },
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("precomp_breadcrumb_overflow_cue").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_back_button").performClick()
        composeRule.runOnIdle { scrollState.dispatchRawDelta(-scrollState.value.toFloat()) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("precomp_breadcrumb_trailing_overflow_cue").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_breadcrumb_overflow_cue").assertDoesNotExist()
        composeRule.onNodeWithTag("precomp_crumb_0").performSemanticsAction(SemanticsActions.OnClick) { it() }
        assertEquals(1, backs)
        assertEquals(listOf(0), crumbClicks)
        composeRule.onNodeWithTag("precomp_breadcrumb_bar").assertHeightIsAtMost(44.dp)
    }

    // ------------------------------------------------------------------
    // PreCompInspectorCard
    // ------------------------------------------------------------------

    @Test
    fun `inspector shows title comp id clip count and depth badge`() {
        mountCard()
        composeRule.onNodeWithText("Sub Comp").assertIsDisplayed()
        composeRule.onNodeWithText("comp-sub").assertIsDisplayed()
        composeRule.onNodeWithText("3 clips").assertIsDisplayed()
        composeRule.onNodeWithText("D2").assertIsDisplayed()
    }

    @Test
    fun `inspector uses singular clip count`() {
        mountCard(nestedClipCount = 1)
        composeRule.onNodeWithText("1 clip").assertIsDisplayed()
    }

    @Test
    fun `inspector formats duration timecode`() {
        mountCard(durationUs = 3_723_456L)
        composeRule.onNodeWithText("00:00:03.723").assertIsDisplayed()
    }

    @Test
    fun `inspector clamps negative duration to zero`() {
        mountCard(durationUs = -5L)
        composeRule.onNodeWithText("00:00:00.000").assertIsDisplayed()
    }

    @Test
    fun `inspector collapse switch exposes semantics and toggles`() {
        var toggles = 0
        var lastToggle: Boolean? = null
        var locked = 0
        mountCard(
            onToggleCollapse = {
                toggles++
                lastToggle = it
            },
            onLockedAttempt = { locked++ },
        )
        assertEquals(listOf("Collapse Transformations"), contentDescriptionsOf("precomp_collapse_switch"))
        assertEquals("Off", stateDescriptionOf("precomp_collapse_switch"))
        composeRule.onNodeWithTag("precomp_collapse_switch").performClick()
        assertEquals(1, toggles)
        assertEquals(true, lastToggle)
        assertEquals(0, locked)
    }

    @Test
    fun `inspector collapse switch reports on state`() {
        mountCard(collapseTransformations = true)
        assertEquals("On", stateDescriptionOf("precomp_collapse_switch"))
    }

    @Test
    fun `inspector enter sub comp fires callback`() {
        var enters = 0
        mountCard(onEnterSubComp = { enters++ })
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().performClick()
        assertEquals(1, enters)
    }

    @Test
    fun `inspector unpack requires two taps`() {
        var unpacks = 0
        mountCard(onUnpackPreComp = { unpacks++ })
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().performClick()
        assertEquals(0, unpacks)
        composeRule.onNodeWithText("Confirm Unpack").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_confirm_button").performClick()
        assertEquals(1, unpacks)
        composeRule.onNodeWithTag("precomp_unpack_button").assertIsDisplayed()
    }

    @Test
    fun `inspector unpack cancel resets without invoking callback`() {
        var unpacks = 0
        mountCard(onUnpackPreComp = { unpacks++ })
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("precomp_unpack_cancel_button").performClick()
        assertEquals(0, unpacks)
        composeRule.onNodeWithTag("precomp_unpack_confirm_button").assertDoesNotExist()
        composeRule.onNodeWithTag("precomp_unpack_button").assertIsDisplayed()
    }

    @Test
    fun `inspector missing target shows warning remove button and disabled actions`() {
        var removed = 0
        var enters = 0
        var unpacks = 0
        mountCard(
            isTargetMissing = true,
            onRemoveClip = { removed++ },
            onEnterSubComp = { enters++ },
            onUnpackPreComp = { unpacks++ },
        )
        composeRule.onNodeWithTag("precomp_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Target composition is missing.").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("precomp_unpack_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("precomp_enter_button").performClick()
        composeRule.onNodeWithTag("precomp_unpack_button").performClick()
        assertEquals(0, enters)
        assertEquals(0, unpacks)
        composeRule.onNodeWithTag("precomp_remove_missing_button").performScrollTo().performClick()
        assertEquals(1, removed)
    }

    @Test
    fun `inspector missing target without remove callback hides remove button`() {
        mountCard(isTargetMissing = true)
        composeRule.onNodeWithTag("precomp_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Target composition is missing.").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_remove_missing_button").assertDoesNotExist()
    }

    @Test
    fun `inspector missing target locked shows unlock guidance`() {
        mountCard(isTargetMissing = true, isLocked = true)
        composeRule
            .onNodeWithText("Target composition is missing. Unlock the track to remove this clip.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_remove_missing_button").assertDoesNotExist()
        composeRule.onNodeWithTag("precomp_unlock_button").assertIsDisplayed()
    }

    @Test
    fun `inspector missing target unlocked never labels switch as request unlock`() {
        mountCard(isTargetMissing = true)
        assertNotEquals("Request unlock", onClickLabelOf("precomp_collapse_switch"))
    }

    @Test
    fun `inspector missing target locked never labels switch as request unlock`() {
        mountCard(isTargetMissing = true, isLocked = true)
        assertNotEquals("Request unlock", onClickLabelOf("precomp_collapse_switch"))
    }

    @Test
    fun `inspector cycle warning disables enter but keeps other actions active`() {
        var toggles = 0
        var enters = 0
        mountCard(
            cycleOrDepthWarning = "Nesting depth exceeded.",
            onToggleCollapse = { toggles++ },
            onEnterSubComp = { enters++ },
        )
        composeRule.onNodeWithTag("precomp_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Nesting depth exceeded.").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("precomp_enter_button").performClick()
        assertEquals(0, enters)
        composeRule.onNodeWithTag("precomp_unpack_button").assertIsEnabled()
        composeRule.onNodeWithTag("precomp_collapse_switch").performClick()
        assertEquals(1, toggles)
    }

    @Test
    fun `inspector locked exposes locked semantics and single unlock button`() {
        mountCard(isLocked = true, collapseTransformations = true)
        assertEquals("Locked", stateDescriptionOf("precomp_inspector_card"))
        assertEquals("Locked", stateDescriptionOf("precomp_unpack_button"))
        composeRule.onNodeWithTag("precomp_unpack_button").assertIsNotEnabled()
        assertEquals("Locked, On", stateDescriptionOf("precomp_collapse_switch"))
        assertEquals("Request unlock", onClickLabelOf("precomp_collapse_switch"))
        composeRule.onNodeWithTag("precomp_collapse_locked_border").assertDoesNotExist()
        assertEquals(
            1,
            composeRule.onAllNodesWithTag("precomp_unlock_button").fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithTag("precomp_unlock_button").assertHeightIsEqualTo(32.dp)
    }

    @Test
    fun `inspector locked unchecked shows border and switch requests unlock`() {
        var locked = 0
        var toggles = 0
        mountCard(
            isLocked = true,
            collapseTransformations = false,
            onLockedAttempt = { locked++ },
            onToggleCollapse = { toggles++ },
        )
        assertEquals("Locked, Off", stateDescriptionOf("precomp_collapse_switch"))
        composeRule.onNodeWithTag("precomp_collapse_locked_border").assertExists()
        composeRule.onNodeWithTag("precomp_collapse_switch").performClick()
        assertEquals(1, locked)
        assertEquals(0, toggles)
        composeRule.onNodeWithTag("precomp_unlock_button").performScrollTo().performClick()
        assertEquals(2, locked)
    }

    @Test
    fun `inspector locked switch still requests unlock with cycle warning`() {
        var locked = 0
        mountCard(
            isLocked = true,
            cycleOrDepthWarning = "Cycle detected.",
            onLockedAttempt = { locked++ },
        )
        composeRule.onNodeWithTag("precomp_collapse_switch").performClick()
        assertEquals(1, locked)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `inspector combined locked missing warning fits without text overflow`() {
        mountCard(
            isLocked = true,
            isTargetMissing = true,
            cycleOrDepthWarning = "Cycle detected.",
            fontScale = 2f,
        )
        val banner = textOf("precomp_warning_banner_text")
        assertTrue(banner.contains("Cycle detected."), banner)
        assertTrue(banner.contains("Target composition is missing. Unlock the track to remove this clip."), banner)
        composeRule.onNodeWithTag("precomp_remove_missing_button").assertDoesNotExist()
        val layout = textLayoutOf("precomp_warning_banner_text")
        assertFalse(layout.didOverflowHeight)
        assertFalse(layout.hasVisualOverflow)
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `inspector unlocked missing worst case is scroll reachable in landscape`() {
        mountCard(isTargetMissing = true, onRemoveClip = {})
        composeRule.onNodeWithTag("precomp_remove_missing_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `inspector locked worst case is scroll reachable in landscape with large targets`() {
        mountCard(
            isLocked = true,
            cycleOrDepthWarning = "Cycle detected.",
            collapseTransformations = true,
            largeTouchTargets = true,
        )
        composeRule.onNodeWithTag("precomp_unlock_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_remove_missing_button").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `inspector stacks actions at narrow phone width with raised font scale`() {
        mountCard(fontScale = 1.15f)
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo()
        val enter = composeRule.onNodeWithTag("precomp_enter_button").getBoundsInRoot()
        val unpack = composeRule.onNodeWithTag("precomp_unpack_button").getBoundsInRoot()
        assertTrue(enter.bottom <= unpack.top, "enter=${enter.bottom} unpack=${unpack.top}")
    }

    @Test
    fun `inspector keeps actions side by side on standard phone width`() {
        mountCard(fontScale = 1.15f)
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo()
        val enter = composeRule.onNodeWithTag("precomp_enter_button").getBoundsInRoot()
        val unpack = composeRule.onNodeWithTag("precomp_unpack_button").getBoundsInRoot()
        assertEquals(enter.top.value, unpack.top.value, 0.5f)
        assertTrue(enter.right <= unpack.left, "enter=${enter.right} unpack=${unpack.left}")
    }

    @Test
    @Config(qualifiers = "w640dp-h320dp-420dpi")
    fun `inspector supports disabled scrolling inside outer scroll container`() {
        mountCard(
            isLocked = true,
            cycleOrDepthWarning = "Cycle detected.",
            enableScroll = false,
            outerScroll = true,
        )
        composeRule.onNodeWithTag("precomp_unlock_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-420dpi")
    fun `inspector renders on compact phone portrait`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w720dp-h840dp-420dpi")
    fun `inspector renders on small foldable`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-420dpi")
    fun `inspector renders on wide landscape`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w840dp-h720dp-420dpi")
    fun `inspector renders on tablet landscape`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-160dpi")
    fun `inspector renders on mid tablet`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-160dpi")
    fun `inspector renders on desktop expanded`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1440dp-h900dp-160dpi")
    fun `inspector renders on large desktop`() {
        mountCard()
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_enter_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `inspector renders on compact portrait with doubled font scale`() {
        mountCard(fontScale = 2f)
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-420dpi")
    fun `inspector renders on compact portrait with font scale one and a half`() {
        mountCard(fontScale = 1.5f)
        composeRule.onNodeWithTag("precomp_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("precomp_unpack_button").performScrollTo().assertIsDisplayed()
    }
}
