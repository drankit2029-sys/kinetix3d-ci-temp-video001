package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.evaluator.PreCompEvaluator
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.PreCompClipPayload
import com.kinetix3d.model.PreCompDiagnosticCode
import com.kinetix3d.model.PreCompHelper
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task061HardwareSmokeAndroidTest {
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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_061_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun precomp_create_and_unpack_roundtrip() {
        val project = demoProjectState()
        val before = project.activeComposition().clips.mapValues { it.value.timelineInUs to it.value.timelineOutUs }
        val created = PreCompHelper.createPreCompFromClips(project, setOf("Title", "Logo"), "sub1", "Sub One")
        assertTrue(created.diagnostics.toString(), created.isSuccess)
        val afterCreate = created.state
        val parentAfterCreate = afterCreate.activeComposition()
        assertEquals(5, parentAfterCreate.clips.size)
        assertTrue(afterCreate.compositions.containsKey("sub1"))
        val sub = afterCreate.compositions.getValue("sub1")
        assertEquals(2, sub.clips.size)
        assertEquals(0L, sub.clips.getValue("Title").timelineInUs)
        assertEquals(4_000_000L, sub.clips.getValue("Title").timelineOutUs)
        assertEquals(12_000_000L, sub.clips.getValue("Logo").timelineInUs)
        val precomp = parentAfterCreate.clips.getValue(created.createdClipId!!)
        assertEquals(2_000_000L, precomp.timelineInUs)
        assertEquals(19_000_000L, precomp.timelineOutUs)
        assertTrue(PreCompHelper.validatePreCompGraph(afterCreate).isValid)
        val unpacked = PreCompHelper.unPreComp(afterCreate, created.createdClipId!!)
        assertTrue(unpacked.diagnostics.toString(), unpacked.isSuccess)
        val restored = unpacked.state.activeComposition()
        assertEquals(6, restored.clips.size)
        assertFalse(restored.clips.containsKey(created.createdClipId!!))
        assertFalse(unpacked.state.compositions.containsKey("sub1"))
        for ((clipId, range) in before) {
            val clip = restored.clips.getValue(clipId)
            assertEquals("range of $clipId", range, clip.timelineInUs to clip.timelineOutUs)
        }
        verifiedChecks += "precomp_create_and_unpack_roundtrip"
    }

    @Test
    fun precomp_cycle_and_depth_validation() {
        val cycle = chainState(listOf("A", "B"), cycle = true)
        val cycleCodes = PreCompHelper.validatePreCompGraph(cycle).diagnostics.map { it.code }
        assertTrue(cycleCodes.toString(), cycleCodes.contains(PreCompDiagnosticCode.CYCLE_DETECTED))
        val self = chainState(listOf("Solo"), cycle = true)
        val selfCodes = PreCompHelper.validatePreCompGraph(self).diagnostics.map { it.code }
        assertTrue(selfCodes.toString(), selfCodes.contains(PreCompDiagnosticCode.CYCLE_DETECTED))
        val deep = chainState((0 until 10).map { "C$it" })
        val deepResult = PreCompHelper.validatePreCompGraph(deep)
        assertTrue(
            deepResult.diagnostics.toString(),
            deepResult.diagnostics.any { it.code == PreCompDiagnosticCode.MAX_DEPTH_EXCEEDED },
        )
        assertTrue(deepResult.maxObservedDepth > PreCompHelper.DEFAULT_MAX_DEPTH)
        val dangling = chainState(listOf("Only"))
        val withGhost =
            dangling.copy(
                compositions =
                    persistentMapOf(
                        "Only" to
                            dangling.compositions.getValue("Only").copy(
                                clips =
                                    persistentMapOf(
                                        "ghost_clip" to
                                            ClipNode(
                                                clipId = "ghost_clip",
                                                trackId = "V1",
                                                timelineInUs = 0L,
                                                timelineOutUs = 1_000_000L,
                                                payload = PreCompClipPayload(targetCompId = "ghost"),
                                            ),
                                    ),
                            ),
                    ),
            )
        assertTrue(
            PreCompHelper
                .validatePreCompGraph(withGhost)
                .diagnostics
                .any { it.code == PreCompDiagnosticCode.MISSING_TARGET_COMP },
        )
        verifiedChecks += "precomp_cycle_and_depth_validation"
    }

    @Test
    fun precomp_evaluator_flattening_and_remap() {
        val project = demoProjectState()
        val created = PreCompHelper.createPreCompFromClips(project, setOf("Title", "B-Roll"), "sub2", "Sub Two")
        assertTrue(created.diagnostics.toString(), created.isSuccess)
        val frame = PreCompEvaluator.evaluateAt(created.state, "main", 3_000_000L)
        assertFalse(frame.truncatedByCycleOrDepth)
        val nested = frame.samples.filter { it.compId == "sub2" }
        assertTrue(frame.samples.toString(), nested.isNotEmpty())
        assertEquals(1, nested.first().nestingDepth)
        assertTrue(nested.first().compPath.contains("sub2"))
        assertEquals(1f, nested.first().effectiveOpacity, 1e-4f)
        assertEquals(frame.samples.map { it.zOrderKey }, frame.samples.map { it.zOrderKey }.sorted())
        val forward =
            ClipNode(
                clipId = "remap_f",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 10_000_000L,
                sourceInUs = 2_000_000L,
                sourceOutUs = 8_000_000L,
                timeRemap = TimeRemapSpec.ConstantRate(2f),
            )
        assertEquals(4_000_000L, PreCompEvaluator.mapClipTimeToSourceUs(forward, 1_000_000L))
        assertEquals(
            6_000_000L,
            PreCompEvaluator.mapClipTimeToSourceUs(forward.copy(reversed = true), 1_000_000L),
        )
        assertEquals(
            8_000_000L,
            PreCompEvaluator.mapClipTimeToSourceUs(forward.copy(reversed = true), 0L),
        )
        val ramp =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0.2f),
                    Keyframe(1_000_000L, 4f),
                ),
            )
        val bezier = forward.copy(timeRemap = TimeRemapSpec.VelocityBezierCurve(ramp))
        val start = PreCompEvaluator.mapClipTimeToSourceUs(bezier, 0L)
        val mid1 = PreCompEvaluator.mapClipTimeToSourceUs(bezier, 2_500_000L)
        val mid2 = PreCompEvaluator.mapClipTimeToSourceUs(bezier, 5_000_000L)
        val end = PreCompEvaluator.mapClipTimeToSourceUs(bezier, 10_000_000L)
        assertTrue("$start <= $mid1 <= $mid2 <= $end", start <= mid1 && mid1 <= mid2 && mid2 <= end)
        assertEquals(2_000_000L, start)
        assertEquals(8_000_000L, end)
        val halted = PreCompEvaluator.evaluateAt(chainState(listOf("A", "B"), cycle = true), "A", 0L)
        assertTrue(halted.truncatedByCycleOrDepth)
        val deepHalt = PreCompEvaluator.evaluateAt(chainState((0 until 10).map { "D$it" }), "D0", 0L)
        assertTrue(deepHalt.truncatedByCycleOrDepth)
        verifiedChecks += "precomp_evaluator_flattening_and_remap"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private fun chainState(
        ids: List<String>,
        cycle: Boolean = false,
    ): ProjectState {
        val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
        val comps =
            ids.mapIndexed { index, id ->
                val next =
                    when {
                        index + 1 < ids.size -> ids[index + 1]
                        cycle -> ids.first()
                        else -> null
                    }
                val clips =
                    if (next == null) {
                        persistentMapOf()
                    } else {
                        persistentMapOf(
                            "link_$index" to
                                ClipNode(
                                    clipId = "link_$index",
                                    trackId = "V1",
                                    timelineInUs = 0L,
                                    timelineOutUs = 1_000_000L,
                                    payload = PreCompClipPayload(targetCompId = next),
                                ),
                        )
                    }
                id to CompositionGraph(id, id, settings, clips, persistentListOf(TrackNode("V1", TrackType.VIDEO)))
            }
        return ProjectState(
            projectId = "chain",
            settings = settings,
            compositions = persistentMapOf(*comps.toTypedArray()),
            activeCompId = ids.first(),
        )
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
