package com.kinetix3d.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * TASK-040: reversed ripple-trim source math must saturate on Long overflow
 * and keep sourceOut at least 1 us, matching trimClip's coerceAtLeast(1L).
 */
class Task040ReversedRippleTrimGuardTest {
    @Test
    fun `non positive source out is raised to one microsecond`() {
        assertEquals(0L to 1L, ProjectEditor.clampReversedRippleSourceRange(0L, 0L, 0L))
        assertEquals(0L to 1L, ProjectEditor.clampReversedRippleSourceRange(0L, -5L, 0L))
        assertEquals(0L to 1L, ProjectEditor.clampReversedRippleSourceRange(123L, -5L, Long.MIN_VALUE))
        assertEquals(4L to 5L, ProjectEditor.clampReversedRippleSourceRange(10L, 5L, 0L))
    }

    @Test
    fun `saturating subtraction never wraps on extreme src deltas`() {
        // Long.MIN_VALUE subtraction overflows positive: saturate to MAX, then clamp.
        assertEquals(
            Long.MAX_VALUE - 1L to Long.MAX_VALUE,
            ProjectEditor.clampReversedRippleSourceRange(Long.MAX_VALUE, Long.MAX_VALUE, Long.MIN_VALUE),
        )
        assertEquals(
            99L to 100L,
            ProjectEditor.clampReversedRippleSourceRange(5L, 100L, Long.MIN_VALUE),
        )
        // Long.MAX_VALUE subtraction stays representable here and clamps at 0.
        assertEquals(
            0L to 100L,
            ProjectEditor.clampReversedRippleSourceRange(0L, 100L, Long.MAX_VALUE),
        )
        // Long.MIN_VALUE - Long.MAX_VALUE overflows negative: saturate to MIN, then clamp.
        assertEquals(
            0L to 100L,
            ProjectEditor.clampReversedRippleSourceRange(Long.MIN_VALUE, 100L, Long.MAX_VALUE),
        )
        // Long.MAX_VALUE - (-1) overflows positive.
        assertEquals(
            99L to 100L,
            ProjectEditor.clampReversedRippleSourceRange(Long.MAX_VALUE, 100L, -1L),
        )
    }

    @Test
    fun `plain subtraction shifts the in point within the out bound`() {
        assertEquals(25L to 100L, ProjectEditor.clampReversedRippleSourceRange(50L, 100L, 25L))
        assertEquals(75L to 100L, ProjectEditor.clampReversedRippleSourceRange(50L, 100L, -25L))
        assertEquals(0L to 100L, ProjectEditor.clampReversedRippleSourceRange(50L, 100L, 500L))
    }

    @Test
    fun `ripple trim out on a reversed clip shifts source in and keeps source out`() {
        val extended = ProjectEditor.rippleTrimOut(reversedState(), "v1", 2_500_000L)
        val extendedClip = extended.activeComposition().clips.getValue("v1")
        assertEquals(2_500_000L, extendedClip.timelineOutUs)
        assertEquals(1_500_000L, extendedClip.sourceInUs)
        assertEquals(4_000_000L, extendedClip.sourceOutUs)

        val shrunk = ProjectEditor.rippleTrimOut(reversedState(), "v1", 1_500_000L)
        val shrunkClip = shrunk.activeComposition().clips.getValue("v1")
        assertEquals(1_500_000L, shrunkClip.timelineOutUs)
        assertEquals(2_500_000L, shrunkClip.sourceInUs)
        assertEquals(4_000_000L, shrunkClip.sourceOutUs)
    }

    private fun reversedState(): ProjectState {
        val clip =
            ClipNode(
                clipId = "v1",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 2_000_000L,
                sourceInUs = 2_000_000L,
                sourceOutUs = 4_000_000L,
                reversed = true,
                payload = VideoClipPayload,
            )
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = CompSettings(width = 1920, height = 1080, fps = 30.0),
                tracks = persistentListOf(TrackNode("V1", TrackType.VIDEO)),
                clips = persistentMapOf("v1" to clip),
            )
        return ProjectState(
            projectId = "demo",
            settings = composition.settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }
}
