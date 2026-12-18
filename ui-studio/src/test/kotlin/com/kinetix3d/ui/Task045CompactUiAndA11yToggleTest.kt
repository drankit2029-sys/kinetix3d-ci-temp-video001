package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.state.StudioPreferencesBackend
import com.kinetix3d.ui.state.StudioPreferencesStore
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.studioTouchTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task045CompactUiAndA11yToggleTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeBackend : StudioPreferencesBackend {
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()

        override fun getString(key: String): String? = strings[key]

        override fun putString(
            key: String,
            value: String,
        ) {
            strings[key] = value
        }

        override fun getBooleanOrNull(key: String): Boolean? = booleans[key]

        override fun putBoolean(
            key: String,
            value: Boolean,
        ) {
            booleans[key] = value
        }

        override fun remove(key: String) {
            strings.remove(key)
            booleans.remove(key)
        }
    }

    @Test
    fun largeTouchTargetsPrefsDefaultToFalseAndRoundTrip() =
        runBlocking {
            val backend = FakeBackend()
            val store = StudioPreferencesStore(backend, kotlinx.coroutines.Dispatchers.Unconfined)
            assertFalse(store.readLargeTouchTargets())
            assertFalse(store.loadLargeTouchTargets())
            store.setLargeTouchTargets(true)
            assertTrue(store.loadLargeTouchTargets())
            store.setLargeTouchTargets(false)
            assertFalse(store.loadLargeTouchTargets())
            assertEquals(StudioPreferencesStore.KEY_LARGE_TOUCH_TARGETS, "large_touch_targets")
        }

    @Test
    fun themeLocalDefaultsToCompact() {
        var seen: Boolean? = null
        var target: androidx.compose.ui.unit.Dp? = null
        composeRule.setContent {
            KinetixTheme {
                seen = LocalLargeTouchTargets.current
                target = studioTouchTarget(32.dp)
            }
        }
        composeRule.waitForIdle()
        assertEquals(false, seen)
        assertEquals(32.dp, target)
    }

    @Test
    fun themeLocalOptInReturns48() {
        var seen: Boolean? = null
        var target: androidx.compose.ui.unit.Dp? = null
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = true) {
                seen = LocalLargeTouchTargets.current
                target = studioTouchTarget(32.dp)
            }
        }
        composeRule.waitForIdle()
        assertEquals(true, seen)
        assertEquals(48.dp, target)
    }

    @Test
    fun appearanceCardShowsCompactSubtitleByDefault() {
        composeRule.setContent { KinetixTheme { appearanceCard(large = false) } }
        composeRule.onNodeWithText("Large touch targets (48dp)").assertExists()
        composeRule.onNodeWithText("Compact studio controls (Default)").assertExists()
    }

    @Test
    fun appearanceCardShowsAccessibilitySubtitleWhenEnabled() {
        composeRule.setContent { KinetixTheme { appearanceCard(large = true) } }
        composeRule.onNodeWithText("48dp minimum targets (Accessibility)").assertExists()
    }

    @Test
    fun landscapeSubBarCompactDefaultVs48() {
        var large by mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                Box(Modifier.requiredSize(1000.dp, 412.dp)) {
                    PhoneLandscapeSplitLayout(
                        splitFractionState = remember { mutableFloatStateOf(0.6f) },
                        onSplitFractionChange = {},
                        onResetSplitFraction = {},
                        activeSegment = LandscapeRightSegment.FX_COLOR,
                        onSelectSegment = {},
                        previewSlot = { _ -> },
                        timelineSlot = { _ -> },
                        fxInspectorSlot = { _ -> },
                        audioMixerSlot = { _ -> },
                        topBarSlot = { _ -> },
                    )
                }
            }
        }
        val menu = composeRule.onNodeWithContentDescription("Pane menu")
        menu.assertHeightIsAtLeast(32.dp)
        assertTrue(runCatching { menu.assertHeightIsAtLeast(48.dp) }.isFailure)
        composeRule.runOnIdle { large = true }
        menu.assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun clipFxIconButtonsCompactDefaultVs48() {
        var large by mutableStateOf(false)
        val holder = StudioStateHolder(demoProjectState())
        val graph =
            holder.timeline.demoState
                .activeComposition()
                .clips.values
                .first()
                .nodeGraph
        composeRule.setContent {
            KinetixTheme(largeTouchTargets = large) {
                Box(Modifier.requiredSize(400.dp, 480.dp)) {
                    ClipFxStackPanel(holder = holder, effectiveNodeGraph = graph, activeClipProvider = { null })
                }
            }
        }
        val add = composeRule.onNodeWithContentDescription("+ Add Effect")
        add.assertHeightIsAtLeast(36.dp)
        assertTrue(runCatching { add.assertHeightIsAtLeast(48.dp) }.isFailure)
        composeRule.runOnIdle { large = true }
        add.assertHeightIsAtLeast(48.dp)
    }

    @androidx.compose.runtime.Composable
    private fun appearanceCard(large: Boolean) {
        com.kinetix3d.ui.AppearanceSettingsCard(
            themeId = com.kinetix3d.ui.theme.StudioThemeId.OBSIDIAN_PRO,
            onSelectTheme = {},
            reduceMotionOverride = null,
            onSetReduceMotionOverride = {},
            largeTouchTargets = large,
            onSetLargeTouchTargets = {},
        )
    }
}
