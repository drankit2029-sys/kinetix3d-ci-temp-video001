/*
 * Kinetix3D Studio — engine-render
 * Premultiplied alpha-over compositing for the Filament stage (TASK-P0D §2.4):
 * out = fg.rgb + bg.rgb * (1 - fg.a), a = fg.a + bg.a * (1 - fg.a).
 * Fullscreen gl_VertexID triangle with an empty ES3 VAO bound (strict drivers).
 */

package com.kinetix3d.render.stage3d

import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30

class AlphaOverCompositePass {
    private var programId: Int = 0
    private var vao: Int = 0
    private var bgLoc: Int = -1
    private var fgLoc: Int = -1
    private var ready = false

    fun initialize(): Boolean {
        if (ready) return true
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
        bgLoc = GLES20.glGetUniformLocation(programId, "uBackground")
        fgLoc = GLES20.glGetUniformLocation(programId, "uForeground")
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        ready = true
        return true
    }

    fun render(
        bgTexture: Int,
        fgTexture: Int,
        targetFbo: Int,
        width: Int,
        height: Int,
    ) {
        if (!ready || programId == 0 || width <= 0 || height <= 0) return
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTexture)
        GLES20.glUniform1i(bgLoc, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fgTexture)
        GLES20.glUniform1i(fgLoc, 1)
        if (vao != 0) GLES30.glBindVertexArray(vao)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        if (vao != 0) GLES30.glBindVertexArray(0)
        // Restore default texture state (unit 0 active, nothing bound).
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    /** EGL-context-guarded release: safe no-op without a current context. */
    fun release() {
        if (!ready) return
        ready = false
        if (EGL14.eglGetCurrentContext() == EGL14.EGL_NO_CONTEXT) {
            programId = 0
            vao = 0
            return
        }
        if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
        if (programId != 0) GLES20.glDeleteProgram(programId)
        vao = 0
        programId = 0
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
in vec2 vUv;
uniform sampler2D uBackground;
uniform sampler2D uForeground;
out vec4 fragColor;
void main() {
  vec4 bg = texture(uBackground, vUv);
  vec4 fg = texture(uForeground, vUv);
  float a = clamp(fg.a, 0.0, 1.0);
  fragColor = vec4(fg.rgb + bg.rgb * (1.0 - a), a + bg.a * (1.0 - a));
}
"""
    }
}
