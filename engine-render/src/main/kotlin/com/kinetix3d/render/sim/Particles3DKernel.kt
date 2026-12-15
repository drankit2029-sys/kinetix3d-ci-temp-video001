/*
 * Kinetix3D Studio — engine-render
 * Phase 6B 3D particle rendering. `#version 300 es` GLES 3.0 instanced draw.
 * Pure-CPU simulation lives in [Particles3DSolver]; this kernel uploads
 * per-instance transforms and draws a camera-facing quad per particle.
 * trimCaches() frees transient buffers; release() deletes all GL resources.
 */

package com.kinetix3d.render.sim

import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class Particles3DKernel {
    private var program = 0
    private var wboitProgram = 0
    private var vao = 0
    private var quadVbo = 0
    private var instanceVbo = 0
    private var instanceCapacityFloats = 0
    private var instanceBuffer: FloatBuffer? = null
    private var ready = false

    // Cached uniform locations (SIM-04): queried once at initialize(), never per frame.
    private var uViewLoc = -1
    private var uProjectionLoc = -1
    private var uSizeScaleLoc = -1
    private var wboitViewLoc = -1
    private var wboitProjectionLoc = -1
    private var wboitSizeScaleLoc = -1
    private val drawBuffersTwo = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1)
    private val drawBuffersOne = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0)

    /** Compile program + build instanced quad. Must run on the GL thread. Idempotent. */
    fun initialize(): Boolean {
        if (ready) return true
        program = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (program == 0) return false
        wboitProgram = compileProgram(VERTEX_SHADER, WBOIT_FRAGMENT_SHADER)
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        val vboArr = IntArray(2)
        GLES20.glGenBuffers(2, vboArr, 0)
        quadVbo = vboArr[0]
        instanceVbo = vboArr[1]

        val quad =
            floatArrayOf(
                -0.5f,
                -0.5f,
                0.5f,
                -0.5f,
                -0.5f,
                0.5f,
                0.5f,
                0.5f,
            )
        val quadBuf =
            ByteBuffer
                .allocateDirect(
                    quad.size * Float.SIZE_BYTES,
                ).order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        quadBuf.put(quad).position(0)

        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quad.size * Float.SIZE_BYTES, quadBuf, GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(ATTR_QUAD)
        GLES20.glVertexAttribPointer(ATTR_QUAD, 2, GLES20.GL_FLOAT, false, 2 * Float.SIZE_BYTES, 0)

        // Per-instance: position (xyz) + size + color (rgba) = 8 floats.
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, instanceVbo)
        GLES20.glEnableVertexAttribArray(ATTR_INSTANCE_POS)
        GLES20.glVertexAttribPointer(ATTR_INSTANCE_POS, 3, GLES20.GL_FLOAT, false, INSTANCE_STRIDE_BYTES, 0)
        GLES30.glVertexAttribDivisor(ATTR_INSTANCE_POS, 1)
        GLES20.glEnableVertexAttribArray(ATTR_INSTANCE_SIZE)
        GLES20.glVertexAttribPointer(
            ATTR_INSTANCE_SIZE,
            1,
            GLES20.GL_FLOAT,
            false,
            INSTANCE_STRIDE_BYTES,
            3 * Float.SIZE_BYTES,
        )
        GLES30.glVertexAttribDivisor(ATTR_INSTANCE_SIZE, 1)
        GLES20.glEnableVertexAttribArray(ATTR_INSTANCE_COLOR)
        GLES20.glVertexAttribPointer(
            ATTR_INSTANCE_COLOR,
            4,
            GLES20.GL_FLOAT,
            false,
            INSTANCE_STRIDE_BYTES,
            4 * Float.SIZE_BYTES,
        )
        GLES30.glVertexAttribDivisor(ATTR_INSTANCE_COLOR, 1)

        GLES30.glBindVertexArray(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)

        uViewLoc = GLES20.glGetUniformLocation(program, "uView")
        uProjectionLoc = GLES20.glGetUniformLocation(program, "uProjection")
        uSizeScaleLoc = GLES20.glGetUniformLocation(program, "uSizeScale")
        if (wboitProgram != 0) {
            wboitViewLoc = GLES20.glGetUniformLocation(wboitProgram, "uView")
            wboitProjectionLoc = GLES20.glGetUniformLocation(wboitProgram, "uProjection")
            wboitSizeScaleLoc = GLES20.glGetUniformLocation(wboitProgram, "uSizeScale")
        }
        ready = true
        return true
    }

    /**
     * Draw [count] instances. [instanceData] = 8 floats/instance
     * (x,y,z,size,r,g,b,a). Writes into [outputFramebuffer]. Camera matrices
     * are column-major; particles billboard toward the camera.
     */
    fun render(
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        instanceData: FloatArray,
        count: Int,
        viewMatrix: FloatArray,
        projectionMatrix: FloatArray,
        sizeScale: Float = 1f,
        wboitMode: Boolean = false,
    ) {
        if (!ready || count <= 0 || width <= 0 || height <= 0) return
        if (instanceData.size < count * INSTANCE_FLOATS || viewMatrix.size < 16 || projectionMatrix.size < 16) return
        val needed = count * INSTANCE_FLOATS
        ensureInstanceCapacity(needed)
        val buf = instanceBuffer ?: return
        buf.position(0)
        buf.put(instanceData, 0, needed)
        buf.position(0)

        val useWboit = wboitMode && wboitProgram != 0
        val activeProgram = if (useWboit) wboitProgram else program
        val viewLoc = if (useWboit) wboitViewLoc else uViewLoc
        val projectionLoc = if (useWboit) wboitProjectionLoc else uProjectionLoc
        val sizeScaleLoc = if (useWboit) wboitSizeScaleLoc else uSizeScaleLoc
        val safeSizeScale = if (sizeScale.isFinite()) sizeScale else 1f

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(activeProgram)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, instanceVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, needed * Float.SIZE_BYTES, buf, GLES20.GL_DYNAMIC_DRAW)

        GLES20.glUniformMatrix4fv(viewLoc, 1, false, viewMatrix, 0)
        GLES20.glUniformMatrix4fv(projectionLoc, 1, false, projectionMatrix, 0)
        GLES20.glUniform1f(sizeScaleLoc, safeSizeScale)

        if (wboitMode) {
            // Dual-MRT: per-attachment blend state from WboitPass.begin() must survive.
            GLES30.glDrawBuffers(2, drawBuffersTwo, 0)
        } else {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDrawBuffers(1, drawBuffersOne, 0)
        }

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES20.GL_TRIANGLE_STRIP, 0, 4, count)
        GLES30.glBindVertexArray(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        if (wboitMode) {
            GLES30.glDrawBuffers(1, drawBuffersOne, 0)
        } else {
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** Drop transient CPU/instance caches. */
    fun trimCaches() {
        instanceCapacityFloats = 0
        instanceBuffer = null
    }

    /** Delete all GL resources. Safe without a GL context (pure-JVM no-op). */
    fun release() {
        if (!ready && program == 0 && wboitProgram == 0 && quadVbo == 0 && instanceVbo == 0 && vao == 0) return
        if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) {
            if (instanceVbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(instanceVbo), 0)
            if (quadVbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
            if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            if (wboitProgram != 0) GLES20.glDeleteProgram(wboitProgram)
            if (program != 0) GLES20.glDeleteProgram(program)
        }
        instanceVbo = 0
        quadVbo = 0
        vao = 0
        wboitProgram = 0
        program = 0
        ready = false
        trimCaches()
    }

    private fun ensureInstanceCapacity(floats: Int) {
        if (instanceCapacityFloats >= floats && instanceBuffer != null) return
        val capacity = floats.coerceAtLeast(INSTANCE_FLOATS)
        instanceBuffer =
            ByteBuffer.allocateDirect(capacity * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        instanceCapacityFloats = capacity
    }

    private fun compileProgram(
        vertexSrc: String,
        fragmentSrc: String,
    ): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs)
            if (fs != 0) GLES20.glDeleteShader(fs)
            return 0
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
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
        const val INSTANCE_FLOATS: Int = 8
        private const val INSTANCE_STRIDE_BYTES: Int = INSTANCE_FLOATS * Float.SIZE_BYTES
        private const val ATTR_QUAD: Int = 0
        private const val ATTR_INSTANCE_POS: Int = 1
        private const val ATTR_INSTANCE_SIZE: Int = 2
        private const val ATTR_INSTANCE_COLOR: Int = 3

        /** Upper clamp of the WBOIT weight; keeps RGBA16F accum far below 65504. */
        const val WBOIT_MAX_WEIGHT: Float = 300f

        /** Pure-JVM mirror of the WBOIT_FRAGMENT_SHADER weight formula. */
        internal fun wboitWeight(
            alpha: Float,
            fragZ: Float,
        ): Float {
            val a = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
            val base = minOf(1f, a * 10f) + 0.01f
            val depth = if (fragZ.isFinite()) (1f - fragZ * 0.9f).coerceIn(0f, 1f) else 0f
            val w =
                Math.pow(base.toDouble(), 3.0) * 1e8 *
                    Math.pow(depth.toDouble(), 3.0)
            return w.toFloat().coerceIn(1e-2f, WBOIT_MAX_WEIGHT)
        }

        const val VERTEX_SHADER: String = """#version 300 es
layout(location = 0) in vec2 aQuad;
layout(location = 1) in vec3 aInstancePos;
layout(location = 2) in float aInstanceSize;
layout(location = 3) in vec4 aInstanceColor;
uniform mat4 uView;
uniform mat4 uProjection;
uniform float uSizeScale;
out vec4 vColor;
void main() {
  vec3 right = vec3(uView[0][0], uView[1][0], uView[2][0]);
  vec3 up = vec3(uView[0][1], uView[1][1], uView[2][1]);
  float size = aInstanceSize * uSizeScale;
  vec3 worldPos = aInstancePos + (right * aQuad.x + up * aQuad.y) * size;
  vColor = aInstanceColor;
  gl_Position = uProjection * uView * vec4(worldPos, 1.0);
}
"""

        const val FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
in vec4 vColor;
out vec4 fragColor;
void main() {
  float a = clamp(vColor.a, 0.0, 1.0);
  fragColor = vec4(vColor.rgb * a, a);
}
"""

        const val WBOIT_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
in vec4 vColor;
layout(location = 0) out vec4 fragAccum;
layout(location = 1) out vec4 fragRevealage;
void main() {
  float alpha = clamp(vColor.a, 0.0, 1.0);
  float w = clamp(pow(min(1.0, alpha * 10.0) + 0.01, 3.0) * 1e8 * pow(1.0 - gl_FragCoord.z * 0.9, 3.0), 1e-2, 3e2);
  fragAccum = vec4(vColor.rgb * alpha, alpha) * w;
  fragRevealage = vec4(alpha, alpha, alpha, alpha);
}
"""
    }
}
