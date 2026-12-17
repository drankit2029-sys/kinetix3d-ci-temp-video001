package com.kinetix3d.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.state.PlaybackCoordinator
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.state.resolveAudioMasterPositionUs
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-031 WS-2: EOF-resume playback consistency + secondary sheet compact-landscape/48dp a11y. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-420dpi")
class Task031PlaybackAndSheetA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun heightPx(tag: String): Int {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return node.size.height
    }

    private fun dpPx(dp: Int): Int = with(composeRule.density) { dp.dp.roundToPx() }

    @Composable
    private fun PresetHost(layoutMode: StudioLayoutMode) {
        val holder = remember { StudioStateHolder(demoProjectState()) }
        KinetixTheme {
            PresetManagerOverlayHost(
                layoutMode = layoutMode,
                show = true,
                onDismiss = {},
                holder = holder,
                nodeGraph = holder.nodeGraph,
                activeClipProvider = { null },
            )
        }
    }

    @Composable
    private fun StarterHost() {
        KinetixTheme {
            StarterTemplateGallerySheet(visible = true, onSelectTemplate = {}, onDismiss = {})
        }
    }

    // ---- 3.1 PlaybackCoordinator EOF-resume consistency ----

    @Test
    fun `tick loop resets EOF playhead and does not re-park on null audio`() {
        val playhead = mutableLongStateOf(1_000_000L)
        val coordinator = PlaybackCoordinator(playhead, durationUs = 1_000_000L, frameRate = 60.0)
        coordinator.updateTimeline(1_000_000L, 60.0)
        val observed = mutableListOf<Long>()
        var playing = true
        var frames = 0L
        val frameClock =
            object : MonotonicFrameClock {
                var nowNanos = 0L

                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    if (frames == 0L) nowNanos = System.nanoTime()
                    frames += 1
                    nowNanos += 16_666_667L
                    observed += playhead.longValue
                    return onFrame(nowNanos)
                }
            }
        runBlocking {
            withContext(frameClock) {
                coordinator.runPlaybackTickLoop(
                    isPlaying = { playing },
                    stop = { playing = false },
                    playheadUs = { playhead.longValue },
                    // Inactive / seek-pending audio: the wall clock must stay the master.
                    audioPositionUs = { null },
                )
            }
        }
        assertEquals(0L, observed.first(), "EOF resume must reset the playhead before the first frame")
        assertTrue(observed.zipWithNext().all { (a, b) -> b > a }, "playhead must advance smoothly: $observed")
        assertTrue(observed.size >= 30, "must not re-park on the initial null-audio frames: ${observed.size}")
        assertEquals(1_000_000L, playhead.longValue)
    }

    @Test
    fun `audio master position is gated by active transport and seek-pending null`() {
        assertNull(resolveAudioMasterPositionUs(isActive = false) { 42L })
        assertNull(resolveAudioMasterPositionUs(isActive = true) { null })
        assertEquals(42L, resolveAudioMasterPositionUs(isActive = true) { 42L })
        // audioPositionUs stays consistent: no playback -> null, never a stale position.
        assertNull(PlaybackCoordinator(durationUs = 1_000_000L).audioPositionUs(null))
    }

    // ---- 3.2 PresetManagerOverlayHost compact-landscape + 48dp ----

    @Test
    @Config(qualifiers = "w640dp-h320dp")
    fun `preset manager compact landscape uses 075 budget and keeps outer controls 48dp`() {
        composeRule.setContent { PresetHost(StudioLayoutMode.COMPACT_LANDSCAPE) }
        val bodyHeight = heightPx("sheet_preset_manager")
        // 0.55f capped the body at ~106.dp; the 0.75f budget reaches ~170.dp (<= 240.dp).
        assertTrue(bodyHeight in dpPx(140)..dpPx(240), "body must use the 0.75f sheet budget: ${bodyHeight}px")
        composeRule.onNodeWithText("Share / Import Card").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription("Close presets").assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp")
    fun `preset manager tablet dialog close is 48dp on both axes`() {
        composeRule.setContent { PresetHost(StudioLayoutMode.EXPANDED_DESKTOP) }
        composeRule.onNodeWithTag("sheet_preset_manager").assertExists()
        composeRule.onNodeWithText("Close").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w674dp-h841dp")
    fun `preset manager foldable dialog close is 48dp on both axes`() {
        composeRule.setContent { PresetHost(StudioLayoutMode.MEDIUM_FOLDABLE) }
        composeRule.onNodeWithText("Close").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w720dp-h640dp")
    fun `preset manager wide foldable dialog close is 48dp on both axes`() {
        composeRule.setContent { PresetHost(StudioLayoutMode.MEDIUM_FOLDABLE) }
        composeRule.onNodeWithText("Close").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }

    // ---- 3.2 StarterTemplateGallerySheet compact-landscape + 48dp ----

    @Test
    @Config(qualifiers = "w640dp-h320dp")
    fun `starter templates compact landscape expands to 075 and keeps use template 48dp`() {
        composeRule.setContent { StarterHost() }
        val sheetHeight = heightPx("sheet_starter_templates")
        assertTrue(sheetHeight > dpPx(176) && sheetHeight <= dpPx(240), "expected the 0.75f budget: ${sheetHeight}px")
        composeRule.onAllNodesWithText("Use Template")[0].performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `starter templates portrait keeps the 055 cap and 48dp use template`() {
        composeRule.setContent { StarterHost() }
        val sheetHeight = heightPx("sheet_starter_templates")
        assertTrue(sheetHeight <= dpPx(503), "portrait must stay within the 0.55f cap: ${sheetHeight}px")
        composeRule.onAllNodesWithText("Use Template")[0].performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w720dp-h640dp")
    fun `starter templates foldable keeps the 055 cap and 48dp use template`() {
        composeRule.setContent { StarterHost() }
        val sheetHeight = heightPx("sheet_starter_templates")
        assertTrue(sheetHeight <= dpPx(352), "the 0.55f cap must hold at 640dp height: ${sheetHeight}px")
        composeRule.onAllNodesWithText("Use Template")[0].performScrollTo().assertHeightIsAtLeast(48.dp)
    }
}
