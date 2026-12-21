/*
 * Kinetix3D Studio - core-evaluator
 * TASK-061 WS-1: JUnit 5 tests for PreCompEvaluator.
 */

package com.kinetix3d.evaluator

import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.ClipPayload
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.PreCompClipPayload
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.VideoClipPayload
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Task061PreCompEvaluatorTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun curve(vararg keys: Pair<Long, Float>): KeyframeCurve<Float> =
        KeyframeCurve(keyframes = keys.map { (timeUs, value) -> Keyframe(timeUs, value) })

    private fun clip(
        clipId: String,
        trackId: String = "V1",
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 1_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = timelineOutUs - timelineInUs,
        timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        reversed: Boolean = false,
        payload: ClipPayload = VideoClipPayload,
        transform: TransformBlock = TransformBlock(),
    ): ClipNode =
        ClipNode(
            clipId = clipId,
            trackId = trackId,
            timelineInUs = timelineInUs,
            timelineOutUs = timelineOutUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timeRemap = timeRemap,
            reversed = reversed,
            payload = payload,
            transform = transform,
        )

    private fun preCompClip(
        clipId: String,
        targetCompId: String,
        trackId: String = "V1",
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 1_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = timelineOutUs - timelineInUs,
        collapseTransformations: Boolean = false,
        timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        reversed: Boolean = false,
        transform: TransformBlock = TransformBlock(),
    ): ClipNode =
        clip(
            clipId = clipId,
            trackId = trackId,
            timelineInUs = timelineInUs,
            timelineOutUs = timelineOutUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timeRemap = timeRemap,
            reversed = reversed,
            payload = PreCompClipPayload(targetCompId, collapseTransformations),
            transform = transform,
        )

    private fun comp(
        compId: String,
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        clips: List<ClipNode> = emptyList(),
    ): CompositionGraph =
        CompositionGraph(
            compositionId = compId,
            name = compId,
            settings = settings,
            clips = clips.associateBy { it.clipId }.toPersistentMap(),
            tracks = tracks.toPersistentList(),
        )

    private fun state(vararg comps: CompositionGraph): ProjectState =
        ProjectState(
            projectId = "task061",
            settings = settings,
            compositions = comps.associateBy { it.compositionId }.toPersistentMap(),
            activeCompId = comps.first().compositionId,
        )

    private fun collapsedLeaf(
        rootCollapse: Boolean,
        midCollapse: Boolean,
    ): FlattenedClipSample {
        val s =
            state(
                comp("main", clips = listOf(preCompClip("r", "mid", collapseTransformations = rootCollapse))),
                comp("mid", clips = listOf(preCompClip("m", "deep", collapseTransformations = midCollapse))),
                comp("deep", clips = listOf(clip("leaf"))),
            )
        return PreCompEvaluator.evaluateAt(s, "main", 0L).samples.single()
    }

    @Test
    fun `flat evaluation honors inclusive start and exclusive end`() {
        val s = state(comp("main", clips = listOf(clip("c", timelineInUs = 1_000L, timelineOutUs = 2_000L))))
        assertTrue(PreCompEvaluator.evaluateAt(s, "main", 999L).samples.isEmpty())
        assertEquals(listOf("c"), PreCompEvaluator.evaluateAt(s, "main", 1_000L).samples.map { it.clipId })
        assertEquals(listOf("c"), PreCompEvaluator.evaluateAt(s, "main", 1_999L).samples.map { it.clipId })
        assertTrue(PreCompEvaluator.evaluateAt(s, "main", 2_000L).samples.isEmpty())
    }

    @Test
    fun `empty comp yields an empty snapshot`() {
        val snapshot = PreCompEvaluator.evaluateAt(state(comp("main")), "main", 0L)
        assertTrue(snapshot.samples.isEmpty())
        assertFalse(snapshot.truncatedByCycleOrDepth)
        assertFalse(snapshot.truncatedByBudget)
        assertEquals(0, snapshot.maxDepthReached)
    }

    @Test
    fun `negative timeline and missing root are rejected`() {
        val s = state(comp("main", clips = listOf(clip("c"))))
        val negative = PreCompEvaluator.evaluateAt(s, "main", -1L)
        assertTrue(negative.samples.isEmpty())
        assertFalse(negative.truncatedByCycleOrDepth)
        val missing = PreCompEvaluator.evaluateAt(s, "ghost", 0L)
        assertTrue(missing.samples.isEmpty())
        assertEquals(0, missing.maxDepthReached)
    }

    @Test
    fun `freeze frame guard maps to sourceIn`() {
        val frozen = clip("c", sourceInUs = 500L, sourceOutUs = 500L)
        assertEquals(500L, PreCompEvaluator.mapClipTimeToSourceUs(frozen, 400L))
        val s = state(comp("main", clips = listOf(frozen)))
        assertEquals(
            500L,
            PreCompEvaluator
                .evaluateAt(s, "main", 400L)
                .samples
                .single()
                .sourceTimeUs,
        )
    }

    @Test
    fun `nested precomp applies the source offset`() {
        val s =
            state(
                comp("main", clips = listOf(preCompClip("p", "sub", sourceInUs = 200L, sourceOutUs = 1_200L))),
                comp("sub", clips = listOf(clip("c", timelineOutUs = 2_000L))),
            )
        val sample = PreCompEvaluator.evaluateAt(s, "main", 300L).samples.single()
        assertEquals(500L, sample.localTimeUs)
        assertEquals(1, sample.nestingDepth)
        assertEquals(listOf("main", "sub"), sample.compPath)
    }

    @Test
    fun `nested precomp clamps to the trimmed source range`() {
        val parent = preCompClip("p", "sub", sourceInUs = 0L, sourceOutUs = 500L)
        assertEquals(500L, PreCompEvaluator.mapClipTimeToSourceUs(parent, 800L))
    }

    @Test
    fun `constant rate two x scales nested time`() {
        val parent =
            preCompClip("p", "sub", sourceOutUs = 1_000L, timeRemap = TimeRemapSpec.ConstantRate(2f))
        assertEquals(800L, PreCompEvaluator.mapClipTimeToSourceUs(parent, 400L))
        assertEquals(1_000L, PreCompEvaluator.mapClipTimeToSourceUs(parent, 800L))
    }

    @Test
    fun `constant rate half x scales nested time`() {
        val parent = preCompClip("p", "sub", timeRemap = TimeRemapSpec.ConstantRate(0.5f))
        assertEquals(400L, PreCompEvaluator.mapClipTimeToSourceUs(parent, 800L))
    }

    @Test
    fun `reversed precomp walks the source backwards`() {
        val parent = preCompClip("p", "sub", sourceInUs = 0L, sourceOutUs = 1_000L, reversed = true)
        assertEquals(700L, PreCompEvaluator.mapClipTimeToSourceUs(parent, 300L))
    }

    @Test
    fun `velocity ramp below two keyframes falls back to proportional`() {
        val oneKey = TimeRemapSpec.VelocityBezierCurve(KeyframeCurve(keyframes = listOf(Keyframe(0L, 1f))))
        val forward =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 500L,
                sourceOutUs = 3_500L,
                timeRemap = oneKey,
            )
        assertEquals(1_250L, PreCompEvaluator.mapClipTimeToSourceUs(forward, 3_500L))
        val reversed = forward.copy(reversed = true)
        assertEquals(2_750L, PreCompEvaluator.mapClipTimeToSourceUs(reversed, 3_500L))
    }

    @Test
    fun `velocity ramp mapping is monotonic and bounded`() {
        val ramp = TimeRemapSpec.VelocityBezierCurve(curve(0L to 1f, 1_000_000L to 4f))
        val ramped = clip("c", timelineOutUs = 1_000_000L, sourceInUs = 100L, sourceOutUs = 1_100L, timeRemap = ramp)
        assertEquals(100L, PreCompEvaluator.mapClipTimeToSourceUs(ramped, 0L))
        assertEquals(1_100L, PreCompEvaluator.mapClipTimeToSourceUs(ramped, 1_000_000L))
        var previous = Long.MIN_VALUE
        for (step in 0..100) {
            val mapped = PreCompEvaluator.mapClipTimeToSourceUs(ramped, step * 10_000L)
            assertTrue(mapped >= previous, "mapping regressed at step $step")
            assertTrue(mapped in 100L..1_100L)
            previous = mapped
        }
    }

    @Test
    fun `asymmetric reversed velocity ramp matches the integrator`() {
        val speedCurve = curve(0L to 0.2f, 1_000_000L to 4f)
        val ramped =
            clip(
                "c",
                timelineOutUs = 1_000_000L,
                sourceInUs = 100L,
                sourceOutUs = 1_100L,
                reversed = true,
                timeRemap = TimeRemapSpec.VelocityBezierCurve(speedCurve),
            )
        val integrator = SpeedRampIntegrator.fromCurve(speedCurve)
        for (timeUs in listOf(0L, 250_000L, 500_000L, 750_000L, 1_000_000L)) {
            val progress = (timeUs.toDouble() / 1_000_000.0).toFloat()
            val raw = integrator.sourceTimeUs(progress, 1_000L)
            val expected = (1_100L - raw).coerceIn(100L, 1_100L)
            assertEquals(expected, PreCompEvaluator.mapClipTimeToSourceUs(ramped, timeUs))
        }
    }

    @Test
    fun `animated opacity uses clip-local timestamps`() {
        val animated =
            clip(
                "c",
                timelineInUs = 2_000_000L,
                timelineOutUs = 6_000_000L,
                sourceOutUs = 4_000_000L,
                transform = TransformBlock(curves = mapOf("opacity" to curve(0L to 0.2f, 4_000_000L to 1f))),
            )
        val s = state(comp("main", clips = listOf(animated)))
        val sample = PreCompEvaluator.evaluateAt(s, "main", 3_000_000L).samples.single()
        assertTrue(abs(sample.effectiveOpacity - 0.4f) < 1e-4f)
        assertTrue(abs(sample.effectiveOpacity - 0.8f) > 0.1f)
    }

    @Test
    fun `static opacity multiplies through precomps`() {
        val s =
            state(
                comp(
                    "main",
                    clips =
                        listOf(
                            preCompClip("p", "sub", transform = TransformBlock(opacity = 0.5f)),
                            clip("top", transform = TransformBlock(opacity = 0.6f)),
                        ),
                ),
                comp("sub", clips = listOf(clip("c", transform = TransformBlock(opacity = 0.5f)))),
            )
        val snapshot = PreCompEvaluator.evaluateAt(s, "main", 0L)
        assertEquals(0.25f, snapshot.samples.first { it.clipId == "c" }.effectiveOpacity, 1e-4f)
        assertEquals(0.6f, snapshot.samples.first { it.clipId == "top" }.effectiveOpacity, 1e-4f)
    }

    @Test
    fun `empty opacity curve falls back to static opacity`() {
        val empty =
            clip(
                "c",
                transform = TransformBlock(opacity = 0.7f, curves = mapOf("opacity" to KeyframeCurve<Float>())),
            )
        val s = state(comp("main", clips = listOf(empty)))
        assertEquals(
            0.7f,
            PreCompEvaluator
                .evaluateAt(s, "main", 0L)
                .samples
                .single()
                .effectiveOpacity,
            1e-4f,
        )
    }

    @Test
    fun `three levels accumulate opacity`() {
        val s =
            state(
                comp("main", clips = listOf(preCompClip("r", "mid", transform = TransformBlock(opacity = 0.5f)))),
                comp("mid", clips = listOf(preCompClip("m", "deep", transform = TransformBlock(opacity = 0.5f)))),
                comp("deep", clips = listOf(clip("leaf", transform = TransformBlock(opacity = 0.5f)))),
            )
        val sample = PreCompEvaluator.evaluateAt(s, "main", 0L).samples.single()
        assertEquals(0.125f, sample.effectiveOpacity, 1e-4f)
        assertEquals(2, sample.nestingDepth)
        assertEquals(3, sample.compPath.size)
    }

    @Test
    fun `collapse transformations only survives when every level opts in`() {
        assertTrue(collapsedLeaf(rootCollapse = true, midCollapse = true).collapseTransformations)
        assertFalse(collapsedLeaf(rootCollapse = true, midCollapse = false).collapseTransformations)
        assertFalse(collapsedLeaf(rootCollapse = false, midCollapse = true).collapseTransformations)
        val rootLeaf = PreCompEvaluator.evaluateAt(state(comp("main", clips = listOf(clip("leaf")))), "main", 0L)
        assertFalse(rootLeaf.samples.single().collapseTransformations)
    }

    @Test
    fun `z order is deterministic across tracks and nested comps`() {
        val s =
            state(
                comp(
                    "main",
                    tracks = listOf(TrackNode("V1", TrackType.VIDEO), TrackNode("V2", TrackType.VIDEO)),
                    clips =
                        listOf(
                            clip("upper", trackId = "V2", timelineOutUs = 1_000L),
                            clip("lower", trackId = "V1", timelineOutUs = 1_000L),
                            preCompClip("nested", "sub", trackId = "V1", timelineOutUs = 1_000L),
                        ),
                ),
                comp("sub", clips = listOf(clip("inner", timelineOutUs = 1_000L))),
            )
        val first = PreCompEvaluator.evaluateAt(s, "main", 0L)
        val second = PreCompEvaluator.evaluateAt(s, "main", 0L)
        assertEquals(listOf("lower", "inner", "upper"), first.samples.map { it.clipId })
        assertEquals(listOf(0L, 1L, 2L), first.samples.map { it.zOrderKey })
        assertEquals(first.samples.map { it.clipId }, second.samples.map { it.clipId })
        assertEquals(first.samples.map { it.zOrderKey }, second.samples.map { it.zOrderKey })
        assertEquals(0, first.samples.first { it.clipId == "lower" }.trackIndex)
        assertEquals(1, first.samples.first { it.clipId == "upper" }.trackIndex)
    }

    @Test
    fun `diamond dag respects the sample budget`() {
        val s =
            state(
                comp("r", clips = listOf(preCompClip("r1", "s", timelineOutUs = 1_000L))),
                comp(
                    "s",
                    clips =
                        listOf(
                            preCompClip("s1", "t", timelineOutUs = 1_000L),
                            preCompClip("s2", "t", timelineOutUs = 1_000L),
                        ),
                ),
                comp(
                    "t",
                    clips =
                        listOf(
                            preCompClip("t1", "u", timelineOutUs = 1_000L),
                            preCompClip("t2", "u", timelineOutUs = 1_000L),
                        ),
                ),
                comp("u", clips = listOf(clip("u1", timelineOutUs = 1_000L), clip("u2", timelineOutUs = 1_000L))),
            )
        val full = PreCompEvaluator.evaluateAt(s, "r", 0L)
        assertFalse(full.truncatedByBudget)
        assertEquals(8, full.samples.size)
        val capped = PreCompEvaluator.evaluateAt(s, "r", 0L, maxEvaluatedSamples = 5)
        assertTrue(capped.truncatedByBudget)
        assertTrue(capped.samples.size < 8)
        val generous = PreCompEvaluator.evaluateAt(s, "r", 0L, maxEvaluatedSamples = 100)
        assertFalse(generous.truncatedByBudget)
        assertEquals(8, generous.samples.size)
    }

    @Test
    fun `self cycle is truncated without throwing`() {
        val s = state(comp("main", clips = listOf(preCompClip("self", "main"))))
        val snapshot = PreCompEvaluator.evaluateAt(s, "main", 0L)
        assertTrue(snapshot.truncatedByCycleOrDepth)
        assertTrue(snapshot.samples.isEmpty())
    }

    @Test
    fun `multi hop cycle is truncated`() {
        val s =
            state(
                comp("main", clips = listOf(preCompClip("toB", "b"))),
                comp("b", clips = listOf(preCompClip("toMain", "main"))),
            )
        val snapshot = PreCompEvaluator.evaluateAt(s, "main", 0L)
        assertTrue(snapshot.truncatedByCycleOrDepth)
    }

    @Test
    fun `dangling target is truncated`() {
        val s = state(comp("main", clips = listOf(preCompClip("dangling", "ghost"))))
        assertTrue(PreCompEvaluator.evaluateAt(s, "main", 0L).truncatedByCycleOrDepth)
    }

    @Test
    fun `depth beyond the maximum is truncated`() {
        val comps =
            (0 until 10).map { index ->
                val nextId = if (index + 1 < 10) "chain${index + 1}" else null
                comp(
                    "chain$index",
                    clips = listOfNotNull(nextId?.let { preCompClip("pc$index", it) }),
                )
            }
        val snapshot = PreCompEvaluator.evaluateAt(state(*comps.toTypedArray()), "chain0", 0L)
        assertTrue(snapshot.truncatedByCycleOrDepth)
        assertEquals(8, snapshot.maxDepthReached)
    }

    @Test
    fun `mapClipTimeToSourceUs clamps outside the clip window`() {
        val ramp = TimeRemapSpec.VelocityBezierCurve(curve(0L to 1f, 1_000_000L to 4f))
        val ramped = clip("c", timelineOutUs = 1_000_000L, sourceOutUs = 1_000L, timeRemap = ramp)
        assertEquals(0L, PreCompEvaluator.mapClipTimeToSourceUs(ramped, -500L))
        assertEquals(1_000L, PreCompEvaluator.mapClipTimeToSourceUs(ramped, 2_000_000L))
        val constant = clip("d", timelineOutUs = 1_000L, sourceOutUs = 500L)
        assertEquals(500L, PreCompEvaluator.mapClipTimeToSourceUs(constant, 5_000L))
    }

    @Test
    fun `opacity curve values are clamped to zero and one`() {
        val over =
            clip("over", transform = TransformBlock(curves = mapOf("opacity" to curve(0L to 2f))))
        val under =
            clip("under", transform = TransformBlock(curves = mapOf("opacity" to curve(0L to -1f))))
        val s = state(comp("main", clips = listOf(over, under)))
        val snapshot = PreCompEvaluator.evaluateAt(s, "main", 0L)
        assertEquals(1f, snapshot.samples.first { it.clipId == "over" }.effectiveOpacity)
        assertEquals(0f, snapshot.samples.first { it.clipId == "under" }.effectiveOpacity)
    }
}
