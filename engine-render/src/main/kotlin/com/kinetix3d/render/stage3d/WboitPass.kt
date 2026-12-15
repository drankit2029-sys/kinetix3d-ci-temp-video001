/*
 * Kinetix3D Studio — engine-render
 * Phase 6B Weighted-Blended Order-Independent Transparency (WBOIT) pass.
 *
 * Runtime-gated: `GLES32.glBlendFuncSeparatei` only when
 * `eglCore.isEs32 && profile.supportsGles32 && profile.tier != TIER_3`
 * (+ GL_FRAMEBUFFER_COMPLETE on the MRT target). Falls back to plain
 * `glBlendFuncSeparate` elsewhere.
 *
 * Once purely GLES3 MRAA is available in GLES31, the WBOIT MRT framebuffer
 * from [ReferenceCountedFboPool.acquireWboitMrt] is used; otherwise the pass
 * degrades to a sorted translucent blend.
 */

package com.kinetix3d.render.stage3d

import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES32
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.EglCore

class WboitPass(
    private val eglCore: EglCore,
    private val profile: DeviceCapabilityProfile,
) {
    // Pre-allocated per-frame clear/draw-buffer arrays (no GC churn).
    private val clearZero = floatArrayOf(0f, 0f, 0f, 0f)
    private val clearOne = floatArrayOf(1f, 1f, 1f, 1f)
    private val clearDepth = floatArrayOf(1f)
    private val drawBuffersTwo =
        intArrayOf(GLES20.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1)
    private val drawBuffersOne = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0)

    /** Per-attachment clear: accum = 0, revealage = 1 (fully revealing), depth = 1. */
    fun clear(
        framebufferId: Int,
        width: Int,
        height: Int,
    ) {
        if (width <= 0 || height <= 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebufferId)
        GLES20.glViewport(0, 0, width, height)
        runCatching {
            GLES30.glDrawBuffers(2, drawBuffersTwo, 0)
        }
        GLES30.glClearBufferfv(GLES30.GL_COLOR, 0, clearZero, 0)
        GLES30.glClearBufferfv(GLES30.GL_COLOR, 1, clearOne, 0)
        GLES20.glDepthMask(true)
        GLES30.glClearBufferfv(GLES30.GL_DEPTH, 0, clearDepth, 0)
        runCatching {
            GLES30.glDrawBuffers(1, drawBuffersOne, 0)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** True when index-separate blending may be used. */
    fun canUseSeparatei(): Boolean = isSeparateiSupported(eglCore, profile)

    /**
     * Set up WBOIT accumulation blending: accum = ONE/ONE, revealage =
     * ZERO/ONE_MINUS_SRC_ALPHA (index 1), depth test on.
     */
    fun begin() {
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        if (canUseSeparatei()) {
            GLES32.glBlendFuncSeparatei(0, GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ONE, ACCUM_DST_ALPHA)
            GLES32.glBlendFuncSeparatei(
                1,
                GLES20.GL_ZERO,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ZERO,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
            )
        } else {
            // Single-target fallback: premultiplied translucent blend matching the
            // non-WBOIT particle path. composite() then passes attachment 0 through.
            GLES20.glBlendFuncSeparate(
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
            )
        }
    }

    /** Composite revealage: accum * (1 - revealage). */
    fun composite(
        accumTextureId: Int,
        revealageTextureId: Int,
        outputFramebufferId: Int,
        width: Int,
        height: Int,
        quad: CompositeQuad = CompositeQuad(),
    ) {
        if (width <= 0 || height <= 0) return
        val separatei = canUseSeparatei()
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebufferId)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        // Composite over the already-blitted background.
        GLES20.glEnable(GLES20.GL_BLEND)
        if (separatei) {
            GLES20.glBlendFuncSeparate(
                GLES20.GL_SRC_ALPHA,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
            )
        } else {
            // Attachment 0 already holds premultiplied color.
            GLES20.glBlendFuncSeparate(
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ONE,
                GLES20.GL_ONE_MINUS_SRC_ALPHA,
            )
        }
        if (quad.programId != 0) {
            GLES20.glUseProgram(quad.programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, accumTextureId)
            GLES20.glUniform1i(quad.accumLoc, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, revealageTextureId)
            GLES20.glUniform1i(quad.revealageLoc, 1)
            GLES20.glUniform1i(quad.separateiLoc, if (separatei) 1 else 0)
            quad.draw()
        }
        // Restore the default texture state (unit 0 active, nothing bound).
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun end() {
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    companion object {
        /** Accumulation alpha destination factor: additive weights need `GL_ONE`. */
        const val ACCUM_DST_ALPHA: Int = GLES20.GL_ONE

        /** Pure-JVM WBOIT resolve matching [CompositeQuad.FRAGMENT_SHADER]. */
        fun resolveCompositeRgb(
            accumR: Float,
            accumG: Float,
            accumB: Float,
            accumA: Float,
        ): FloatArray {
            val safeA = if (accumA.isFinite()) accumA else 0f
            val denom = maxOf(safeA, 1e-4f)

            fun clean(c: Float): Float {
                val v = if (c.isFinite()) c / denom else 0f
                return if (v.isFinite()) v.coerceIn(0f, 1e4f) else 0f
            }
            return floatArrayOf(clean(accumR), clean(accumG), clean(accumB))
        }

        /** The exact runtime gate for indexed separate blending. */
        fun isSeparateiSupported(
            eglCore: EglCore,
            profile: DeviceCapabilityProfile,
        ): Boolean = eglCore.isEs32 && profile.supportsGles32 && profile.tier != HardwareTier.TIER_3
    }
}

/** Tiny full-screen quad for compositing the WBOIT targets. */
class CompositeQuad {
    var programId: Int = 0
        private set

    var accumLoc: Int = -1
        private set

    var revealageLoc: Int = -1
        private set

    var separateiLoc: Int = -1
        private set

    private var vao: Int = 0

    fun create(): Boolean {
        if (programId != 0) return true
        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        if (vs == 0 || fs == 0) {
            // Delete whichever shader compiled so a partial failure leaks nothing.
            if (vs != 0) GLES20.glDeleteShader(vs)
            if (fs != 0) GLES20.glDeleteShader(fs)
            return false
        }
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vs)
        GLES20.glAttachShader(programId, fs)
        GLES20.glLinkProgram(programId)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val status = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
            return false
        }
        accumLoc = GLES20.glGetUniformLocation(programId, "uAccum")
        revealageLoc = GLES20.glGetUniformLocation(programId, "uRevealage")
        separateiLoc = GLES20.glGetUniformLocation(programId, "uSeparatei")
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        return true
    }

    fun draw() {
        if (programId == 0) return
        // Fullscreen triangle without a VBO (gl_VertexID, GLES3); ES3 VAO bound.
        if (vao != 0) GLES30.glBindVertexArray(vao)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        if (vao != 0) GLES30.glBindVertexArray(0)
    }

    fun release() {
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        vao = 0
        if (programId != 0) GLES20.glDeleteProgram(programId)
        programId = 0
        accumLoc = -1
        revealageLoc = -1
        separateiLoc = -1
    }

    private fun compile(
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
        const val VERTEX_SHADER: String = """#version 300 es
out vec2 vUv;
void main() {
  vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
  vUv = p;
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
"""

        const val FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
precision highp sampler2D;
in vec2 vUv;
uniform sampler2D uAccum;
uniform sampler2D uRevealage;
uniform int uSeparatei;
out vec4 fragColor;
void main() {
  vec4 accum = texture(uAccum, vUv);
  if (uSeparatei == 0) {
    fragColor = accum;
    return;
  }
  if (any(isinf(accum)) || any(isnan(accum))) {
    accum = vec4(0.0);
  }
  float revealage = clamp(texture(uRevealage, vUv).r, 0.0, 1.0);
  vec3 color = accum.rgb / max(accum.a, 1e-4);
  fragColor = vec4(color, 1.0 - revealage);
}
"""
    }
}
