package com.kinetix3d.render.export

import com.kinetix3d.model.BlendMode
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.CutTransition
import com.kinetix3d.model.HandlePolicy
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.render.BlendModeMapper
import com.kinetix3d.render.ClipTimeRemapEvaluator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pure-JVM parity coverage for the multi-clip export timeline: time-remap
 * (ConstantRate / VelocityBezierCurve / reverse / freeze), deterministic V<n>
 * Z-order and all 8 built-in transition classifications + progress curves.
 */
class MultiClipExportParityTest {
    private fun clip(
        id: String,
        inUs: Long,
        outUs: Long,
        sourceIn: Long = 0L,
        sourceOut: Long = 0L,
        reversed: Boolean = false,
        hasAudio: Boolean = true,
        trackOrder: Int = 0,
        trackId: String = "V1",
        timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        isFreezeFrame: Boolean = false,
        blendMode: BlendMode = BlendMode.NORMAL,
        nodeGraph: com.kinetix3d.model.NodeGraph = com.kinetix3d.model.NodeGraph(),
    ) = ExportClipSource(
        clipId = id,
        sourcePath = "/sdcard/DCIM/original_$id.mp4",
        timelineInUs = inUs,
        timelineOutUs = outUs,
        sourceInUs = sourceIn,
        sourceOutUs = sourceOut,
        reversed = reversed,
        hasAudio = hasAudio,
        trackOrder = trackOrder,
        trackId = trackId,
        timeRemap = timeRemap,
        isFreezeFrame = isFreezeFrame,
        blendMode = blendMode,
        nodeGraph = nodeGraph,
    )

    private fun overlap(
        cutUs: Long = 2_000_000L,
        durationUs: Long = 500_000L,
        alignment: Float = 0.5f,
        timelineStartUs: Long = 1_800_000L,
        outputStartUs: Long = 0L,
        outputEndUs: Long = 400_000L,
        progressCurve: KeyframeCurve<Float> = KeyframeCurve.linear(),
        nodeGraph: com.kinetix3d.model.NodeGraph = com.kinetix3d.model.NodeGraph(),
    ) = TransitionOverlap(
        transitionId = "t1",
        outgoingClipId = "a",
        incomingClipId = "b",
        cutUs = cutUs,
        outputStartUs = outputStartUs,
        outputEndUs = outputEndUs,
        timelineStartUs = timelineStartUs,
        timelineEndUs = timelineStartUs + (outputEndUs - outputStartUs),
        handlePolicy = HandlePolicy.OVERLAP_HANDLES,
        alignment = alignment,
        durationUs = durationUs,
        progressCurve = progressCurve,
        nodeGraph = nodeGraph,
    )

    @Test
    fun `velocity bezier curve maps source pts monotonically`() {
        val curve =
            KeyframeCurve.linear(
                listOf(
                    Keyframe(0L, 1f),
                    Keyframe(1_000_000L, 4f),
                    Keyframe(2_000_000L, 1f),
                ),
            )
        val clips =
            listOf(
                clip(
                    "a",
                    0L,
                    2_000_000L,
                    sourceIn = 0L,
                    sourceOut = 4_000_000L,
                    timeRemap = TimeRemapSpec.VelocityBezierCurve(curve),
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 2_000_000L)
        val seg = plan.videoSegments.single()
        val samples = (0..8).map { MultiClipExportTimeline.sourcePtsUsAt(seg, it * 250_000L) }
        assertEquals(0L, samples.first())
        assertEquals(4_000_000L, samples.last())
        assertTrue(samples.zipWithNext().all { (a, b) -> b >= a }, "source pts must be monotonic: $samples")
    }

    @Test
    fun `velocity bezier curve honours clipped export window`() {
        // Uniform velocity curve maps progress -> progress; a window starting
        // 1 s into a 4 s clip must therefore read exactly 1 s of source.
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 1f), Keyframe(2_000_000L, 1f)))
        val clips =
            listOf(
                clip(
                    "a",
                    0L,
                    4_000_000L,
                    sourceIn = 0L,
                    sourceOut = 4_000_000L,
                    timeRemap = TimeRemapSpec.VelocityBezierCurve(curve),
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 1_000_000L, rangeUs = 2_000_000L)
        val seg = plan.videoSegments.single()
        assertEquals(1_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 0L))
        assertEquals(2_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 1_000_000L))
        assertEquals(3_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 2_000_000L))
    }

    @Test
    fun `constant rate two times consumes source twice as fast`() {
        val clips =
            listOf(
                clip(
                    "a",
                    0L,
                    1_000_000L,
                    sourceIn = 0L,
                    sourceOut = 2_000_000L,
                    timeRemap = TimeRemapSpec.ConstantRate(2f),
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        val seg = plan.videoSegments.single()
        assertEquals(0L, MultiClipExportTimeline.sourcePtsUsAt(seg, 0L))
        assertEquals(1_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 500_000L))
        assertEquals(2_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 1_000_000L))
    }

    @Test
    fun `constant rate half speed consumes source half as fast`() {
        val clips =
            listOf(
                clip(
                    "a",
                    0L,
                    1_000_000L,
                    sourceIn = 0L,
                    sourceOut = 1_000_000L,
                    timeRemap = TimeRemapSpec.ConstantRate(0.5f),
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        val seg = plan.videoSegments.single()
        assertEquals(250_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 500_000L))
        assertEquals(500_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 1_000_000L))
    }

    @Test
    fun `reversed clip walks the source backwards`() {
        val clips = listOf(clip("r", 0L, 1_000_000L, sourceIn = 5_000_000L, sourceOut = 6_000_000L, reversed = true))
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        val seg = plan.videoSegments.single()
        assertEquals(6_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 0L))
        assertEquals(5_500_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 500_000L))
        assertEquals(5_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, 1_000_000L))
    }

    @Test
    fun `freeze frame always reads its single source frame`() {
        val clips =
            listOf(
                clip(
                    "f",
                    0L,
                    2_000_000L,
                    sourceIn = 3_000_000L,
                    sourceOut = 3_000_000L,
                    isFreezeFrame = true,
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 2_000_000L)
        val seg = plan.videoSegments.single()
        assertTrue(seg.isFreezeFrame)
        assertEquals(3_000_000L, seg.clipSourceInUs)
        assertEquals(3_000_000L, seg.clipSourceOutUs)
        assertEquals(3_000_000L, clips.single().effectiveSourceOutUs)
        for (outputUs in listOf(0L, 500_000L, 1_000_000L, 2_000_000L)) {
            assertEquals(3_000_000L, MultiClipExportTimeline.sourcePtsUsAt(seg, outputUs))
        }
    }

    @Test
    fun `active segments sort V1 before V2 deterministically`() {
        val clips =
            listOf(
                clip("v2", 0L, 1_000_000L, trackId = "V2", trackOrder = 2),
                clip("v1", 0L, 1_000_000L, trackId = "V1", trackOrder = 1),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        repeat(5) {
            assertEquals(listOf("v1", "v2"), MultiClipExportTimeline.activeSegmentsAt(plan, 500_000L).map { it.clipId })
        }
    }

    @Test
    fun `all eight built-in transitions classify`() {
        val expected =
            listOf(
                TransitionKind.CROSS_DISSOLVE,
                TransitionKind.WHIP_PAN_BLUR,
                TransitionKind.ZOOM_SPIN,
                TransitionKind.GLITCH_SLICE,
                TransitionKind.LUMA_WIPE,
                TransitionKind.FLASH_BLOOM,
                TransitionKind.RGB_SPLIT_CUT,
                TransitionKind.PAGE_PEEL,
            )
        assertEquals(8, BuiltInTransitions.all.size)
        BuiltInTransitions.all.zip(expected).forEach { (preset, kind) ->
            assertEquals(kind, TransitionPlanEvaluator.classify(preset.graph), "preset ${preset.name}")
        }
    }

    @Test
    fun `unknown transition graph defaults to cross dissolve`() {
        assertEquals(
            TransitionKind.CROSS_DISSOLVE,
            TransitionPlanEvaluator.classify(com.kinetix3d.model.NodeGraph()),
        )
        // Unknown mode id also falls back.
        val unknown =
            com.kinetix3d.model.NodeGraph(
                nodes =
                    kotlinx.collections.immutable.persistentMapOf(
                        "fx" to
                            com.kinetix3d.model.GraphNode(
                                nodeId = "fx",
                                schemaId = "kinetix.unknown",
                                modeId = "not_a_transition",
                            ),
                    ),
            )
        assertEquals(TransitionKind.CROSS_DISSOLVE, TransitionPlanEvaluator.classify(unknown))
    }

    @Test
    fun `empty default progress curve uses raw t`() {
        val params = TransitionPlanEvaluator.evaluate(overlap(), outputUs = 200_000L)
        assertEquals(0.5f, params.progress)
        assertEquals(0.5f, params.mixAlpha)
        assertEquals(TransitionKind.CROSS_DISSOLVE, params.kind)
    }

    @Test
    fun `non empty progress curve is sampled`() {
        // A 2-keyframe curve holding 0 must override rawT = 0.5.
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 0f), Keyframe(1_000_000L, 0f)))
        val params = TransitionPlanEvaluator.evaluate(overlap(progressCurve = curve), outputUs = 200_000L)
        assertEquals(0f, params.progress)
        assertEquals(0f, params.mixAlpha)
    }

    @Test
    fun `clipped transition overlap raw t stays positive`() {
        // Full overlap starts at 1.75 s but the window starts at 1.8 s.
        val params = TransitionPlanEvaluator.evaluate(overlap(), outputUs = 0L)
        assertTrue(params.progress > 0f, "clipped overlap must not restart at t=0")
        assertEquals(0.1f, params.progress, 1e-6f)
    }

    @Test
    fun `transition overlap carries curve and node graph`() {
        val curve = KeyframeCurve.linear(listOf(Keyframe(0L, 0.25f), Keyframe(500_000L, 0.75f)))
        val preset = BuiltInTransitions.all.first { it.name == BuiltInTransitions.WHIP_PAN_BLUR }
        val transition =
            CutTransition(
                transitionId = "t1",
                outgoingClipId = "a",
                incomingClipId = "b",
                durationUs = 500_000L,
                progressCurve = curve,
                nodeGraph = preset.graph,
            )
        val clips = listOf(clip("a", 0L, 2_000_000L), clip("b", 2_000_000L, 4_000_000L))
        val plan = MultiClipExportTimeline.plan(clips, listOf(transition), startUs = 1_800_000L, rangeUs = 400_000L)
        val planned = plan.transitions.single()
        assertEquals(curve, planned.progressCurve)
        assertEquals(preset.graph, planned.nodeGraph)
        val params = TransitionPlanEvaluator.evaluate(planned, outputUs = 200_000L)
        assertEquals(TransitionKind.WHIP_PAN_BLUR, params.kind)
    }

    @Test
    fun `freeze frame is excluded from audio segments`() {
        val clips =
            listOf(
                clip(
                    "f",
                    0L,
                    1_000_000L,
                    sourceIn = 2_000_000L,
                    sourceOut = 2_000_000L,
                    hasAudio = true,
                    isFreezeFrame = true,
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        assertEquals(1, plan.videoSegments.size)
        assertTrue(plan.audioSegments.isEmpty())
    }

    @Test
    fun `blend mode and node graph flow into segments`() {
        val presetGraph = BuiltInTransitions.all.first().graph
        val clips =
            listOf(
                clip(
                    "a",
                    0L,
                    1_000_000L,
                    blendMode = BlendMode.OVERLAY,
                    nodeGraph = presetGraph,
                ),
            )
        val plan = MultiClipExportTimeline.plan(clips, startUs = 0L, rangeUs = 1_000_000L)
        val seg = plan.videoSegments.single()
        assertEquals(BlendMode.OVERLAY, seg.blendMode)
        assertEquals(presetGraph, seg.nodeGraph)
        assertEquals(BlendModeMapper.MODE_OVERLAY, BlendModeMapper.toShaderMode(seg.blendMode))
    }
}
