package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.evaluator.FloatKeyframeLerp
import com.kinetix3d.evaluator.KeyframeEvaluator
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.Extrapolation
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectEditor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TrackNode
import com.kinetix3d.model.TrackType
import com.kinetix3d.render.export.ExportCodecRequest
import com.kinetix3d.render.export.ExportCodecSelector
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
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
 * TASK-042 consolidated hardware smoke (SM-M366B SDK 37 and AVD): the 4
 * cross-module public-API checks from §4.1 (project editor locks/slide, keyframe
 * finiteness, codec selector NaN FPS). No Compose or UI-test framework is used
 * here; the failure-aware TestWatcher writes files/wave_042_out/wave_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task042HardwareSmokeAndroidTest {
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
                val outDir = File(context.filesDir, OUT_DIR_NAME).apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "wave_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun asset(
        id: String,
        durationUs: Long,
    ): MediaAssetDescriptor =
        MediaAssetDescriptor(
            assetId = id,
            uri = "/tmp/$id.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1,
            kind = AssetKind.VIDEO,
            durationUs = durationUs,
        )

    private fun stateOf(
        vararg clips: ClipNode,
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        media: List<MediaAssetDescriptor> = emptyList(),
    ): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                tracks = tracks.toPersistentList(),
                clips = persistentMapOf(*clips.map { it.clipId to it }.toTypedArray()),
            )
        return ProjectState(
            projectId = "task042-smoke",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
            mediaPool = persistentMapOf(*media.map { it.assetId to it }.toTypedArray()),
        )
    }

    @Test
    fun projectEditorSlideClipLockedAndReversed() {
        val locked =
            stateOf(
                ClipNode("c", "V1", 1_000_000L, 2_000_000L),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)),
            )
        assertSame(
            "slideClip on a locked track must return the original state",
            locked,
            ProjectEditor.slideClip(locked, "c", 500_000L),
        )

        val clip = ClipNode("c", "V1", 1_000_000L, 2_000_000L)
        val next =
            ClipNode(
                "n",
                "V1",
                2_000_000L,
                3_000_000L,
                sourceInUs = 1_000_000L,
                sourceOutUs = 4_000_000L,
                reversed = true,
                assetId = "a1",
            )
        val media = listOf(asset("a1", 5_000_000L))
        val moved = ProjectEditor.slideClip(stateOf(clip, next, media = media), "c", 500_000L)
        val updated = moved.activeComposition().clips.getValue("n")
        assertEquals(1_000_000L, updated.sourceInUs)
        assertEquals(3_500_000L, updated.sourceOutUs)
        assertEquals(2_500_000L, updated.timelineInUs)
        assertTrue(updated.sourceInUs < updated.sourceOutUs)
        verifiedChecks += "project_editor_slide_clip_locked_and_reversed"
    }

    @Test
    fun projectEditorAddClipLockedTrack() {
        val locked =
            stateOf(
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO, isLocked = true),
                        TrackNode("V2", TrackType.VIDEO),
                    ),
            )
        assertSame("addClip must refuse a locked track", locked, ProjectEditor.addClip(locked, "V1", 0L, 1_000_000L))
        val inserted = ProjectEditor.addClip(locked, "V2", 0L, 1_000_000L)
        assertEquals(
            "V2",
            inserted
                .activeComposition()
                .clips.values
                .single()
                .trackId,
        )
        verifiedChecks += "project_editor_add_clip_locked_track"
    }

    @Test
    fun keyframeEvaluatorExtrapolateLinearFinite() {
        val curve = KeyframeCurve(listOf(Keyframe(0L, 0f), Keyframe(1L, 1e30f)), Extrapolation.LINEAR)
        val evaluated = KeyframeEvaluator.evaluateFloat(curve, 1_000_000_000L)
        val lerped = FloatKeyframeLerp.lerp(0f, 1e30f, 1_000_000_000f)
        assertTrue("evaluateFloat must stay finite, got $evaluated", evaluated.isFinite())
        assertTrue("FloatKeyframeLerp must stay finite, got $lerped", lerped.isFinite())
        verifiedChecks += "keyframe_evaluator_extrapolate_linear_finite"
    }

    @Test
    fun exportCodecSelectorNanFpsSafe() {
        val profile =
            DeviceCapabilityProfile(
                tier = HardwareTier.TIER_1,
                maxHwDecoders = 4,
                supportsRgba16f = true,
                supportsAhbZeroCopy = true,
                maxTextureSize = 8192,
                safeVramBudgetMb = 32,
                decodeMatrix = emptyMap(),
                largeMemoryClassMb = 8192,
            )
        val seen = mutableListOf<Double>()
        val choice =
            ExportCodecSelector.select(
                ExportCodecRequest(1920, 1080, Double.NaN, profile),
                probe = { _, _, _, probedFps, _, _, _ ->
                    seen.add(probedFps)
                    true
                },
            )
        assertTrue("choice fps must be finite, got ${choice.fps}", choice.fps.isFinite())
        assertEquals(30.0, choice.fps, 0.0)
        assertTrue(seen.isNotEmpty() && seen.all { it.isFinite() && it == 30.0 })
        verifiedChecks += "export_codec_selector_nan_fps_safe"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 4
        const val OUT_DIR_NAME = "wave_042_out"
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
