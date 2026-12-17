package com.kinetix3d.render

import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.evaluator.ArcLengthTable
import com.kinetix3d.evaluator.FollowPathEvaluator
import com.kinetix3d.evaluator.PolygonEvaluator
import com.kinetix3d.model.PolygonShape
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Phase 4 curve-deform kernel.
 * 64x64 subdivided quad mesh (65x65 verts, 8192 triangles) deformed by a 512x3 RGBA32F LUT.
 */
class CurveDeformKernel {
    private var program = 0
    private var vbo = 0
    private var ibo = 0
    private var lutTexture = 0
    private var vertexCount = 0
    private var indexCount = 0
    private var lutSamples = LUT_SAMPLES
    private var cachedPolygonVersion: Long = Long.MIN_VALUE
    private var cpuFallback = false
    private var cpuVertexBuffer: FloatBuffer? = null

    var ready: Boolean = false
        private set

    fun ensureCreated(): Boolean {
        if (ready) return true
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, Phase4Shaders.CURVE_DEFORM_VERT)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, Phase4Shaders.CURVE_DEFORM_FRAG)
        if (!CurveDeformShaderCleanupPolicy.verifyOrCleanup(vs, fs) { GLES20.glDeleteShader(it) }) return false
        program = GLES20.glCreateProgram()
        if (program == 0) {
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return false
        }
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(program)
            program = 0
            return false
        }
        createMesh()
        if (!CurveDeformShaderCleanupPolicy.verifyMeshOrRelease(program, vbo, ibo) { release() }) return false
        ready = true
        return true
    }

    /**
     * Renders the deformed mesh. If RGBA32F LUT upload fails, falls back to CPU deformation.
     *
     * @param polygonVersion cache key for LUT
     */
    fun render(
        table: ArcLengthTable,
        polygonVersion: Long,
        deformStrength: Float,
        width: Int,
        height: Int,
        sourceTextureId: Int = 0,
        outputFramebuffer: Int = 0,
        tileOffsetX: Float = 0f,
        tileOffsetY: Float = 0f,
        tileScaleX: Float = 1f,
        tileScaleY: Float = 1f,
    ) {
        if (!ensureCreated()) return
        ensureLut(table, polygonVersion)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)

        val uArcLut = GLES20.glGetUniformLocation(program, "uArcLut")
        val uLutSamples = GLES20.glGetUniformLocation(program, "uLutSamples")
        val uDeformStrength = GLES20.glGetUniformLocation(program, "uDeformStrength")
        val uViewport = GLES20.glGetUniformLocation(program, "uViewport")
        val uSource = GLES20.glGetUniformLocation(program, "uSource")
        val uTileOffset = GLES20.glGetUniformLocation(program, "uTileOffset")
        val uTileScale = GLES20.glGetUniformLocation(program, "uTileScale")

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (cpuFallback) 0 else lutTexture)
        GLES20.glUniform1i(uArcLut, 0)
        GLES20.glUniform1i(uLutSamples, lutSamples)
        GLES20.glUniform1f(uDeformStrength, if (cpuFallback) 0f else deformStrength)
        GLES20.glUniform2f(uViewport, width.toFloat(), height.toFloat())
        GLES20.glUniform2f(uTileOffset, tileOffsetX, tileOffsetY)
        GLES20.glUniform2f(
            uTileScale,
            if (tileScaleX > 0f) tileScaleX else 1f,
            if (tileScaleY > 0f) tileScaleY else 1f,
        )

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sourceTextureId)
        GLES20.glUniform1i(uSource, 1)

        if (cpuFallback) {
            updateCpuVertices(table, deformStrength)
        }

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        val stride = 4 * 4
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, stride, 2 * 4)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES20.glDisableVertexAttribArray(0)
        GLES20.glDisableVertexAttribArray(1)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun ensureLut(
        table: ArcLengthTable,
        polygonVersion: Long,
    ) {
        if (polygonVersion == cachedPolygonVersion && (lutTexture != 0 || cpuFallback)) return
        cachedPolygonVersion = polygonVersion
        cpuFallback = false

        val data = buildLutTextureData(table, lutSamples)
        val buf =
            ByteBuffer
                .allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(data)
                    position(0)
                }
        if (lutTexture == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            lutTexture = ids[0]
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA32F,
            lutSamples,
            3, // rows: pos, tangent, normal
            0,
            GLES20.GL_RGBA,
            GLES20.GL_FLOAT,
            buf,
        )
        val err = GLES20.glGetError()
        if (err == GLES20.GL_INVALID_ENUM || err == GLES20.GL_INVALID_OPERATION || err != GLES20.GL_NO_ERROR) {
            // Automatic Tier-3 CPU fallback
            cpuFallback = true
            GLES20.glDeleteTextures(1, intArrayOf(lutTexture), 0)
            lutTexture = 0
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun createMesh() {
        val cols = GRID + 1
        val rows = GRID + 1
        vertexCount = cols * rows
        val verts = FloatArray(vertexCount * 4)
        var vi = 0
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                val fx = x.toFloat() / GRID
                val fy = y.toFloat() / GRID
                // aPos = (along, across) in 0..1, aUv = (along, across)
                verts[vi++] = fx
                verts[vi++] = fy
                verts[vi++] = fx
                verts[vi++] = fy
            }
        }
        val vBuf =
            ByteBuffer
                .allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(verts)
                    position(0)
                }
        cpuVertexBuffer =
            ByteBuffer
                .allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        vbo = ids[0]
        ibo = ids[1]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, vBuf, GLES20.GL_DYNAMIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        val indices = ShortArray(GRID * GRID * 6)
        var ii = 0
        for (y in 0 until GRID) {
            for (x in 0 until GRID) {
                val tl = (y * cols + x).toShort()
                val tr = (y * cols + x + 1).toShort()
                val bl = ((y + 1) * cols + x).toShort()
                val br = ((y + 1) * cols + x + 1).toShort()
                indices[ii++] = tl
                indices[ii++] = bl
                indices[ii++] = tr
                indices[ii++] = tr
                indices[ii++] = bl
                indices[ii++] = br
            }
        }
        indexCount = indices.size
        val iBuf =
            ByteBuffer
                .allocateDirect(indices.size * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer()
                .apply {
                    put(indices)
                    position(0)
                }
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, iBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun updateCpuVertices(
        table: ArcLengthTable,
        deformStrength: Float,
    ) {
        val cols = GRID + 1
        val rows = GRID + 1
        val out = FloatArray(cols * rows * 4)
        var vi = 0
        val total = table.totalLength
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                val fx = x.toFloat() / GRID
                val fy = y.toFloat() / GRID
                val d = fx * total
                val p = PolygonEvaluator.sampleAtArcLength(table, d)
                val angle = Math.toRadians(FollowPathEvaluator.tangentDegrees(table, d).toDouble()).toFloat()
                val nx = -sin(angle)
                val ny = cos(angle)
                val across = (fy - 0.5f) * 2f * 0.1f
                val defX = p.x + nx * across
                val defY = p.y + ny * across
                val s = deformStrength.coerceIn(0f, 1f)
                val finalX = fx + (defX - fx) * s
                val finalY = fy + (defY - fy) * s
                out[vi++] = finalX
                out[vi++] = finalY
                out[vi++] = fx
                out[vi++] = fy
            }
        }
        val buf = cpuVertexBuffer ?: return
        buf.position(0)
        buf.put(out)
        buf.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, out.size * 4, buf)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun release() {
        if (lutTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(lutTexture), 0)
            lutTexture = 0
        }
        if (vbo != 0) {
            GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
            vbo = 0
        }
        if (ibo != 0) {
            GLES20.glDeleteBuffers(1, intArrayOf(ibo), 0)
            ibo = 0
        }
        if (program != 0) {
            GLES20.glDeleteProgram(program)
            program = 0
        }
        cpuVertexBuffer = null
        cachedPolygonVersion = Long.MIN_VALUE
        cpuFallback = false
        ready = false
    }

    private fun compileShader(
        type: Int,
        source: String,
    ): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        const val GRID = 64
        const val LUT_SAMPLES = 512

        /**
         * Deterministic 64-bit FNV-1a + SplitMix64 hash over every field that affects the
         * curve-deform LUT: polygonId, closed, and each vertex's position, Bezier handles and
         * corner radius. Any vertex/handle drag therefore invalidates [ensureLut].
         */
        fun computePolygonVersion(shape: PolygonShape): Long {
            var h = -3750763034362895579L // FNV-1a 64-bit offset basis (0xcbf29ce484222325)

            fun mix(v: Long) {
                h = (h xor v) * 1099511628211L
            }

            fun mixFloat(f: Float) {
                val bits = if (f == 0f) 0 else f.toBits() // canonicalize -0.0f == +0.0f and canonical NaN
                mix(bits.toLong() and 0xFFFF_FFFFL)
            }

            mix(shape.polygonId.length.toLong())
            for (i in shape.polygonId.indices) mix(shape.polygonId[i].code.toLong())
            mix(if (shape.closed) 1L else 0L)
            mix(shape.vertices.size.toLong())
            for (v in shape.vertices) {
                mixFloat(v.x)
                mixFloat(v.y)
                mixFloat(v.inX)
                mixFloat(v.inY)
                mixFloat(v.outX)
                mixFloat(v.outY)
                mixFloat(v.cornerRadius)
            }
            h = h xor (h ushr 33)
            h *= -49064778989728563L
            h = h xor (h ushr 33)
            return if (h == Long.MIN_VALUE) h xor 1L else h
        }

        /** Composition-space point to tile-local clip space, mirroring CURVE_DEFORM_VERT. */
        fun projectToTileClip(
            compX: Float,
            compY: Float,
            tileOffsetX: Float = 0f,
            tileOffsetY: Float = 0f,
            tileScaleX: Float = 1f,
            tileScaleY: Float = 1f,
        ): Pair<Float, Float> {
            val sx = if (tileScaleX > 1e-5f) tileScaleX else 1f
            val sy = if (tileScaleY > 1e-5f) tileScaleY else 1f
            val tileX = (compX - tileOffsetX) / sx
            val tileY = (compY - tileOffsetY) / sy
            return Pair(tileX * 2f - 1f, tileY * 2f - 1f)
        }

        /** Composition-space UV to tile-local UV, mirroring the CURVE_DEFORM_VERT vUv mapping. */
        fun mapCompUvToTileUv(
            compU: Float,
            compV: Float,
            tileOffsetX: Float = 0f,
            tileOffsetY: Float = 0f,
            tileScaleX: Float = 1f,
            tileScaleY: Float = 1f,
        ): Pair<Float, Float> {
            val sx = if (tileScaleX > 1e-5f) tileScaleX else 1f
            val sy = if (tileScaleY > 1e-5f) tileScaleY else 1f
            return Pair((compU - tileOffsetX) / sx, (compV - tileOffsetY) / sy)
        }

        /**
         * Builds a 512x3 RGBA32F LUT (row 0=pos, row 1=tangent, row 2=normal).
         * This is the data uploaded to the LUT texture.
         */
        fun buildLutTextureData(
            table: ArcLengthTable,
            samples: Int = LUT_SAMPLES,
        ): FloatArray {
            val n = max(2, samples)
            val out = FloatArray(n * 3 * 4)
            val total = table.totalLength
            for (i in 0 until n) {
                val t = if (n == 1) 0f else i.toFloat() / (n - 1).toFloat()
                val d = t * total
                val p = PolygonEvaluator.sampleAtArcLength(table, d)
                val angleDeg = FollowPathEvaluator.tangentDegrees(table, d)
                val angle = Math.toRadians(angleDeg.toDouble()).toFloat()
                val tx = cos(angle)
                val ty = sin(angle)
                val nx = -ty
                val ny = tx

                val row0 = (0 * n + i) * 4
                out[row0 + 0] = p.x
                out[row0 + 1] = p.y
                out[row0 + 2] = if (total <= 0f) 0f else d / total
                out[row0 + 3] = 1f

                val row1 = (1 * n + i) * 4
                out[row1 + 0] = tx
                out[row1 + 1] = ty
                out[row1 + 2] = angle
                out[row1 + 3] = 0f

                val row2 = (2 * n + i) * 4
                out[row2 + 0] = nx
                out[row2 + 1] = ny
                out[row2 + 2] = 0f
                out[row2 + 3] = 0f
            }
            return out
        }
    }
}

/**
 * Pure-Kotlin GL resource cleanup policy for [CurveDeformKernel.ensureCreated].
 * Kept public so cross-module hardware smoke tests can exercise the exact
 * branches without an EGL context.
 */
object CurveDeformShaderCleanupPolicy {
    /** True when both shader handles are live; otherwise deletes whatever compiled and returns false. */
    inline fun verifyOrCleanup(
        vs: Int,
        fs: Int,
        deleteShader: (Int) -> Unit,
    ): Boolean {
        if (vs > 0 && fs > 0) return true
        if (vs > 0) deleteShader(vs)
        if (fs > 0) deleteShader(fs)
        return false
    }

    /** True when the program and both mesh buffers are live; otherwise releases everything and returns false. */
    inline fun verifyMeshOrRelease(
        program: Int,
        vbo: Int,
        ibo: Int,
        releaseResources: () -> Unit,
    ): Boolean {
        if (program > 0 && vbo > 0 && ibo > 0) return true
        releaseResources()
        return false
    }
}
