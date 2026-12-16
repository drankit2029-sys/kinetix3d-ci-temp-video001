package com.kinetix3d.ui

import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.TrackType
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * TASK-022 WS-C on-device smoke: NLE track-stack partition rendering.
 *
 * Builds the canonical 5-track stack (V3, V2, V1, A1, A2) through the public
 * [ProjectEditor.addTrack] API, mounts [TimelinePanel] at each of the six
 * canonical [StudioFormFactor] dp sizes, and asserts the track-header rail
 * renders every header unclipped with strictly increasing Y:
 * y(V3) < y(V2) < y(V1) < y(A1) < y(A2).
 *
 * Consumed by scripts/burst_task_022_sm_m366b.sh via task022_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task022SmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private data class FormFactorCase(
        val formFactor: StudioFormFactor,
        val widthDp: Int,
        val heightDp: Int,
    )

    private fun fiveTrackProject() =
        listOf(TrackType.VIDEO, TrackType.AUDIO).fold(demoProjectState()) { state, type ->
            ProjectEditor.addTrack(state, type)
        }

    private fun assertStackUnclippedAndOrdered(case: FormFactorCase) {
        assertEquals(
            "canonical dp size must classify into its bucket",
            case.formFactor,
            classifyStudioFormFactor(case.widthDp, case.heightDp),
        )
        val state = fiveTrackProject()
        assertEquals(
            "NLE track partition must stack V3,V2,V1 above A1,A2",
            TrackStack,
            state.activeComposition().tracks.map { it.trackId },
        )
        val project = state.activeComposition().toTimelineProjectUi()
        composeRule.setContent {
            KinetixTheme {
                Box(Modifier.requiredSize(case.widthDp.dp, case.heightDp.dp)) {
                    TimelinePanel(
                        project = project,
                        onPlayheadChange = {},
                        isPlaying = false,
                        onPlayingChange = {},
                        formFactor = case.formFactor,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val tracksRow = composeRule.onNodeWithTag("timeline_tracks_row").fetchSemanticsNode().boundsInRoot
        val bounds =
            TrackStack.associateWith { trackId ->
                composeRule.onNodeWithTag("track_header_$trackId").fetchSemanticsNode().unclippedBoundsInRoot()
            }
        bounds.forEach { (trackId, b) ->
            assertTrue("$trackId header $b outside tracks row $tracksRow", b.top >= tracksRow.top - 1f)
            assertTrue("$trackId header $b outside tracks row $tracksRow", b.bottom <= tracksRow.bottom + 1f)
        }
        val ys = TrackStack.map { bounds.getValue(it).top }
        assertEquals("track header Y order broken for ${case.formFactor}: $ys", ys.sorted(), ys)
        assertTrue(
            "track header Y order not strictly increasing for ${case.formFactor}: $ys",
            ys.zipWithNext().all { (upper, lower) -> upper < lower },
        )
        verifiedFormFactors += case.formFactor.name
    }

    /** Clipped bounds must equal the node's full layout size to count as unclipped. */
    private fun SemanticsNode.unclippedBoundsInRoot(): Rect {
        assertTrue("track header node is not placed", layoutInfo.isPlaced)
        val bounds = boundsInRoot
        assertTrue(
            "track header clipped: bounds=$bounds layoutSize=$size",
            abs(bounds.width - size.width) <= 1f && abs(bounds.height - size.height) <= 1f,
        )
        return bounds
    }

    @Test
    fun compactPortrait320x568() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.COMPACT_PORTRAIT, 320, 568),
        )

    @Test
    fun standardPortrait360x780() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.STANDARD_PORTRAIT, 360, 780),
        )

    @Test
    fun phoneLandscape540x360() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.PHONE_LANDSCAPE, 540, 360),
        )

    @Test
    fun foldableUnfolded673x841() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.FOLDABLE_UNFOLDED, 673, 841),
        )

    @Test
    fun tabletLandscape900x490() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.TABLET_LANDSCAPE, 900, 490),
        )

    @Test
    fun desktopExpanded1600x900() =
        assertStackUnclippedAndOrdered(
            FormFactorCase(StudioFormFactor.DESKTOP_EXPANDED, 1600, 900),
        )

    @After
    fun tearDown() {
        val debugInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugInfo)
        peakPssKb = maxOf(peakPssKb, debugInfo.totalPss.toLong())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(context.filesDir, "task022_out").apply { mkdirs() }
        val json =
            JSONObject()
                .put("peak_pss_kb", peakPssKb)
                .put("form_factors_verified", verifiedFormFactors.joinToString(","))
                .put("track_stack", TrackStack.joinToString(","))
        File(outDir, "task022_metrics.json").writeText(json.toString())
    }

    private companion object {
        val TrackStack = listOf("V3", "V2", "V1", "A1", "A2")
        val verifiedFormFactors = mutableListOf<String>()
        var peakPssKb = 0L
    }
}
