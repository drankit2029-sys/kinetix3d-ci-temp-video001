/*
 * Kinetix3D Studio — engine-render
 * Phase 7A pure-Kotlin ShaderToy adapter. No android.*, no GL. JVM-testable.
 *
 * Adapts single-pass ShaderToy `void mainImage(out vec4, in vec2)` shaders to
 * the Kinetix fullscreen-quad contract (`in vec2 vUv; out vec4 fragColor;`,
 * `void main()`) WITHOUT any `#define` injection, so the user's 64-define
 * budget and depth-2 expansion ceiling in [SafeGlslPreprocessor] stay untouched
 * and every UGC DoS ceiling still applies afterwards.
 *
 * Single canonical pipeline order inside [GlslSandboxValidator.validate]:
 *   ShaderToyAdapter.adapt -> SafeGlslPreprocessor.preprocess -> validation.
 *
 * Native Kinetix GLSL (no `mainImage`) is returned verbatim.
 *
 * Multi-buffer ShaderToy (`iChannel1`–`iChannel3`, `// Buffer A`..`// Buffer D`)
 * is rejected with a structured [GlslError]; single-pass only.
 *
 * Token-boundary substitutions (comment-stripped source):
 *   iTime          -> uTime
 *   iResolution    -> vec3(uResolution, 1.0)
 *   iChannel0      -> uSource
 *   iFrame         -> int(uTime * 60.0)
 *   iTimeDelta     -> (1.0 / 60.0)
 *   iMouse         -> vec4(0.0)
 *   iAudioBass     -> uAudioBass
 *   iAudioMid      -> uAudioMid
 *   iAudioHigh     -> uAudioHigh
 *   iAudioRms      -> uAudioRms
 *   texture2D      -> texture
 */

package com.kinetix3d.render.glsl

/** Result of adapting [ShaderToyAdapter.adapt]. */
sealed interface ShaderToyAdaptResult {
    /** Adapted (or verbatim native) source ready for [SafeGlslPreprocessor]. */
    data class Ok(
        val source: String,
        /** True when a ShaderToy `mainImage` was detected and rewritten. */
        val wasShaderToy: Boolean,
        /** Lines prepended before the user body (0 for native shaders). */
        val prependedLineCount: Int = 0,
    ) : ShaderToyAdaptResult

    /** Multi-buffer or otherwise unsupported ShaderToy construct. */
    data class Unsupported(
        val errors: List<GlslError>,
    ) : ShaderToyAdaptResult
}

object ShaderToyAdapter {
    /** Message used for multi-buffer ShaderToy rejection. */
    const val MULTI_BUFFER_MESSAGE: String =
        "Multi-buffer ShaderToy shaders using iChannel1–3 are not supported in single-pass mode"

    /** Single-pass ShaderToy entry point. */
    val mainImageRegex: Regex =
        Regex("""\bvoid\s+mainImage\s*\(\s*out\s+vec4\s+\w+\s*,\s*(?:in\s+)?vec2\s+\w+\s*\)""")

    /** iChannel1..iChannel3 require multi-buffer inputs. */
    private val extraChannelRegex: Regex = Regex("""\biChannel[1-3]\b""")

    /** ShaderToy multi-buffer marker comments (raw source scan). */
    private val bufferMarkerRegex: Regex = Regex("""//\s*Buffer\s+[A-D]\b""", RegexOption.IGNORE_CASE)

    /** Token-boundary scans for the rewritten audio uniforms. */
    private val uAudioBassTokenRegex: Regex = Regex("""\buAudioBass\b""")
    private val uAudioMidTokenRegex: Regex = Regex("""\buAudioMid\b""")
    private val uAudioHighTokenRegex: Regex = Regex("""\buAudioHigh\b""")
    private val uAudioRmsTokenRegex: Regex = Regex("""\buAudioRms\b""")

    /** Standard uniforms prepended when missing. */
    const val UNIFORM_SOURCE: String = "uniform sampler2D uSource;"
    const val UNIFORM_TIME: String = "uniform float uTime;"
    const val UNIFORM_RESOLUTION: String = "uniform vec2 uResolution;"
    const val UNIFORM_AUDIO_BASS: String = "uniform float uAudioBass;"
    const val UNIFORM_AUDIO_MID: String = "uniform float uAudioMid;"
    const val UNIFORM_AUDIO_HIGH: String = "uniform float uAudioHigh;"
    const val UNIFORM_AUDIO_RMS: String = "uniform float uAudioRms;"

    /** Appended fullscreen-quad entry point. */
    const val APPENDED_MAIN: String =
        "void main() {\n  mainImage(fragColor, vUv * uResolution);\n}"

    /** Token-boundary substitutions, longest-first where prefixes overlap. */
    private val substitutions: List<Pair<Regex, String>> =
        listOf(
            Regex("""\biTimeDelta\b""") to "(1.0 / 60.0)",
            Regex("""\biResolution\b""") to "vec3(uResolution, 1.0)",
            Regex("""\biChannel0\b""") to "uSource",
            Regex("""\biFrame\b""") to "int(uTime * 60.0)",
            Regex("""\biMouse\b""") to "vec4(0.0)",
            Regex("""\biAudioBass\b""") to "uAudioBass",
            Regex("""\biAudioMid\b""") to "uAudioMid",
            Regex("""\biAudioHigh\b""") to "uAudioHigh",
            Regex("""\biAudioRms\b""") to "uAudioRms",
            Regex("""\btexture2D\b""") to "texture",
            Regex("""\biTime\b""") to "uTime",
        )

    /**
     * Adapt [source]. Oversized input is passed through untouched as
     * `Ok(source, wasShaderToy = false)` so [SafeGlslPreprocessor] emits its
     * canonical oversize error. Pre-check happens before any regex work.
     */
    fun adapt(source: String): ShaderToyAdaptResult {
        // 0. Size cap pre-check (length AND UTF-8 bytes), before regex work.
        if (source.length > SafeGlslPreprocessor.MAX_SOURCE_BYTES ||
            source.toByteArray(Charsets.UTF_8).size > SafeGlslPreprocessor.MAX_SOURCE_BYTES
        ) {
            return ShaderToyAdaptResult.Ok(source = source, wasShaderToy = false)
        }

        // 1. Detection on comment-stripped source.
        val noComments = GlslSandboxValidator.stripComments(source)
        if (mainImageRegex.find(noComments) == null) {
            return ShaderToyAdaptResult.Ok(source = source, wasShaderToy = false)
        }

        // 2. Multi-buffer rejection.
        extraChannelRegex.find(noComments)?.let { match ->
            return ShaderToyAdaptResult.Unsupported(
                listOf(
                    GlslError(
                        line = lineNo(noComments, match.range.first),
                        message = MULTI_BUFFER_MESSAGE,
                        source = lineAt(noComments, match.range.first),
                    ),
                ),
            )
        }
        bufferMarkerRegex.find(source)?.let { match ->
            return ShaderToyAdaptResult.Unsupported(
                listOf(
                    GlslError(
                        line = lineNo(source, match.range.first),
                        message = MULTI_BUFFER_MESSAGE,
                        source = lineAt(source, match.range.first),
                    ),
                ),
            )
        }

        // 3. Token-boundary substitution on comment-stripped source.
        var body = noComments
        for ((regex, replacement) in substitutions) {
            body = regex.replace(body, replacement)
        }

        // 4. Prepend missing standard uniform declarations. Audio uniforms are
        // prepended only when the rewritten token actually appears in the body,
        // so shaders without iAudio* adapt bit-identically to before.
        val prefix = StringBuilder()
        if (!isUniformDeclared(body, "sampler2D", "uSource")) prefix.append(UNIFORM_SOURCE).append('\n')
        if (!isUniformDeclared(body, "float", "uTime")) prefix.append(UNIFORM_TIME).append('\n')
        if (!isUniformDeclared(body, "vec2", "uResolution")) prefix.append(UNIFORM_RESOLUTION).append('\n')
        if (uAudioBassTokenRegex.containsMatchIn(body) && !isUniformDeclared(body, "float", "uAudioBass")) {
            prefix.append(UNIFORM_AUDIO_BASS).append('\n')
        }
        if (uAudioMidTokenRegex.containsMatchIn(body) && !isUniformDeclared(body, "float", "uAudioMid")) {
            prefix.append(UNIFORM_AUDIO_MID).append('\n')
        }
        if (uAudioHighTokenRegex.containsMatchIn(body) && !isUniformDeclared(body, "float", "uAudioHigh")) {
            prefix.append(UNIFORM_AUDIO_HIGH).append('\n')
        }
        if (uAudioRmsTokenRegex.containsMatchIn(body) && !isUniformDeclared(body, "float", "uAudioRms")) {
            prefix.append(UNIFORM_AUDIO_RMS).append('\n')
        }

        // 5. Append fullscreen-quad main unless the shader already defines one.
        // trimEnd (not trim) preserves leading blank/comment lines so editor lines stay 1-to-1.
        val hasMain = Regex("""\bvoid\s+main\s*\(""").containsMatchIn(body)
        val adapted =
            prefix.toString() +
                body.trimEnd() +
                (if (hasMain) "\n" else "\n\n" + APPENDED_MAIN + "\n")

        return ShaderToyAdaptResult.Ok(
            source = adapted,
            wasShaderToy = true,
            prependedLineCount = prefix.count { it == '\n' },
        )
    }

    /** True when `uniform <glslType> <name>;` is already declared. */
    private fun isUniformDeclared(
        source: String,
        glslType: String,
        name: String,
    ): Boolean {
        val regex =
            Regex(
                """\buniform\s+(?:highp\s+|mediump\s+|lowp\s+)?""" +
                    Regex.escape(glslType) +
                    """\s+""" + Regex.escape(name) + """\s*(?:\[[^\]]*\])?\s*;""",
            )
        return regex.containsMatchIn(source)
    }

    /** 1-based line number of [index] in [text]. */
    private fun lineNo(
        text: String,
        index: Int,
    ): Int {
        val end = index.coerceIn(0, text.length)
        var line = 1
        for (i in 0 until end) if (text[i] == '\n') line++
        return line
    }

    /** Trimmed full line containing [index]. */
    private fun lineAt(
        text: String,
        index: Int,
    ): String {
        var i = index.coerceIn(0, text.length)
        // P1-05: an index landing exactly on '\n' belongs to the line before it.
        if (i > 0 && i < text.length && text[i] == '\n') i--
        val start = text.lastIndexOf('\n', i).let { if (it < 0) 0 else it + 1 }
        val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
        return text.substring(start, end).trim()
    }
}
