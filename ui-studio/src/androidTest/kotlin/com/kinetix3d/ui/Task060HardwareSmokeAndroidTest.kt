package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.sim.AnalyticBokehDof
import com.kinetix3d.render.sim.FrustumPlanes3D
import com.kinetix3d.render.sim.cullAndDepthSortInstances
import com.kinetix3d.render.stage3d.AutoIblProbe
import com.kinetix3d.render.stage3d.AutoIblShSampler
import com.kinetix3d.render.stage3d.ImagePlane3DBuilder
import com.kinetix3d.render.stage3d.Text3DExtrusionBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task060HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_060_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun stage3d_geometry_builders_and_tier3_cap() {
        val plane = ImagePlane3DBuilder.build(aspectRatio = 16f / 9f, doubleSided = true)
        assertTrue(plane.hasFiniteAttributes())
        assertEquals(8, plane.vertexCount)
        assertEquals(4, plane.triangleCount)
        val single = ImagePlane3DBuilder.build(aspectRatio = Float.NaN, heightMeters = -1f)
        assertTrue(single.hasFiniteAttributes())
        assertEquals(4, single.vertexCount)
        val square = floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f)
        val extruded = Text3DExtrusionBuilder.buildFromContour(square, depth = 0.2f)
        assertTrue(extruded.hasFiniteAttributes())
        assertTrue(extruded.vertexCount <= Text3DExtrusionBuilder.MAX_VERTICES_TIER3)
        assertTrue(extruded.triangleCount <= Text3DExtrusionBuilder.MAX_TRIANGLES_TIER3)
        verifiedChecks += "stage3d_geometry_builders_and_tier3_cap"
    }

    @Test
    fun auto_ibl_sh_sampler_luminance_invariants() {
        val width = 8
        val height = 8
        val rgba = ByteArray(width * height * 4) { i -> if (i % 4 == 3) 0xFF.toByte() else 0x80.toByte() }
        val result = AutoIblShSampler.sampleFromRgba8888(rgba, width, height)
        assertEquals(27, result.shIrradiance.size)
        assertEquals(18, result.cubeFaceRgb.size)
        assertTrue(result.shIrradiance.all { it.isFinite() && it >= -4f && it <= 4f })
        assertTrue(result.shIrradiance[0] >= 0f)
        assertTrue(result.recommendedIntensity >= AutoIblProbe.MIN_IBL)
        assertTrue(result.recommendedIntensity <= AutoIblProbe.MAX_IBL)
        val mismatch = AutoIblShSampler.sampleFromRgba8888(ByteArray(3), width, height)
        assertEquals(27, mismatch.shIrradiance.size)
        verifiedChecks += "auto_ibl_sh_sampler_luminance_invariants"
    }

    @Test
    fun particles3d_frustum_cull_zsort_and_bokeh() {
        val identity =
            floatArrayOf(
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                0f,
                1f,
            )
        val frustum = FrustumPlanes3D.fromViewProjection(identity)
        assertTrue(frustum != null)
        assertTrue(frustum!!.isSphereVisible(0f, 0f, 0f, 0.5f))
        assertTrue(!frustum.isSphereVisible(5f, 0f, 0f, 0.5f))
        val data = FloatArray(3 * 8)
        val depths = floatArrayOf(0.1f, 0.5f, 0.9f)
        for (i in depths.indices) {
            data[i * 8 + 2] = depths[i]
            data[i * 8 + 3] = 1f
            data[i * 8 + 7] = 1f
        }
        val outIndices = IntArray(3)
        val outDepths = FloatArray(3)
        val result =
            cullAndDepthSortInstances(
                data,
                3,
                frustum,
                0f,
                0f,
                0f,
                HardwareTier.TIER_1,
                false,
                outIndices,
                outDepths,
            )
        assertEquals(3, result.visibleCount)
        assertEquals(listOf(2, 1, 0), outIndices.take(3).toList())
        assertTrue(outDepths[0] >= outDepths[1] && outDepths[1] >= outDepths[2])
        assertEquals(0f, AnalyticBokehDof.circleOfConfusionPx(5f, 5f, 2.8f), 1e-6f)
        val blurred = AnalyticBokehDof.circleOfConfusionPx(10f, 5f, 2.8f)
        assertTrue(blurred.isFinite() && blurred > 0f)
        assertEquals(0.8f, AnalyticBokehDof.energyConservingAlpha(0.8f, 0f, 10f), 1e-6f)
        val alpha = AnalyticBokehDof.energyConservingAlpha(0.8f, 10f, 10f)
        assertTrue(alpha < 0.8f && alpha >= 0f)
        verifiedChecks += "particles3d_frustum_cull_zsort_and_bokeh"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
