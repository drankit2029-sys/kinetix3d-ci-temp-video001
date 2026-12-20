/*
 * Kinetix3D Studio - core-model
 * TASK-056 WS-1: CSS/Lottie easing parser-serializer and compact KeyframeCurve<Float>
 * text/CSV-block interchange codec. Pure Kotlin/JVM: zero android.* imports.
 */

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.pow

data class LottieTangent(
    val x: Float,
    val y: Float,
) {
    val isFinite: Boolean get() = x.isFinite() && y.isFinite()
}

enum class EasingCurveDiagnosticCode(
    val isFatal: Boolean,
) {
    // Non-fatal warnings:
    LOTTIE_X_CLAMPED(isFatal = false),
    EXTRAPOLATION_DEFAULTED(isFatal = false),
    BLANK_LINE_SKIPPED(isFatal = false),

    // Fatal errors:
    EMPTY_INPUT(isFatal = true),
    INPUT_TOO_LARGE(isFatal = true),
    UNKNOWN_EASING_FUNCTION(isFatal = true),
    MALFORMED_SYNTAX(isFatal = true),
    MALFORMED_NUMBER(isFatal = true),
    BEZIER_X_OUT_OF_RANGE(isFatal = true),
    INVALID_SPRING_PARAMETER(isFatal = true),
    INVALID_EXTRAPOLATION(isFatal = true),
    NON_INCREASING_TIME(isFatal = true),
    KEYFRAME_LIMIT_EXCEEDED(isFatal = true),
}

data class EasingCurveDiagnostic(
    val code: EasingCurveDiagnosticCode,
    val line: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

data class EasingParseResult(
    val easing: Easing?,
    val diagnostics: List<EasingCurveDiagnostic>,
) {
    val isValid: Boolean get() = easing != null && diagnostics.none { it.isFatal() }
}

data class KeyframeCurveParseResult(
    val curve: KeyframeCurve<Float>?,
    val diagnostics: List<EasingCurveDiagnostic>,
) {
    val isValid: Boolean get() = curve != null && diagnostics.none { it.isFatal() }
}

object EasingCurveCodec {
    const val MAX_INPUT_BYTES = 1_048_576
    const val MAX_KEYFRAMES = 10_000

    fun parseCssEasing(input: String): EasingParseResult {
        if (exceedsUtf8ByteLimit(input, MAX_INPUT_BYTES)) {
            return easingFail(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, "Input exceeds byte limit")
        }
        val token = input.trim()
        if (token.isEmpty()) return easingFail(EasingCurveDiagnosticCode.EMPTY_INPUT, "Empty easing")
        when (token.lowercase(Locale.US)) {
            "linear" -> return EasingParseResult(Easing.Linear, emptyList())
            "ease" -> return EasingParseResult(Easing.CubicBezier(0.25f, 0.1f, 0.25f, 1f), emptyList())
            "ease-in" -> return EasingParseResult(Easing.CubicBezier(0.42f, 0f, 1f, 1f), emptyList())
            "ease-out" -> return EasingParseResult(Easing.CubicBezier(0f, 0f, 0.58f, 1f), emptyList())
            "ease-in-out" -> return EasingParseResult(Easing.CubicBezier(0.42f, 0f, 0.58f, 1f), emptyList())
            "step-start", "step-end" -> return EasingParseResult(Easing.Hold, emptyList())
        }
        val open = token.indexOf('(')
        val rawName = if (open >= 0) token.substring(0, open) else token.takeWhile { it.isLetter() || it == '-' }
        val name = rawName.trim().lowercase(Locale.US)
        if (name != "cubic-bezier" && name != "spring") {
            return easingFail(EasingCurveDiagnosticCode.UNKNOWN_EASING_FUNCTION, "Unknown easing function '$name'")
        }
        if (open < 0 || !token.endsWith(")")) {
            return easingFail(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, "Missing parentheses")
        }
        val args = token.substring(open + 1, token.length - 1).split(',').map { it.trim() }
        return if (name == "spring") parseSpringArgs(args) else parseBezierArgs(args)
    }

    fun exportCssEasing(
        easing: Easing,
        precision: Int = 4,
    ): String {
        val p = precision.coerceIn(0, 8)
        return when (easing) {
            is Easing.Linear -> "linear"
            is Easing.Hold -> "step-end"
            is Easing.CubicBezier -> bezierCss(easing, p)
            is Easing.Spring -> springCss(easing, p)
        }
    }

    fun fromLottieTangents(
        outTangent: LottieTangent,
        inTangent: LottieTangent,
    ): EasingParseResult {
        if (!outTangent.isFinite || !inTangent.isFinite) {
            return easingFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, "Tangents must be finite")
        }
        val ox = unitOrZero(outTangent.x)
        val ix = unitOrZero(inTangent.x)
        val diagnostics =
            if (ox != outTangent.x || ix != inTangent.x) {
                listOf(EasingCurveDiagnosticCode.LOTTIE_X_CLAMPED.diag(1, "Lottie x clamped into [0, 1]"))
            } else {
                emptyList()
            }
        val easing = Easing.CubicBezier(ox, normalizeZero(outTangent.y), ix, normalizeZero(inTangent.y))
        return EasingParseResult(easing, diagnostics)
    }

    fun toLottieTangents(easing: Easing): Pair<LottieTangent, LottieTangent> =
        when (easing) {
            is Easing.Linear -> LottieTangent(0f, 0f) to LottieTangent(1f, 1f)
            is Easing.Hold -> LottieTangent(0f, 0f) to LottieTangent(0f, 0f)
            is Easing.CubicBezier -> bezierTangents(easing)
            is Easing.Spring -> LottieTangent(0.25f, 0.1f) to LottieTangent(0.25f, 1f)
        }

    fun parseCurveBlock(input: String): KeyframeCurveParseResult {
        val diagnostics = mutableListOf<EasingCurveDiagnostic>()
        if (exceedsUtf8ByteLimit(input, MAX_INPUT_BYTES)) {
            return diagnostics.curveFail(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, 1, "Input exceeds byte limit")
        }
        val body =
            when {
                input.endsWith("\r\n") -> input.dropLast(2)
                input.endsWith("\n") -> input.dropLast(1)
                else -> input
            }
        if (body.isBlank()) return diagnostics.curveFail(EasingCurveDiagnosticCode.EMPTY_INPUT, 1, "Empty curve block")
        val lines = body.split('\n').map { it.removeSuffix("\r") }
        val keyframes = mutableListOf<Keyframe<Float>>()
        var extrapolation: Extrapolation? = null
        for (idx in lines.indices) {
            val lineNo = idx + 1
            val line = lines[idx].trim()
            if (line.isEmpty()) {
                if (idx != lines.lastIndex) {
                    diagnostics += EasingCurveDiagnosticCode.BLANK_LINE_SKIPPED.diag(lineNo, "Blank line skipped")
                }
                continue
            }
            if (line.startsWith("#")) continue
            if (line.startsWith("EXTRAPOLATION=")) {
                if (extrapolation != null || keyframes.isNotEmpty()) {
                    return diagnostics.curveFail(
                        EasingCurveDiagnosticCode.MALFORMED_SYNTAX,
                        lineNo,
                        "Unexpected EXTRAPOLATION header",
                    )
                }
                val name = line.substringAfter('=').trim().uppercase(Locale.US)
                val ext =
                    Extrapolation.entries.firstOrNull { it.name == name }
                        ?: return diagnostics.curveFail(
                            EasingCurveDiagnosticCode.INVALID_EXTRAPOLATION,
                            lineNo,
                            "Invalid extrapolation",
                        )
                extrapolation = ext
                continue
            }
            val parts = line.split(',', limit = 3)
            if (parts.size < 2) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, lineNo, "Need timeUs,value")
            }
            val timeUs = parts[0].trim().toLongOrNull()
            if (timeUs == null) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, lineNo, "Bad timeUs")
            }
            val rawValue = parseNumberToken(parts[1])
            if (rawValue == null) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, lineNo, "Bad value")
            }
            if (!rawValue.isFinite()) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, lineNo, "Value must be finite")
            }
            val easingText = parts.getOrElse(2) { "" }.trim()
            val easing: Easing
            if (easingText.isEmpty()) {
                easing = Easing.Linear
            } else {
                val easingResult = parseCssEasing(easingText)
                if (!easingResult.isValid) {
                    easingResult.diagnostics.forEach { diagnostics += it.copy(line = lineNo) }
                    return KeyframeCurveParseResult(null, diagnostics.toList())
                }
                easing = easingResult.easing!!
            }
            if (keyframes.isNotEmpty() && timeUs <= keyframes.last().timeUs) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.NON_INCREASING_TIME, lineNo, "Not increasing")
            }
            if (keyframes.size >= MAX_KEYFRAMES) {
                return diagnostics.curveFail(EasingCurveDiagnosticCode.KEYFRAME_LIMIT_EXCEEDED, lineNo, "Too many")
            }
            keyframes += Keyframe(timeUs, normalizeZero(rawValue), easing)
        }
        if (keyframes.isEmpty()) {
            diagnostics += EasingCurveDiagnosticCode.EMPTY_INPUT.diag(1, "No keyframe rows")
            return KeyframeCurveParseResult(null, diagnostics.toList())
        }
        val ext =
            extrapolation ?: run {
                diagnostics += EasingCurveDiagnosticCode.EXTRAPOLATION_DEFAULTED.diag(1, "Defaulted to HOLD")
                Extrapolation.HOLD
            }
        return KeyframeCurveParseResult(KeyframeCurve(keyframes.toList(), ext), diagnostics.toList())
    }

    fun exportCurveBlock(
        curve: KeyframeCurve<Float>,
        precision: Int = 4,
    ): String {
        val p = precision.coerceIn(0, 8)
        val sb = StringBuilder("EXTRAPOLATION=${curve.extrapolation.name}")
        curve.keyframes.forEach { keyframe ->
            val value = normalizeZero(finiteOr(keyframe.value, 0f))
            sb.append('\n').append(keyframe.timeUs).append(',')
            sb.append(formatNumber(value, p)).append(',').append(exportCssEasing(keyframe.easing, p))
        }
        return sb.toString()
    }

    private fun parseBezierArgs(args: List<String>): EasingParseResult {
        if (args.size != 4) return easingFail(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, "cubic-bezier needs 4 values")
        val values =
            args.map { token ->
                val parsed = parseNumberToken(token)
                if (parsed == null) {
                    return easingFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, "Malformed control point")
                }
                parsed
            }
        if (values.any { !it.isFinite() }) {
            return easingFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, "Control points must be finite")
        }
        val x1 = normalizeZero(values[0])
        val y1 = normalizeZero(values[1])
        val x2 = normalizeZero(values[2])
        val y2 = normalizeZero(values[3])
        if (x1 !in 0f..1f) {
            return easingFail(EasingCurveDiagnosticCode.BEZIER_X_OUT_OF_RANGE, "x1 must be within [0, 1]")
        }
        if (x2 !in 0f..1f) {
            return easingFail(EasingCurveDiagnosticCode.BEZIER_X_OUT_OF_RANGE, "x2 must be within [0, 1]")
        }
        return EasingParseResult(Easing.CubicBezier(x1, y1, x2, y2), emptyList())
    }

    private fun parseSpringArgs(args: List<String>): EasingParseResult {
        if (args.size != 2) return easingFail(EasingCurveDiagnosticCode.MALFORMED_SYNTAX, "spring needs 2 values")
        val values =
            args.map { token ->
                val parsed = parseNumberToken(token)
                if (parsed == null) {
                    return easingFail(EasingCurveDiagnosticCode.MALFORMED_NUMBER, "Malformed spring value")
                }
                parsed
            }
        if (values.any { !it.isFinite() || it <= 0f }) {
            return easingFail(EasingCurveDiagnosticCode.INVALID_SPRING_PARAMETER, "Spring values must be positive")
        }
        return EasingParseResult(Easing.Spring(values[0], values[1]), emptyList())
    }

    /** Rejects JVM type suffixes and hex float literals; returns null when unparseable. */
    private fun parseNumberToken(token: String): Float? {
        val t = token.trim()
        if (t.isEmpty()) return null
        if (t.last() in "fFdD") return null
        val unsigned = t.removePrefix("+").removePrefix("-")
        if (unsigned.startsWith("0x", ignoreCase = true)) return null
        return t.toFloatOrNull()
    }

    private fun springCss(
        easing: Easing.Spring,
        p: Int,
    ): String {
        val stiffness = formatNumber(springNumber(easing.stiffness, p), p)
        val damping = formatNumber(springNumber(easing.damping, p), p)
        return "spring($stiffness, $damping)"
    }

    private fun bezierCss(
        easing: Easing.CubicBezier,
        p: Int,
    ): String {
        val x1 = unitOrZero(easing.x1)
        val y1 = finiteOr(easing.y1, 0f)
        val x2 = unitOrZero(easing.x2)
        val y2 = finiteOr(easing.y2, 0f)
        val args = listOf(x1, y1, x2, y2)
        return "cubic-bezier(${args.joinToString(", ") { formatNumber(it, p) }})"
    }

    private fun bezierTangents(easing: Easing.CubicBezier): Pair<LottieTangent, LottieTangent> {
        val x1 = unitOrZero(easing.x1)
        val y1 = normalizeZero(finiteOr(easing.y1, 0f))
        val x2 = unitOrZero(easing.x2)
        val y2 = normalizeZero(finiteOr(easing.y2, 0f))
        return LottieTangent(x1, y1) to LottieTangent(x2, y2)
    }

    private fun unitOrZero(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

    private fun finiteOr(
        v: Float,
        fallback: Float,
    ): Float = if (v.isFinite()) v else fallback

    private fun normalizeZero(v: Float): Float = if (v == 0f) 0f else v

    private fun springNumber(
        v: Float,
        precision: Int,
    ): Float {
        val safe = finiteOr(v, 1f)
        val positive = if (safe <= 0f) 1f else safe
        val floor = 10.0.pow(-precision).toFloat()
        return if (positive < floor) floor else positive
    }

    private fun formatNumber(
        v: Float,
        precision: Int,
    ): String {
        val raw = String.format(Locale.US, "%.${precision}f", normalizeZero(v))
        val trimmed = if (raw.contains('.')) raw.trimEnd('0').trimEnd('.') else raw
        return if (trimmed == "-0" || trimmed.isEmpty()) "0" else trimmed
    }

    private fun EasingCurveDiagnosticCode.diag(
        line: Int,
        message: String,
    ): EasingCurveDiagnostic = EasingCurveDiagnostic(this, line, message)

    private fun easingFail(
        code: EasingCurveDiagnosticCode,
        message: String,
    ): EasingParseResult = EasingParseResult(null, listOf(code.diag(1, message)))

    private fun List<EasingCurveDiagnostic>.curveFail(
        code: EasingCurveDiagnosticCode,
        line: Int,
        message: String,
    ): KeyframeCurveParseResult = KeyframeCurveParseResult(null, this + code.diag(line, message))
}

private fun exceedsUtf8ByteLimit(
    text: String,
    maxBytes: Int,
): Boolean {
    if (text.length > maxBytes) return true
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        var width = 3
        if (cp <= 0x7F) width = 1
        if (cp in 0x80..0x7FF) width = 2
        if (Character.charCount(cp) == 2) width = 4
        bytes += width
        if (bytes > maxBytes) return true
        i += Character.charCount(cp)
    }
    return false
}
