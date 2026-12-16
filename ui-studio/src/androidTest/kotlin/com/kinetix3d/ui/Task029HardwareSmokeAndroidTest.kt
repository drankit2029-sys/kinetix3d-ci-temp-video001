package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.CompositeKernel
import com.kinetix3d.render.DagRenderExecutor
import com.kinetix3d.render.export.TransitionCompositeCall
import com.kinetix3d.render.export.TransitionFrameParams
import com.kinetix3d.render.export.TransitionKind
import com.kinetix3d.render.export.TransitionOverlap
import com.kinetix3d.render.export.TransitionPlanEvaluator
import com.kinetix3d.render.export.resolveCompositeCall
import com.kinetix3d.render.stage3d.Camera3DController
import com.kinetix3d.render.stage3d.Stage3DEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/**
 * TASK-029 hardware smoke: no Compose test rule and no UI-test framework (AVD API <= 36,
 * SM-M366B SDK 37). Exercises only public :engine-render APIs - camera dolly/clip-plane
 * parity, Stage3D creation gating, transition composite dispatch and the trim registry -
 * while a failure-aware TestWatcher writes task029_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task029HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, "task029_out").apply { mkdirs() }
                val json =
                    JSONObject()
                        .put("status", if (!hasFailure && verifiedChecks.size >= 4) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", (peakPssKb / 1024f).roundToInt())
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task029_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun cameraFrameBoundsResetsDollyAndClipPlaneOverridesRoundTrip() {
        val camera = Camera3DController()
        camera.dollyTo(5f)
        camera.frameBounds(floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f))
        assertEquals("frameBounds must reset dolly", 0f, camera.state.dolly)
        camera.dollyTo(2f)
        assertEquals(2f, camera.state.dolly)
        camera.dollyTo(0f)
        assertEquals("dollyTo(0f) must not be skipped", 0f, camera.state.dolly)
        camera.setClipPlanes(0.25f, 80f)
        assertEquals(0.25f, camera.state.near)
        assertEquals(80f, camera.state.far)
        verifiedChecks += "camera_dolly_reset_clip_plane_parity"
    }

    @Test
    fun stage3dCreationStateRequiresAllocationAndRenderTarget() {
        assertFalse(Stage3DEngine.resolveInitialCreationState(false, false))
        assertFalse(Stage3DEngine.resolveInitialCreationState(false, true))
        assertFalse(Stage3DEngine.resolveInitialCreationState(true, false))
        assertTrue(Stage3DEngine.resolveInitialCreationState(true, true))
        verifiedChecks += "stage3d_creation_state_gating"
    }

    @Test
    fun transitionEvaluateAndResolveDispatchLumaSplitAndGlitch() {
        val lumaParams = frameParams(BuiltInTransitions.LUMA_WIPE)
        assertEquals(TransitionKind.LUMA_WIPE, lumaParams.kind)
        val luma: TransitionCompositeCall = resolveCompositeCall(lumaParams)
        assertEquals(CompositeKernel.TRANSITION_MODE_LUMA_WIPE, luma.transitionMode)
        assertTrue("wipe param ${luma.transitionParam}", luma.transitionParam in 0f..1f)

        val splitParams = frameParams(BuiltInTransitions.RGB_SPLIT_CUT)
        assertEquals(TransitionKind.RGB_SPLIT_CUT, splitParams.kind)
        val split: TransitionCompositeCall = resolveCompositeCall(splitParams)
        assertEquals(CompositeKernel.TRANSITION_MODE_RGB_SPLIT, split.transitionMode)
        assertTrue("split param ${split.transitionParam}", split.transitionParam > 0f)

        val glitchParams = frameParams(BuiltInTransitions.GLITCH_SLICE)
        assertEquals(TransitionKind.GLITCH_SLICE, glitchParams.kind)
        val glitch: TransitionCompositeCall = resolveCompositeCall(glitchParams)
        assertEquals(CompositeKernel.TRANSITION_MODE_GLITCH_SLICE, glitch.transitionMode)
        assertTrue("glitch param ${glitch.transitionParam}", glitch.transitionParam > 0f)
        verifiedChecks += "transition_luma_split_glitch_dispatch"
    }

    @Test
    fun trimAllRequestIsSafeFromMainAndBackgroundThreads() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { DagRenderExecutor.requestTrimAll() }
        var failure: Throwable? = null
        val worker =
            Thread {
                try {
                    DagRenderExecutor.requestTrimAll()
                } catch (t: Throwable) {
                    failure = t
                }
            }
        worker.start()
        worker.join(5_000L)
        assertFalse("background trim thread hung", worker.isAlive)
        assertNull("requestTrimAll threw: $failure", failure)
        verifiedChecks += "trim_all_main_and_background_thread_safe"
    }

    private fun frameParams(presetName: String): TransitionFrameParams {
        val graph = BuiltInTransitions.all.first { it.name == presetName }.graph
        return TransitionPlanEvaluator.evaluate(overlap(graph), outputUs = 375_000L)
    }

    private fun overlap(nodeGraph: NodeGraph): TransitionOverlap =
        TransitionOverlap(
            transitionId = "t029",
            outgoingClipId = "v1",
            incomingClipId = "v2",
            cutUs = 1_000_000L,
            outputStartUs = 0L,
            outputEndUs = 500_000L,
            timelineStartUs = 500_000L,
            timelineEndUs = 1_000_000L,
            handlePolicy = HandlePolicy.OVERLAP_HANDLES,
            alignment = 0.5f,
            durationUs = 500_000L,
            nodeGraph = nodeGraph,
        )

    private companion object {
        const val PSS_LIMIT_KB = 389120
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
