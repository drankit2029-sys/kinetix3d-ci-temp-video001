package com.kinetix3d.render

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.render.plan.DagRenderPlanner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-021 WS-B pure-JVM hardening tests: planner previewScale validation,
 * letterbox-aligned A/B split rects, MediaCodec EOS final-frame retention,
 * Phase-5B kernel-key isolation and DirtyRenderLock lifecycle recovery.
 */
class Task021RenderHardeningTest {
    private val comp = CompSettings(width = 1920, height = 1080, fps = 60.0)
    private val profile = DeviceCapabilityProfile.tier2Default()

    // ------------------------------------------------------------------
    // 1. Planner previewScale validation (ER-08)
    // ------------------------------------------------------------------

    @Test
    fun `planner rejects non-finite and non-positive preview scales`() {
        val planner = DagRenderPlanner()
        val invalid = listOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN, 0f, -1f)
        for (scale in invalid) {
            assertFailsWith<IllegalArgumentException>("previewScale=$scale must be rejected") {
                planner.plan(NodeGraph.passthrough(), comp, scale, profile)
            }
        }
        // The valid neighbour still plans.
        assertTrue(planner.plan(NodeGraph.passthrough(), comp, 0.5f, profile).tiles.isNotEmpty())
    }

    // ------------------------------------------------------------------
    // 2. A/B split rect stays inside the letterbox/pillarbox rect (ER-03)
    // ------------------------------------------------------------------

    @Test
    fun `ab split stays inside 16 by 9 letterbox in 9 by 16 window`() {
        val fit = computeLetterboxViewport(16, 9, 1080, 2340)
        val rect = assertNotNull(computeAbSplitRect(16, 9, 1080, 2340, 0.5f))
        assertEquals(fit.x, rect.viewportX)
        assertEquals(fit.y, rect.viewportY)
        assertEquals(fit.width, rect.viewportW)
        assertEquals(fit.height, rect.viewportH)
        val splitPx = (fit.width * 0.5f).toInt()
        assertEquals(fit.x + splitPx, rect.scissorX)
        assertEquals(fit.y, rect.scissorY)
        assertEquals(fit.width - splitPx, rect.scissorW)
        assertEquals(fit.height, rect.scissorH)
        assertTrue(rect.scissorX >= fit.x, "scissor must not start inside the left bar")
        assertEquals(fit.x + fit.width, rect.scissorX + rect.scissorW)
    }

    @Test
    fun `ab split stays inside 9 by 16 pillarbox in 16 by 9 window`() {
        val fit = computeLetterboxViewport(9, 16, 2340, 1080)
        val rect = assertNotNull(computeAbSplitRect(9, 16, 2340, 1080, 0.5f))
        assertEquals(fit.x, rect.viewportX)
        assertEquals(fit.y, rect.viewportY)
        assertEquals(fit.width, rect.viewportW)
        assertEquals(fit.height, rect.viewportH)
        assertEquals(fit.x + (fit.width * 0.5f).toInt(), rect.scissorX)
        assertEquals(fit.y, rect.scissorY)
        assertEquals(fit.height, rect.scissorH)
        assertEquals(fit.x + fit.width, rect.scissorX + rect.scissorW)
    }

    @Test
    fun `ab split stays inside 1 by 1 square in 16 by 9 window`() {
        val fit = computeLetterboxViewport(1, 1, 1920, 1080)
        val rect = assertNotNull(computeAbSplitRect(1, 1, 1920, 1080, 0.25f))
        assertEquals(fit.x, rect.viewportX)
        assertEquals(fit.y, rect.viewportY)
        assertEquals(fit.width, rect.viewportW)
        assertEquals(fit.height, rect.viewportH)
        assertEquals(fit.x + (fit.width * 0.25f).toInt(), rect.scissorX)
        assertEquals(fit.width - (fit.width * 0.25f).toInt(), rect.scissorW)
        assertEquals(fit.y, rect.scissorY)
        assertEquals(fit.height, rect.scissorH)
        assertEquals(fit.x + fit.width, rect.scissorX + rect.scissorW)
    }

    @Test
    fun `ab split returns null when nothing remains on the right`() {
        assertNull(computeAbSplitRect(16, 9, 1080, 2340, 1f))
        assertNull(computeAbSplitRect(16, 9, 1080, 2340, 1.5f))
        // A zero-sized window has no drawable fit rect.
        assertNull(computeAbSplitRect(16, 9, 0, 0, 0.5f))
        // Fraction 0 keeps the full compare width (no left main area).
        val full = assertNotNull(computeAbSplitRect(16, 9, 1080, 2340, 0f))
        assertEquals(full.viewportW, full.scissorW)
    }

    // ------------------------------------------------------------------
    // 3. MediaCodec EOS final-frame retention (ER-07)
    // ------------------------------------------------------------------

    private fun policy(
        state: MediaCodecSeekEosPolicy.SeekState,
        outputIndex: Int,
        hasData: Boolean,
        ptsUs: Long,
        end: Boolean,
        inputDone: Boolean,
        targetUs: Long = 200L,
    ): MediaCodecSeekEosPolicy.Action =
        MediaCodecSeekEosPolicy.onPreTargetOutput(
            outputIndex = outputIndex,
            hasData = hasData,
            ptsUs = ptsUs,
            end = end,
            inputDone = inputDone,
            targetUs = targetUs,
            state = state,
        )

    @Test
    fun `eos retains and renders the final frame before the target`() {
        val state = MediaCodecSeekEosPolicy.SeekState()
        // Input still open: pre-target frames are dropped as before.
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Drop(7),
            policy(state, 7, hasData = true, ptsUs = 100L, end = false, inputDone = false),
        )
        // Input EOF reached: hold at most one pre-target frame.
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Hold(8, MediaCodecSeekEosPolicy.NO_BUFFER),
            policy(state, 8, hasData = true, ptsUs = 120L, end = false, inputDone = true),
        )
        // A newer pre-target frame supersedes the held one.
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Hold(9, 8),
            policy(state, 9, hasData = true, ptsUs = 180L, end = false, inputDone = true),
        )
        assertEquals(9, state.pendingOutputIndex)
        // Empty EOS marker: the held final frame is rendered, never dropped.
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Eos(heldIndex = 9, heldPtsUs = 180L, resultPtsUs = 200L),
            policy(state, 10, hasData = false, ptsUs = 0L, end = true, inputDone = true),
        )
        assertEquals(180L, state.renderedPtsUs)
        assertEquals(MediaCodecSeekEosPolicy.NO_BUFFER, state.pendingOutputIndex)
    }

    @Test
    fun `eos without held frame reports the target only after real data`() {
        val empty = MediaCodecSeekEosPolicy.SeekState()
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Eos(MediaCodecSeekEosPolicy.NO_BUFFER, -1L, -1L),
            policy(empty, 1, hasData = false, ptsUs = 0L, end = true, inputDone = true),
        )
        val sawData = MediaCodecSeekEosPolicy.SeekState()
        policy(sawData, 2, hasData = true, ptsUs = 50L, end = false, inputDone = false)
        assertEquals(
            MediaCodecSeekEosPolicy.Action.Eos(MediaCodecSeekEosPolicy.NO_BUFFER, -1L, 200L),
            policy(sawData, 3, hasData = false, ptsUs = 0L, end = true, inputDone = true),
        )
        // A frame at/after the target is not a pre-target buffer.
        val past = MediaCodecSeekEosPolicy.SeekState()
        assertEquals(
            MediaCodecSeekEosPolicy.Action.NotPreTarget,
            policy(past, 4, hasData = true, ptsUs = 250L, end = false, inputDone = true),
        )
    }

    // ------------------------------------------------------------------
    // 4. OptionalKernelInitTracker isolation (ER-01)
    // ------------------------------------------------------------------

    @Test
    fun `phase 5b kernel failures never mark legacy kernel keys`() {
        val legacyKeys =
            listOf(
                "colorSuite",
                "blur",
                "tiles",
                "glow",
                "vectorify",
                "keyer",
                "oscillate",
                "optics",
                "layerStyle",
                "cornerPin",
            )
        for (phase5b in listOf("blurAndGlow", "distortAndStyle", "colorAndTime")) {
            val tracker = OptionalKernelInitTracker()
            assertFalse(tracker.initOptional(phase5b) { false })
            assertTrue(tracker.isFailed(phase5b), "$phase5b must be marked failed")
            assertEquals(setOf(phase5b), tracker.failedKernels)
            for (legacy in legacyKeys) {
                assertFalse(tracker.isFailed(legacy), "$legacy is a dead legacy key and must never be checked")
            }
        }
    }

    // ------------------------------------------------------------------
    // 5. DirtyRenderLock lifecycle (ER-06)
    // ------------------------------------------------------------------

    @Test
    fun `failed render still clears the breadcrumb in finally`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "task021-dirty-render-${System.nanoTime()}")
        val lock = DirtyRenderLock(dir)
        try {
            lock.beginFrame(generation = 7L, nodeIdHash = 0xABC)
            assertEquals(DirtyRenderLock.State.ACTIVE_RECORD, lock.inspect().state)
            assertTrue(lock.inspect().requiresRecovery)
            try {
                // Simulates executor.render(...) throwing mid-frame.
                throw IllegalStateException("render failed")
            } catch (_: IllegalStateException) {
                // Caller recovers; the finally below must still clean the record.
            } finally {
                lock.clearAfterSwap()
            }
            assertEquals(DirtyRenderLock.State.CLEAN, lock.inspect().state)
            assertFalse(lock.inspect().requiresRecovery)
        } finally {
            lock.close()
            dir.deleteRecursively()
        }
    }
}
