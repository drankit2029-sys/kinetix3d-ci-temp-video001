package com.kinetix3d.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioWindowLayoutTest {
    @Test
    fun `classifies phone portrait`() {
        assertEquals(StudioLayoutMode.COMPACT_PORTRAIT, classifyStudioLayout(360, 800))
        assertEquals(StudioLayoutMode.COMPACT_PORTRAIT, classifyStudioLayout(412, 915))
    }

    @Test
    fun `split screen portrait stays compact portrait but uses compact chrome`() {
        val mode = classifyStudioLayout(360, 400)
        assertEquals(StudioLayoutMode.COMPACT_PORTRAIT, mode)
        assertTrue(useCompactTimelineChrome(mode, 400))
        val metrics = studioLayoutMetrics(mode, 400)
        assertTrue(metrics.compactChrome)
        assertEquals(32f, metrics.minTouchTarget.value, 0.01f)
    }

    @Test
    fun `classifies phone landscape`() {
        assertEquals(StudioLayoutMode.COMPACT_LANDSCAPE, classifyStudioLayout(800, 360))
    }

    @Test
    fun `classifies unfolded foldable`() {
        assertEquals(StudioLayoutMode.MEDIUM_FOLDABLE, classifyStudioLayout(673, 841))
    }

    @Test
    fun `classifies tablet desktop`() {
        assertEquals(StudioLayoutMode.EXPANDED_DESKTOP, classifyStudioLayout(1280, 800))
    }

    @Test
    fun `compact landscape track budget fits two tracks`() {
        val metrics = studioLayoutMetrics(StudioLayoutMode.COMPACT_LANDSCAPE, 360)
        // 48% of 360dp = ~173dp total timeline area; 36dp unified bar + 28dp ruler = 64dp chrome
        // leaves >= 109dp, which fits >= 2 * 40dp tracks.
        val timelineHeightDp = 360 * 0.48f
        val tracksViewport = timelineHeightDp - 36f - metrics.timelineRulerHeight.value
        assertTrue("tracks viewport should fit >=2 tracks", tracksViewport >= metrics.timelineTrackHeight.value * 2f)
    }

    @Test
    fun `touch targets meet minimums`() {
        val landscape = studioLayoutMetrics(StudioLayoutMode.COMPACT_LANDSCAPE, 360)
        val portrait = studioLayoutMetrics(StudioLayoutMode.COMPACT_PORTRAIT, 800)
        val foldable = studioLayoutMetrics(StudioLayoutMode.MEDIUM_FOLDABLE, 841)
        val desktop = studioLayoutMetrics(StudioLayoutMode.EXPANDED_DESKTOP, 800)

        assertEquals(32f, landscape.minTouchTarget.value, 0.01f)
        assertEquals(44f, portrait.minTouchTarget.value, 0.01f)
        assertEquals(44f, foldable.minTouchTarget.value, 0.01f)
        assertEquals(44f, desktop.minTouchTarget.value, 0.01f)
        assertTrue(landscape.compactChrome)
        assertFalse(portrait.compactChrome)
    }

    @Test
    fun `useCompactTimelineChrome covers compact portrait split screen`() {
        assertTrue(useCompactTimelineChrome(StudioLayoutMode.COMPACT_LANDSCAPE, 360))
        assertTrue(useCompactTimelineChrome(StudioLayoutMode.COMPACT_PORTRAIT, 400))
        assertFalse(useCompactTimelineChrome(StudioLayoutMode.COMPACT_PORTRAIT, 800))
        assertFalse(useCompactTimelineChrome(StudioLayoutMode.MEDIUM_FOLDABLE, 841))
        assertFalse(useCompactTimelineChrome(StudioLayoutMode.EXPANDED_DESKTOP, 800))
    }

    @Test
    fun `focus modes are available`() {
        assertEquals(4, StudioFocusMode.entries.size)
        assertEquals(StudioFocusMode.BALANCED, StudioFocusMode.valueOf("BALANCED"))
        assertEquals(StudioFocusMode.FOCUS_TIMELINE, StudioFocusMode.valueOf("FOCUS_TIMELINE"))
        assertEquals(StudioFocusMode.FOCUS_PREVIEW, StudioFocusMode.valueOf("FOCUS_PREVIEW"))
        assertEquals(StudioFocusMode.FOCUS_DECK, StudioFocusMode.valueOf("FOCUS_DECK"))
    }

    @Test
    fun `classifies all six form factor buckets`() {
        assertEquals(StudioFormFactor.COMPACT_PORTRAIT, classifyStudioFormFactor(320, 568))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(412, 915))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(800, 360))
        assertEquals(StudioFormFactor.FOLDABLE_UNFOLDED, classifyStudioFormFactor(673, 841))
        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(1280, 800))
        assertEquals(StudioFormFactor.DESKTOP_EXPANDED, classifyStudioFormFactor(1600, 900))
        assertEquals(6, StudioFormFactor.entries.size)
    }

    @Test
    fun `classifier has zero width height gaps`() {
        val seen = mutableSetOf<StudioFormFactor>()
        for (w in 200..1600 step 8) {
            for (h in 200..1200 step 8) {
                val factor = classifyStudioFormFactor(w, h)
                seen += factor
                // Every window maps to exactly one bucket and legacy routing stays total.
                assertEquals(factor, classifyStudioFormFactor(w, h, safeHeightDp = h))
                assertTrue(factor.toLegacyLayoutMode() in StudioLayoutMode.entries)
            }
        }
        assertEquals(StudioFormFactor.entries.toSet(), seen)
    }

    @Test
    fun `safe height under 434 falls back to compact portrait`() {
        assertEquals(StudioFormFactor.COMPACT_PORTRAIT, classifyStudioFormFactor(412, 915, safeHeightDp = 433))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(412, 915, safeHeightDp = 434))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(360, 800))
    }

    @Test
    fun `phone landscape covers 480 plus widths by sub 480 heights`() {
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(560, 340))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(700, 400))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(839, 479))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(915, 412))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(559, 400))
        assertEquals(StudioFormFactor.COMPACT_PORTRAIT, classifyStudioFormFactor(400, 400))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(560, 480))
        assertEquals(StudioFormFactor.STANDARD_PORTRAIT, classifyStudioFormFactor(360, 780))
        assertEquals(StudioFormFactor.PHONE_LANDSCAPE, classifyStudioFormFactor(540, 360))
        assertEquals(StudioFormFactor.TABLET_LANDSCAPE, classifyStudioFormFactor(900, 490))
    }

    @Test
    fun `legacy layout mode is always derived from the form factor classifier`() {
        for (w in 200..1700 step 7) {
            for (h in 200..1300 step 7) {
                assertEquals(
                    "parity broken at ${w}x$h",
                    classifyStudioFormFactor(w, h).toLegacyLayoutMode(),
                    classifyStudioLayout(w, h),
                )
            }
        }
    }

    @Test
    fun `track height is 44 on compact portrait and 48 elsewhere`() {
        assertEquals(44f, StudioFormFactor.COMPACT_PORTRAIT.timelineTrackHeightDp.value, 0.01f)
        StudioFormFactor.entries.filter { it != StudioFormFactor.COMPACT_PORTRAIT }.forEach {
            assertEquals("$it track height", 48f, it.timelineTrackHeightDp.value, 0.01f)
        }
        assertEquals(28f, StudioFormFactor.COMPACT_PORTRAIT.paneSubBarHeightDp.value, 0.01f)
        assertEquals(36f, StudioFormFactor.PHONE_LANDSCAPE.paneSubBarHeightDp.value, 0.01f)
    }

    @Test
    fun `min touch target is 36 on phones and 48 on foldable plus`() {
        assertEquals(36f, StudioFormFactor.COMPACT_PORTRAIT.minTouchTargetDp.value, 0.01f)
        assertEquals(36f, StudioFormFactor.PHONE_LANDSCAPE.minTouchTargetDp.value, 0.01f)
        assertEquals(48f, StudioFormFactor.STANDARD_PORTRAIT.minTouchTargetDp.value, 0.01f)
        assertEquals(48f, StudioFormFactor.FOLDABLE_UNFOLDED.minTouchTargetDp.value, 0.01f)
        assertEquals(48f, StudioFormFactor.TABLET_LANDSCAPE.minTouchTargetDp.value, 0.01f)
        assertEquals(48f, StudioFormFactor.DESKTOP_EXPANDED.minTouchTargetDp.value, 0.01f)
    }
}
