package com.kinetix3d.render.stage3d

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** TASK-017 WS-A: pure-JVM hardening tests for Stage3D/Filament/GLB/WBOIT (S3D-01..11). */
class Task017Stage3DHardeningTest {
    // ---- GLB / PNG helpers -------------------------------------------------

    private fun pad4(
        bytes: ByteArray,
        pad: Int,
    ): ByteArray {
        val rem = bytes.size % 4
        if (rem == 0) return bytes
        return ByteArray(bytes.size + (4 - rem)) { if (it < bytes.size) bytes[it] else pad.toByte() }
    }

    private fun glb(
        json: String,
        binData: ByteArray = ByteArray(0),
    ): ByteArray {
        val jsonPadded = pad4(json.toByteArray(Charsets.UTF_8), 0x20)
        val binPadded = if (binData.isNotEmpty()) pad4(binData, 0) else ByteArray(0)
        val total = 12 + 8 + jsonPadded.size + (if (binData.isNotEmpty()) 8 + binPadded.size else 0)
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(GlbValidator.GLB_MAGIC)
        buf.putInt(2)
        buf.putInt(total)
        buf.putInt(jsonPadded.size)
        buf.putInt(GlbValidator.CHUNK_JSON)
        buf.put(jsonPadded)
        if (binData.isNotEmpty()) {
            buf.putInt(binPadded.size)
            buf.putInt(GlbValidator.CHUNK_BIN)
            buf.put(binPadded)
        }
        return buf.array()
    }

    private fun putBe32(
        out: ByteArray,
        index: Int,
        value: Int,
    ) {
        out[index] = (value shr 24).toByte()
        out[index + 1] = (value shr 16).toByte()
        out[index + 2] = (value shr 8).toByte()
        out[index + 3] = value.toByte()
    }

    private fun pngHeader(
        width: Int,
        height: Int,
    ): ByteArray {
        val out = ByteArray(24)
        out[0] = 0x89.toByte()
        out[1] = 'P'.code.toByte()
        out[2] = 'N'.code.toByte()
        out[3] = 'G'.code.toByte()
        out[4] = 0x0D
        out[5] = 0x0A
        out[6] = 0x1A
        out[7] = 0x0A
        out[8] = 0
        out[9] = 0
        out[10] = 0
        out[11] = 13
        out[12] = 'I'.code.toByte()
        out[13] = 'H'.code.toByte()
        out[14] = 'D'.code.toByte()
        out[15] = 'R'.code.toByte()
        putBe32(out, 16, width)
        putBe32(out, 20, height)
        return out
    }

    private fun dataUri(
        mime: String,
        bytes: ByteArray,
    ): String = "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)

    private fun imageGlb(
        uri: String,
        binData: ByteArray = ByteArray(0),
    ): ByteArray =
        glb(
            """{"asset":{"version":"2.0"},"images":[{"uri":"$uri"}]}""",
            binData,
        )

    // ---- S3D-01 ------------------------------------------------------------

    @Test
    fun `S3D-01 accumulation dst alpha is GL_ONE for additive weights`() {
        assertEquals(1, WboitPass.ACCUM_DST_ALPHA)
    }

    @Test
    fun `S3D-01 resolveCompositeRgb normalizes accum and guards non-finite`() {
        val resolved = WboitPass.resolveCompositeRgb(2f, 1f, 0.5f, 2f)
        assertEquals(1f, resolved[0], 1e-4f)
        assertEquals(0.5f, resolved[1], 1e-4f)
        assertEquals(0.25f, resolved[2], 1e-4f)

        val guarded = WboitPass.resolveCompositeRgb(Float.NaN, Float.POSITIVE_INFINITY, 1f, Float.NaN)
        assertTrue(guarded.all { it.isFinite() && it in 0f..1e4f })

        val zeroAlpha = WboitPass.resolveCompositeRgb(1f, 1f, 1f, 0f)
        assertTrue(zeroAlpha.all { it.isFinite() && it >= 9999f })
    }

    // ---- S3D-02 ------------------------------------------------------------

    @Test
    fun `S3D-02 needsTargetReallocation detects width or height change`() {
        assertTrue(Stage3DEngine.needsTargetReallocation(480, 270, 960, 540))
        assertTrue(Stage3DEngine.needsTargetReallocation(480, 270, 480, 540))
        assertTrue(Stage3DEngine.needsTargetReallocation(480, 270, 960, 270))
        assertFalse(Stage3DEngine.needsTargetReallocation(480, 270, 480, 270))
    }

    // ---- S3D-03 ------------------------------------------------------------

    @Test
    fun `S3D-03 rejects oversized data URI PNG image`() {
        val result = GlbValidator.validate(imageGlb(dataUri("image/png", pngHeader(4096, 4096))))
        assertFalse(result.ok)
        assertEquals(4096, result.maxTextureDimension)
        assertTrue(result.errors.any { it.contains("texture dimension") })
    }

    @Test
    fun `S3D-03 accepts small data URI PNG image and records dimension`() {
        val result = GlbValidator.validate(imageGlb(dataUri("image/png", pngHeader(64, 32))))
        assertTrue(result.ok, result.errors.toString())
        assertEquals(64, result.maxTextureDimension)
    }

    @Test
    fun `S3D-03 rejects zero and unsigned overflow PNG IHDR dimensions`() {
        val zero = GlbValidator.validate(imageGlb(dataUri("image/png", pngHeader(0, 16))))
        assertFalse(zero.ok)
        assertTrue(zero.errors.any { it.contains("malformed embedded image") })

        // 0xFFFFFFFF as an unsigned u32 exceeds Int.MAX_VALUE.
        val overflow = GlbValidator.validate(imageGlb(dataUri("image/png", pngHeader(-1, 16))))
        assertFalse(overflow.ok)
        assertTrue(overflow.errors.any { it.contains("malformed embedded image") })
    }

    // ---- S3D-04 ------------------------------------------------------------

    @Test
    fun `S3D-04 rejects overflowing bufferView byteOffset plus byteLength`() {
        val png = pngHeader(16, 16)
        val json =
            """{"asset":{"version":"2.0"},"bufferViews":[""" +
                """{"buffer":0,"byteOffset":9223372036854775807,"byteLength":9223372036854775807}],""" +
                """"images":[{"bufferView":0,"mimeType":"image/png"}]}"""
        val result = GlbValidator.validate(glb(json, binData = png))
        assertFalse(result.ok)
        assertTrue(result.errors.any { it.contains("out of BIN chunk bounds") })
    }

    @Test
    fun `S3D-04 rejects negative or non-finite accessor count and saturates triangles`() {
        val negative =
            """{"asset":{"version":"2.0"},"accessors":[{"type":"SCALAR","count":-3}],""" +
                """"meshes":[{"primitives":[{"indices":0}]}]}"""
        val negativeResult = GlbValidator.validate(glb(negative))
        assertFalse(negativeResult.ok)
        assertTrue(negativeResult.errors.any { it.contains("accessors[0].count") })

        val nonFinite = """{"asset":{"version":"2.0"},"accessors":[{"type":"SCALAR","count":1e999}]}"""
        val nonFiniteResult = GlbValidator.validate(glb(nonFinite))
        assertTrue(nonFiniteResult.errors.any { it.contains("accessors[0].count") })

        val saturated =
            """{"asset":{"version":"2.0"},"accessors":[{"type":"SCALAR","count":9223372036854775807}],""" +
                """"meshes":[{"primitives":[{"indices":0},{"indices":0},{"indices":0},{"indices":0}]}]}"""
        assertEquals(Long.MAX_VALUE, GlbValidator.validate(glb(saturated)).triangleCount)
    }

    @Test
    fun `S3D-04 MiniJson rejects truncated trailing comma`() {
        assertNull(MiniJson.parse("""{"a":1,"""))
        assertNull(MiniJson.parse("[1,"))
        assertNull(MiniJson.parse("[1"))
        assertNull(MiniJson.parse("""{"a":1"""))
    }

    @Test
    fun `S3D-04 MiniJson rejects trailing garbage tokens after root`() {
        assertNull(MiniJson.parse("""{"a":1} garbage"""))
        assertNull(MiniJson.parse("""{} []"""))
        assertNotNull(MiniJson.parse("""{"a":1} """))
    }

    @Test
    fun `S3D-04 MiniJson rejects truncated unicode escape without throwing`() {
        assertNull(MiniJson.parse("""{"a":"\u12"}"""))
        assertNull(MiniJson.parse("""{"a":"\u1"""))
        assertNotNull(MiniJson.parse("""{"a":"\u0041"}"""))
    }

    // ---- S3D-05 ------------------------------------------------------------

    @Test
    fun `S3D-05 studioFaceRgbaBytes writes endian independent RGBA order`() {
        // Face 0 tint is (0.55, 0.60, 0.68): blue >= green >= red in memory.
        // A packed 0xAARRGGBB Int write would swap R and B on little-endian.
        val bytes = PbrLightRig.studioFaceRgbaBytes(0, 4)
        assertEquals(4 * 4 * 4, bytes.size)
        var i = 0
        while (i < bytes.size) {
            val r = bytes[i].toInt() and 0xFF
            val g = bytes[i + 1].toInt() and 0xFF
            val b = bytes[i + 2].toInt() and 0xFF
            val a = bytes[i + 3].toInt() and 0xFF
            assertEquals(0xFF, a)
            assertTrue(b >= g && g >= r, "expected [r,g,b,a] order, got [$r,$g,$b,$a]")
            i += 4
        }
    }

    @Test
    fun `S3D-05 studioFaceRgbaBytes preserves overhead warm tint and dark floor`() {
        fun avg(
            channel: Int,
            bytes: ByteArray,
        ): Double {
            var sum = 0L
            var n = 0
            var i = channel
            while (i < bytes.size) {
                sum += (bytes[i].toInt() and 0xFF).toLong()
                n++
                i += 4
            }
            return sum.toDouble() / n
        }
        val overhead = PbrLightRig.studioFaceRgbaBytes(2, 8)
        assertTrue(avg(0, overhead) > avg(2, overhead), "overhead face should be warm (R > B)")
        val floor = PbrLightRig.studioFaceRgbaBytes(3, 8)
        assertTrue(avg(0, floor) < 64.0 && avg(1, floor) < 64.0 && avg(2, floor) < 64.0)
    }

    // ---- S3D-10 ------------------------------------------------------------

    @Test
    fun `S3D-10 AutoIblProbe ignores NaN and Inf samples`() {
        val probe = AutoIblProbe()
        val allBad =
            probe.probeLuminance(
                floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
            )
        assertEquals(AutoIblProbe.DEFAULT_IBL_INTENSITY, allBad)

        val mixed =
            probe.probeLuminance(
                floatArrayOf(Float.NaN, 0.5f, 0.5f, Float.POSITIVE_INFINITY, 0.2f, 0.2f),
            )
        assertTrue(mixed.isFinite() && mixed in AutoIblProbe.MIN_IBL..AutoIblProbe.MAX_IBL)

        val cube = probe.neutralCubeSamples(level = Float.NaN)
        assertTrue(cube.all { it.isFinite() && it in 0f..1f })
    }

    // ---- S3D-06 ------------------------------------------------------------

    @Test
    fun `S3D-06 mutators and frameBounds ignore NaN and Inf inputs`() {
        val controller = Camera3DController()
        controller.setFov(Float.NaN)
        assertEquals(60f, controller.state.fovDegrees)
        controller.orbit(Float.POSITIVE_INFINITY, Float.NaN)
        assertEquals(0f, controller.state.orbitYawDegrees)
        assertEquals(0f, controller.state.orbitPitchDegrees)
        controller.setOrbit(Float.NaN, Float.NEGATIVE_INFINITY)
        assertEquals(0f, controller.state.orbitYawDegrees)
        assertEquals(0f, controller.state.orbitPitchDegrees)
        controller.dollyBy(Float.NaN)
        assertEquals(0f, controller.state.dolly)
        controller.dollyTo(Float.POSITIVE_INFINITY)
        assertEquals(0f, controller.state.dolly)

        controller.frameBounds(
            floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 3f),
            floatArrayOf(Float.NaN, 1f, Float.NEGATIVE_INFINITY),
        )
        val state = controller.state
        assertTrue(state.targetX.isFinite() && state.targetY.isFinite() && state.targetZ.isFinite())
        assertTrue(state.baseDistance.isFinite() && state.near.isFinite() && state.far.isFinite())

        controller.setClipPlanes(Float.NaN, Float.POSITIVE_INFINITY)
        assertTrue(controller.state.near.isFinite() && controller.state.far.isFinite())
        assertTrue(controller.distance().isFinite())
    }

    @Test
    fun `S3D-06 lookAt stays orthonormal for degenerate eye and parallel up`() {
        fun check(view: FloatArray) {
            val c0 = floatArrayOf(view[0], view[1], view[2])
            val c1 = floatArrayOf(view[4], view[5], view[6])
            val c2 = floatArrayOf(view[8], view[9], view[10])

            fun len(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])

            fun dot(
                a: FloatArray,
                b: FloatArray,
            ) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
            assertEquals(1f, len(c0), 1e-4f)
            assertEquals(1f, len(c1), 1e-4f)
            assertEquals(1f, len(c2), 1e-4f)
            assertEquals(0f, dot(c0, c1), 1e-4f)
            assertEquals(0f, dot(c0, c2), 1e-4f)
            assertEquals(0f, dot(c1, c2), 1e-4f)
        }
        // eye == center
        check(Camera3DController.lookAt(floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 2f, 3f), floatArrayOf(0f, 1f, 0f)))
        // forward parallel to up
        check(Camera3DController.lookAt(floatArrayOf(0f, 0f, 0f), floatArrayOf(0f, 5f, 0f), floatArrayOf(0f, 1f, 0f)))
    }

    @Test
    fun `S3D-06 perspective guards non-positive aspect and inverted planes`() {
        val zeroAspect = Camera3DController.perspective(60f, 0f, 0.1f, 100f)
        assertTrue(zeroAspect.all { it.isFinite() })
        assertEquals(-1f, zeroAspect[11])

        val negativeAspect = Camera3DController.perspective(60f, -2f, 0.1f, 100f)
        assertTrue(negativeAspect.all { it.isFinite() })

        val inverted = Camera3DController.perspective(60f, 2f, 10f, 1f)
        assertTrue(inverted.all { it.isFinite() })
        assertEquals(-1f, inverted[11])
    }

    // ---- S3D-08 ------------------------------------------------------------

    @Test
    fun `S3D-08 AlphaOver shader uses highp and clamps fg alpha`() {
        val shader = AlphaOverCompositePass.FRAGMENT_SHADER
        assertTrue(shader.contains("precision highp float"))
        assertFalse(shader.contains("precision mediump float"))
        assertTrue(shader.contains("clamp(fg.a, 0.0, 1.0)"))
    }
}
