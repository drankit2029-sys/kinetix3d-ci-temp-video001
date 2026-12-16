/*
 * Kinetix3D Studio — engine-render
 * External OES blit kernel with HDR10/HLG tone-mapping (ES 3.00 primary, ES 1.00 fallback).
 */

package com.kinetix3d.render

import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Blits a `GL_TEXTURE_EXTERNAL_OES` source into an output framebuffer, applying
 * HDR10 (PQ) / HLG tone-mapping when the requested HDR mode is not SDR.
 *
 * The GLSL ES 3.00 path (`GL_OES_EGL_image_external_essl3`) is probed first; drivers
 * advertising GLES 3.0 without the ESSL3 external-image extension automatically fall
 * back to a legacy ES 1.00 [FullscreenQuad] program (plain blit, no tone-mapping).
 */
class OesHdrBlitKernel {
    private var program = 0
    private var vbo = 0
    private var positionLocation = -1
    private var textureLocation = -1
    private var matrixLocation = -1
    private var hdrModeLocation = -1
    private var tileOffsetLocation = -1
    private var tileScaleLocation = -1
    private var ownerContext: EGLContext? = null
    private var legacyQuad: FullscreenQuad? = null
    private var legacyTextureLocation = -1
    private var legacyMatrixLocation = -1

    private val vertexBuffer: FloatBuffer =
        ByteBuffer
            .allocateDirect(VERTICES.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(VERTICES)
                position(0)
            }

    /** True when the driver forced the legacy ES 1.00 fallback path. */
    val isLegacyFallback: Boolean get() = legacyQuad != null

    fun initialize(): Boolean {
        release()
        ownerContext = EGL14.eglGetCurrentContext()
        if (createEs3Program()) return true
        Log.w(TAG, "ES3 OES shader unavailable; using ES1.00 HDR fallback")
        val quad = FullscreenQuad()
        if (!quad.create(FRAGMENT_SHADER_ES1)) {
            Log.e(TAG, "ES1.00 OES fallback shader failed")
            quad.release()
            ownerContext = null
            return false
        }
        legacyQuad = quad
        legacyTextureLocation = GLES20.glGetUniformLocation(quad.programId, "uTexture")
        legacyMatrixLocation = GLES20.glGetUniformLocation(quad.programId, "uTexMatrix")
        if (legacyTextureLocation < 0 || legacyMatrixLocation < 0) {
            Log.e(TAG, "ES1.00 OES fallback uniform lookup failed")
            quad.release()
            legacyQuad = null
            ownerContext = null
            return false
        }
        return true
    }

    fun render(
        inputTexture: Int,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        tileOffsetX: Float,
        tileOffsetY: Float,
        tileScaleX: Float,
        tileScaleY: Float,
        textureMatrix: FloatArray?,
        hdrMode: Int = HdrToneMapPolicy.HDR_MODE_SDR,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, inputTexture)
        val matrix = textureMatrix ?: IDENTITY
        val legacy = legacyQuad
        if (legacy != null) {
            legacy.use(tileOffsetX, tileOffsetY, tileScaleX, tileScaleY)
            GLES20.glUniform1i(legacyTextureLocation, 0)
            GLES20.glUniformMatrix4fv(legacyMatrixLocation, 1, false, matrix, 0)
            legacy.draw()
        } else {
            drawEs3(tileOffsetX, tileOffsetY, tileScaleX, tileScaleY, matrix, hdrMode)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    fun release() {
        legacyQuad?.release()
        legacyQuad = null
        legacyTextureLocation = -1
        legacyMatrixLocation = -1
        if (program == 0 && vbo == 0) {
            positionLocation = -1
            textureLocation = -1
            matrixLocation = -1
            hdrModeLocation = -1
            tileOffsetLocation = -1
            tileScaleLocation = -1
            ownerContext = null
            return
        }
        val owner = ownerContext
        val current = EGL14.eglGetCurrentContext()
        val canDelete = owner != null && current != EGL14.EGL_NO_CONTEXT && current == owner
        if (vbo != 0) {
            if (canDelete) GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
            vbo = 0
        }
        if (program != 0) {
            if (canDelete) GLES20.glDeleteProgram(program)
            program = 0
        }
        positionLocation = -1
        textureLocation = -1
        matrixLocation = -1
        hdrModeLocation = -1
        tileOffsetLocation = -1
        tileScaleLocation = -1
        ownerContext = null
    }

    private fun drawEs3(
        tileOffsetX: Float,
        tileOffsetY: Float,
        tileScaleX: Float,
        tileScaleY: Float,
        matrix: FloatArray,
        hdrMode: Int,
    ) {
        if (program == 0 || vbo == 0 || positionLocation < 0) return
        GLES20.glUseProgram(program)
        if (tileOffsetLocation >= 0) GLES20.glUniform2f(tileOffsetLocation, tileOffsetX, tileOffsetY)
        if (tileScaleLocation >= 0) GLES20.glUniform2f(tileScaleLocation, tileScaleX, tileScaleY)
        GLES20.glUniform1i(textureLocation, 0)
        GLES20.glUniformMatrix4fv(matrixLocation, 1, false, matrix, 0)
        if (hdrModeLocation >= 0) GLES20.glUniform1i(hdrModeLocation, hdrMode)
        GLES30.glBindVertexArray(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glEnableVertexAttribArray(positionLocation)
        GLES20.glVertexAttribPointer(positionLocation, 2, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        positionLocation.disableAttributeIfEnabled { GLES20.glDisableVertexAttribArray(it) }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun createEs3Program(): Boolean {
        val vertexShader = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER_ES3)
        val fragmentShader = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER_ES3)
        if (vertexShader == 0 || fragmentShader == 0) {
            if (vertexShader != 0) GLES20.glDeleteShader(vertexShader)
            if (fragmentShader != 0) GLES20.glDeleteShader(fragmentShader)
            Log.d(TAG, "ES3 OES probe compile incomplete; trying ES1.00 fallback")
            return false
        }
        val newProgram = GLES20.glCreateProgram()
        if (newProgram == 0) {
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
            Log.d(TAG, "ES3 OES probe program creation failed; trying ES1.00 fallback")
            return false
        }
        GLES20.glAttachShader(newProgram, vertexShader)
        GLES20.glAttachShader(newProgram, fragmentShader)
        GLES20.glLinkProgram(newProgram)
        val status = IntArray(1)
        GLES20.glGetProgramiv(newProgram, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        if (status[0] == 0) {
            Log.d(TAG, "ES3 OES probe link diagnostic: ${GLES20.glGetProgramInfoLog(newProgram)}")
            GLES20.glDeleteProgram(newProgram)
            return false
        }
        positionLocation = GLES20.glGetAttribLocation(newProgram, "aPosition")
        textureLocation = GLES20.glGetUniformLocation(newProgram, "uTexture")
        matrixLocation = GLES20.glGetUniformLocation(newProgram, "uTexMatrix")
        hdrModeLocation = GLES20.glGetUniformLocation(newProgram, "uHdrMode")
        tileOffsetLocation = GLES20.glGetUniformLocation(newProgram, "uTileOffset")
        tileScaleLocation = GLES20.glGetUniformLocation(newProgram, "uTileScale")
        val buffers = IntArray(1)
        GLES20.glGenBuffers(1, buffers, 0)
        val newVbo = buffers[0]
        if (positionLocation < 0 || textureLocation < 0 || newVbo == 0) {
            Log.d(TAG, "ES3 OES probe locations unavailable; trying ES1.00 fallback")
            GLES20.glDeleteProgram(newProgram)
            if (newVbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(newVbo), 0)
            return false
        }
        vertexBuffer.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, newVbo)
        GLES20.glBufferData(
            GLES20.GL_ARRAY_BUFFER,
            VERTICES.size * Float.SIZE_BYTES,
            vertexBuffer,
            GLES20.GL_STATIC_DRAW,
        )
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        program = newProgram
        vbo = newVbo
        return true
    }

    private fun compile(
        type: Int,
        source: String,
    ): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.d(TAG, "ES3 OES probe compile diagnostic: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val TAG = "KinetixOesHdrBlit"

        internal fun Int.disableAttributeIfEnabled(disabler: (Int) -> Unit) {
            if (this >= 0) disabler(this)
        }

        private val VERTICES = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

        private val IDENTITY =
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

        internal const val VERTEX_SHADER_ES3 = """
            #version 300 es
            precision highp float;
            layout(location = 0) in vec2 aPosition;
            uniform vec2 uTileOffset;
            uniform vec2 uTileScale;
            out vec2 vUv;
            void main() {
                vUv = (aPosition * 0.5 + 0.5) * uTileScale + uTileOffset;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        internal const val FRAGMENT_SHADER_ES3 = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            in vec2 vUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            uniform int uHdrMode;
            out vec4 fragColor;

            vec3 hlgToLinear(vec3 e) {
                const float a = 0.17883277;
                const float b = 0.28466892;
                const float c = 0.55991073;
                vec3 lo = (e * e) / 3.0;
                vec3 hi = (exp((e - c) / a) + b) / 12.0;
                return mix(lo, hi, step(vec3(0.5), e));
            }

            vec3 pqToLinear(vec3 e) {
                const float m1 = 0.1593017578125;
                const float m2 = 78.84375;
                const float c1 = 0.8359375;
                const float c2 = 18.8515625;
                const float c3 = 18.6875;
                vec3 p = pow(max(e, vec3(0.0)), vec3(1.0 / m2));
                vec3 num = max(p - vec3(c1), vec3(0.0));
                vec3 den = max(vec3(c2) - vec3(c3) * p, vec3(1e-6));
                return pow(num / den, vec3(1.0 / m1)) * 49.2610837;
            }

            vec3 bt2020ToBt709(vec3 rgb) {
                mat3 m = mat3(
                     1.6605, -0.1246, -0.0182,
                    -0.5876,  1.1329, -0.1006,
                    -0.0728, -0.0083,  1.1187
                );
                return max(m * rgb, vec3(0.0));
            }

            vec3 hableCurve(vec3 x) {
                const float A = 0.15;
                const float B = 0.50;
                const float C = 0.10;
                const float D = 0.20;
                const float E = 0.02;
                const float F = 0.30;
                return ((x * (A * x + C * B) + D * E) / (x * (A * x + B) + D * F)) - E / F;
            }

            vec3 hableToneMap(vec3 rgb) {
                const float W = 11.2;
                vec3 curr = hableCurve(rgb * 2.0);
                vec3 whiteScale = vec3(1.0) / hableCurve(vec3(W));
                return clamp(curr * whiteScale, vec3(0.0), vec3(1.0));
            }

            vec3 linearToRec709(vec3 v) {
                vec3 c = clamp(v, vec3(0.0), vec3(1.0));
                vec3 lo = 4.5 * c;
                vec3 hi = 1.099 * pow(c, vec3(0.45)) - 0.099;
                return mix(lo, hi, step(vec3(0.018), c));
            }

            void main() {
                vec2 uv = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;
                vec4 color = texture(uTexture, uv);
                if (uHdrMode == 0) {
                    fragColor = color;
                    return;
                }
                vec3 lin2020 = (uHdrMode == 1) ? (hlgToLinear(color.rgb) * 4.0) : pqToLinear(color.rgb);
                vec3 lin709 = bt2020ToBt709(lin2020);
                vec3 sdrLin = hableToneMap(lin709);
                fragColor = vec4(linearToRec709(sdrLin), color.a);
            }
        """

        internal const val FRAGMENT_SHADER_ES1 = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vUv;
            uniform samplerExternalOES uTexture;
            uniform mat4 uTexMatrix;
            void main() {
                vec2 uv = (uTexMatrix * vec4(vUv, 0.0, 1.0)).xy;
                gl_FragColor = texture2D(uTexture, uv);
            }
        """
    }
}
