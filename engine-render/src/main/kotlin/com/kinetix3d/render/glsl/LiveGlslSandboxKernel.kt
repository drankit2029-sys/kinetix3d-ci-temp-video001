/*
 * Kinetix3D Studio — engine-render
 * Phase 6B live GLSL sandbox kernel. Compiles user snippets safely through
 * [FullscreenQuadEs3] (the Phase 4 ES 3.0 quad contract), capturing structured
 * line-numbered errors while retaining the last-known-good program. On an
 * initial compile error it installs a pass-through fallback.
 *
 * The validator ([GlslSandboxValidator]) runs first; nothing here executes
 * arbitrary user code beyond the shader compiler itself.
 */

package com.kinetix3d.render.glsl

import android.opengl.GLES20
import android.util.Log
import com.kinetix3d.render.FullscreenQuadEs3
import kotlin.math.roundToInt

class LiveGlslSandboxKernel {
    private var activeQuad: FullscreenQuadEs3? = null
    private var fallbackQuad: FullscreenQuadEs3? = null
    private var lastKnownGoodSource: String? = null

    /** Current program id (0 when nothing compiled). */
    val programId: Int get() = (activeQuad ?: fallbackQuad)?.programId ?: 0

    /** Last successfully compiled wrapped source, or null. */
    val lastGoodSource: String? get() = lastKnownGoodSource

    /** Structured line-numbered compile errors from the last [compile] call. */
    var lastErrors: List<GlslError> = emptyList()
        private set

    /** True when the last compile failed and we're drawing the fallback/last-good. */
    var usingFallback: Boolean = false
        private set

    /** Custom uniforms declared by the last successfully compiled shader. */
    var compiledParams: List<GlslParam> = emptyList()
        private set

    /**
     * Validate + compile [userSource]. On success installs it as the new
     * last-known-good. On failure keeps the previous program (or compiles a
     * pass-through fallback if none exists yet) and returns false with
     * [lastErrors] populated.
     */
    fun compile(userSource: String): Boolean {
        // Single canonical pipeline: [GlslSandboxValidator.validate] runs
        // ShaderToyAdapter.adapt -> SafeGlslPreprocessor.preprocess -> validation.
        // No redundant SafeGlslPreprocessor call here.
        val validation = GlslSandboxValidator.validate(userSource)
        if (validation is GlslValidationResult.Invalid) {
            lastErrors = validation.errors
            ensureFallbackOrLastGood()
            return false
        }
        val valid = validation as GlslValidationResult.Valid
        val wrapped = valid.wrappedSource

        // Pre-flight diagnostics: capture the driver's line-numbered log without
        // touching the forbidden FullscreenQuadEs3.kt.
        val diagnostics = diagnoseCompile(wrapped, valid.wrappedGlsl)
        if (diagnostics.isNotEmpty()) {
            lastErrors = diagnostics
            ensureFallbackOrLastGood()
            return false
        }

        val quad = FullscreenQuadEs3()
        if (!quad.create(wrapped)) {
            // Driver rejected what diagnostics accepted: report a generic error.
            lastErrors = listOf(GlslError(0, "shader program link/compile failed (see logcat '$TAG')"))
            ensureFallbackOrLastGood()
            return false
        }
        // Success: swap in, release the old active program and any fallback.
        val old = activeQuad
        activeQuad = quad
        lastKnownGoodSource = wrapped
        compiledParams = valid.params
        lastErrors = emptyList()
        usingFallback = false
        old?.release()
        fallbackQuad?.release()
        fallbackQuad = null
        return true
    }

    /**
     * Draw the active (or fallback) program full-screen.
     *
     * Defaulted params preserve 100% backward compatibility. Binds runtime
     * uniforms whenever the linked program declares them:
     * `uSource` (texture unit 0), `uTexture` (texture unit 0),
     * `uTime` ([timeSec]), `uResolution` ([width], [height]),
     * `uAudioBass`/`uAudioMid`/`uAudioHigh`/`uAudioRms` (audio bands,
     * finite-guarded and clamped to `0f..1f`).
     */
    fun draw(
        timeSec: Float = 0f,
        width: Int = 1,
        height: Int = 1,
        paramValues: Map<String, FloatArray> = emptyMap(),
        audioBass: Float = 0f,
        audioMid: Float = 0f,
        audioHigh: Float = 0f,
        audioRms: Float = 0f,
    ) {
        val quad = activeQuad ?: fallbackQuad ?: return
        val program = quad.programId
        if (program != 0) {
            GLES20.glUseProgram(program)
            val uSource = GLES20.glGetUniformLocation(program, "uSource")
            if (uSource >= 0) GLES20.glUniform1i(uSource, 0)
            val uTexture = GLES20.glGetUniformLocation(program, "uTexture")
            if (uTexture >= 0) GLES20.glUniform1i(uTexture, 0)
            val uTime = GLES20.glGetUniformLocation(program, "uTime")
            if (uTime >= 0) GLES20.glUniform1f(uTime, if (timeSec.isFinite()) timeSec else 0f)
            val uResolution = GLES20.glGetUniformLocation(program, "uResolution")
            if (uResolution >= 0) {
                GLES20.glUniform2f(uResolution, width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())
            }
            val uAudioBass = GLES20.glGetUniformLocation(program, "uAudioBass")
            if (uAudioBass >= 0) {
                GLES20.glUniform1f(uAudioBass, if (audioBass.isFinite()) audioBass.coerceIn(0f, 1f) else 0f)
            }
            val uAudioMid = GLES20.glGetUniformLocation(program, "uAudioMid")
            if (uAudioMid >= 0) {
                GLES20.glUniform1f(uAudioMid, if (audioMid.isFinite()) audioMid.coerceIn(0f, 1f) else 0f)
            }
            val uAudioHigh = GLES20.glGetUniformLocation(program, "uAudioHigh")
            if (uAudioHigh >= 0) {
                GLES20.glUniform1f(uAudioHigh, if (audioHigh.isFinite()) audioHigh.coerceIn(0f, 1f) else 0f)
            }
            val uAudioRms = GLES20.glGetUniformLocation(program, "uAudioRms")
            if (uAudioRms >= 0) {
                GLES20.glUniform1f(uAudioRms, if (audioRms.isFinite()) audioRms.coerceIn(0f, 1f) else 0f)
            }
            // Live custom uniforms from // @param annotations (DagParamResolver-fed).
            for (param in compiledParams) {
                val values = paramValues[param.name] ?: continue
                if (values.isEmpty()) continue
                val loc = GLES20.glGetUniformLocation(program, param.name)
                if (loc < 0) continue
                when (param.glslType) {
                    "float" -> {
                        GLES20.glUniform1f(loc, finiteOrZero(values[0]))
                    }

                    "int" -> {
                        GLES20.glUniform1i(loc, finiteOrZero(values[0]).roundToInt())
                    }

                    "bool" -> {
                        GLES20.glUniform1i(loc, if (finiteOrZero(values[0]) != 0f) 1 else 0)
                    }

                    "vec2" -> {
                        if (values.size >= 2) {
                            GLES20.glUniform2f(loc, finiteOrZero(values[0]), finiteOrZero(values[1]))
                        }
                    }

                    "vec3" -> {
                        if (values.size >= 3) {
                            GLES20.glUniform3f(
                                loc,
                                finiteOrZero(values[0]),
                                finiteOrZero(values[1]),
                                finiteOrZero(values[2]),
                            )
                        }
                    }

                    "vec4" -> {
                        if (values.size >= 4) {
                            GLES20.glUniform4f(
                                loc,
                                finiteOrZero(values[0]),
                                finiteOrZero(values[1]),
                                finiteOrZero(values[2]),
                                finiteOrZero(values[3]),
                            )
                        }
                    }

                    else -> {
                        when (values.size) {
                            1 -> {
                                GLES20.glUniform1f(loc, finiteOrZero(values[0]))
                            }

                            2 -> {
                                GLES20.glUniform2f(loc, finiteOrZero(values[0]), finiteOrZero(values[1]))
                            }

                            3 -> {
                                GLES20.glUniform3f(
                                    loc,
                                    finiteOrZero(values[0]),
                                    finiteOrZero(values[1]),
                                    finiteOrZero(values[2]),
                                )
                            }

                            else -> {
                                GLES20.glUniform4f(
                                    loc,
                                    finiteOrZero(values[0]),
                                    finiteOrZero(values[1]),
                                    finiteOrZero(values[2]),
                                    finiteOrZero(values[3]),
                                )
                            }
                        }
                    }
                }
            }
        }
        quad.draw()
    }

    /** Release all GL programs. */
    fun release() {
        activeQuad?.release()
        fallbackQuad?.release()
        activeQuad = null
        fallbackQuad = null
        lastKnownGoodSource = null
        compiledParams = emptyList()
        lastErrors = emptyList()
        usingFallback = false
    }

    /** Keep last-known-good if present, otherwise install a pass-through fallback. */
    private fun ensureFallbackOrLastGood() {
        if (activeQuad != null) {
            usingFallback = true
            return
        }
        if (fallbackQuad == null) {
            val quad = FullscreenQuadEs3()
            if (quad.create(PASS_THROUGH_FRAGMENT)) fallbackQuad = quad
        }
        usingFallback = true
    }

    private fun finiteOrZero(value: Float): Float = if (value.isFinite()) value else 0f

    /**
     * Compile [wrapped] in a disposable program purely to read the info log.
     * Returns parsed line-numbered errors (empty when it compiles).
     */
    private fun diagnoseCompile(
        wrapped: String,
        wrappedGlsl: WrappedGlsl? = null,
    ): List<GlslError> {
        val shader = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER)
        if (shader == 0) return emptyList()
        try {
            GLES20.glShaderSource(shader, wrapped)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] != 0) return emptyList()
            val log = GLES20.glGetShaderInfoLog(shader).orEmpty()
            Log.w(TAG, "sandbox shader compile failed: $log")
            return parseInfoLog(log).map { err ->
                val mappedLine = wrappedGlsl?.mapWrappedLineToUserLine(err.line) ?: err.line
                Log.i(TAG, "sandbox_error_remapped userLine=$mappedLine rawLine=${err.line}")
                if (mappedLine != err.line) err.copy(line = mappedLine) else err
            }
        } finally {
            GLES20.glDeleteShader(shader)
        }
    }

    companion object {
        private const val TAG = "KinetixGlslSandbox"

        /**
         * Pass-through fallback honoring the FullscreenQuadEs3 contract
         * (`in vec2 vUv; out vec4 fragColor;`), sampling an optional input.
         */
        const val PASS_THROUGH_FRAGMENT: String = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTexture;
out vec4 fragColor;
void main() {
  fragColor = texture(uTexture, vUv);
}
"""

        private val mesaRegex =
            Regex("""(\d+):(\d+)\((\d+)\):\s*(error|warning)\s*:\s*(.*)""", RegexOption.IGNORE_CASE)
        private val genericRegex =
            Regex("""(?:(ERROR|WARNING):\s*)?(\d+):(\d+):\s*(.*)""", RegexOption.IGNORE_CASE)

        /**
         * Parse Mesa (`0:12(5): error: ...`), ARM Mali / Khronos
         * (`ERROR: 0:12: ...`) and Adreno / ANGLE (`0:12: P0001: ...`) driver
         * logs into structured errors carrying the 1-based wrapped line number.
         * Warnings are only reported when no error line was parsed (P1-07).
         */
        fun parseInfoLog(log: String): List<GlslError> {
            val errors = ArrayList<GlslError>()
            val warnings = ArrayList<GlslError>()
            for (line in log.lines()) {
                val mesa = mesaRegex.find(line)
                if (mesa != null) {
                    val shaderIndex = mesa.groupValues[1].toIntOrNull() ?: 0
                    val lineNo = mesa.groupValues[2].toIntOrNull() ?: 0
                    val severity = mesa.groupValues[4].lowercase()
                    val message = mesa.groupValues[5]
                    when (severity) {
                        "error" -> errors.add(GlslError(lineNo, message.trim(), "shader#$shaderIndex"))
                        "warning" -> warnings.add(GlslError(lineNo, message.trim(), "shader#$shaderIndex"))
                    }
                    continue
                }
                val generic = genericRegex.find(line)
                if (generic != null) {
                    val shaderIndex = generic.groupValues[2].toIntOrNull() ?: 0
                    val lineNo = generic.groupValues[3].toIntOrNull() ?: 0
                    val message = generic.groupValues[4]
                    val entry = GlslError(lineNo, message.trim(), "shader#$shaderIndex")
                    if (generic.groupValues[1].equals("WARNING", ignoreCase = true)) {
                        warnings.add(entry)
                    } else {
                        errors.add(entry)
                    }
                } else if (line.contains("error", ignoreCase = true) && line.isNotBlank()) {
                    errors.add(GlslError(0, line.trim()))
                }
            }
            if (errors.isEmpty()) {
                return if (warnings.isEmpty() && log.isNotBlank()) listOf(GlslError(0, log.trim())) else warnings
            }
            return errors
        }
    }
}
