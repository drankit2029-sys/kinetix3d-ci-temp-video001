/*
 * Kinetix3D Studio — engine-render
 * Phase 7A pure-Kotlin GLSL preprocessor sandbox. No android.*, no GL. JVM-testable.
 *
 * Bounded preprocessing for untrusted UGC shader source:
 *   - <= 32 KB raw UTF-8 input
 *   - <= 64 constant/expression `#define` macros
 *   - <= depth 2 recursive/chained macro expansion
 *   - <= 64 KB expanded output (defeats billion-laughs define bombs in
 *     O(MAX_EXPANDED_BYTES) time)
 *   - `#include`, `##` token pasting and banned `#extension` directives are rejected.
 */

package com.kinetix3d.render.glsl

/** Result of bounded GLSL preprocessing. */
sealed interface SafeGlslPreprocessResult {
    /** Expanded source, safe to hand to the validator/compiler. */
    data class Ok(
        val source: String,
    ) : SafeGlslPreprocessResult

    /** Structured, line-numbered errors; nothing must be compiled. */
    data class Error(
        val errors: List<GlslError>,
    ) : SafeGlslPreprocessResult
}

object SafeGlslPreprocessor {
    /** Max raw UTF-8 input size. */
    const val MAX_SOURCE_BYTES: Int = 32 * 1024

    /** Max `#define` directives. */
    const val MAX_DEFINES: Int = 64

    /** Max recursive/chained macro expansion depth. */
    const val MAX_EXPANSION_DEPTH: Int = 2

    /** Max expanded output size. */
    const val MAX_EXPANDED_BYTES: Int = 64 * 1024

    /** Extensions that are never permitted in the sandbox. */
    val BANNED_EXTENSIONS: Set<String> =
        setOf(
            "all",
            "GL_OES_standard_derivatives",
            "GL_OES_EGL_image_external",
            "GL_OES_EGL_image_external_essl3",
            "GL_EXT_frag_depth",
            "GL_EXT_draw_buffers",
            "GL_EXT_shader_framebuffer_fetch",
            "GL_EXT_shader_texture_lod",
            "GL_EXT_gpu_shader5",
            "GL_EXT_geometry_shader",
            "GL_EXT_tessellation_shader",
            "GL_EXT_multi_draw_arrays",
            "GL_EXT_shader_io_blocks",
            "GL_EXT_separate_shader_objects",
            "GL_EXT_texture_buffer",
            "GL_EXT_texture_cube_map_array",
            "GL_ANDROID_extension_pack_es31a",
            "GL_KHR_blend_equation_advanced",
            "GL_KHR_robustness",
            "GL_ARM_",
            "GL_KHR_",
            "GL_INTEL_",
            "GL_OVR_",
            "GL_NV_",
            "GL_ARB_",
            "GL_AMD_",
            "GL_APPLE_",
            "GL_WEBGL_",
            "GL_MESA_",
            "GL_QCOM_",
            "GL_SAMSUNG_",
            "GL_HUAWEI_",
            "GL_IMG_",
            "GL_VIVANTE_",
            "GL_OES_",
            "GL_EXT_",
        )

    fun isBannedExtension(name: String): Boolean {
        val upper = name.uppercase()
        return BANNED_EXTENSIONS.any { entry ->
            val banned = entry.uppercase()
            if (banned.endsWith("_")) upper.startsWith(banned) else upper == banned
        }
    }

    private val defineRegex = Regex("""^\s*#\s*define\s+([A-Za-z_]\w*)(.*)$""")
    private val includeRegex = Regex("""^\s*#\s*include\b""")
    private val extensionRegex = Regex("""^\s*#\s*extension\s+(\S+)\s*:\s*(\S+)""")

    private class ExpansionDepthExceeded(
        val line: Int,
    ) : Exception()

    private class ExpansionBytesExceeded(
        val line: Int,
    ) : Exception()

    /**
     * Validate + expand [source]. Never throws: oversized input, too many defines,
     * forbidden directives or unbounded expansion all return [SafeGlslPreprocessResult.Error].
     */
    fun preprocess(source: String): SafeGlslPreprocessResult {
        if (exceedsUtf8Bytes(source, MAX_SOURCE_BYTES)) {
            return SafeGlslPreprocessResult.Error(
                listOf(GlslError(0, "source size exceeds max $MAX_SOURCE_BYTES bytes (32 KB)")),
            )
        }
        val noComments = stripComments(source)
        // P0-03.1: line splicing (`#\` + newline + `extension`) is never allowed.
        if (noComments.contains('\\')) {
            return SafeGlslPreprocessResult.Error(
                listOf(GlslError(0, "backslash / line continuation is blocked in the GLSL sandbox")),
            )
        }
        val errors = ArrayList<GlslError>()
        val lines = noComments.lines()
        val macros = LinkedHashMap<String, String>()
        var defineCount = 0
        val out = ExpansionBuffer()
        try {
            lines.forEachIndexed { index, line ->
                val lineNo = index + 1
                val trimmed = line.trim()
                if (includeRegex.containsMatchIn(line)) {
                    errors.add(GlslError(lineNo, "`#include` is blocked in the GLSL sandbox", trimmed))
                }
                if (line.contains("##")) {
                    errors.add(GlslError(lineNo, "`##` token pasting is blocked in the GLSL sandbox", trimmed))
                }
                extensionRegex.find(line)?.let { match ->
                    val name = match.groupValues[1]
                    val behavior = match.groupValues[2]
                    if (isBannedExtension(name) || behavior.equals("require", true) ||
                        behavior.equals("enable", true)
                    ) {
                        errors.add(GlslError(lineNo, "banned `#extension $name`", trimmed))
                    }
                }
                val define = defineRegex.find(line)
                if (define != null) {
                    defineCount++
                    if (defineCount > MAX_DEFINES) {
                        errors.add(GlslError(lineNo, "too many #define macros ($defineCount > $MAX_DEFINES)", trimmed))
                    }
                    val name = define.groupValues[1]
                    val rawBody = define.groupValues[2]
                    if (rawBody.startsWith("(")) {
                        errors.add(
                            GlslError(
                                lineNo,
                                "function-like macros are blocked; only constant #define macros are allowed",
                                trimmed,
                            ),
                        )
                    }
                    // P0-03.3: sequential scoping - only lines AFTER this define can use it.
                    macros[name] = rawBody.trim()
                    out.append("")
                } else if (line.trimStart().startsWith("#")) {
                    out.append(line)
                } else {
                    expandInto(line, 0, macros, out, lineNo)
                }
                out.append('\n')
                if (out.bytes > MAX_EXPANDED_BYTES) throw ExpansionBytesExceeded(lineNo)
            }
        } catch (e: ExpansionDepthExceeded) {
            return SafeGlslPreprocessResult.Error(
                listOf(GlslError(e.line, "macro expansion depth exceeds max $MAX_EXPANSION_DEPTH")),
            )
        } catch (e: ExpansionBytesExceeded) {
            return SafeGlslPreprocessResult.Error(
                listOf(GlslError(e.line, "expanded source exceeds max $MAX_EXPANDED_BYTES bytes (64 KB)")),
            )
        }
        if (errors.isNotEmpty()) {
            return SafeGlslPreprocessResult.Error(errors.sortedBy { it.line })
        }
        // P0-03.4: re-scan every expanded line for directives hiding behind macros.
        // Only `#version` is allowed (GlslSandboxValidator folds it into one ES 3.00 header).
        val directiveErrors = ArrayList<GlslError>()
        val versionRegex = Regex("""^#\s*version\b""")
        out.toString().lines().forEachIndexed { index, line ->
            val directive = line.trimStart()
            if (directive.startsWith("#") && !versionRegex.containsMatchIn(directive)) {
                directiveErrors.add(
                    GlslError(index + 1, "disallowed preprocessor directive after macro expansion", line.trim()),
                )
            }
        }
        if (directiveErrors.isNotEmpty()) return SafeGlslPreprocessResult.Error(directiveErrors)
        return SafeGlslPreprocessResult.Ok(out.toString())
    }

    /** StringBuilder with an incremental UTF-8 byte counter (P1-04). */
    private class ExpansionBuffer {
        private val sb = StringBuilder()
        var bytes: Long = 0L
            private set

        fun append(text: String) {
            sb.append(text)
            for (c in text) bytes += charBytes(c)
        }

        fun append(c: Char) {
            sb.append(c)
            bytes += charBytes(c)
        }

        private fun charBytes(c: Char): Int =
            when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.code in 0xD800..0xDFFF -> 2
                else -> 3
            }

        override fun toString(): String = sb.toString()
    }

    /** Recursive expansion with a hard depth cap and a hard output-size cap. */
    private fun expandInto(
        text: String,
        depth: Int,
        macros: Map<String, String>,
        out: ExpansionBuffer,
        lineNo: Int,
    ) {
        if (depth > MAX_EXPANSION_DEPTH) throw ExpansionDepthExceeded(lineNo)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isLetter() || c == '_') {
                val start = i
                while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                val identifier = text.substring(start, i)
                val body = macros[identifier]
                if (body != null) {
                    expandInto(body, depth + 1, macros, out, lineNo)
                } else {
                    out.append(identifier)
                }
            } else {
                out.append(c)
                i++
            }
            if (out.bytes > MAX_EXPANDED_BYTES) throw ExpansionBytesExceeded(lineNo)
        }
    }

    /** UTF-8 byte size without allocating for obviously-oversized input. */
    private fun exceedsUtf8Bytes(
        source: String,
        max: Int,
    ): Boolean {
        // UTF-8 encodes every char in at least one byte, so chars > max implies bytes > max.
        if (source.length > max) return true
        return source.toByteArray(Charsets.UTF_8).size > max
    }

    /** Strip `//` and block comments while preserving line numbers. */
    private fun stripComments(source: String): String {
        val sb = StringBuilder(source.length)
        var i = 0
        var inBlock = false
        while (i < source.length) {
            val c = source[i]
            if (inBlock) {
                if (c == '*' && i + 1 < source.length && source[i + 1] == '/') {
                    inBlock = false
                    i += 2
                    // P1-03: closing space keeps `int/*c*/x` -> `int x`, never `intx`.
                    sb.append(' ')
                } else {
                    if (c == '\n') sb.append('\n')
                    i++
                }
            } else if (c == '/' && i + 1 < source.length && source[i + 1] == '/') {
                while (i < source.length && source[i] != '\n') i++
            } else if (c == '/' && i + 1 < source.length && source[i + 1] == '*') {
                inBlock = true
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
