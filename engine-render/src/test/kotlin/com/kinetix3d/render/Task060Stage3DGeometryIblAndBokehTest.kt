package com.kinetix3d.render

import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.kernels.ParticleBudgetPolicy
import com.kinetix3d.render.sim.AnalyticBokehDof
import com.kinetix3d.render.sim.FrustumPlanes3D
import com.kinetix3d.render.sim.InstanceBatchBuffer
import com.kinetix3d.render.sim.cullAndDepthSortInstances
import com.kinetix3d.render.stage3d.AutoIblProbe
import com.kinetix3d.render.stage3d.AutoIblShSampler
import com.kinetix3d.render.stage3d.ImagePlane3DBuilder
import com.kinetix3d.render.stage3d.PbrLightRig
import com.kinetix3d.render.stage3d.Stage3DMeshData
import com.kinetix3d.render.stage3d.Text3DExtrusionBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/** TASK-060 WS-1: pure-JVM Stage 3D geometry/IBL and particles cull/bokeh hardening. */
class Task060Stage3DGeometryIblAndBokehTest {
    private val square = floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f)

    // ===================== ImagePlane3DBuilder =====================

    @Test
    fun `image plane preserves aspect ratio and height`() {
        val wide = ImagePlane3DBuilder.build(2f, 1f)
        assertEquals(2f, extent(wide, 0), 1e-5f)
        assertEquals(1f, extent(wide, 1), 1e-5f)

        val tall = ImagePlane3DBuilder.build(0.5f, 2f)
        assertEquals(1f, extent(tall, 0), 1e-5f)
        assertEquals(2f, extent(tall, 1), 1e-5f)
    }

    @Test
    fun `image plane single sided has front normals and two triangles`() {
        val mesh = ImagePlane3DBuilder.build(1f, 1f)
        assertEquals(4, mesh.vertexCount)
        assertEquals(2, mesh.triangleCount)
        assertEquals(6, mesh.indices.size)
        for (i in 0 until mesh.vertexCount) {
            assertEquals(1f, component(mesh, i, 5), 0f)
            assertEquals(0f, component(mesh, i, 2), 0f)
        }
        assertTrue(mesh.hasFiniteAttributes())
    }

    @Test
    fun `image plane double sided mirrors back face normals and winding`() {
        val mesh = ImagePlane3DBuilder.build(1f, 1f, doubleSided = true)
        assertEquals(8, mesh.vertexCount)
        assertEquals(4, mesh.triangleCount)
        assertEquals(12, mesh.indices.size)
        for (i in 0 until 4) {
            assertEquals(1f, component(mesh, i, 5), 0f)
            assertEquals(-1f, component(mesh, i + 4, 5), 0f)
            assertEquals(1f - component(mesh, i, 6), component(mesh, i + 4, 6), 0f)
        }
        assertEquals(4, mesh.indices[6].toInt())
        assertEquals(6, mesh.indices[7].toInt())
        assertEquals(5, mesh.indices[8].toInt())
        assertTrue(mesh.hasFiniteAttributes())
    }

    @Test
    fun `image plane flip V inverts only UVs`() {
        val normal = ImagePlane3DBuilder.build(1.5f, 0.75f)
        val flipped = ImagePlane3DBuilder.build(1.5f, 0.75f, flipV = true)
        assertEquals(normal.vertexCount, flipped.vertexCount)
        for (i in 0 until normal.vertexCount) {
            for (channel in 0..5) {
                assertEquals(component(normal, i, channel), component(flipped, i, channel), 0f)
            }
            assertEquals(1f - component(normal, i, 7), component(flipped, i, 7), 0f)
        }
    }

    @Test
    fun `image plane sanitizes non finite aspect and height`() {
        val fallback = ImagePlane3DBuilder.build(Float.NaN, -2f)
        assertEquals(1f, extent(fallback, 0), 1e-5f)
        assertEquals(1f, extent(fallback, 1), 1e-5f)

        val clamped = ImagePlane3DBuilder.build(1_000f, 0.0001f)
        assertEquals(0.2f, extent(clamped, 0), 1e-4f)
        assertEquals(0.01f, extent(clamped, 1), 1e-4f)

        val infinite = ImagePlane3DBuilder.build(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        assertEquals(1f, extent(infinite, 0), 1e-5f)
        assertTrue(infinite.hasFiniteAttributes())
    }

    // ===================== Text3DExtrusionBuilder =====================

    @Test
    fun `text extrusion unit square has front back and outward side normals`() {
        val mesh = Text3DExtrusionBuilder.buildFromContour(square, 0.2f)
        assertEquals(16, mesh.vertexCount)
        assertEquals(12, mesh.triangleCount)
        assertTrue(mesh.hasFiniteAttributes())
        var front = 0
        var back = 0
        var side = 0
        for (i in 0 until mesh.vertexCount) {
            val nx = component(mesh, i, 3)
            val ny = component(mesh, i, 4)
            val nz = component(mesh, i, 5)
            assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-5f)
            if (abs(nz - 1f) < 1e-5f) {
                front++
            } else if (abs(nz + 1f) < 1e-5f) {
                back++
            } else {
                side++
                assertEquals(0f, nz, 0f)
                assertTrue(nx * component(mesh, i, 0) + ny * component(mesh, i, 1) > 0f)
            }
        }
        assertEquals(4, front)
        assertEquals(4, back)
        assertEquals(8, side)
    }

    @Test
    fun `text extrusion normalizes clockwise input to counter clockwise`() {
        val cw = FloatArray(square.size)
        val points = square.size / 2
        for (i in 0 until points) {
            cw[i * 2] = square[(points - 1 - i) * 2]
            cw[i * 2 + 1] = square[(points - 1 - i) * 2 + 1]
        }
        val fromCcw = Text3DExtrusionBuilder.buildFromContour(square, 0.2f)
        val fromCw = Text3DExtrusionBuilder.buildFromContour(cw, 0.2f)
        assertEquals(fromCcw.vertexCount, fromCw.vertexCount)
        assertEquals(fromCcw.triangleCount, fromCw.triangleCount)
        assertTrue(capTriangleCrossZ(fromCcw) > 0f)
        assertTrue(capTriangleCrossZ(fromCw) > 0f)
    }

    @Test
    fun `text extrusion triangulates concave L shape without overlaps`() {
        val lShape = floatArrayOf(0f, 0f, 2f, 0f, 2f, 1f, 1f, 1f, 1f, 2f, 0f, 2f)
        val mesh = Text3DExtrusionBuilder.buildFromContour(lShape, 0.3f)
        assertEquals(24, mesh.vertexCount)
        assertEquals(20, mesh.triangleCount)
        assertTrue(mesh.hasFiniteAttributes())
        assertEquals(3f, frontCapArea(mesh), 1e-3f)
    }

    @Test
    fun `text extrusion bevel insets caps and stays valid`() {
        val plain = Text3DExtrusionBuilder.buildFromContour(square, 0.4f)
        val beveled = Text3DExtrusionBuilder.buildFromContour(square, 0.4f, bevelSize = 0.05f)
        assertEquals(32, beveled.vertexCount)
        assertEquals(28, beveled.triangleCount)
        assertTrue(beveled.vertexCount > plain.vertexCount)
        assertTrue(beveled.triangleCount > plain.triangleCount)
        assertTrue(beveled.hasFiniteAttributes())
        var minCapX = Float.MAX_VALUE
        for (i in 0 until beveled.vertexCount) {
            if (component(beveled, i, 5) > 0.9f) minCapX = min(minCapX, abs(component(beveled, i, 0)))
        }
        assertTrue(minCapX > 0.9f)
        assertTrue(minCapX < 1f)
    }

    @Test
    fun `text extrusion rejects degenerate contours`() {
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(floatArrayOf(0f, 0f, 1f), 0.1f))
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(floatArrayOf(0f, 0f, 1f, 0f), 0.1f))
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(floatArrayOf(0f, 0f, 1f, 0f, 2f, 0f), 0.1f))
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(floatArrayOf(0f, 0f, 1f, 1f), 0.1f))
        assertEmpty(
            Text3DExtrusionBuilder.buildFromContour(
                floatArrayOf(Float.NaN, 0f, 1f, Float.NaN, 2f, 2f),
                0.1f,
            ),
        )
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(FloatArray(0), 0.1f))
        // Consecutive duplicates are filtered instead of rejected.
        val deduped =
            Text3DExtrusionBuilder.buildFromContour(
                floatArrayOf(0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
                0.1f,
            )
        assertEquals(16, deduped.vertexCount)
    }

    @Test
    fun `text extrusion enforces strict Tier3 vertex budget`() {
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(square, 0.1f, maxVertices = 12))
        assertEmpty(Text3DExtrusionBuilder.buildFromContour(square, 0.1f, maxVertices = 0))
        val exact = Text3DExtrusionBuilder.buildFromContour(square, 0.1f, maxVertices = 16)
        assertEquals(16, exact.vertexCount)
        assertEquals(12, exact.triangleCount)
    }

    // ===================== AutoIblShSampler =====================

    @Test
    fun `auto IBL uniform gray yields constant L0 and near zero higher bands`() {
        val bytes = grayImage(8, 32, 128)
        val result = AutoIblShSampler.sampleFromRgba8888(bytes, 8, 32, maxStride = 1)
        assertEquals(256, result.validPixelCount)
        assertEquals(result.shIrradiance[0], result.shIrradiance[1], 1e-5f)
        assertEquals(result.shIrradiance[1], result.shIrradiance[2], 1e-5f)
        val linear = (128f / 255f) * (128f / 255f)
        assertEquals(0.282095f * PI.toFloat() * linear, result.shIrradiance[0], 1e-3f)
        for (i in 3 until result.shIrradiance.size) {
            assertEquals(0f, result.shIrradiance[i], 1e-3f)
        }
    }

    @Test
    fun `auto IBL bright overhead biases positive Y`() {
        val width = 16
        val height = 16
        val bytes = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = (y * width + x) * 4
                val value = if (y < height / 2) 255 else 0
                bytes[offset] = value.toByte()
                bytes[offset + 1] = value.toByte()
                bytes[offset + 2] = value.toByte()
                bytes[offset + 3] = 255.toByte()
            }
        }
        val result = AutoIblShSampler.sampleFromRgba8888(bytes, width, height, maxStride = 1)
        assertTrue(result.shIrradiance[3] > 0.1f)
        assertEquals(0f, result.shIrradiance[6], 0.01f)
        assertEquals(0f, result.shIrradiance[9], 0.01f)
        assertTrue(result.cubeFaceRgb[6] > result.cubeFaceRgb[9])
    }

    @Test
    fun `auto IBL cube face dominance matches directional gradient`() {
        val width = 16
        val height = 8
        val bytes = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = (y * width + x) * 4
                val value = if (x < width / 2) 255 else 0
                bytes[offset] = value.toByte()
                bytes[offset + 1] = value.toByte()
                bytes[offset + 2] = value.toByte()
                bytes[offset + 3] = 255.toByte()
            }
        }
        val result = AutoIblShSampler.sampleFromRgba8888(bytes, width, height, maxStride = 1)
        assertTrue(result.cubeFaceRgb[12] > 0.9f)
        assertTrue(result.cubeFaceRgb[15] < 0.1f)
    }

    @Test
    fun `auto IBL size mismatch and zero dimensions fall back`() {
        val mismatch = AutoIblShSampler.sampleFromRgba8888(ByteArray(3), 2, 1)
        assertArrayEquals(PbrLightRig.STUDIO_SH_IRRADIANCE, mismatch.shIrradiance, 1e-6f)
        assertEquals(0, mismatch.validPixelCount)
        assertEquals(AutoIblProbe.DEFAULT_IBL_INTENSITY, mismatch.recommendedIntensity, 0f)
        for (value in mismatch.cubeFaceRgb) assertEquals(0.5f, value, 0f)

        val zeroDimensions = AutoIblShSampler.sampleFromRgba8888(ByteArray(0), 0, 0)
        assertEquals(0, zeroDimensions.validPixelCount)
        assertArrayEquals(PbrLightRig.STUDIO_SH_IRRADIANCE, zeroDimensions.shIrradiance, 1e-6f)
    }

    @Test
    fun `auto IBL output is finite and clamped`() {
        val random = Random(42)
        val bytes = ByteArray(32 * 16 * 4)
        random.nextBytes(bytes)
        val result = AutoIblShSampler.sampleFromRgba8888(bytes, 32, 16, maxStride = 1)
        assertTrue(result.validPixelCount > 0)
        for (value in result.shIrradiance) {
            assertTrue(value.isFinite())
            assertTrue(value in -4f..4f)
        }
        assertTrue(result.shIrradiance[0] >= 0f)
        assertTrue(result.shIrradiance[1] >= 0f)
        assertTrue(result.shIrradiance[2] >= 0f)
    }

    @Test
    fun `auto IBL recommended intensity stays in probe band`() {
        val black = AutoIblShSampler.sampleFromRgba8888(grayImage(4, 4, 0), 4, 4)
        val white = AutoIblShSampler.sampleFromRgba8888(grayImage(4, 4, 255), 4, 4)
        assertEquals(AutoIblProbe.MAX_IBL, black.recommendedIntensity, 1e-4f)
        assertEquals(AutoIblProbe.DEFAULT_IBL_INTENSITY, white.recommendedIntensity, 1e-4f)
        for (result in listOf(black, white)) {
            assertTrue(result.recommendedIntensity in AutoIblProbe.MIN_IBL..AutoIblProbe.MAX_IBL)
        }
    }

    // ===================== FrustumPlanes3D & cullAndDepthSortInstances =====================

    @Test
    fun `frustum identity extracts six unit planes`() {
        val extracted = FrustumPlanes3D.fromViewProjection(identity())
        assertNotNull(extracted)
        val frustum = extracted!!
        val planes = frustum.planes
        assertEquals(24, planes.size)
        for (plane in 0 until 6) {
            val nx = planes[plane * 4]
            val ny = planes[plane * 4 + 1]
            val nz = planes[plane * 4 + 2]
            assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-5f)
        }
        assertTrue(frustum.isSphereVisible(0f, 0f, 0f, 0.5f))
        assertFalse(frustum.isSphereVisible(2f, 0f, 0f, 0.1f))
        assertFalse(frustum.isSphereVisible(0f, 0f, 2f, 0.5f))
        assertTrue(frustum.isSphereVisible(1.5f, 0f, 0f, 1f))
        assertFalse(frustum.isSphereVisible(1.5f, 0f, 0f, 0f))
    }

    @Test
    fun `frustum rejects non finite and degenerate view projections`() {
        assertNull(FrustumPlanes3D.fromViewProjection(FloatArray(8)))
        assertNull(FrustumPlanes3D.fromViewProjection(FloatArray(16)))
        val nan = identity()
        nan[3] = Float.NaN
        assertNull(FrustumPlanes3D.fromViewProjection(nan))
        val infinite = identity()
        infinite[12] = Float.POSITIVE_INFINITY
        assertNull(FrustumPlanes3D.fromViewProjection(infinite))
        val frustum = FrustumPlanes3D.fromViewProjection(identity())!!
        assertFalse(frustum.isSphereVisible(Float.NaN, 0f, 0f, 1f))
        assertFalse(frustum.isSphereVisible(0f, Float.POSITIVE_INFINITY, 0f, 1f))
        // Negative radius is treated as 0.
        assertTrue(frustum.isSphereVisible(1f, 0f, 0f, -5f))
        assertFalse(frustum.isSphereVisible(1.5f, 0f, 0f, -1f))
    }

    @Test
    fun `frustum perspective culls behind camera and beyond far plane`() {
        val extracted = FrustumPlanes3D.fromViewProjection(perspective(60f, 1f, 0.1f, 100f))
        assertNotNull(extracted)
        val frustum = extracted!!
        assertTrue(frustum.isSphereVisible(0f, 0f, -1f, 0f))
        assertTrue(frustum.isSphereVisible(0f, 0f, -50f, 0f))
        assertFalse(frustum.isSphereVisible(0f, 0f, 1f, 0f))
        assertFalse(frustum.isSphereVisible(0f, 0f, -500f, 0f))
        assertFalse(frustum.isSphereVisible(500f, 0f, -1f, 0f))
    }

    @Test
    fun `cull sort orders back to front and is stable on ties`() {
        val data = FloatArray(3 * 8)
        data[2] = -3f
        data[8 + 2] = -1f
        data[16 + 2] = -2f
        val indices = IntArray(3)
        val depths = FloatArray(3)
        val result =
            cullAndDepthSortInstances(
                data,
                3,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_1,
                false,
                indices,
                depths,
            )
        assertEquals(3, result.visibleCount)
        assertEquals(listOf(0, 2, 1), result.sortedIndices.take(3))
        assertEquals(0, result.culledCount)
        assertEquals(0, result.budgetClampedCount)

        val tied = FloatArray(3 * 8)
        for (i in 0 until 3) tied[i * 8 + 2] = -2f
        val tiedResult =
            cullAndDepthSortInstances(
                tied,
                3,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_1,
                false,
                IntArray(3),
                FloatArray(3),
            )
        assertEquals(listOf(0, 1, 2), tiedResult.sortedIndices.take(3))
    }

    @Test
    fun `cull sort enforces particle budget and thermal scale`() {
        val count = 4_100
        val data = FloatArray(count * 8)
        for (i in 0 until count) data[i * 8 + 2] = -1f
        val indices = IntArray(count)
        val depths = FloatArray(count)
        val preview =
            cullAndDepthSortInstances(
                data,
                count,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_3,
                false,
                indices,
                depths,
            )
        val previewBudget = ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false)
        assertEquals(previewBudget, preview.visibleCount)
        assertEquals(count - previewBudget, preview.budgetClampedCount)
        assertEquals(0, preview.culledCount)

        val thermal =
            cullAndDepthSortInstances(
                data,
                count,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_3,
                false,
                indices,
                depths,
                thermalScale = 0.5f,
            )
        val thermalBudget = ParticleBudgetPolicy.maxParticles(HardwareTier.TIER_3, export = false, thermalScale = 0.5f)
        assertEquals(thermalBudget, thermal.visibleCount)
        assertEquals(count - thermalBudget, thermal.budgetClampedCount)

        val tierOne =
            cullAndDepthSortInstances(
                data,
                10,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_1,
                false,
                indices,
                depths,
            )
        assertEquals(0, tierOne.budgetClampedCount)

        val withNaN = FloatArray(2 * 8)
        withNaN[0] = Float.NaN
        val guarded =
            cullAndDepthSortInstances(
                withNaN,
                2,
                null,
                0f,
                0f,
                0f,
                HardwareTier.TIER_1,
                false,
                IntArray(2),
                FloatArray(2),
            )
        assertEquals(1, guarded.culledCount)
        assertEquals(1, guarded.visibleCount)
    }

    // ===================== AnalyticBokehDof & InstanceBatchBuffer =====================

    @Test
    fun `bokeh exact focus plane yields zero coc`() {
        assertEquals(0f, AnalyticBokehDof.circleOfConfusionPx(5f, 5f, 2.8f), 0f)
        assertEquals(0f, AnalyticBokehDof.circleOfConfusionPx(2.3f, 2.3f, 8f), 0f)
    }

    @Test
    fun `bokeh monotonic increase away from focus`() {
        val nearOne = AnalyticBokehDof.circleOfConfusionPx(4.5f, 5f, 2.8f)
        val nearTwo = AnalyticBokehDof.circleOfConfusionPx(3f, 5f, 2.8f)
        val farOne = AnalyticBokehDof.circleOfConfusionPx(6f, 5f, 2.8f)
        val farTwo = AnalyticBokehDof.circleOfConfusionPx(10f, 5f, 2.8f)
        assertTrue(nearOne < nearTwo)
        assertTrue(farOne < farTwo)
        assertTrue(farOne > 0f)
        assertEquals(4.0584f, farTwo, 0.01f)
    }

    @Test
    fun `bokeh smaller f stop widens coc`() {
        val wide = AnalyticBokehDof.circleOfConfusionPx(10f, 5f, 1.4f)
        val narrow = AnalyticBokehDof.circleOfConfusionPx(10f, 5f, 16f)
        assertTrue(wide > narrow)
    }

    @Test
    fun `bokeh energy conserving alpha shrinks with coc`() {
        assertEquals(0.8f, AnalyticBokehDof.energyConservingAlpha(0.8f, 0f, 20f), 0f)
        val small = AnalyticBokehDof.energyConservingAlpha(0.8f, 5f, 20f)
        val large = AnalyticBokehDof.energyConservingAlpha(0.8f, 10f, 20f)
        assertTrue(large < small)
        assertTrue(small < 0.8f)
        assertEquals(30f, AnalyticBokehDof.effectiveRadiusPx(20f, 10f), 0f)
        assertEquals(20f, AnalyticBokehDof.effectiveRadiusPx(20f, -5f), 0f)
        assertEquals(0f, AnalyticBokehDof.effectiveRadiusPx(Float.NaN, Float.NaN), 0f)
    }

    @Test
    fun `bokeh guards non finite inputs`() {
        val samples =
            listOf(
                AnalyticBokehDof.circleOfConfusionPx(Float.NaN, Float.NaN, Float.NaN, Float.NaN, 0f, 0f, Float.NaN),
                AnalyticBokehDof.circleOfConfusionPx(Float.POSITIVE_INFINITY, 5f, 2.8f),
                AnalyticBokehDof.circleOfConfusionPx(-1f, 5f, 2.8f),
                AnalyticBokehDof.circleOfConfusionPx(10f, 5f, 0f),
                AnalyticBokehDof.circleOfConfusionPx(0.05f, 0.05f, 2.8f),
            )
        for (sample in samples) {
            assertTrue("coc must stay finite: $sample", sample.isFinite())
            assertTrue(sample in 0f..48f)
        }
    }

    @Test
    fun `instance batch packs stride 8 with sanitization`() {
        val transforms =
            floatArrayOf(
                1f,
                2f,
                3f,
                4f,
                0.5f,
                0.6f,
                0.7f,
                0.8f,
                Float.NaN,
                5f,
                6f,
                7f,
                0f,
                0f,
                0f,
                0f,
            )
        val out = FloatArray(16)
        val written = InstanceBatchBuffer.pack(transforms, 2, out)
        assertEquals(2, written)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f, 0.5f, 0.6f, 0.7f, 0.8f), out.copyOfRange(0, 8), 0f)
        assertEquals(0f, out[8], 0f)
        assertEquals(5f, out[9], 0f)
    }

    @Test
    fun `instance batch packs stride 16 matrices and honors sorted indices`() {
        val transforms = FloatArray(32)
        transforms[12] = 1f
        transforms[13] = 2f
        transforms[14] = 3f
        transforms[28] = 4f
        transforms[29] = 5f
        transforms[30] = 6f
        val out = FloatArray(16)
        val written = InstanceBatchBuffer.pack(transforms, 2, out, sortedIndices = intArrayOf(1, 0), stride = 16)
        assertEquals(2, written)
        assertArrayEquals(floatArrayOf(4f, 5f, 6f, 1f, 1f, 1f, 1f, 1f), out.copyOfRange(0, 8), 0f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 1f, 1f, 1f, 1f, 1f), out.copyOfRange(8, 16), 0f)
    }

    @Test
    fun `instance batch validates bounds and output capacity`() {
        val transforms = FloatArray(24) { it.toFloat() }
        val out = FloatArray(24)
        val written = InstanceBatchBuffer.pack(transforms, 3, out, sortedIndices = intArrayOf(2, 7, 0))
        assertEquals(2, written)
        assertEquals(16f, out[0], 0f)
        assertEquals(0f, out[8], 0f)

        assertEquals(1, InstanceBatchBuffer.pack(transforms, 3, FloatArray(8)))
        assertEquals(1, InstanceBatchBuffer.pack(FloatArray(8), 100, FloatArray(8)))
    }

    // ===================== Helpers =====================

    private fun component(
        mesh: Stage3DMeshData,
        vertex: Int,
        channel: Int,
    ): Float = mesh.vertices[vertex * Stage3DMeshData.VERTEX_STRIDE + channel]

    private fun extent(
        mesh: Stage3DMeshData,
        axis: Int,
    ): Float {
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (i in 0 until mesh.vertexCount) {
            val value = component(mesh, i, axis)
            low = min(low, value)
            high = max(high, value)
        }
        return high - low
    }

    private fun assertEmpty(mesh: Stage3DMeshData) {
        assertEquals(0, mesh.vertexCount)
        assertEquals(0, mesh.triangleCount)
        assertEquals(0, mesh.vertices.size)
        assertEquals(0, mesh.indices.size)
    }

    private fun capTriangleCrossZ(mesh: Stage3DMeshData): Float {
        for (triangle in 0 until mesh.triangleCount) {
            val i0 = mesh.indices[triangle * 3].toInt()
            val i1 = mesh.indices[triangle * 3 + 1].toInt()
            val i2 = mesh.indices[triangle * 3 + 2].toInt()
            if (!isFrontCapVertex(mesh, i0) || !isFrontCapVertex(mesh, i1) || !isFrontCapVertex(mesh, i2)) {
                continue
            }
            return triangleCrossZ(mesh, i0, i1, i2)
        }
        return 0f
    }

    private fun frontCapArea(mesh: Stage3DMeshData): Float {
        var area = 0f
        for (triangle in 0 until mesh.triangleCount) {
            val i0 = mesh.indices[triangle * 3].toInt()
            val i1 = mesh.indices[triangle * 3 + 1].toInt()
            val i2 = mesh.indices[triangle * 3 + 2].toInt()
            if (!isFrontCapVertex(mesh, i0) || !isFrontCapVertex(mesh, i1) || !isFrontCapVertex(mesh, i2)) {
                continue
            }
            area += abs(triangleCrossZ(mesh, i0, i1, i2)) * 0.5f
        }
        return area
    }

    private fun isFrontCapVertex(
        mesh: Stage3DMeshData,
        vertex: Int,
    ): Boolean = component(mesh, vertex, 5) > 0.9f

    private fun triangleCrossZ(
        mesh: Stage3DMeshData,
        a: Int,
        b: Int,
        c: Int,
    ): Float {
        val ax = component(mesh, a, 0)
        val ay = component(mesh, a, 1)
        val abx = component(mesh, b, 0) - ax
        val aby = component(mesh, b, 1) - ay
        val acx = component(mesh, c, 0) - ax
        val acy = component(mesh, c, 1) - ay
        return abx * acy - aby * acx
    }

    private fun grayImage(
        width: Int,
        height: Int,
        value: Int,
    ): ByteArray {
        val bytes = ByteArray(width * height * 4)
        for (i in bytes.indices step 4) {
            bytes[i] = value.toByte()
            bytes[i + 1] = value.toByte()
            bytes[i + 2] = value.toByte()
            bytes[i + 3] = 255.toByte()
        }
        return bytes
    }

    private fun identity(): FloatArray =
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

    private fun perspective(
        fovDegrees: Float,
        aspect: Float,
        near: Float,
        far: Float,
    ): FloatArray {
        val f = (1.0 / tan(Math.toRadians(fovDegrees.toDouble() / 2.0))).toFloat()
        val rangeInv = 1f / (near - far)
        return floatArrayOf(
            f / aspect,
            0f,
            0f,
            0f,
            0f,
            f,
            0f,
            0f,
            0f,
            0f,
            (far + near) * rangeInv,
            -1f,
            0f,
            0f,
            2f * far * near * rangeInv,
            0f,
        )
    }
}
