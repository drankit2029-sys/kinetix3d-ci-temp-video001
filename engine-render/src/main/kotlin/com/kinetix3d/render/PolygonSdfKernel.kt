package com.kinetix3d.render

import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Phase 4 polygon SDF kernel (GPU CSG path).
 *
 * Uploads flattened segments into a std140 UBO and renders via FullscreenQuadEs3.
 */
class PolygonSdfKernel {
    private val quad = FullscreenQuadEs3()
    private var uboId: Int = 0
    var ready: Boolean = false
        private set

    private val uboScratchFloats = FloatArray(MAX_SEGMENTS * 2 * 4)
    private val uboScratchBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(MAX_SEGMENTS * 2 * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    internal fun scratchBufferIdentityHash(): Int = System.identityHashCode(uboScratchBuffer)

    internal fun scratchFloatAt(index: Int): Float = uboScratchFloats[index]

    /**
     * Packs primary + secondary polygon segments and feathers into the reusable
     * [uboScratchFloats] scratch array (zeroing stale tails), mirrors them into
     * [uboScratchBuffer] and returns `segCount to segCount2`.
     */
    internal fun packSegmentsIntoScratch(
        shape: PolygonShape,
        second: PolygonShape?,
        effectiveFeather: Float,
    ): Pair<Int, Int> {
        val (segments, feathers) = flatten(shape, effectiveFeather)
        val (segments2, feathers2) =
            if (second != null) {
                flatten(second, effectiveFeather)
            } else {
                Pair(emptyList(), emptyList())
            }
        val segCount = min(MAX_SEGMENTS, segments.size)
        val segCount2 = min(MAX_SEGMENTS - segCount, segments2.size)
        uboScratchFloats.fill(0f)
        // block 0: segments [0 .. MAX_SEGMENTS)
        for (i in 0 until segCount) {
            val s = segments[i]
            val o = i * 4
            uboScratchFloats[o + 0] = s[0]
            uboScratchFloats[o + 1] = s[1]
            uboScratchFloats[o + 2] = s[2]
            uboScratchFloats[o + 3] = s[3]
        }
        val secondOffset = segCount
        for (i in 0 until segCount2) {
            val s = segments2[i]
            val o = (secondOffset + i) * 4
            uboScratchFloats[o + 0] = s[0]
            uboScratchFloats[o + 1] = s[1]
            uboScratchFloats[o + 2] = s[2]
            uboScratchFloats[o + 3] = s[3]
        }
        // block 1: feathers [MAX_SEGMENTS .. 2*MAX_SEGMENTS)
        val featherBase = MAX_SEGMENTS * 4
        for (i in 0 until segCount) {
            val f = feathers[i]
            val o = featherBase + i * 4
            uboScratchFloats[o + 0] = f[0]
            uboScratchFloats[o + 1] = f[1]
            uboScratchFloats[o + 2] = f[2]
            uboScratchFloats[o + 3] = f[3]
        }
        for (i in 0 until segCount2) {
            val f = feathers2[i]
            val o = featherBase + (secondOffset + i) * 4
            uboScratchFloats[o + 0] = f[0]
            uboScratchFloats[o + 1] = f[1]
            uboScratchFloats[o + 2] = f[2]
            uboScratchFloats[o + 3] = f[3]
        }
        uboScratchBuffer.clear()
        uboScratchBuffer.put(uboScratchFloats)
        uboScratchBuffer.flip()
        return segCount to segCount2
    }

    fun ensureCreated(): Boolean {
        if (ready) return true
        ready = quad.create(Phase4Shaders.POLYGON_SDF_FRAG)
        if (!ready) return false
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        uboId = ids[0]
        if (uboId == 0) {
            quad.release()
            ready = false
            return false
        }
        val totalBytes = (MAX_SEGMENTS * 2) * 4 * 4 // 2 vec4 arrays * 256 * 16 bytes = 8192
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, uboId)
        GLES30.glBufferData(GLES30.GL_UNIFORM_BUFFER, totalBytes, null, GLES20.GL_DYNAMIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, 0)
        return true
    }

    fun draw(
        shape: PolygonShape,
        second: PolygonShape? = null,
        width: Int = 1,
        height: Int = 1,
        outputFramebuffer: Int = 0,
        sourceTexture: Int = 0,
        mode: Int = 0,
        invert: Boolean = false,
        featherOverride: Float? = null,
        strokeWidth: Float = 0.01f,
        tileOffsetX: Float = 0f,
        tileOffsetY: Float = 0f,
        tileScaleX: Float = 1f,
        tileScaleY: Float = 1f,
    ): Boolean {
        val params =
            PolygonSdfDrawPolicy.sanitize(
                width = width,
                height = height,
                featherOverride = featherOverride,
                shapeFeather = shape.feather,
                opacity = shape.opacity,
                mode = mode,
                strokeWidth = strokeWidth,
                tileOffsetX = tileOffsetX,
                tileOffsetY = tileOffsetY,
                tileScaleX = tileScaleX,
                tileScaleY = tileScaleY,
            ) ?: return false
        if (!ensureCreated()) return false
        val (segCount, segCount2) = packSegmentsIntoScratch(shape, second, params.effectiveFeather)

        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, uboId)
        GLES30.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, uboScratchFloats.size * 4, uboScratchBuffer)
        val blockIndex = GLES30.glGetUniformBlockIndex(quad.programId, "PolygonData")
        if (blockIndex >= 0) {
            GLES30.glUniformBlockBinding(quad.programId, blockIndex, 0)
            GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, uboId)
        }

        GLES20.glUseProgram(quad.programId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uSegmentCount"), segCount)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uSegmentCount2"), segCount2)
        GLES20.glUniform4f(
            GLES20.glGetUniformLocation(quad.programId, "uColor"),
            1f,
            1f,
            1f,
            params.opacity,
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(quad.programId, "uFeather"), params.effectiveFeather)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uMode"), params.mode)
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(quad.programId, "uStrokeWidth"),
            params.strokeWidth,
        )
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uUseSecond"), if (segCount2 > 0) 1 else 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uCsgOp"), shape.booleanOp.ordinal)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uInvert"), if (invert) 1 else 0)
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(quad.programId, "uTileOffset"),
            params.tileOffsetX,
            params.tileOffsetY,
        )
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(quad.programId, "uTileScale"),
            params.tileScaleX,
            params.tileScaleY,
        )
        val hasSource = sourceTexture != 0
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uHasSource"), if (hasSource) 1 else 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (hasSource) sourceTexture else 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(quad.programId, "uSource"), 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, params.width, params.height)
        quad.draw()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, 0)
        return true
    }

    fun release() {
        if (uboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(uboId), 0)
            uboId = 0
        }
        quad.release()
        ready = false
    }

    internal fun flatten(
        shape: PolygonShape,
        feather: Float = shape.feather,
    ): Pair<List<FloatArray>, List<FloatArray>> {
        val verts = shape.vertices
        if (verts.size < 2) return Pair(emptyList(), emptyList())
        val segs = ArrayList<FloatArray>(verts.size * 4)
        val feathers = ArrayList<FloatArray>(verts.size * 4)
        val count = verts.size
        val last = if (shape.closed) count else count - 1
        val safeFeather = PolygonSdfDrawPolicy.sanitizeFeather(feather)
        for (i in 0 until last) {
            val a = verts[i]
            val b = verts[(i + 1) % count]
            appendSegment(segs, feathers, a, b, safeFeather)
        }
        return Pair(segs.take(MAX_SEGMENTS), feathers.take(MAX_SEGMENTS))
    }

    private fun appendSegment(
        segs: MutableList<FloatArray>,
        feathers: MutableList<FloatArray>,
        a: PolygonVertex,
        b: PolygonVertex,
        defaultFeather: Float,
    ) {
        if (!a.x.isFinite() || !a.y.isFinite() || !b.x.isFinite() || !b.y.isFinite()) return

        fun finiteOrZero(v: Float): Float = if (v.isFinite()) v else 0f

        val aOutX = finiteOrZero(a.outX)
        val aOutY = finiteOrZero(a.outY)
        val bInX = finiteOrZero(b.inX)
        val bInY = finiteOrZero(b.inY)
        val hasCurve = (aOutX != 0f || aOutY != 0f || bInX != 0f || bInY != 0f)
        if (!hasCurve) {
            segs += floatArrayOf(a.x, a.y, b.x, b.y)
            val fa = defaultFeather
            val fb = defaultFeather
            feathers += floatArrayOf(fa, fb, 0f, 0f)
        } else {
            val steps = 8
            var px = a.x
            var py = a.y
            val c1x = a.x + aOutX
            val c1y = a.y + aOutY
            val c2x = b.x + bInX
            val c2y = b.y + bInY
            val fa = defaultFeather
            val fb = defaultFeather
            for (s in 1..steps) {
                val t = s.toFloat() / steps
                val mt = 1f - t
                val x = mt * mt * mt * a.x + 3 * mt * mt * t * c1x + 3 * mt * t * t * c2x + t * t * t * b.x
                val y = mt * mt * mt * a.y + 3 * mt * mt * t * c1y + 3 * mt * t * t * c2y + t * t * t * b.y
                if (!x.isFinite() || !y.isFinite()) continue
                val t0 = (s - 1).toFloat() / steps
                segs += floatArrayOf(px, py, x, y)
                feathers += floatArrayOf(fa + (fb - fa) * t0, fa + (fb - fa) * t, 0f, 0f)
                px = x
                py = y
            }
        }
    }

    companion object {
        const val MAX_SEGMENTS = 256
    }
}

/** Sanitized uniform set consumed by [PolygonSdfKernel.draw]. */
data class PolygonSdfDrawParams(
    val width: Int,
    val height: Int,
    val effectiveFeather: Float,
    val opacity: Float,
    val mode: Int,
    val strokeWidth: Float,
    val tileOffsetX: Float,
    val tileOffsetY: Float,
    val tileScaleX: Float,
    val tileScaleY: Float,
)

/** Pure-Kotlin guard for the draw uniforms: non-finite values would poison the framebuffer. */
object PolygonSdfDrawPolicy {
    fun sanitizeFeather(feather: Float): Float = if (feather.isFinite()) feather.coerceAtLeast(0f) else 0f

    fun sanitize(
        width: Int,
        height: Int,
        featherOverride: Float?,
        shapeFeather: Float,
        opacity: Float,
        mode: Int,
        strokeWidth: Float,
        tileOffsetX: Float = 0f,
        tileOffsetY: Float = 0f,
        tileScaleX: Float = 1f,
        tileScaleY: Float = 1f,
    ): PolygonSdfDrawParams? {
        if (width <= 0 || height <= 0) return null

        fun scale(value: Float): Float = if (value.isFinite() && value != 0f) value else 1f

        return PolygonSdfDrawParams(
            width = width,
            height = height,
            effectiveFeather = sanitizeFeather(featherOverride ?: shapeFeather),
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 0f,
            mode = mode.coerceIn(0, 2),
            strokeWidth = if (strokeWidth.isFinite()) strokeWidth.coerceAtLeast(0.001f) else 0.01f,
            tileOffsetX = if (tileOffsetX.isFinite()) tileOffsetX else 0f,
            tileOffsetY = if (tileOffsetY.isFinite()) tileOffsetY else 0f,
            tileScaleX = scale(tileScaleX),
            tileScaleY = scale(tileScaleY),
        )
    }
}
