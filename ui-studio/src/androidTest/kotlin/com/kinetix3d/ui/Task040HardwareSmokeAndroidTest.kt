package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.SafExtractorDataSourcePolicy
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.VideoClipPayload
import com.kinetix3d.render.export.GifLimits
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.round

/**
 * TASK-040 hardware smoke (SM-M366B SDK 37 and AVD): SAF descriptor
 * close-on-bind-failure, non-finite GIF fps fallback and saturating reversed
 * ripple-trim source math. No Compose or UI-test framework is used here; the
 * failure-aware TestWatcher writes files/task040_out/task040_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task040HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task040_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task040_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class FakeAfd {
        var closeCount = 0
            private set

        fun close() {
            closeCount++
        }
    }

    @Test
    fun safAfdClosesOnBindError() {
        val primary = IllegalStateException("corrupt SAF media")
        val failing = FakeAfd()
        val thrown =
            runCatching {
                SafExtractorDataSourcePolicy.bindAfdOrClose(
                    afd = failing,
                    close = {
                        it.close()
                        throw IllegalArgumentException("close failed")
                    },
                ) {
                    throw primary
                }
            }.exceptionOrNull()
        assertSame("primary bind failure must win over a close failure", primary, thrown)
        assertEquals(1, failing.closeCount)

        val bound = FakeAfd()
        val returned =
            SafExtractorDataSourcePolicy.bindAfdOrClose(
                afd = bound,
                close = { it.close() },
            ) { }
        assertSame(bound, returned)
        assertEquals("successful bind must leave the afd open", 0, bound.closeCount)
        verifiedChecks += "saf_afd_closes_on_bind_error"
    }

    @Test
    fun gifNonFiniteFpsIsSafe() {
        // Non-finite fps falls back to the 12 fps default, so its delay must
        // equal the 12 fps delay (and never round a NaN in delayHundredths).
        val fallbackDelay = GifLimits.delayHundredths(12.0)
        for (fps in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            assertEquals("clampFps($fps)", 12.0, GifLimits.clampFps(fps), 0.0)
            assertEquals("delayHundredths($fps)", fallbackDelay, GifLimits.delayHundredths(fps))
            assertEquals("delayHundredths($fps) floor", 8, GifLimits.delayHundredths(fps))
        }
        verifiedChecks += "gif_nan_fps_safe"
    }

    @Test
    fun reversedRippleTrimStaysSafe() {
        assertEquals(0L to 1L, ProjectEditor.clampReversedRippleSourceRange(0L, 0L, Long.MIN_VALUE))
        val probe = ProjectEditor.clampReversedRippleSourceRange(2_000_000L, 4_000_000L, Long.MIN_VALUE)
        assertTrue("sourceOut must stay >= 1us: $probe", probe.second >= 1L)
        assertTrue("sourceIn must stay in [0, sourceOut): $probe", probe.first in 0L until probe.second)

        val state = reversedState()
        val clip = state.activeComposition().clips.getValue("v1")
        for (delta in listOf(500_000L, -500_000L)) {
            val trimmed = ProjectEditor.rippleTrimOut(state, "v1", clip.timelineOutUs + delta)
            val trimmedClip = trimmed.activeComposition().clips.getValue("v1")
            // ConstantRate(1f): srcDelta == delta, the exact contract rippleTrimOut uses.
            val (expectedIn, expectedOut) =
                ProjectEditor.clampReversedRippleSourceRange(clip.sourceInUs, clip.sourceOutUs, delta)
            assertEquals(clip.timelineOutUs + delta, trimmedClip.timelineOutUs)
            assertEquals(expectedIn, trimmedClip.sourceInUs)
            assertEquals(expectedOut, trimmedClip.sourceOutUs)
        }
        verifiedChecks += "reversed_ripple_trim_safe"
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
            projectId = "task040",
            settings = composition.settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
        )
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
