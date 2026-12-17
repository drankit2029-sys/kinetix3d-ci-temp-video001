package com.kinetix3d.render.export

import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import kotlinx.collections.immutable.persistentMapOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-043 WS-1 (B002-02): NaN/Infinity-safe transition planning and compositing. */
class Task043TransitionCompositorNaNTest {
    private fun curve(vararg values: Float): KeyframeCurve<Float> =
        KeyframeCurve.linear(values.mapIndexed { index, value -> Keyframe(index * 500_000L, value) })

    private fun graphWithMode(modeId: String): NodeGraph =
        NodeGraph(nodes = persistentMapOf("n1" to GraphNode(nodeId = "n1", schemaId = "transition", modeId = modeId)))

    private fun overlap(
        alignment: Float = 0.5f,
        durationUs: Long = 1_000_000L,
        cutUs: Long = 1_000_000L,
        timelineStartUs: Long = 0L,
        outputStartUs: Long = 0L,
        progressCurve: KeyframeCurve<Float> = KeyframeCurve.linear(),
        nodeGraph: NodeGraph = NodeGraph(),
    ) = TransitionOverlap(
        transitionId = "t1",
        outgoingClipId = "a",
        incomingClipId = "b",
        cutUs = cutUs,
        outputStartUs = outputStartUs,
        outputEndUs = outputStartUs + durationUs.coerceAtLeast(0L),
        timelineStartUs = timelineStartUs,
        timelineEndUs = timelineStartUs + durationUs,
        handlePolicy = HandlePolicy.OVERLAP_HANDLES,
        alignment = alignment,
        durationUs = durationUs,
        nodeGraph = nodeGraph,
        progressCurve = progressCurve,
    )

    private fun assertFiniteUnit(vararg values: Float) {
        for (value in values) {
            assertTrue(value.isFinite(), "expected finite, got $value")
            assertTrue(value in 0f..1f, "expected unit range, got $value")
        }
    }

    @Test
    fun `nan progress curve falls back to finite raw t`() {
        val params =
            TransitionPlanEvaluator.evaluate(
                overlap(progressCurve = curve(Float.NaN, Float.NaN), nodeGraph = graphWithMode("optical_mip")),
                outputUs = 500_000L,
            )
        assertFiniteUnit(params.progress, params.mixAlpha, params.flashBoost)
        assertTrue(params.wipeThreshold.isFinite())
        assertTrue(params.splitOffset.isFinite())
        assertTrue(params.effectIntensity.isFinite())
    }

    @Test
    fun `infinite progress curve values fall back safely`() {
        val params =
            TransitionPlanEvaluator.evaluate(
                overlap(
                    progressCurve = curve(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
                    nodeGraph = graphWithMode("rgb_split"),
                ),
                outputUs = 250_000L,
            )
        assertFiniteUnit(params.progress, params.mixAlpha, params.splitOffset, params.effectIntensity)
    }

    @Test
    fun `resolve composite call sanitizes nan progress and mix alpha`() {
        val nan =
            TransitionFrameParams(
                progress = Float.NaN,
                kind = TransitionKind.FLASH_BLOOM,
                mixAlpha = Float.NaN,
                blendShaderMode = 0,
                flashBoost = Float.NaN,
                wipeThreshold = Float.NaN,
                splitOffset = Float.NaN,
                effectIntensity = Float.NaN,
            )
        val flash = resolveCompositeCall(nan)
        assertFalse(flash.swapBaseAndOverlay)
        assertEquals(0f, flash.opacity)
        val dissolve = resolveCompositeCall(nan.copy(kind = TransitionKind.CROSS_DISSOLVE))
        assertEquals(0f, dissolve.opacity)
        val infinite = resolveCompositeCall(nan.copy(progress = Float.POSITIVE_INFINITY))
        assertFalse(infinite.swapBaseAndOverlay)
    }

    @Test
    fun `non finite alignment and negative duration are clamped`() {
        for (alignment in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val params =
                TransitionPlanEvaluator.evaluate(
                    overlap(
                        alignment = alignment,
                        durationUs = -5L,
                        cutUs = Long.MAX_VALUE,
                        timelineStartUs = Long.MAX_VALUE - 10L,
                    ),
                    outputUs = 10L,
                )
            assertFiniteUnit(params.progress, params.mixAlpha)
        }
    }

    @Test
    fun `extreme keyframe times clamp eval t without overflow`() {
        val extreme =
            KeyframeCurve.linear(
                listOf(
                    Keyframe(Long.MIN_VALUE, Float.NaN),
                    Keyframe(Long.MAX_VALUE, Float.NaN),
                ),
            )
        val params = TransitionPlanEvaluator.evaluate(overlap(progressCurve = extreme), outputUs = 500_000L)
        assertFiniteUnit(params.progress, params.mixAlpha)
    }
}
