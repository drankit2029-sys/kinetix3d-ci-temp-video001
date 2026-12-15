/*
 * Kinetix3D Studio — engine-render
 * Phase 6B pure-Kotlin GLSL sandbox validator. No android.*, no GL. JVM-testable.
 *
 * Safety pipeline (ORDER MATTERS):
 *   0. bounded preprocessing ([SafeGlslPreprocessor]): <= 32 KB source, <= 64
 *      constant `#define`s, expansion depth <= 2, <= 64 KB expanded output;
 *      rejects `#include`, `##` token pasting and banned `#extension`s
 *   1. strip block comments and `//` line comments
 *   2. block banned `#extension`s
 *   3. reject unbounded `while` / `do` loops
 *   4. cap nested `for` iteration product (<= 256, nesting depth <= 2)
 *   5. parse `@slider` / `@color` / `@point2d` params
 *   6. wrap user fragment snippet into the `#version 300 es` FullscreenQuadEs3
 *      contract (`in vec2 vUv; out vec4 fragColor;`)
 *
 * Structured errors are line-numbered. Nothing here ever runs user code.
 */

package com.kinetix3d.render.glsl

import java.math.BigInteger

/** Custom sandbox param kind parsed from `@slider` / `@color` / `@point2d` / `// @param`. */
enum class GlslParamType {
    SLIDER,
    COLOR,
    POINT2D,
    FLOAT,
    INT,
    BOOL,
    VEC2,
    VEC3,
    VEC4,
}

/** One parsed custom parameter; materialized downstream into `GraphNode.params`. */
data class GlslParam(
    val name: String,
    val type: GlslParamType,
    /** Uniform GLSL type: float (slider), vec3 (color), vec2 (point2d). */
    val glslType: String,
    val defaultValue: List<Float>,
    /** Slider min (0 for color/point2d). */
    val min: Float = 0f,
    /** Slider max (1 for color/point2d). */
    val max: Float = 1f,
)

/** Line-numbered structured error. */
data class GlslError(
    val line: Int,
    val message: String,
    val source: String = "",
)

/**
 * Wrapped shader plus its exact wrapped-line -> user-line map.
 * [wrappedToUserLine] is indexed by `wrappedLine - 1` (1-based wrapped lines).
 */
data class WrappedGlsl(
    val source: String,
    val headerLineCount: Int,
    val wrappedToUserLine: IntArray,
) {
    fun mapWrappedLineToUserLine(wrappedLine: Int): Int {
        if (wrappedToUserLine.isEmpty()) return maxOf(1, wrappedLine - headerLineCount)
        if (wrappedLine < 1) return 1
        if (wrappedLine > wrappedToUserLine.size) return wrappedToUserLine.last()
        return wrappedToUserLine[wrappedLine - 1]
    }

    override fun equals(other: Any?): Boolean =
        other is WrappedGlsl &&
            source == other.source &&
            headerLineCount == other.headerLineCount &&
            wrappedToUserLine.contentEquals(other.wrappedToUserLine)

    override fun hashCode(): Int {
        var r = source.hashCode()
        r = 31 * r + headerLineCount
        r = 31 * r + wrappedToUserLine.contentHashCode()
        return r
    }
}

/** Result of validation + wrapping. */
sealed interface GlslValidationResult {
    data class Valid(
        /** Fully wrapped `#version 300 es` fragment shader. */
        val wrappedSource: String,
        /** Comment-stripped, annotation-stripped user source. */
        val sanitizedSource: String,
        val params: List<GlslParam>,
        val wrappedGlsl: WrappedGlsl? = null,
    ) : GlslValidationResult

    data class Invalid(
        val errors: List<GlslError>,
        /** Best-effort wrapped source (not safe to compile). */
        val wrappedSource: String? = null,
    ) : GlslValidationResult
}

object GlslSandboxValidator {
    /** Fully wrapped output targets the FullscreenQuadEs3 contract. */
    const val VERSION_DIRECTIVE: String = "#version 300 es"
    const val CONTRACT_INPUT: String = "in vec2 vUv;"
    const val CONTRACT_OUTPUT: String = "out vec4 fragColor;"

    /** Max total nested-for iteration product. */
    const val MAX_LOOP_ITERATION_PRODUCT: Long = 256L

    /** Max nested `for` depth. */
    const val MAX_LOOP_DEPTH: Int = 2

    /** Extensions that are never permitted in the sandbox. */
    val BANNED_EXTENSIONS: Set<String>
        get() = SafeGlslPreprocessor.BANNED_EXTENSIONS

    private val annotationRegex =
        Regex("""@(slider|color|point2d)\s*\(([^)]*)\)""", RegexOption.IGNORE_CASE)

    /** Strip block comments (incl. nested-safe simple scan) then `//` line comments. */
    fun stripComments(source: String): String {
        val sb = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            // Line comment
            if (c == '/' && i + 1 < n && source[i + 1] == '/') {
                // Skip to end of line (keep newline)
                while (i < n && source[i] != '\n') i++
                continue
            }
            // Block comment
            if (c == '/' && i + 1 < n && source[i + 1] == '*') {
                i += 2
                while (i + 1 < n && !(source[i] == '*' && source[i + 1] == '/')) {
                    // Preserve newlines inside block comments for line accuracy.
                    if (source[i] == '\n') sb.append('\n')
                    i++
                }
                i = (i + 2).coerceAtMost(n)
                // P1-03: closing space keeps `int/*c*/x` -> `int x`, never `intx`.
                sb.append(' ')
                continue
            }
            // String literal: keep verbatim (GLSL has no string literals, but be safe)
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    /**
     * Validate [source] and produce a wrapped `#version 300 es` shader.
     * @param userUniforms optional extra uniform declarations injected verbatim.
     */
    fun validate(
        source: String,
        userUniforms: String = "",
    ): GlslValidationResult {
        // P1-01: oversized input is rejected before any annotation/comment/wrap work.
        if (source.length > SafeGlslPreprocessor.MAX_SOURCE_BYTES ||
            source.toByteArray(Charsets.UTF_8).size > SafeGlslPreprocessor.MAX_SOURCE_BYTES
        ) {
            return GlslValidationResult.Invalid(
                errors =
                    listOf(
                        GlslError(
                            0,
                            "source size exceeds max ${SafeGlslPreprocessor.MAX_SOURCE_BYTES} bytes (32 KB)",
                        ),
                    ),
                wrappedSource = null,
            )
        }
        val errors = ArrayList<GlslError>()

        // Annotations (incl. // @param) are parsed from the ORIGINAL
        // pre-adaptation source so ShaderToy comment stripping cannot lose them.
        val annotationsFromOriginal = extractAnnotations(source)

        // -1. ShaderToy adaptation FIRST (single canonical pipeline):
        //     ShaderToyAdapter.adapt -> SafeGlslPreprocessor.preprocess -> validation.
        //     Adapted output still obeys every UGC DoS ceiling below.
        var wasShaderToy = false
        var prependedLineCount = 0
        val adaptedSource =
            when (val adaptation = ShaderToyAdapter.adapt(source)) {
                is ShaderToyAdaptResult.Ok -> {
                    wasShaderToy = adaptation.wasShaderToy
                    prependedLineCount = adaptation.prependedLineCount
                    adaptation.source
                }

                is ShaderToyAdaptResult.Unsupported -> {
                    return GlslValidationResult.Invalid(
                        errors = adaptation.errors.sortedBy { it.line },
                        wrappedSource = null,
                    )
                }
            }

        // 0. Bounded preprocessing: #define expansion, #include/##/extension bans,
        //    32 KB source / 64 defines / depth 2 / 64 KB expanded ceilings.
        val preprocessed = SafeGlslPreprocessor.preprocess(adaptedSource)
        if (preprocessed is SafeGlslPreprocessResult.Error) {
            val noComments = stripComments(adaptedSource)
            val params = mergeParams(annotationsFromOriginal + extractAnnotations(noComments))
            return GlslValidationResult.Invalid(
                errors =
                    remapShaderToyLines(preprocessed.errors, prependedLineCount, wasShaderToy)
                        .sortedBy { it.line },
                wrappedSource = wrap(sanitizeBody(noComments), params, userUniforms),
            )
        }
        val original = (preprocessed as SafeGlslPreprocessResult.Ok).source

        // 1. Strip comments (annotations parsed from original + stripped).
        val noComments = stripComments(original)
        val annotationsFromRaw = annotationsFromOriginal
        val annotationsFromStripped = extractAnnotations(noComments)

        // 2. Block banned extensions.
        scanLines(noComments) { lineNo, line ->
            val extMatch = Regex("""^\s*#\s*extension\s+(\S+)\s*:\s*(\S+)""").find(line)
            if (extMatch != null) {
                val name = extMatch.groupValues[1].trim()
                val behavior = extMatch.groupValues[2].trim()
                if (isBannedExtension(name) || behavior.equals("require", ignoreCase = true) ||
                    behavior.equals("enable", ignoreCase = true)
                ) {
                    errors.add(GlslError(lineNo, "banned `#extension $name`", line.trim()))
                }
            }
        }

        // 3/4. Loop analysis on comment-stripped source.
        val loopIssues = analyzeLoops(noComments)
        errors.addAll(loopIssues)

        // Parse params (raw @param + stripped + inline, merged by name; @param wins).
        val params = mergeParams(annotationsFromRaw + annotationsFromStripped + parseInlineUniformParams(noComments))

        // Build sanitized source: strip `#version`, `#extension`, `#define`, annotations.
        val sanitized = sanitizeBody(noComments)

        if (errors.isNotEmpty()) {
            return GlslValidationResult.Invalid(
                errors =
                    remapShaderToyLines(errors, prependedLineCount, wasShaderToy)
                        .sortedBy { it.line },
                wrappedSource = wrap(sanitized, params, userUniforms),
            )
        }

        val wrappedGlsl =
            wrapWithLineMap(
                sanitizedUserSource = sanitized,
                params = params,
                userUniforms = userUniforms,
                shaderToyPrependedLines = if (wasShaderToy) prependedLineCount else 0,
            )
        return GlslValidationResult.Valid(
            wrappedSource = wrappedGlsl.source,
            sanitizedSource = sanitized.trimEnd(),
            params = params,
            wrappedGlsl = wrappedGlsl,
        )
    }

    /** Convenience: wrapped shader or null. */
    fun wrappedSourceOrNull(source: String): String? =
        when (val r = validate(source)) {
            is GlslValidationResult.Valid -> r.wrappedSource
            is GlslValidationResult.Invalid -> null
        }

    // ------------------------------------------------------------------
    // Annotation parsing
    // ------------------------------------------------------------------

    private val paramAnnotationRegex =
        Regex(
            """//\s*@param\s+(float|int|bool|vec2|vec3|vec4|color)\s+(\w+)([^\n]*)""",
            RegexOption.IGNORE_CASE,
        )

    /** Parses `// @param <type> <name> <default...> [min] [max]` annotations. */
    fun extractParamAnnotations(source: String): List<GlslParam> {
        val out = ArrayList<GlslParam>()
        for (match in paramAnnotationRegex.findAll(source)) {
            val kind = match.groupValues[1].lowercase()
            val name = match.groupValues[2]
            if (name.isEmpty()) continue
            val tokens =
                match.groupValues[3]
                    .trim()
                    .split(Regex("[,\\s]+"))
                    .filter { it.isNotEmpty() }
            val numbers =
                tokens.mapNotNull { token ->
                    when (token.lowercase()) {
                        "true" -> 1f
                        "false" -> 0f
                        else -> token.toFloatOrNull()?.takeIf { it.isFinite() }
                    }
                }

            fun num(
                idx: Int,
                fallback: Float,
            ): Float = numbers.getOrNull(idx) ?: fallback
            when (kind) {
                "float" -> {
                    val def = num(0, 0f)
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.FLOAT,
                            "float",
                            listOf(def),
                            num(1, 0f),
                            num(2, 1f),
                        ),
                    )
                }

                "int" -> {
                    val def = num(0, 0f)
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.INT,
                            "int",
                            listOf(def),
                            num(1, 0f),
                            num(2, 1f),
                        ),
                    )
                }

                "bool" -> {
                    val def = num(0, 0f)
                    out.add(GlslParam(name, GlslParamType.BOOL, "bool", listOf(def), 0f, 1f))
                }

                "vec2" -> {
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.VEC2,
                            "vec2",
                            listOf(num(0, 0f), num(1, 0f)),
                            num(2, 0f),
                            num(3, 1f),
                        ),
                    )
                }

                "vec3" -> {
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.VEC3,
                            "vec3",
                            listOf(num(0, 0f), num(1, 0f), num(2, 0f)),
                            num(3, 0f),
                            num(4, 1f),
                        ),
                    )
                }

                "vec4" -> {
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.VEC4,
                            "vec4",
                            listOf(num(0, 0f), num(1, 0f), num(2, 0f), num(3, 0f)),
                            num(4, 0f),
                            num(5, 1f),
                        ),
                    )
                }

                "color" -> {
                    out.add(
                        GlslParam(
                            name,
                            GlslParamType.COLOR,
                            "vec3",
                            listOf(num(0, 1f), num(1, 1f), num(2, 1f)),
                            num(3, 0f),
                            num(4, 1f),
                        ),
                    )
                }
            }
        }
        return out
    }

    private fun extractAnnotations(source: String): List<GlslParam> {
        val out = ArrayList<GlslParam>()
        out.addAll(extractParamAnnotations(source))
        for (match in annotationRegex.findAll(source)) {
            val kind = match.groupValues[1].lowercase()
            val args =
                match.groupValues[2]
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            // Bind name: scan forward for `uniform <type> <name>`, or backward on same line.
            val name =
                findUniformName(source, match.range.last + 1) ?: findUniformNameBefore(source, match.range.first)
                    ?: continue
            val parsed =
                when (kind) {
                    "slider" -> {
                        val min = args.getOrNull(0)?.toFiniteFloatOrNull() ?: 0f
                        val max = args.getOrNull(1)?.toFiniteFloatOrNull() ?: 1f
                        val def = args.getOrNull(2)?.toFiniteFloatOrNull() ?: min
                        GlslParam(name, GlslParamType.SLIDER, "float", listOf(def), min, max)
                    }

                    "color" -> {
                        val r = args.getOrNull(0)?.toFiniteFloatOrNull() ?: 1f
                        val g = args.getOrNull(1)?.toFiniteFloatOrNull() ?: 1f
                        val b = args.getOrNull(2)?.toFiniteFloatOrNull() ?: 1f
                        GlslParam(name, GlslParamType.COLOR, "vec3", listOf(r, g, b), 0f, 1f)
                    }

                    "point2d" -> {
                        val x = args.getOrNull(0)?.toFiniteFloatOrNull() ?: 0.5f
                        val y = args.getOrNull(1)?.toFiniteFloatOrNull() ?: 0.5f
                        GlslParam(name, GlslParamType.POINT2D, "vec2", listOf(x, y), 0f, 1f)
                    }

                    else -> {
                        continue
                    }
                }
            out.add(parsed)
        }
        return out
    }

    private fun String.toFiniteFloatOrNull(): Float? = toFloatOrNull()?.takeIf { it.isFinite() }

    private fun findUniformName(
        source: String,
        fromIndex: Int,
    ): String? {
        // Look ahead on the SAME line only for `uniform <type> <name>`.
        val end = source.indexOf('\n', fromIndex).let { if (it < 0) source.length else it }
        val region = source.substring(fromIndex, end)
        val re = Regex("""\buniform\s+(?:highp\s+|mediump\s+|lowp\s+)?\w+\s+(\w+)""")
        return re.find(region)?.groupValues?.getOrNull(1)
    }

    private fun findUniformNameBefore(
        source: String,
        annotationStart: Int,
    ): String? {
        val lineStart = source.lastIndexOf('\n', annotationStart - 1).let { if (it < 0) 0 else it + 1 }
        val region = source.substring(lineStart, annotationStart)
        val re = Regex("""\buniform\s+(?:highp\s+|mediump\s+|lowp\s+)?\w+\s+(\w+)""")
        return re.find(region)?.groupValues?.getOrNull(1)
    }

    /** Custom params can also be declared as `@slider`-less uniforms with explicit names. */
    private fun parseInlineUniformParams(source: String): List<GlslParam> {
        // We only emit params for annotated uniforms; plain uniforms are user-managed.
        return emptyList()
    }

    private fun mergeParams(params: List<GlslParam>): List<GlslParam> {
        val seen = LinkedHashMap<String, GlslParam>()
        for (p in params) {
            val existing = seen[p.name]
            // P1-02: dedupe by name; a typed `// @param` wins over a legacy annotation.
            if (existing == null || (existing.isLegacyAnnotation() && !p.isLegacyAnnotation())) {
                seen[p.name] = p
            }
        }
        return seen.values.map { if (it.min <= it.max) it else it.copy(min = it.max, max = it.min) }
    }

    private fun GlslParam.isLegacyAnnotation(): Boolean =
        type == GlslParamType.SLIDER || type == GlslParamType.COLOR || type == GlslParamType.POINT2D

    // ------------------------------------------------------------------
    // Sanitizing
    // ------------------------------------------------------------------

    /** 1-to-1 line-preserving sanitize: directive lines become empty lines. */
    private fun sanitizeBody(noComments: String): String {
        val lines = noComments.lines()
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#version") ||
                Regex("""^#\s*extension\b""").containsMatchIn(trimmed) ||
                Regex("""^#\s*define\b""").containsMatchIn(trimmed)
            ) {
                out.add("")
                continue
            }
            // Strip standalone annotation tokens (and trailing ones).
            val cleaned = annotationRegex.replace(line, "").trimEnd()
            out.add(cleaned)
        }
        return out.joinToString("\n")
    }

    /** Wrap user snippet into `#version 300 es` + FullscreenQuadEs3 contract. */
    fun wrap(
        sanitizedUserSource: String,
        params: List<GlslParam> = emptyList(),
        userUniforms: String = "",
    ): String = wrapWithLineMap(sanitizedUserSource, params, userUniforms).source

    /**
     * Wrap with an exact wrapped-line -> user-line map. Leading blank/directive
     * lines are preserved (`trimEnd` only) so both native shaders starting with
     * `// @param`/`#version` and ShaderToy shaders (via [shaderToyPrependedLines]
     * from `ShaderToyAdaptResult.Ok.prependedLineCount`) map 1-to-1.
     */
    fun wrapWithLineMap(
        sanitizedUserSource: String,
        params: List<GlslParam> = emptyList(),
        userUniforms: String = "",
        shaderToyPrependedLines: Int = 0,
    ): WrappedGlsl {
        val body = sanitizedUserSource.trimEnd()
        val header = ArrayList<String>()
        header.add(VERSION_DIRECTIVE)
        header.add("precision highp float;")
        header.add("precision highp int;")
        header.add(CONTRACT_INPUT)
        header.add(CONTRACT_OUTPUT)
        // Injected custom uniforms, skipping any the user already declared.
        val emitted = HashSet<String>()
        for (p in params) {
            if (!emitted.add(p.name)) continue
            val declared =
                Regex(
                    """\buniform\s+(?:highp\s+|mediump\s+|lowp\s+)?""" +
                        Regex.escape(p.glslType) +
                        """\s+""" + Regex.escape(p.name) + """\s*(?:\[[^\]]*\])?\s*;""",
                ).containsMatchIn(body)
            if (!declared) header.add("uniform ${p.glslType} ${p.name};")
        }
        if (userUniforms.isNotBlank()) header.addAll(userUniforms.trimEnd().lines())
        val headerLineCount = header.size

        val hasMain = Regex("""\bvoid\s+main\s*\(""").containsMatchIn(body)
        val bodyLines = if (body.isEmpty()) emptyList() else body.lines()
        val wrappedLines = ArrayList<String>(header)
        if (hasMain) {
            wrappedLines.addAll(bodyLines)
        } else {
            wrappedLines.add("void main() {")
            wrappedLines.addAll(bodyLines)
            wrappedLines.add("}")
        }

        fun userLineForSanitized(sanitizedLine: Int): Int = maxOf(1, sanitizedLine - shaderToyPrependedLines)

        val map = IntArray(wrappedLines.size)
        for (w in wrappedLines.indices) {
            map[w] =
                when {
                    w < headerLineCount -> {
                        1
                    }

                    hasMain -> {
                        userLineForSanitized(w - headerLineCount + 1)
                    }

                    w == headerLineCount -> {
                        userLineForSanitized(1)
                    }

                    w <= headerLineCount + bodyLines.size -> {
                        userLineForSanitized(w - headerLineCount)
                    }

                    else -> {
                        userLineForSanitized(maxOf(1, bodyLines.size))
                    }
                }
        }
        return WrappedGlsl(
            source = wrappedLines.joinToString("\n") + "\n",
            headerLineCount = headerLineCount,
            wrappedToUserLine = map,
        )
    }

    private fun remapShaderToyLines(
        errors: List<GlslError>,
        prependedLineCount: Int,
        wasShaderToy: Boolean,
    ): List<GlslError> =
        if (!wasShaderToy || prependedLineCount <= 0) {
            errors
        } else {
            errors.map { it.copy(line = maxOf(1, it.line - prependedLineCount)) }
        }

    // ------------------------------------------------------------------
    // Loop analysis
    // ------------------------------------------------------------------

    private val whileRegex = Regex("""\bwhile\b""")
    private val doRegex = Regex("""\bdo\b""")
    private val forHeaderRegex = Regex("""\bfor\s*\(""")
    private val statementKeywordRegex = Regex("""(for|if|while|switch|do|else)\b""")
    private val inoutRegex = Regex("""\binout\b""")
    private val outQualifierRegex = Regex("""\bout\b""")
    private val outParamTailRegex =
        Regex("""^out\b\s+(?:(?:highp|mediump|lowp|in|out|inout)\s+)*\w+\s+\w+\s*[,)]""")
    private val forInitRegex =
        Regex("""^(?:(?:highp|mediump|lowp)\s+)?int\s+([A-Za-z_]\w*)\s*=\s*(-?\d+)$""")
    private val forCondRegex = Regex("""^([A-Za-z_]\w*)\s*(<=|>=|<|>)\s*(-?\d+)$""")
    private val forPostIncrRegex = Regex("""^([A-Za-z_]\w*)\s*(\+\+|--)$""")
    private val forPreIncrRegex = Regex("""^(\+\+|--)\s*([A-Za-z_]\w*)$""")
    private val forCompoundRegex = Regex("""^([A-Za-z_]\w*)\s*([+\-])=\s*(\d+)$""")
    private val forAssignStepRegex = Regex("""^([A-Za-z_]\w*)\s*=\s*([A-Za-z_]\w*)\s*([+\-])\s*(\d+)$""")
    private val intMin: BigInteger = BigInteger.valueOf(Int.MIN_VALUE.toLong())
    private val intMax: BigInteger = BigInteger.valueOf(Int.MAX_VALUE.toLong())

    /** Rejects unbounded while/do, mutated counters and inout/out params; caps nesting work & depth. */
    fun analyzeLoops(noComments: String): List<GlslError> {
        val errors = ArrayList<GlslError>()

        // P0-02: full-text scans so multi-line `while\n(true)` / `do ... while\n(true)` cannot hide.
        for (m in whileRegex.findAll(noComments)) {
            val lineNo = lineOf(noComments, m.range.first)
            errors.add(
                GlslError(
                    lineNo,
                    "unbounded `while` loops are rejected in the GLSL sandbox",
                    lineText(noComments, lineNo),
                ),
            )
        }
        for (m in doRegex.findAll(noComments)) {
            val lineNo = lineOf(noComments, m.range.first)
            errors.add(
                GlslError(
                    lineNo,
                    "unbounded `do` loops are rejected in the GLSL sandbox",
                    lineText(noComments, lineNo),
                ),
            )
        }

        // P0-01.3: inout/out pass parameters allow mutating a counter by reference.
        for (m in inoutRegex.findAll(noComments)) {
            val lineNo = lineOf(noComments, m.range.first)
            errors.add(
                GlslError(lineNo, "`inout` parameters are rejected in the GLSL sandbox", lineText(noComments, lineNo)),
            )
        }
        val mainImageRanges = ArrayList<IntRange>()
        for (m in Regex("""\bvoid\s+mainImage\s*\(""").findAll(noComments)) {
            val open = noComments.indexOf('(', m.range.first)
            val close = findMatchingParen(noComments, open)
            if (close > open) mainImageRanges.add(open..close)
        }
        for (m in outQualifierRegex.findAll(noComments)) {
            val index = m.range.first
            if (mainImageRanges.any { index in it }) continue
            val tail = noComments.substring(index, minOf(noComments.length, index + 80))
            if (!outParamTailRegex.containsMatchIn(tail)) continue
            val lineNo = lineOf(noComments, index)
            errors.add(
                GlslError(lineNo, "`out` parameters are rejected in the GLSL sandbox", lineText(noComments, lineNo)),
            )
        }

        // P0-01: parse each `for` header, find its whole body, then build the nesting tree.
        data class ForInfo(
            val line: Int,
            val count: Long?,
            val startIndex: Int,
            val endIndex: Int,
        )

        val infos = ArrayList<ForInfo>()
        for (m in forHeaderRegex.findAll(noComments)) {
            val openParen = noComments.indexOf('(', m.range.first)
            val closeParen = findMatchingParen(noComments, openParen)
            val lineNo = lineOf(noComments, m.range.first)
            if (closeParen < 0) {
                errors.add(
                    GlslError(
                        lineNo,
                        "malformed `for` header",
                        noComments.substring(m.range.first, minOf(noComments.length, m.range.first + 40)),
                    ),
                )
                continue
            }
            val header = noComments.substring(openParen + 1, closeParen)
            val estimate = parseForHeader(header)
            if (estimate == null) {
                errors.add(
                    GlslError(lineNo, "unbounded `for` loop; require integer literal bound + step", header.trim()),
                )
                continue
            }
            // Whole body (recursing through brace-less nested control flow) for nesting + mutation.
            val bodyEnd = findStatementEnd(noComments, skipWhitespace(noComments, closeParen + 1))
            val end = if (bodyEnd < 0) noComments.length else bodyEnd
            val body = noComments.substring(closeParen + 1, (end + 1).coerceAtMost(noComments.length))
            if (mutatesCounter(body, estimate.varName)) {
                errors.add(GlslError(lineNo, "loop counter `${estimate.varName}` is mutated inside the loop body", ""))
            }
            infos.add(ForInfo(lineNo, estimate.count, m.range.first, end))
        }

        // P0-01.5: true nesting tree (parent = smallest enclosing interval).
        val parent = IntArray(infos.size) { -1 }
        for (i in infos.indices) {
            var best = -1
            for (j in infos.indices) {
                if (i == j) continue
                val inner = infos[i]
                val outer = infos[j]
                val contains = inner.startIndex > outer.startIndex && inner.endIndex <= outer.endIndex
                val tighter =
                    best < 0 || outer.startIndex > infos[best].startIndex ||
                        (outer.startIndex == infos[best].startIndex && outer.endIndex < infos[best].endIndex)
                if (contains && tighter) best = j
            }
            parent[i] = best
        }
        val children = List(infos.size) { ArrayList<Int>() }
        for (i in infos.indices) {
            if (parent[i] >= 0) children[parent[i]].add(i)
        }
        val depth = IntArray(infos.size)
        val work = LongArray(infos.size)
        // Children always start after their parent, so descending start order is post-order.
        for (i in infos.indices.sortedByDescending { infos[it].startIndex }) {
            var d = 1
            var childSum = 0L
            for (c in children[i]) {
                d = maxOf(d, depth[c] + 1)
                childSum = minOf(childSum + work[c], MAX_LOOP_ITERATION_PRODUCT + 1)
            }
            depth[i] = d
            work[i] = saturatingMul(infos[i].count ?: 1L, maxOf(1L, childSum))
        }
        for (i in infos.indices) {
            if (depth[i] > MAX_LOOP_DEPTH) {
                errors.add(GlslError(infos[i].line, "nested `for` depth ${depth[i]} exceeds max $MAX_LOOP_DEPTH", ""))
            }
            if (work[i] > MAX_LOOP_ITERATION_PRODUCT) {
                errors.add(
                    GlslError(
                        infos[i].line,
                        "nested `for` iteration product ${work[i]} exceeds max $MAX_LOOP_ITERATION_PRODUCT",
                        "",
                    ),
                )
            }
        }

        // De-dup identical errors.
        return errors.distinct()
    }

    /** Estimate integer iteration count for a `for` header, or null if unbounded. */
    fun estimateForCount(header: String): Long? = parseForHeader(header)?.count

    private data class ForEstimate(
        val varName: String,
        val count: Long,
    )

    /**
     * Exact anchored `for` header parse: loop-local `int` init, literal comparison
     * bound on the same variable, and one of the four allowed step forms.
     */
    private fun parseForHeader(header: String): ForEstimate? {
        val parts = splitTopLevel(header, ';')
        if (parts.size != 3) return null
        val init = forInitRegex.find(parts[0].trim()) ?: return null
        val varName = init.groupValues[1]
        val start = init.groupValues[2].toBigIntegerOrNull() ?: return null
        if (start < intMin || start > intMax) return null
        val cond = forCondRegex.find(parts[1].trim()) ?: return null
        if (cond.groupValues[1] != varName) return null
        val op = cond.groupValues[2]
        val bound = cond.groupValues[3].toBigIntegerOrNull() ?: return null
        if (bound < intMin || bound > intMax) return null
        val incr = parts[2].trim()
        val step: BigInteger =
            when {
                forPostIncrRegex.matches(incr) -> {
                    val m = forPostIncrRegex.find(incr)!!
                    if (m.groupValues[1] != varName) return null
                    if (m.groupValues[2] == "++") BigInteger.ONE else BigInteger.ONE.negate()
                }

                forPreIncrRegex.matches(incr) -> {
                    val m = forPreIncrRegex.find(incr)!!
                    if (m.groupValues[2] != varName) return null
                    if (m.groupValues[1] == "++") BigInteger.ONE else BigInteger.ONE.negate()
                }

                forCompoundRegex.matches(incr) -> {
                    val m = forCompoundRegex.find(incr)!!
                    val magnitude = m.groupValues[3].toBigIntegerOrNull() ?: return null
                    if (m.groupValues[1] != varName || magnitude.signum() == 0) return null
                    if (m.groupValues[2] == "-") magnitude.negate() else magnitude
                }

                forAssignStepRegex.matches(incr) -> {
                    val m = forAssignStepRegex.find(incr)!!
                    val magnitude = m.groupValues[4].toBigIntegerOrNull() ?: return null
                    val sameVar = m.groupValues[1] == varName && m.groupValues[2] == varName
                    if (!sameVar || magnitude.signum() == 0) return null
                    if (m.groupValues[3] == "-") magnitude.negate() else magnitude
                }

                else -> {
                    return null
                }
            }
        // Overflow-safe iteration math in BigInteger; reject a counter that leaves Int range.
        val stepAbs = step.abs()
        val dist =
            when (op) {
                "<" -> if (step.signum() <= 0) return null else bound - start
                "<=" -> if (step.signum() <= 0) return null else bound - start + BigInteger.ONE
                ">" -> if (step.signum() >= 0) return null else start - bound
                else -> if (step.signum() >= 0) return null else start - bound + BigInteger.ONE
            }
        val count =
            if (dist.signum() <= 0) {
                BigInteger.ZERO
            } else {
                (dist + stepAbs - BigInteger.ONE).divide(stepAbs)
            }
        if (count.signum() > 0) {
            val post = if (step.signum() > 0) start + count * stepAbs else start - count * stepAbs
            if (post < intMin || post > intMax) return null
        }
        return ForEstimate(varName, count.toLong())
    }

    /** True when the loop body directly mutates [varName] (incl. parenthesized l-values). */
    private fun mutatesCounter(
        body: String,
        varName: String,
    ): Boolean {
        val v = Regex.escape(varName)
        val direct = Regex("""\b$v(?:\s*\))*\s*(?:\+\+|--|(?:<<|>>|[+\-*/%&|^])?=(?!=))""")
        val prefix = Regex("""(?:\+\+|--)\s*(?:\(\s*)*$v\b""")
        return direct.containsMatchIn(body) || prefix.containsMatchIn(body)
    }

    private fun saturatingMul(
        a: Long,
        b: Long,
    ): Long {
        if (a <= 0L || b <= 0L) return 0L
        return if (a > MAX_LOOP_ITERATION_PRODUCT / b) MAX_LOOP_ITERATION_PRODUCT + 1L else a * b
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun isBannedExtension(name: String): Boolean = SafeGlslPreprocessor.isBannedExtension(name)

    private fun scanLines(
        text: String,
        action: (lineNo: Int, line: String) -> Unit,
    ) {
        text.lines().forEachIndexed { idx, line -> action(idx + 1, line) }
    }

    private fun lineOf(
        text: String,
        index: Int,
    ): Int {
        var line = 1
        var i = 0
        val end = index.coerceAtMost(text.length)
        while (i < end) {
            if (text[i] == '\n') line++
            i++
        }
        return line
    }

    private fun lineText(
        text: String,
        lineNo: Int,
    ): String = text.lines().getOrNull(lineNo - 1)?.trim() ?: ""

    private fun findMatchingParen(
        text: String,
        openIndex: Int,
    ): Int {
        if (openIndex < 0 || openIndex >= text.length || text[openIndex] != '(') return -1
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            when (text[i]) {
                '(' -> {
                    depth++
                }

                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private fun findMatchingBrace(
        text: String,
        openIndex: Int,
    ): Int {
        if (openIndex < 0 || openIndex >= text.length || text[openIndex] != '{') return -1
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            when (text[i]) {
                '{' -> {
                    depth++
                }

                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    /**
     * End index of the statement starting at [start], recursing through brace-less
     * nested `for`/`if`/`else`/`{ ... }` so an outer loop owns the whole inner chain.
     */
    private fun findStatementEnd(
        text: String,
        start: Int,
    ): Int {
        val i = skipWhitespace(text, start)
        if (i >= text.length) return text.length
        if (text[i] == '{') {
            val close = findMatchingBrace(text, i)
            return if (close < 0) text.length else close
        }
        if (text[i] == ';') return i
        val keyword =
            statementKeywordRegex
                .find(text, i)
                ?.takeIf { it.range.first == i }
                ?.groupValues
                ?.get(1)
        if (keyword == null) {
            var k = i
            while (k < text.length && text[k] != ';' && text[k] != '}') k++
            return k
        }
        val j = skipWhitespace(text, i + keyword.length)
        if (j >= text.length || text[j] != '(') return findStatementEnd(text, j)
        val close = findMatchingParen(text, j)
        if (close < 0) return text.length
        var end = findStatementEnd(text, close + 1)
        if (keyword == "if") {
            val afterBranch = if (end < text.length && (text[end] == ';' || text[end] == '}')) end + 1 else end
            val next = skipWhitespace(text, afterBranch)
            val isElse =
                next + 4 <= text.length && text.regionMatches(next, "else", 0, 4) &&
                    (next + 4 == text.length || !(text[next + 4].isLetterOrDigit() || text[next + 4] == '_'))
            if (isElse) end = findStatementEnd(text, next + 4)
        }
        return end
    }

    private fun skipWhitespace(
        text: String,
        start: Int,
    ): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun splitTopLevel(
        s: String,
        delim: Char,
    ): List<String> {
        val parts = ArrayList<String>()
        var depth = 0
        val cur = StringBuilder()
        for (c in s) {
            when (c) {
                '(', '[', '{' -> {
                    depth++
                    cur.append(c)
                }

                ')', ']', '}' -> {
                    depth--
                    cur.append(c)
                }

                delim -> {
                    if (depth == 0) {
                        parts.add(cur.toString())
                        cur.clear()
                    } else {
                        cur.append(c)
                    }
                }

                else -> {
                    cur.append(c)
                }
            }
        }
        parts.add(cur.toString())
        return parts
    }
}
