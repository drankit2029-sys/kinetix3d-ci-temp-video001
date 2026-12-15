/*
 * Kinetix3D Studio — engine-render: pure-Kotlin Adobe .cube 3D LUT parser
 * (<= 12 MB / <= 300k lines, validated before allocation) + builtin LUTs.
 */

package com.kinetix3d.render.kernels

import kotlin.math.roundToInt

/** Parsed .cube 3D LUT. [rgbData] is R-fastest, `size^3 * 3` floats. */
data class CubeLut3D(
    val title: String,
    val size: Int,
    val domainMin: FloatArray,
    val domainMax: FloatArray,
    val rgbData: FloatArray,
) {
    /** RGBA8 bytes (`size^3 * 4`, A = 0xFF); every row is 4-byte aligned. */
    fun toRgba8Bytes(): ByteArray {
        val entries = size.toLong() * size.toLong() * size.toLong()
        require(
            size >= 1 && entries * 3L <= Int.MAX_VALUE && entries * 4L <= Int.MAX_VALUE &&
                rgbData.size.toLong() >= entries * 3L,
        ) { "rgbData (${rgbData.size}) too small for $size^3 RGB entries" }
        val out = ByteArray((entries * 4L).toInt())
        for (i in 0 until entries.toInt()) {
            out[i * 4] = toByte8(rgbData[i * 3])
            out[i * 4 + 1] = toByte8(rgbData[i * 3 + 1])
            out[i * 4 + 2] = toByte8(rgbData[i * 3 + 2])
            out[i * 4 + 3] = 0xFF.toByte()
        }
        return out
    }

    private fun toByte8(v: Float): Byte = ((if (v.isFinite()) v.coerceIn(0f, 1f) else 0f) * 255f).roundToInt().toByte()

    override fun equals(other: Any?): Boolean =
        other is CubeLut3D &&
            title == other.title &&
            size == other.size &&
            domainMin.contentEquals(other.domainMin) &&
            domainMax.contentEquals(other.domainMax) &&
            rgbData.contentEquals(other.rgbData)

    override fun hashCode(): Int {
        var r = title.hashCode()
        r = 31 * r + size
        r = 31 * r + domainMin.contentHashCode()
        r = 31 * r + domainMax.contentHashCode()
        r = 31 * r + rgbData.contentHashCode()
        return r
    }
}

object CubeLutParser {
    const val MAX_CUBE_BYTES: Int = 12 * 1024 * 1024
    const val MAX_CUBE_LINES: Int = 300_000
    const val MIN_SIZE: Int = 2
    const val MAX_SIZE: Int = 65

    fun parse(text: String): Result<CubeLut3D> {
        // Ceilings enforced before any line list / float array allocation.
        var lineCount = 1
        var utf8Bytes = 0L
        var i = 0
        while (i < text.length) {
            if (text[i] == '\n') lineCount++
            utf8Bytes += utf8CharBytes(text, i)
            if (utf8Bytes > MAX_CUBE_BYTES) {
                return Result.failure(IllegalArgumentException("LUT exceeds $MAX_CUBE_BYTES UTF-8 bytes"))
            }
            i += if (isSurrogatePair(text, i)) 2 else 1
        }
        if (lineCount > MAX_CUBE_LINES) {
            return Result.failure(IllegalArgumentException("LUT exceeds $MAX_CUBE_LINES lines ($lineCount)"))
        }
        return try {
            Result.success(parseInternal(text))
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        }
    }

    private fun isSurrogatePair(
        text: String,
        i: Int,
    ): Boolean = Character.isHighSurrogate(text[i]) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])

    /** UTF-8 byte length of the code point starting at [i] (never allocates a ByteArray). */
    private fun utf8CharBytes(
        text: String,
        i: Int,
    ): Int {
        val c = text[i].code
        return when {
            c < 0x80 -> 1
            c < 0x800 -> 2
            isSurrogatePair(text, i) -> 4
            else -> 3
        }
    }

    private fun parseInternal(text: String): CubeLut3D {
        var title = ""
        var size = -1
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        val data = ArrayList<Float>()
        val maxFloats = MAX_SIZE * MAX_SIZE * MAX_SIZE * 3
        text.lineSequence().forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            val line = stripInlineComment(rawLine).trim()
            if (line.isEmpty()) return@forEachIndexed
            when {
                keywordRemainder(line, "TITLE") != null -> {
                    title = keywordRemainder(line, "TITLE")!!.trim('"')
                }

                keywordRemainder(line, "LUT_1D_SIZE") != null -> {
                    throw IllegalArgumentException("Line $lineNo: 1D LUTs are not supported")
                }

                keywordRemainder(line, "LUT_3D_SIZE") != null -> {
                    if (size > 0) throw IllegalArgumentException("Line $lineNo: duplicate LUT_3D_SIZE")
                    val n =
                        keywordRemainder(line, "LUT_3D_SIZE")!!.toIntOrNull()
                            ?: throw IllegalArgumentException("Line $lineNo: malformed LUT_3D_SIZE")
                    require(n in MIN_SIZE..MAX_SIZE) { "Line $lineNo: LUT_3D_SIZE $n outside $MIN_SIZE..$MAX_SIZE" }
                    size = n
                }

                keywordRemainder(line, "DOMAIN_MIN") != null -> {
                    parseDomain(keywordRemainder(line, "DOMAIN_MIN")!!, "DOMAIN_MIN", domainMin, lineNo)
                }

                keywordRemainder(line, "DOMAIN_MAX") != null -> {
                    parseDomain(keywordRemainder(line, "DOMAIN_MAX")!!, "DOMAIN_MAX", domainMax, lineNo)
                }

                line[0].isLetter() -> {
                    throw IllegalArgumentException("Line $lineNo: unsupported directive '${line.take(24)}'")
                }

                else -> {
                    val parts = line.split(WS_REGEX).filter { it.isNotEmpty() }
                    require(parts.size == 3) { "Line $lineNo: expected 3 RGB values, got ${parts.size}" }
                    for (p in parts) {
                        val v =
                            p.toFloatOrNull()
                                ?: throw IllegalArgumentException("Line $lineNo: malformed float '$p'")
                        require(v.isFinite()) { "Line $lineNo: non-finite LUT value '$p'" }
                        data.add(v)
                    }
                    // Pre-size cap: even before LUT_3D_SIZE is seen, never accumulate past 65^3.
                    if (data.size > maxFloats) {
                        throw IllegalArgumentException("Line $lineNo: more RGB entries than $MAX_SIZE^3")
                    }
                    if (size > 0 && data.size > size * size * size * 3) {
                        throw IllegalArgumentException("Line $lineNo: more RGB entries than $size^3")
                    }
                }
            }
        }
        require(size in MIN_SIZE..MAX_SIZE) { "Missing or invalid LUT_3D_SIZE" }
        for (channel in 0..2) {
            require(domainMin[channel] < domainMax[channel]) {
                "DOMAIN_MIN[$channel] (${domainMin[channel]}) must be < DOMAIN_MAX[$channel] (${domainMax[channel]})"
            }
        }
        val expected = size * size * size
        require(data.size == expected * 3) {
            "LUT entry count ${data.size / 3} != $size^3 ($expected)"
        }
        return CubeLut3D(
            title = title,
            size = size,
            domainMin = domainMin,
            domainMax = domainMax,
            rgbData = FloatArray(data.size) { data[it] },
        )
    }

    /** Strips a trailing `# ...` comment while leaving `#` inside quoted TITLE text intact. */
    private fun stripInlineComment(line: String): String {
        var inQuotes = false
        for (i in line.indices) {
            when {
                line[i] == '"' -> inQuotes = !inQuotes
                line[i] == '#' && !inQuotes -> return line.substring(0, i)
            }
        }
        return line
    }

    /** Case-insensitive keyword match with a word boundary; returns the trimmed remainder or null. */
    private fun keywordRemainder(
        line: String,
        keyword: String,
    ): String? {
        if (line.length < keyword.length) return null
        if (!line.regionMatches(0, keyword, 0, keyword.length, ignoreCase = true)) return null
        if (line.length > keyword.length && !line[keyword.length].isWhitespace()) return null
        return line.substring(keyword.length).trim()
    }

    private fun parseDomain(
        remainder: String,
        keyword: String,
        target: FloatArray,
        lineNo: Int,
    ) {
        val parts = remainder.split(WS_REGEX).filter { it.isNotEmpty() }
        require(parts.size == 3) { "Line $lineNo: $keyword expects 3 values" }
        for (i in 0..2) {
            val v =
                parts[i].toFloatOrNull()
                    ?: throw IllegalArgumentException("Line $lineNo: malformed $keyword value '${parts[i]}'")
            require(v.isFinite()) { "Line $lineNo: non-finite $keyword value" }
            target[i] = v
        }
    }

    private val WS_REGEX = Regex("\\s+")

    /** Deterministic procedural 17^3 LUTs for presets 0..6. */
    fun builtinLut(
        presetIndex: Int,
        size: Int = 17,
    ): CubeLut3D {
        require(presetIndex in 0..6) { "presetIndex $presetIndex outside 0..6" }
        require(size in MIN_SIZE..MAX_SIZE) { "size $size outside $MIN_SIZE..$MAX_SIZE" }
        val titles =
            listOf(
                "Identity",
                "Rec709 Film",
                "Teal & Orange",
                "Kodak 2383 Warm",
                "Bleach Bypass",
                "Monochrome Noir",
                "Cyber Neon",
            )
        val data = FloatArray(size * size * size * 3)
        var i = 0
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val cr = r / (size - 1).toFloat()
                    val cg = g / (size - 1).toFloat()
                    val cb = b / (size - 1).toFloat()
                    val out = transform(presetIndex, cr, cg, cb)
                    data[i * 3] = out[0].coerceIn(0f, 1f)
                    data[i * 3 + 1] = out[1].coerceIn(0f, 1f)
                    data[i * 3 + 2] = out[2].coerceIn(0f, 1f)
                    i++
                }
            }
        }
        return CubeLut3D(
            title = titles[presetIndex],
            size = size,
            domainMin = floatArrayOf(0f, 0f, 0f),
            domainMax = floatArrayOf(1f, 1f, 1f),
            rgbData = data,
        )
    }

    private fun transform(
        preset: Int,
        r: Float,
        g: Float,
        b: Float,
    ): FloatArray {
        fun filmic(c: Float): Float {
            val s = c * c * (3f - 2f * c)
            return c + (s - c) * 0.45f
        }

        fun luma(): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

        fun saturate(s: Float): FloatArray {
            val l = luma()
            return floatArrayOf(l + (r - l) * s, l + (g - l) * s, l + (b - l) * s)
        }
        return when (preset) {
            0 -> {
                floatArrayOf(r, g, b)
            }

            1 -> {
                val f = floatArrayOf(filmic(r), filmic(g), filmic(b))
                val l = 0.2126f * f[0] + 0.7152f * f[1] + 0.0722f * f[2]
                floatArrayOf(l + (f[0] - l) * 1.06f, l + (f[1] - l) * 1.03f, l + (f[2] - l) * 1.08f)
            }

            2 -> {
                val l = luma()
                val shadowMix = (1f - l).coerceIn(0f, 1f)
                val hiMix = l.coerceIn(0f, 1f)
                floatArrayOf(
                    r + shadowMix * -0.04f + hiMix * 0.10f,
                    g + shadowMix * 0.05f + hiMix * 0.02f,
                    b + shadowMix * 0.08f + hiMix * -0.08f,
                )
            }

            3 -> {
                floatArrayOf(
                    (r * 1.07f + 0.015f).coerceIn(0f, 1f),
                    g * 1.0f + 0.005f,
                    (b * 0.93f).coerceIn(0f, 1f),
                )
            }

            4 -> {
                val l = luma()
                val desat = floatArrayOf(l + (r - l) * 0.55f, l + (g - l) * 0.55f, l + (b - l) * 0.55f)
                floatArrayOf(filmic(desat[0]), filmic(desat[1]), filmic(desat[2]))
            }

            5 -> {
                val l = filmic(luma()).coerceIn(0f, 1f)
                floatArrayOf(l, l, l)
            }

            else -> {
                val s = saturate(1.55f)
                floatArrayOf(
                    (s[0] * 1.08f + 0.03f).coerceIn(0f, 1f),
                    s[1] * 0.95f,
                    (s[2] * 1.10f).coerceIn(0f, 1f),
                )
            }
        }
    }
}
