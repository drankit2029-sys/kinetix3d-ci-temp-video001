/*
 * Kinetix3D Studio - core-model
 * TASK-056 WS-1: pure-JVM tests for EasingCurveCodec (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task056EasingCurveCodecTest {
    private fun codes(result: EasingParseResult): List<EasingCurveDiagnosticCode> = result.diagnostics.map { it.code }

    private fun curveCodes(result: KeyframeCurveParseResult): List<EasingCurveDiagnosticCode> =
        result.diagnostics.map { it.code }

    @Test
    fun `empty and whitespace-only input is fatal for both parsers`() {
        listOf("", "   ", "\t\n").forEach { input ->
            assertEquals(EasingCurveDiagnosticCode.EMPTY_INPUT, codes(EasingCurveCodec.parseCssEasing(input)).first())
            val blockCodes = curveCodes(EasingCurveCodec.parseCurveBlock(input))
            assertEquals(EasingCurveDiagnosticCode.EMPTY_INPUT, blockCodes.first())
        }
    }

    @Test
    fun `oversized ASCII input is rejected`() {
        val big = "x".repeat(EasingCurveCodec.MAX_INPUT_BYTES + 1)
        assertEquals(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, codes(EasingCurveCodec.parseCssEasing(big)).first())
        val bigCodes = curveCodes(EasingCurveCodec.parseCurveBlock(big))
        assertEquals(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, bigCodes.first())
    }

    @Test
    fun `oversized multi-byte input is rejected while length stays below the limit`() {
        val big = "é".repeat(EasingCurveCodec.MAX_INPUT_BYTES / 2 + 1)
        assertTrue(big.length < EasingCurveCodec.MAX_INPUT_BYTES)
        assertEquals(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, codes(EasingCurveCodec.parseCssEasing(big)).first())
        val emoji = "😀".repeat(EasingCurveCodec.MAX_INPUT_BYTES / 4 + 1)
        assertTrue(emoji.length < EasingCurveCodec.MAX_INPUT_BYTES)
        val emojiCodes = curveCodes(EasingCurveCodec.parseCurveBlock(emoji))
        assertEquals(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, emojiCodes.first())
    }

    @Test
    fun `css linear keyword parses and exports`() {
        assertEquals(Easing.Linear, EasingCurveCodec.parseCssEasing("linear").easing)
        assertEquals("linear", EasingCurveCodec.exportCssEasing(Easing.Linear))
    }

    @Test
    fun `css ease keyword maps to the classic bezier`() {
        assertEquals(Easing.CubicBezier(0.25f, 0.1f, 0.25f, 1f), EasingCurveCodec.parseCssEasing("ease").easing)
    }

    @Test
    fun `css ease-in maps to its bezier`() {
        assertEquals(Easing.CubicBezier(0.42f, 0f, 1f, 1f), EasingCurveCodec.parseCssEasing("ease-in").easing)
    }

    @Test
    fun `css ease-out maps to its bezier`() {
        assertEquals(Easing.CubicBezier(0f, 0f, 0.58f, 1f), EasingCurveCodec.parseCssEasing("ease-out").easing)
    }

    @Test
    fun `css ease-in-out maps to its bezier`() {
        assertEquals(Easing.CubicBezier(0.42f, 0f, 0.58f, 1f), EasingCurveCodec.parseCssEasing("ease-in-out").easing)
    }

    @Test
    fun `css step keywords map to hold`() {
        assertEquals(Easing.Hold, EasingCurveCodec.parseCssEasing("step-start").easing)
        assertEquals(Easing.Hold, EasingCurveCodec.parseCssEasing("step-end").easing)
        assertEquals("step-end", EasingCurveCodec.exportCssEasing(Easing.Hold))
    }

    @Test
    fun `css keywords are case-insensitive and trimmed`() {
        assertEquals(
            Easing.CubicBezier(0.42f, 0f, 0.58f, 1f),
            EasingCurveCodec.parseCssEasing("  EASE-IN-OUT  ").easing,
        )
    }

    @Test
    fun `cubic bezier allows finite y overshoot`() {
        assertEquals(
            Easing.CubicBezier(0.2f, -0.5f, 0.8f, 1.4f),
            EasingCurveCodec.parseCssEasing("cubic-bezier(0.2, -0.5, 0.8, 1.4)").easing,
        )
    }

    @Test
    fun `cubic bezier rejects x1 out of range`() {
        assertEquals(
            EasingCurveDiagnosticCode.BEZIER_X_OUT_OF_RANGE,
            codes(EasingCurveCodec.parseCssEasing("cubic-bezier(-0.01, 0, 1, 1)")).first(),
        )
    }

    @Test
    fun `cubic bezier rejects x2 out of range`() {
        assertEquals(
            EasingCurveDiagnosticCode.BEZIER_X_OUT_OF_RANGE,
            codes(EasingCurveCodec.parseCssEasing("cubic-bezier(0, 0, 1.01, 1)")).first(),
        )
    }

    @Test
    fun `cubic bezier rejects wrong arity and trailing text`() {
        listOf(
            "cubic-bezier(0.1, 0.2, 0.3)",
            "cubic-bezier(0.1, 0.2, 0.3, 0.4)extra",
            "cubic-bezier 0.1, 0.2, 0.3, 0.4",
        ).forEach { input ->
            val code = codes(EasingCurveCodec.parseCssEasing(input)).first()
            assertEquals(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, code, input)
        }
    }

    @Test
    fun `cubic bezier rejects non-finite numbers suffixes and hex literals`() {
        listOf(
            "cubic-bezier(NaN, 0, 1, 1)",
            "cubic-bezier(0, Infinity, 1, 1)",
            "cubic-bezier(0.1f, 0, 1, 1)",
            "cubic-bezier(0.1F, 0, 1, 1)",
            "cubic-bezier(0.1d, 0, 1, 1)",
            "cubic-bezier(0.1D, 0, 1, 1)",
            "cubic-bezier(0x1, 0, 1, 1)",
            "cubic-bezier(-0X1, 0, 1, 1)",
        ).forEach { input ->
            val code = codes(EasingCurveCodec.parseCssEasing(input)).first()
            assertEquals(EasingCurveDiagnosticCode.MALFORMED_NUMBER, code, input)
        }
    }

    @Test
    fun `unknown easing function is fatal`() {
        listOf("bounce()", "bounce(1, 2)", "wobble").forEach { input ->
            val code = codes(EasingCurveCodec.parseCssEasing(input)).first()
            assertEquals(EasingCurveDiagnosticCode.UNKNOWN_EASING_FUNCTION, code, input)
        }
    }

    @Test
    fun `spring parses round-trips and quantizes at precision zero`() {
        val parsed = EasingCurveCodec.parseCssEasing("spring(180, 18)")
        assertEquals(Easing.Spring(180f, 18f), parsed.easing)
        assertEquals("spring(180, 18)", EasingCurveCodec.exportCssEasing(parsed.easing!!))
        assertEquals("spring(1, 1)", EasingCurveCodec.exportCssEasing(Easing.Spring(0.5f, 0.5f), precision = 0))
        val quantized = EasingCurveCodec.exportCssEasing(Easing.Spring(0.5f, 0.5f), precision = 0)
        val reparsed = EasingCurveCodec.parseCssEasing(quantized)
        assertTrue(reparsed.isValid)
    }

    @Test
    fun `spring rejects non-positive and non-finite parameters`() {
        listOf("spring(0, 10)", "spring(100, -5)", "spring(NaN, 10)", "spring(100, Infinity)").forEach { input ->
            assertEquals(
                EasingCurveDiagnosticCode.INVALID_SPRING_PARAMETER,
                codes(EasingCurveCodec.parseCssEasing(input)).first(),
                input,
            )
        }
        val shortSpring = codes(EasingCurveCodec.parseCssEasing("spring(1)")).first()
        assertEquals(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, shortSpring)
    }

    @Test
    fun `subnormal bezier x underflows to zero but spring rejects it`() {
        val subnormal = EasingCurveCodec.parseCssEasing("cubic-bezier(1e-46, 0, 1, 1)").easing
        assertEquals(Easing.CubicBezier(0f, 0f, 1f, 1f), subnormal)
        assertEquals(
            EasingCurveDiagnosticCode.INVALID_SPRING_PARAMETER,
            codes(EasingCurveCodec.parseCssEasing("spring(1e-46, 10)")).first(),
        )
    }

    @Test
    fun `signed zero bezier control points normalize for data equality`() {
        val parsed = EasingCurveCodec.parseCssEasing("cubic-bezier(-0.0, -0.0, 1, 1)")
        assertEquals(Easing.CubicBezier(0f, 0f, 1f, 1f), parsed.easing)
    }

    @Test
    fun `lottie tangents map valid x domain directly`() {
        val result = EasingCurveCodec.fromLottieTangents(LottieTangent(0.25f, 0.1f), LottieTangent(0.75f, 0.9f))
        assertEquals(Easing.CubicBezier(0.25f, 0.1f, 0.75f, 0.9f), result.easing)
        assertTrue(result.diagnostics.isEmpty())
    }

    @Test
    fun `lottie tangents clamp out-of-range x with one warning`() {
        val result = EasingCurveCodec.fromLottieTangents(LottieTangent(-0.1f, 0.3f), LottieTangent(1.2f, 0.8f))
        assertEquals(Easing.CubicBezier(0f, 0.3f, 1f, 0.8f), result.easing)
        assertEquals(listOf(EasingCurveDiagnosticCode.LOTTIE_X_CLAMPED), codes(result))
        assertFalse(result.diagnostics.first().isFatal())
    }

    @Test
    fun `lottie tangents reject non-finite components`() {
        listOf(
            LottieTangent(Float.NaN, 0f) to LottieTangent(0.5f, 0.5f),
            LottieTangent(0.5f, 0.5f) to LottieTangent(Float.POSITIVE_INFINITY, 0.5f),
        ).forEach { (out, incoming) ->
            val result = EasingCurveCodec.fromLottieTangents(out, incoming)
            assertNull(result.easing)
            assertEquals(EasingCurveDiagnosticCode.MALFORMED_NUMBER, codes(result).first())
        }
    }

    @Test
    fun `to lottie tangents covers all easing variants`() {
        assertEquals(LottieTangent(0f, 0f) to LottieTangent(1f, 1f), EasingCurveCodec.toLottieTangents(Easing.Linear))
        assertEquals(LottieTangent(0f, 0f) to LottieTangent(0f, 0f), EasingCurveCodec.toLottieTangents(Easing.Hold))
        assertEquals(
            LottieTangent(0.2f, 1.4f) to LottieTangent(0.8f, -0.5f),
            EasingCurveCodec.toLottieTangents(Easing.CubicBezier(0.2f, 1.4f, 0.8f, -0.5f)),
        )
        val spring = EasingCurveCodec.toLottieTangents(Easing.Spring(180f, 18f))
        assertEquals(LottieTangent(0.25f, 0.1f) to LottieTangent(0.25f, 1f), spring)
        val sanitized = EasingCurveCodec.toLottieTangents(Easing.CubicBezier(Float.NaN, Float.NaN, 2f, 0f))
        assertTrue(sanitized.first.isFinite && sanitized.second.isFinite)
        assertEquals(1f, sanitized.second.x)
    }

    @Test
    fun `curve block round-trips all easings and extrapolations`() {
        val curve =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0f, Easing.Linear),
                    Keyframe(250_000L, 1f, Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)),
                    Keyframe(500_000L, 0.5f, Easing.Spring(180f, 18f)),
                    Keyframe(750_000L, 0.25f, Easing.Hold),
                ),
                Extrapolation.PING_PONG,
            )
        val exported = EasingCurveCodec.exportCurveBlock(curve)
        val parsed = EasingCurveCodec.parseCurveBlock(exported)
        assertTrue(parsed.isValid, "${parsed.diagnostics}")
        assertEquals(curve, parsed.curve)
        assertTrue(parsed.diagnostics.isEmpty())
        val crlf = EasingCurveCodec.parseCurveBlock(exported.replace("\n", "\r\n") + "\r\n")
        assertEquals(curve, crlf.curve)
        assertTrue(crlf.diagnostics.isEmpty(), "${crlf.diagnostics}")
    }

    @Test
    fun `curve block rejects a fourth column and empty exports`() {
        val result = EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\n0,1.0,linear,extra")
        assertEquals(EasingCurveDiagnosticCode.UNKNOWN_EASING_FUNCTION, curveCodes(result).first())
        assertNull(result.curve)
        val emptyExport = EasingCurveCodec.exportCurveBlock(KeyframeCurve(emptyList()))
        assertEquals("EXTRAPOLATION=HOLD", emptyExport)
        val emptyCodes = curveCodes(EasingCurveCodec.parseCurveBlock(emptyExport))
        assertEquals(EasingCurveDiagnosticCode.EMPTY_INPUT, emptyCodes.first())
    }

    @Test
    fun `curve block defaults a missing extrapolation header`() {
        val result = EasingCurveCodec.parseCurveBlock("0,1\n1000,2")
        assertTrue(result.isValid)
        assertEquals(Extrapolation.HOLD, result.curve!!.extrapolation)
        assertEquals(listOf(EasingCurveDiagnosticCode.EXTRAPOLATION_DEFAULTED), curveCodes(result))
    }

    @Test
    fun `curve block validates extrapolation headers comments and blank lines`() {
        assertEquals(
            EasingCurveDiagnosticCode.INVALID_EXTRAPOLATION,
            curveCodes(EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=BOUNCE\n0,1")).first(),
        )
        assertEquals(
            EasingCurveDiagnosticCode.MALFORMED_SYNTAX,
            curveCodes(EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\nEXTRAPOLATION=LOOP\n0,1")).first(),
        )
        assertEquals(
            EasingCurveDiagnosticCode.MALFORMED_SYNTAX,
            curveCodes(EasingCurveCodec.parseCurveBlock("0,1\nEXTRAPOLATION=HOLD")).first(),
        )
        val blank = EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\n\n0,1")
        assertEquals(listOf(EasingCurveDiagnosticCode.BLANK_LINE_SKIPPED), curveCodes(blank))
        assertTrue(blank.isValid)
        val comment = EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\n# note\n0,1")
        assertTrue(comment.diagnostics.isEmpty(), "${comment.diagnostics}")
        assertNotNull(comment.curve)
    }

    @Test
    fun `curve block rejects duplicate or decreasing time`() {
        listOf("0,1\n0,2", "100,1\n50,2").forEach { block ->
            assertEquals(
                EasingCurveDiagnosticCode.NON_INCREASING_TIME,
                curveCodes(EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\n$block")).first(),
                block,
            )
        }
    }

    @Test
    fun `curve block rejects more than the keyframe limit`() {
        val rows = (0..EasingCurveCodec.MAX_KEYFRAMES).joinToString("\n") { "$it,1" }
        val result = EasingCurveCodec.parseCurveBlock("EXTRAPOLATION=HOLD\n$rows")
        assertEquals(EasingCurveDiagnosticCode.KEYFRAME_LIMIT_EXCEEDED, curveCodes(result).first())
    }

    @Test
    fun `exports are locale independent and sanitize non-finite values`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val curve = KeyframeCurve(listOf(Keyframe(0L, 0.5f, Easing.CubicBezier(0.25f, 0.1f, 0.75f, 0.9f))))
            val block = EasingCurveCodec.exportCurveBlock(curve)
            assertTrue(block.contains("0.5") && !block.contains("0,5"), block)
            val wildBezier = Easing.CubicBezier(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)
            val css = EasingCurveCodec.exportCssEasing(wildBezier)
            assertFalse(css.contains("NaN") || css.contains("Infinity"), css)
            val spring = EasingCurveCodec.exportCssEasing(Easing.Spring(Float.NaN, Float.NEGATIVE_INFINITY))
            assertFalse(spring.contains("NaN") || spring.contains("Infinity"), spring)
            val sanitized = EasingCurveCodec.exportCurveBlock(KeyframeCurve(listOf(Keyframe(0L, Float.NaN))))
            assertFalse(sanitized.contains("NaN"), sanitized)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `every diagnostic code reports consistent severity`() {
        val warnings =
            setOf(
                EasingCurveDiagnosticCode.LOTTIE_X_CLAMPED,
                EasingCurveDiagnosticCode.EXTRAPOLATION_DEFAULTED,
                EasingCurveDiagnosticCode.BLANK_LINE_SKIPPED,
            )
        EasingCurveDiagnosticCode.entries.forEach { code ->
            assertEquals(code !in warnings, code.isFatal, code.name)
        }
        val fatal = EasingCurveCodec.parseCssEasing("bounce()")
        assertTrue(fatal.diagnostics.any { it.isFatal() })
        assertFalse(fatal.isValid)
        val warning = EasingCurveCodec.parseCurveBlock("0,1")
        assertTrue(warning.diagnostics.none { it.isFatal() })
        assertTrue(warning.isValid)
    }
}
