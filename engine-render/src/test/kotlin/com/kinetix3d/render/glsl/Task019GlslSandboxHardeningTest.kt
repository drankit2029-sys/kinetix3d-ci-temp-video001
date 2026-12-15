/*
 * Kinetix3D Studio — engine-render
 * TASK-019 WS-A: GLSL sandbox loop / backslash / parameter hardening.
 */

package com.kinetix3d.render.glsl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task019GlslSandboxHardeningTest {
    private fun errors(source: String): List<GlslError> =
        when (val r = GlslSandboxValidator.validate(source)) {
            is GlslValidationResult.Invalid -> r.errors
            is GlslValidationResult.Valid -> emptyList()
        }

    private fun assertRejected(
        source: String,
        hint: String = "",
    ) {
        assertTrue(
            GlslSandboxValidator.validate(source) is GlslValidationResult.Invalid,
            "expected rejection: $hint\n$source",
        )
    }

    private fun assertAccepted(source: String) {
        val r = GlslSandboxValidator.validate(source)
        assertTrue(
            r is GlslValidationResult.Valid,
            "expected valid: ${(r as? GlslValidationResult.Invalid)?.errors}\n$source",
        )
    }

    private fun preprocessErrors(source: String): List<GlslError> =
        when (val r = SafeGlslPreprocessor.preprocess(source)) {
            is SafeGlslPreprocessResult.Error -> r.errors
            is SafeGlslPreprocessResult.Ok -> emptyList()
        }

    // ------------------------------------------------------------------
    // P0-01: for-loop parsing, counter mutation, nesting tree
    // ------------------------------------------------------------------

    @Test
    fun `for rejects wrong variable increment`() {
        assertRejected("void main(){ for (int i = 0; i < 10; j++) { } fragColor = vec4(1.0); }")
        assertRejected("void main(){ for (int i = 0; j < 10; i++) { } fragColor = vec4(1.0); }")
        assertRejected("void main(){ for (int i = 0; i < 10; i = j + 1) { } fragColor = vec4(1.0); }")
    }

    @Test
    fun `for rejects uint counter`() {
        assertRejected("void main(){ for (uint i = 0; i < 10; i++) { } fragColor = vec4(1.0); }")
    }

    @Test
    fun `for rejects compound condition and comma operator`() {
        assertRejected("void main(){ for (int i = 0; i < 10 || true; i++) { } fragColor = vec4(1.0); }")
        assertRejected("void main(){ for (int i = 0; i < 10 && i >= 0; i++) { } fragColor = vec4(1.0); }")
        assertRejected("void main(){ for (int i = 0, j = 0; i < 10; i++) { } fragColor = vec4(1.0); }")
    }

    @Test
    fun `for rejects non-local counter and helper mutation`() {
        assertRejected("int g; void reset_g(){ g = 0; } void main(){ for (g = 0; g < 10; g++) { reset_g(); } }")
    }

    @Test
    fun `inout and out parameters are rejected outside mainImage`() {
        assertRejected(
            "void clobber(inout int x) { x = 0; } void main(){ int i = 0; clobber(i); fragColor = vec4(1.0); }",
        )
        assertRejected(
            "void clobber(out int x) { x = 0; } void main(){ int i = 0; clobber(i); fragColor = vec4(1.0); }",
        )
        // mainImage's own out parameter stays allowed for ShaderToy compatibility.
        assertAccepted("void mainImage(out vec4 c, in vec2 f) { c = vec4(1.0); }")
    }

    @Test
    fun `float casts inside loops stay allowed`() {
        assertAccepted(
            """
            void main() {
              float acc = 0.0;
              for (int i = 0; i < 8; i++) {
                for (int j = 0; j < 4; j++) {
                  acc += float(i) + float(i * j);
                }
              }
              fragColor = vec4(acc);
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `mutating the loop counter inside the body is rejected`() {
        val bodies =
            listOf(
                "i--;",
                "i = 0;",
                "(i) = 0;",
                "(i)++;",
                "++(i);",
                "(i)--;",
                "( ( i ) )++;",
                "( ( i ) ) = 0;",
                "i += 0;",
                "i >>= 1;",
                "i <<= 1;",
                "i *= 2;",
            )
        for (body in bodies) {
            assertRejected("void main(){ for (int i = 0; i < 10; i++) { $body } fragColor = vec4(1.0); }", body)
        }
    }

    @Test
    fun `for rejects counter overflow at the bound`() {
        assertRejected(
            "void main(){ for (int i = 2147483640; i < 2147483647; i += 10) { } fragColor = vec4(1.0); }",
        )
        assertNull(GlslSandboxValidator.estimateForCount("int i = 2147483640; i < 2147483647; i += 10"))
        assertNull(GlslSandboxValidator.estimateForCount("int i = 0; i < 9223372036854775807; i++"))
    }

    @Test
    fun `estimateForCount accepts only exact forms`() {
        assertEquals(10L, GlslSandboxValidator.estimateForCount("int i = 0; i < 10; ++i"))
        assertEquals(10L, GlslSandboxValidator.estimateForCount("int i = 10; i > 0; i--"))
        assertEquals(5L, GlslSandboxValidator.estimateForCount("int i = 0; i < 10; i = i + 2"))
        assertNull(GlslSandboxValidator.estimateForCount("uint i = 0; i < 10; i++"))
        assertNull(GlslSandboxValidator.estimateForCount("int i = 0; i < 10; i += 0"))
        assertNull(GlslSandboxValidator.estimateForCount("g = 0; g < 10; g++"))
    }

    @Test
    fun `brace-less three-deep for is rejected`() {
        assertRejected(
            "void main(){ float acc = 0.0; for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) " +
                "for (int k = 0; k < 16; k++) acc += 1.0; fragColor = vec4(acc); }",
        )
    }

    @Test
    fun `sibling inner loops sum instead of multiplying`() {
        assertAccepted(
            """
            void main() {
              float acc = 0.0;
              for (int i = 0; i < 16; i++) {
                for (int j = 0; j < 8; j++) { acc += 1.0; }
                for (int k = 0; k < 8; k++) { acc += 1.0; }
              }
              fragColor = vec4(acc);
            }
            """.trimIndent(),
        )
    }

    // ------------------------------------------------------------------
    // P0-02: multi-line while / do
    // ------------------------------------------------------------------

    @Test
    fun `multi-line while and do are rejected`() {
        val whileErrs = errors("void main(){ int i = 0; while\n(true) { i++; } fragColor = vec4(1.0); }")
        assertTrue(whileErrs.any { it.message.contains("while") }, whileErrs.toString())
        val doErrs = errors("void main(){ int i = 0; do i++; while\n(true); fragColor = vec4(1.0); }")
        assertTrue(doErrs.any { it.message.contains("do") }, doErrs.toString())
    }

    // ------------------------------------------------------------------
    // P0-03 / P1-04: preprocessor hardening
    // ------------------------------------------------------------------

    @Test
    fun `backslash line splicing is rejected`() {
        val spliced = "#\\\nextension GL_EXT_gpu_shader5 : enable\nvoid main(){}"
        assertTrue(preprocessErrors(spliced).any { it.message.contains("backslash") })
        // A backslash inside a comment is harmless (comments are stripped first).
        assertIs<SafeGlslPreprocessResult.Ok>(SafeGlslPreprocessor.preprocess("// \\\nvoid main(){}"))
    }

    @Test
    fun `post-expansion directives are rejected`() {
        assertTrue(preprocessErrors("#define INC #include \"evil.glsl\"\nINC\nvoid main(){}").isNotEmpty())
        assertTrue(preprocessErrors("#if 1\nvoid main(){}\n#endif").any { it.message.contains("directive") })
        assertTrue(preprocessErrors("#pragma optimize(on)\nvoid main(){}").isNotEmpty())
        // #version stays allowed (folded into the single ES 3.00 header later).
        assertIs<SafeGlslPreprocessResult.Ok>(SafeGlslPreprocessor.preprocess("#version 300 es\nvoid main(){}"))
    }

    @Test
    fun `vendor extension prefixes are banned case-insensitively`() {
        val extensions =
            listOf(
                "GL_ARM_shader_framebuffer_fetch",
                "GL_KHR_debug",
                "GL_INTEL_fragment_shader_ordering",
                "GL_OVR_multiview",
            )
        for (ext in extensions) {
            assertTrue(
                preprocessErrors("#extension $ext : enable\nvoid main(){}").any { it.message.contains("banned") },
                ext,
            )
        }
        assertTrue(SafeGlslPreprocessor.isBannedExtension("gl_khr_debug"))
    }

    @Test
    fun `define only affects later lines`() {
        val ok =
            assertIs<SafeGlslPreprocessResult.Ok>(
                SafeGlslPreprocessor.preprocess("void main(){ float x = LATE; }\n#define LATE 1.0"),
            )
        assertTrue(ok.source.lines()[0].contains("LATE"), ok.source)
    }

    @Test
    fun `utf8 byte caps are enforced not char counts`() {
        // 17k 'é' = 34 KB UTF-8 but only 17k chars.
        assertTrue(preprocessErrors("é".repeat(17_000)).any { it.message.contains("32 KB") })
        // Expanded output: 10k 'é' used 4 times = 40k chars but 80k UTF-8 bytes.
        val define = "#define E ${"é".repeat(10_000)}\n"
        val expanded = define + "void main(){ float a = E; float b = E; float c = E; float d = E; }"
        assertTrue(expanded.length < SafeGlslPreprocessor.MAX_SOURCE_BYTES)
        assertTrue(preprocessErrors(expanded).any { it.message.contains("64 KB") })
    }

    @Test
    fun `block comment close keeps token spacing`() {
        assertEquals("int x;", GlslSandboxValidator.stripComments("int/*c*/x;"))
        assertEquals("a \n  b", GlslSandboxValidator.stripComments("a /* multi\nline */ b"))
        val ok = assertIs<SafeGlslPreprocessResult.Ok>(SafeGlslPreprocessor.preprocess("int/*c*/x;\nvoid main(){}"))
        assertTrue(ok.source.contains("int x;"), ok.source)
    }

    // ------------------------------------------------------------------
    // P1-01 / P1-02: validator size short-circuit and param merging
    // ------------------------------------------------------------------

    @Test
    fun `oversized input short-circuits without wrapped source`() {
        val oversized = "a".repeat(SafeGlslPreprocessor.MAX_SOURCE_BYTES + 1)
        val invalid = assertIs<GlslValidationResult.Invalid>(GlslSandboxValidator.validate(oversized))
        assertNull(invalid.wrappedSource)
        assertTrue(invalid.errors.isNotEmpty())
    }

    @Test
    fun `duplicate param annotations merge by name preferring param`() {
        val source =
            "// uniform float uGain; // @param float uGain 2.0 0.0 3.0 @slider(0.0, 1.0, 0.5)\n" +
                "void main() { fragColor = vec4(uGain); }"
        val valid = assertIs<GlslValidationResult.Valid>(GlslSandboxValidator.validate(source))
        val gain = valid.params.filter { it.name == "uGain" }
        assertEquals(1, gain.size, gain.toString())
        assertEquals(GlslParamType.FLOAT, gain[0].type)
        assertEquals(listOf(2f), gain[0].defaultValue)
        assertEquals(1, Regex("""uniform\s+float\s+uGain\s*;""").findAll(valid.wrappedSource).count())
    }

    @Test
    fun `param min max are normalized and non-finite values filtered`() {
        val source =
            "uniform float uX; // @param float uX NaN Infinity 1.0\n" +
                "void main() { fragColor = vec4(uX); }"
        val x =
            assertIs<GlslValidationResult.Valid>(GlslSandboxValidator.validate(source))
                .params
                .first { it.name == "uX" }
        assertEquals(listOf(1f), x.defaultValue)
        assertEquals(0f, x.min)
        assertEquals(1f, x.max)

        val swapped =
            "uniform float uY; // @param float uY 0.5 2.0 1.0\n" +
                "void main() { fragColor = vec4(uY); }"
        val y =
            assertIs<GlslValidationResult.Valid>(GlslSandboxValidator.validate(swapped))
                .params
                .first { it.name == "uY" }
        assertEquals(1f, y.min)
        assertEquals(2f, y.max)
    }

    // ------------------------------------------------------------------
    // P1-05: ShaderToy adapter
    // ------------------------------------------------------------------

    @Test
    fun `shadertoy adaptation does not append a second main`() {
        val src =
            """
            void mainImage(out vec4 c, in vec2 f) { c = vec4(f, 0.0, 1.0); }
            void main() { mainImage(fragColor, vUv); }
            """.trimIndent()
        val ok = assertIs<ShaderToyAdaptResult.Ok>(ShaderToyAdapter.adapt(src))
        assertTrue(ok.wasShaderToy)
        assertEquals(1, Regex("""\bvoid\s+main\s*\(""").findAll(ok.source).count(), ok.source)
        assertIs<GlslValidationResult.Valid>(GlslSandboxValidator.validate(src))
    }

    @Test
    fun `lineAt boundary indices`() {
        val method =
            ShaderToyAdapter::class.java.getDeclaredMethod(
                "lineAt",
                String::class.java,
                Int::class.javaPrimitiveType!!,
            )
        method.isAccessible = true
        // Index exactly on a newline belongs to the line before it.
        assertEquals("first", method.invoke(ShaderToyAdapter, "first\nsecond", 5))
        assertEquals("second", method.invoke(ShaderToyAdapter, "first\nsecond", 6))
        // Index at end of text.
        assertEquals("second", method.invoke(ShaderToyAdapter, "first\nsecond", 12))
    }
}
