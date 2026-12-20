// TASK-055 WS-1: W3C SVG path (d attribute) codec. Pure Kotlin/JVM: zero android.* imports.

package com.kinetix3d.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class SvgViewBox(
    val minX: Float,
    val minY: Float,
    val width: Float,
    val height: Float,
) {
    val isValid: Boolean
        get() = listOf(minX, minY, width, height).all { it.isFinite() } && width > 0f && height > 0f
}

enum class SvgPathDiagnosticCode(
    val isFatal: Boolean,
) {
    ARC_DEGENERATED_TO_LINE(isFatal = false),
    ARC_RADII_SCALED(isFatal = false),
    NON_FINITE_COORDINATE_CLAMPED(isFatal = false),
    CLOSING_SEGMENT_REUSED_START(isFatal = false),
    EMPTY_SUBPATH_SKIPPED(isFatal = false),
    EMPTY_INPUT(isFatal = true),
    INPUT_TOO_LARGE(isFatal = true),
    INVALID_VIEWBOX(isFatal = true),
    MISSING_INITIAL_MOVETO(isFatal = true),
    UNKNOWN_COMMAND(isFatal = true),
    MALFORMED_NUMBER(isFatal = true),
    MALFORMED_ARC_FLAG(isFatal = true),
    MISSING_PARAMETER(isFatal = true),
    COMMAND_LIMIT_EXCEEDED(isFatal = true),
    SUBPATH_LIMIT_EXCEEDED(isFatal = true),
    VERTEX_LIMIT_EXCEEDED(isFatal = true),
}

data class SvgPathDiagnostic(
    val code: SvgPathDiagnosticCode,
    val offset: Int,
    val message: String,
) {
    fun isFatal(): Boolean = code.isFatal
}

data class SvgPathParseResult(
    val shapes: List<PolygonShape>,
    val diagnostics: List<SvgPathDiagnostic>,
) {
    val isValid: Boolean get() = shapes.isNotEmpty() && diagnostics.none { it.isFatal() }
}

object SvgPathCodec {
    const val MAX_INPUT_BYTES = 1_048_576
    const val MAX_COMMANDS = 16_384
    const val MAX_VERTICES_PER_SUBPATH = 4_096
    const val MAX_SUBPATHS = 256

    fun parseSvgPath(
        d: String,
        idPrefix: String = "svg",
        namePrefix: String = "SVG Path",
        viewBox: SvgViewBox? = null,
    ): SvgPathParseResult = SvgPathParser(d, idPrefix, namePrefix, viewBox).parse()

    fun exportSvgPath(
        shape: PolygonShape,
        viewBox: SvgViewBox? = null,
        precision: Int = 4,
    ): String {
        if (shape.vertices.isEmpty()) return ""
        val p = precision.coerceIn(0, 6)
        val ox = viewBox?.minX ?: 0f
        val oy = viewBox?.minY ?: 0f
        val sw = viewBox?.width ?: 1f
        val sh = viewBox?.height ?: 1f
        val map: (Float, Float, Float) -> Float = { v, origin, scale -> if (v.isFinite()) origin + v * scale else 0f }
        val verts = shape.vertices
        val sb = StringBuilder()
        val edge: (Int, Int) -> Unit = { from, to ->
            val prev = verts[from]
            val cur = verts[to]
            val x1 = map(cur.x, ox, sw)
            val y1 = map(cur.y, oy, sh)
            val ix = map(cur.inX, 0f, sw)
            val iy = map(cur.inY, 0f, sh)
            val oxf = map(prev.outX, 0f, sw)
            val oyf = map(prev.outY, 0f, sh)
            if (abs(oxf) <= 1e-6f && abs(oyf) <= 1e-6f && abs(ix) <= 1e-6f && abs(iy) <= 1e-6f) {
                sb.append(" L ${decimal(x1, p)} ${decimal(y1, p)}")
            } else {
                val x0 = map(prev.x, ox, sw)
                val y0 = map(prev.y, oy, sh)
                sb.append(" C ${decimal(x0 + oxf, p)} ${decimal(y0 + oyf, p)}")
                sb.append(" ${decimal(x1 + ix, p)} ${decimal(y1 + iy, p)} ${decimal(x1, p)} ${decimal(y1, p)}")
            }
        }
        sb.append("M ${decimal(map(verts[0].x, ox, sw), p)} ${decimal(map(verts[0].y, oy, sh), p)}")
        for (k in 1 until verts.size) edge(k - 1, k)
        if (shape.closed && verts.size > 1) {
            val tail = verts.last()
            val head = verts[0]
            if (tail.outX != 0f || tail.outY != 0f || head.inX != 0f || head.inY != 0f) edge(verts.lastIndex, 0)
            sb.append(" Z")
        }
        return sb.toString()
    }

    fun exportSvgPaths(
        shapes: List<PolygonShape>,
        viewBox: SvgViewBox? = null,
        precision: Int = 4,
    ): String = shapes.mapNotNull { exportSvgPath(it, viewBox, precision).ifEmpty { null } }.joinToString(" ")

    private fun decimal(
        value: Float,
        precision: Int,
    ): String {
        val safe = if (value.isFinite()) value else 0f
        val raw = String.format(Locale.US, "%.${precision}f", safe)
        val trimmed = if (precision == 0) raw else raw.trimEnd('0').trimEnd('.')
        return if (trimmed == "-0" || trimmed.isEmpty()) "0" else trimmed
    }
}

private fun isSvgWhitespace(ch: Char): Boolean = ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' || ch == '\u000C'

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

private class SvgPathParser(
    private val d: String,
    private val idPrefix: String,
    private val namePrefix: String,
    private val viewBox: SvgViewBox?,
) {
    private class Abort(
        val code: SvgPathDiagnosticCode,
        val detail: String,
    ) : Exception(detail)

    private class Vb(
        var x: Double,
        var y: Double,
    ) {
        var inX = 0.0
        var inY = 0.0
        var outX = 0.0
        var outY = 0.0
    }

    private val diagnostics = mutableListOf<SvgPathDiagnostic>()
    private val shapes = mutableListOf<PolygonShape>()
    private var i = 0
    private var commandCount = 0
    private var subpathCount = 0
    private var current = ' '
    private var cx = 0.0
    private var cy = 0.0
    private var lastCubicC2: Pair<Double, Double>? = null
    private var lastQuadQ1: Pair<Double, Double>? = null
    private var subpath: MutableList<Vb>? = null

    fun parse(): SvgPathParseResult {
        if (d.isEmpty() || d.all { isSvgWhitespace(it) }) return fail(SvgPathDiagnosticCode.EMPTY_INPUT, "Empty")
        if (exceedsUtf8ByteLimit(d, SvgPathCodec.MAX_INPUT_BYTES)) {
            return fail(SvgPathDiagnosticCode.INPUT_TOO_LARGE, "Too large")
        }
        if (viewBox != null && !viewBox.isValid) return fail(SvgPathDiagnosticCode.INVALID_VIEWBOX, "Bad viewBox")
        skipWs()
        if (i >= d.length) return fail(SvgPathDiagnosticCode.EMPTY_INPUT, "Empty")
        if (d[i] != 'M' && d[i] != 'm') return fail(SvgPathDiagnosticCode.MISSING_INITIAL_MOVETO, "Need M/m")
        try {
            run()
        } catch (e: Abort) {
            diagnostics += SvgPathDiagnostic(e.code, i, e.detail)
        }
        finish(false)
        return result()
    }

    private fun run() {
        while (true) {
            skipWs()
            if (i >= d.length) return
            val ch = d[i]
            if (ch in COMMANDS) {
                current = ch
                i++
            } else if (!canStartNumber(ch) || current == ' ') {
                abort(SvgPathDiagnosticCode.UNKNOWN_COMMAND, "Unknown command '$ch'")
            }
            val overLimit = ++commandCount > SvgPathCodec.MAX_COMMANDS
            if (overLimit) abort(SvgPathDiagnosticCode.COMMAND_LIMIT_EXCEEDED, "Limit")
            val rel = current.isLowerCase()
            when (current.uppercaseChar()) {
                'M' -> {
                    val p = numbers(2)
                    val nx = if (rel) cx + p[0] else p[0]
                    val ny = if (rel) cy + p[1] else p[1]
                    startSubpath(nx, ny)
                    cx = nx
                    cy = ny
                    lastCubicC2 = null
                    lastQuadQ1 = null
                    current = if (rel) 'l' else 'L'
                }

                'L' -> {
                    val p = numbers(2)
                    addLine(if (rel) cx + p[0] else p[0], if (rel) cy + p[1] else p[1])
                }

                'H', 'V' -> {
                    val v = number()
                    val horizontal = current.uppercaseChar() == 'H'
                    if (horizontal) addLine(if (rel) cx + v else v, cy) else addLine(cx, if (rel) cy + v else v)
                }

                'C' -> {
                    val p = numbers(6)
                    val (x1r, y1r, x2r, y2r) = p
                    val x1 = if (rel) cx + x1r else x1r
                    val y1 = if (rel) cy + y1r else y1r
                    val x2 = if (rel) cx + x2r else x2r
                    val y2 = if (rel) cy + y2r else y2r
                    addCubic(doubleArrayOf(x1, y1, x2, y2, if (rel) cx + p[4] else p[4], if (rel) cy + p[5] else p[5]))
                    lastCubicC2 = x2 to y2
                    lastQuadQ1 = null
                }

                'S' -> {
                    val (x2r, y2r, exr, eyr) = numbers(4)
                    val x2 = if (rel) cx + x2r else x2r
                    val y2 = if (rel) cy + y2r else y2r
                    val prev = lastCubicC2
                    val x1 = if (prev != null) 2 * cx - prev.first else cx
                    val y1 = if (prev != null) 2 * cy - prev.second else cy
                    addCubic(doubleArrayOf(x1, y1, x2, y2, if (rel) cx + exr else exr, if (rel) cy + eyr else eyr))
                    lastCubicC2 = x2 to y2
                    lastQuadQ1 = null
                }

                'Q' -> {
                    val (qxr, qyr, exr, eyr) = numbers(4)
                    val qx = if (rel) cx + qxr else qxr
                    val qy = if (rel) cy + qyr else qyr
                    addQuad(doubleArrayOf(qx, qy, if (rel) cx + exr else exr, if (rel) cy + eyr else eyr))
                    lastQuadQ1 = qx to qy
                    lastCubicC2 = null
                }

                'T' -> {
                    val (exr, eyr) = numbers(2)
                    val prev = lastQuadQ1
                    val qx = if (prev != null) 2 * cx - prev.first else cx
                    val qy = if (prev != null) 2 * cy - prev.second else cy
                    addQuad(doubleArrayOf(qx, qy, if (rel) cx + exr else exr, if (rel) cy + eyr else eyr))
                    lastQuadQ1 = qx to qy
                    lastCubicC2 = null
                }

                'A' -> {
                    arc(rel)
                }

                else -> {
                    val list = subpath
                    if (list != null) {
                        val first = list.first()
                        if (list.size <= 1) {
                            warn(SvgPathDiagnosticCode.EMPTY_SUBPATH_SKIPPED, "Empty subpath")
                        } else {
                            val last = list.last()
                            if (abs(last.x - first.x) <= 1e-5 && abs(last.y - first.y) <= 1e-5) {
                                first.inX = last.inX
                                first.inY = last.inY
                                list.removeAt(list.lastIndex)
                                warn(SvgPathDiagnosticCode.CLOSING_SEGMENT_REUSED_START, "Closed duplicate")
                            }
                            finish(true)
                        }
                        cx = first.x
                        cy = first.y
                    }
                    current = ' '
                    lastCubicC2 = null
                    lastQuadQ1 = null
                }
            }
        }
    }

    private fun arc(rel: Boolean) {
        val rxIn = number()
        val ryIn = number()
        val rotation = number()
        val large = flag()
        val sweep = flag()
        val dx = number()
        val dy = number()
        val x2 = if (rel) cx + dx else dx
        val y2 = if (rel) cy + dy else dy
        if (cx == x2 && cy == y2) {
            warn(SvgPathDiagnosticCode.ARC_DEGENERATED_TO_LINE, "Coincident endpoints")
            return
        }
        var rx = abs(rxIn)
        var ry = abs(ryIn)
        if (!rx.isFinite() || !ry.isFinite() || rx <= 1e-12 || ry <= 1e-12) {
            warn(SvgPathDiagnosticCode.ARC_DEGENERATED_TO_LINE, "Degenerate radii")
            addLine(x2, y2)
            return
        }
        val phi = (rotation % 360.0) * Math.PI / 180.0
        val cosPhi = cos(phi)
        val sinPhi = sin(phi)
        val hdx = (cx - x2) / 2.0
        val hdy = (cy - y2) / 2.0
        val x1p = cosPhi * hdx + sinPhi * hdy
        val y1p = -sinPhi * hdx + cosPhi * hdy
        var lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry)
        if (!lambda.isFinite()) {
            warn(SvgPathDiagnosticCode.ARC_DEGENERATED_TO_LINE, "Non-finite lambda")
            addLine(x2, y2)
            return
        }
        if (lambda > 1.0) {
            val scale = sqrt(lambda)
            rx *= scale
            ry *= scale
            warn(SvgPathDiagnosticCode.ARC_RADII_SCALED, "Radii scaled")
        }
        val rx2 = rx * rx
        val ry2 = ry * ry
        val den = rx2 * y1p * y1p + ry2 * x1p * x1p
        val num = rx2 * ry2 - den
        val sign = if (large == sweep) -1.0 else 1.0
        val coef = if (den == 0.0) 0.0 else sign * sqrt(maxOf(0.0, num / den))
        val cxp = coef * (rx * y1p / ry)
        val cyp = -coef * (ry * x1p / rx)
        val cxm = cosPhi * cxp - sinPhi * cyp + (cx + x2) / 2.0
        val cym = sinPhi * cxp + cosPhi * cyp + (cy + y2) / 2.0
        if (listOf(rx2, ry2, cxp, cyp, cxm, cym).any { !it.isFinite() }) {
            warn(SvgPathDiagnosticCode.ARC_DEGENERATED_TO_LINE, "Non-finite center")
            addLine(x2, y2)
            return
        }
        val ux = (x1p - cxp) / rx
        val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx
        val vy = (-y1p - cyp) / ry
        val theta1 = atan2(uy, ux)
        var delta = atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        if (!sweep && delta > 0) delta -= 2 * Math.PI
        if (sweep && delta < 0) delta += 2 * Math.PI
        val segments = ceil(abs(delta) / (Math.PI / 2.0)).toInt().coerceIn(1, 4)
        val point: (Double) -> DoubleArray = { a ->
            doubleArrayOf(
                cxm + cosPhi * rx * cos(a) - sinPhi * ry * sin(a),
                cym + sinPhi * rx * cos(a) + cosPhi * ry * sin(a),
                -cosPhi * rx * sin(a) - sinPhi * ry * cos(a),
                -sinPhi * rx * sin(a) + cosPhi * ry * cos(a),
            )
        }
        var a1 = theta1
        repeat(segments) { index ->
            val a2 = theta1 + delta * (index + 1) / segments
            val alpha = 4.0 / 3.0 * tan((a2 - a1) / 4.0)
            val s1 = point(a1)
            val s2 = point(a2)
            val p1x = s1[0] + alpha * s1[2]
            val p1y = s1[1] + alpha * s1[3]
            val p2x = s2[0] - alpha * s2[2]
            val p2y = s2[1] - alpha * s2[3]
            addCubic(doubleArrayOf(p1x, p1y, p2x, p2y, s2[0], s2[1]))
            a1 = a2
        }
        cx = x2
        cy = y2
        lastCubicC2 = null
        lastQuadQ1 = null
    }

    private fun startSubpath(
        x: Double,
        y: Double,
    ) {
        finish(false)
        if (++subpathCount > SvgPathCodec.MAX_SUBPATHS) {
            abort(SvgPathDiagnosticCode.SUBPATH_LIMIT_EXCEEDED, "Subpath limit")
        }
        subpath = mutableListOf(Vb(x, y))
    }

    private fun ensure(): MutableList<Vb> {
        if (subpath == null) startSubpath(cx, cy)
        val list = subpath!!
        if (list.size >= SvgPathCodec.MAX_VERTICES_PER_SUBPATH) {
            abort(SvgPathDiagnosticCode.VERTEX_LIMIT_EXCEEDED, "Vertex limit")
        }
        return list
    }

    private fun addLine(
        x: Double,
        y: Double,
    ) {
        ensure() += Vb(x, y)
        cx = x
        cy = y
        lastCubicC2 = null
        lastQuadQ1 = null
    }

    private fun addQuad(p: DoubleArray) {
        val (qx, qy, x, y) = p
        val k = 2.0 / 3.0
        addCubic(doubleArrayOf(cx + k * (qx - cx), cy + k * (qy - cy), x + k * (qx - x), y + k * (qy - y), x, y))
    }

    private fun addCubic(p: DoubleArray) {
        val (x1, y1, x2, y2) = p
        val x = p[4]
        val y = p[5]
        val list = ensure()
        val last = list.last()
        last.outX = x1 - last.x
        last.outY = y1 - last.y
        list +=
            Vb(x, y).also {
                it.inX = x2 - x
                it.inY = y2 - y
            }
        cx = x
        cy = y
    }

    private fun finish(closed: Boolean) {
        val list = subpath ?: return
        subpath = null
        if (list.size <= 1) {
            warn(SvgPathDiagnosticCode.EMPTY_SUBPATH_SKIPPED, "Empty subpath")
            return
        }
        val index = shapes.size + 1
        shapes += PolygonShape("$idPrefix-$index", "$namePrefix $index", list.map { toVertex(it) }, closed)
    }

    private fun toVertex(v: Vb): PolygonVertex =
        PolygonVertex(
            x = normalize(v.x, viewBox?.minX ?: 0f, viewBox?.width),
            y = normalize(v.y, viewBox?.minY ?: 0f, viewBox?.height),
            inX = normalize(v.inX, 0f, viewBox?.width),
            inY = normalize(v.inY, 0f, viewBox?.height),
            outX = normalize(v.outX, 0f, viewBox?.width),
            outY = normalize(v.outY, 0f, viewBox?.height),
        )

    private fun normalize(
        value: Double,
        origin: Float,
        span: Float?,
    ): Float {
        val base = value.toFloat()
        val mapped = if (span == null) base else (base - origin) / span
        if (mapped.isFinite()) return mapped
        warn(SvgPathDiagnosticCode.NON_FINITE_COORDINATE_CLAMPED, "Non-finite coordinate")
        return 0f
    }

    private fun number(): Double {
        skipSeparator()
        if (i >= d.length || d[i] in COMMANDS) abort(SvgPathDiagnosticCode.MISSING_PARAMETER, "Missing parameter")
        val match = NUMBER.matchAt(d, i) ?: abort(SvgPathDiagnosticCode.MALFORMED_NUMBER, "Malformed number")
        val text = match.value
        val after = i + text.length
        if (after < d.length && d[after].uppercaseChar() == 'E') {
            abort(SvgPathDiagnosticCode.MALFORMED_NUMBER, "Malformed exponent")
        }
        val value = text.toDoubleOrNull()
        if (value == null || !value.isFinite()) abort(SvgPathDiagnosticCode.MALFORMED_NUMBER, "Malformed number")
        i = after
        return value
    }

    private fun numbers(n: Int): DoubleArray = DoubleArray(n) { number() }

    private fun flag(): Boolean {
        skipSeparator()
        if (i >= d.length || d[i] in COMMANDS) abort(SvgPathDiagnosticCode.MISSING_PARAMETER, "Missing arc flag")
        val ch = d[i]
        if (ch != '0' && ch != '1') abort(SvgPathDiagnosticCode.MALFORMED_ARC_FLAG, "Arc flag must be 0/1")
        i++
        return ch == '1'
    }

    private fun skipWs() {
        while (i < d.length && isSvgWhitespace(d[i])) i++
    }

    private fun skipSeparator() {
        skipWs()
        if (i < d.length && d[i] == ',') i++
        skipWs()
    }

    private fun warn(
        code: SvgPathDiagnosticCode,
        message: String,
    ) {
        diagnostics += SvgPathDiagnostic(code, i, message)
    }

    private fun abort(
        code: SvgPathDiagnosticCode,
        message: String,
    ): Nothing = throw Abort(code, message)

    private fun fail(
        code: SvgPathDiagnosticCode,
        message: String,
    ): SvgPathParseResult {
        diagnostics += SvgPathDiagnostic(code, i, message)
        return result()
    }

    private fun result(): SvgPathParseResult = SvgPathParseResult(shapes.toList(), diagnostics.toList())

    private fun canStartNumber(ch: Char): Boolean = ch.isDigit() || ch == '-' || ch == '+' || ch == '.'

    companion object {
        private const val COMMANDS = "MmLlHhVvCcSsQqTtAaZz"
        private val NUMBER = Regex("""[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?""")
    }
}
