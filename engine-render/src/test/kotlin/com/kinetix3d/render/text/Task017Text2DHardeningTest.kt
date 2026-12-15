package com.kinetix3d.render.text

import com.kinetix3d.model.TextAlignment
import com.kinetix3d.model.TextRangeMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TASK-017 WS-C: pure-JVM coverage for the Text2D hardening seams
 * (glyph atlas gutter/upload validation, font-run shaping, unit scaling,
 * pill bounds, CCW quads, wrapping/tracking, range selector guards).
 */
class Task017Text2DHardeningTest {
    private fun clusters(text: String): List<GraphemeCluster> {
        val out = ArrayList<GraphemeCluster>()
        var i = 0
        while (i < text.length) {
            val next = if (text[i] == '\r' && i + 1 < text.length && text[i + 1] == '\n') i + 2 else i + 1
            out += GraphemeCluster(i, next)
            i = next
        }
        return out
    }

    private fun linesOf(
        text: String,
        maxWidthPx: Float,
    ): List<String> =
        wrapClusters(text, clusters(text), maxWidthPx) { it.length * 10f }
            .map { line -> line.joinToString("") { it.text } }

    // 1
    @Test
    fun `ShelfAtlasAllocator reserves 1-texel gutter and preserves exact un-guttered glyph bounds`() {
        val allocator = ShelfAtlasAllocator(pageSize = 25, gutter = 1)
        assertEquals(0 to 0, allocator.place(10, 5))
        assertEquals(11 to 0, allocator.place(10, 5))
        // second shelf starts below the tallest glyph plus the gutter
        assertEquals(0 to 6, allocator.place(10, 5))
    }

    // 2
    @Test
    fun `validateUploadBuffer rejects non-positive or insufficient pixel buffers`() {
        assertEquals(0, validateUploadBuffer(0, 5, 100))
        assertEquals(0, validateUploadBuffer(5, 0, 100))
        assertEquals(0, validateUploadBuffer(5, 5, 10))
        assertEquals(25, validateUploadBuffer(5, 5, 25))
        assertEquals(25, validateUploadBuffer(5, 5, 100))
        // w * h overflows Int -> rejected
        assertEquals(0, validateUploadBuffer(65536, 65536, Int.MAX_VALUE))
    }

    // 3
    @Test
    fun `ShelfAtlasAllocator rejects oversized glyph exceeding PAGE_SIZE without corrupting shelf`() {
        val allocator = ShelfAtlasAllocator(pageSize = 16, gutter = 1)
        assertEquals(null, allocator.place(17, 4))
        assertEquals(null, allocator.place(4, 17))
        // rejected placements must not advance the shelf
        assertEquals(0 to 0, allocator.place(4, 4))
        // an exact PAGE_SIZE glyph is allowed only at (0, 0)
        val exact = ShelfAtlasAllocator(pageSize = 16)
        assertEquals(0 to 0, exact.place(16, 16))
        assertEquals(null, exact.place(1, 1))
    }

    // 4
    @Test
    fun `unitScaleX and unitScaleY preserve 16 by 9 aspect ratio without 2x inflation`() {
        val ux = unitScaleX(1920)
        val uy = unitScaleY(1080)
        assertEquals(1f / 1920f, ux, 1e-9f)
        assertEquals(1f / 1080f, uy, 1e-9f)
        assertEquals(9f / 16f, ux / uy, 1e-5f)
        // old pxScale double-applied the half-height factor
        assertTrue(uy < 2f / 1080f)
        assertEquals(1f, unitScaleX(0))
        assertEquals(1f, unitScaleY(0))
    }

    // 5
    @Test
    fun `Text2DKernel ndcScaleForHeight forwarder stays compatible with Text2DKernelParamTest`() {
        assertEquals(2f / 540f, Text2DKernel.ndcScaleForHeight(540))
        assertEquals(2f / 1080f, Text2DKernel.ndcScaleForHeight(1080))
        assertEquals(2f, Text2DKernel.ndcScaleForHeight(1))
        assertEquals(0.3f, Text2DKernel.alignedX(TextAlignment.CENTER, 0.4f), 1e-6f)
        assertEquals(0.6f, Text2DKernel.alignedX(TextAlignment.RIGHT, 0.4f), 1e-6f)
        assertEquals(0.35f, Text2DKernel.centeredBlockTop(1, 0.3f), 1e-6f)
    }

    // 6
    @Test
    fun `computePillBoundsUnit uses exact 1x pixel padding and pixel-space size`() {
        val b = computePillBoundsUnit(0.2f, 0.2f, 0.4f, 0.4f, padPx = 10f, width = 1000, height = 500)
        assertTrue(b.valid)
        assertEquals(0.19f, b.x0, 1e-6f)
        assertEquals(0.41f, b.x1, 1e-6f)
        assertEquals(0.18f, b.y0, 1e-6f)
        assertEquals(0.42f, b.y1, 1e-6f)
        // exact 1x padding: 200px glyph box + 2 * 10px
        assertEquals(220f, b.pillWidthPx, 1e-3f)
        assertEquals(120f, b.pillHeightPx, 1e-3f)
        assertEquals(-0.62f, b.ndcMinX, 1e-6f)
        assertTrue(!computePillBoundsUnit(Float.NaN, 0f, 1f, 1f, 4f, 100, 100).valid)
    }

    // 7
    @Test
    fun `Text2DShaders PILL_FRAGMENT_SHADER uses pixel-space fwidth smoothstep anti-aliasing`() {
        val src = Text2DShaders.PILL_FRAGMENT_SHADER
        assertTrue(src.contains("#version 300 es"))
        assertTrue(src.contains("uSizePx"))
        assertTrue(src.contains("uRadiusPx"))
        assertTrue(src.contains("fwidth(d)"))
        assertTrue(src.contains("smoothstep"))
        assertTrue(!src.contains("0.5 - d * 2.0"))
    }

    // 8
    @Test
    fun `GlyphShaper groupFontRuns splits mixed Latin emoji and CJK into contiguous font runs`() {
        val fonts = listOf("latin", "latin", "emoji", "cjk", "cjk", "latin")
        val runs = groupFontRuns(fonts.size) { fonts[it] }
        assertEquals(listOf(0..1, 2..2, 3..4, 5..5), runs)
    }

    // 9
    @Test
    fun `GlyphShaper groupFontRuns handles empty single and uniform runs`() {
        assertTrue(groupFontRuns(0) { "a" }.isEmpty())
        assertEquals(listOf(0..0), groupFontRuns(1) { "a" })
        assertEquals(listOf(0..3), groupFontRuns(4) { 7 })
    }

    // 10
    @Test
    fun `FloatVertexBuilder emitQuadCcw emits counter-clockwise positive signed area triangles`() {
        val builder = FloatVertexBuilder()
        builder.emitQuadCcw(0.25f, 0.25f, 0.5f, 0.25f, 0f, 0f, 1f, 1f, 1f)
        assertEquals(6, builder.vertexCount)
        val v = builder.toFloatArray()
        for (t in 0 until 2) {
            val o = t * 3 * FloatVertexBuilder.VERTEX_STRIDE
            val x0 = v[o]
            val y0 = v[o + 1]
            val x1 = v[o + 5]
            val y1 = v[o + 6]
            val x2 = v[o + 10]
            val y2 = v[o + 11]
            val area = 0.5f * ((x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0))
            assertTrue(area > 0f, "triangle $t must be CCW, area=$area")
        }
    }

    // 11
    @Test
    fun `positive shadowOffsetY shifts shadow downward in top-down unit space`() {
        val (x, y) = shadowOffsetUnit(4f, 6f, 1f / 1000f, 1f / 500f)
        assertEquals(0.004f, x, 1e-6f)
        assertEquals(0.012f, y, 1e-6f)
        assertTrue(y > 0f)
        val (_, nanY) = shadowOffsetUnit(0f, Float.NaN, 0.001f, 0.002f)
        assertEquals(0f, nanY)
    }

    // 12
    @Test
    fun `computeLineWidthPx applies tracking once and glyphCacheKey includes padPx`() {
        val line = listOf(LayoutCluster("a", 0), LayoutCluster("b", 1))
        assertEquals(20f, computeLineWidthPx(line, 0f) { 10f }, 1e-6f)
        // tracking is applied once between the two clusters, never doubled
        assertEquals(22f, computeLineWidthPx(line, 2f) { 10f }, 1e-6f)
        assertEquals(22f, computeLineWidthPx(line, { 2f }) { 10f }, 1e-6f)
        val k1 = glyphCacheKey("fill", "a", "sans", null, false, false, 48f, 4, "")
        val k2 = glyphCacheKey("fill", "a", "sans", null, false, false, 48f, 8, "")
        assertTrue(k1 != k2, "padPx must separate cache keys: $k1 vs $k2")
    }

    // 13
    @Test
    fun `wrapClusters handles CRLF and LF explicit line breaks`() {
        val text = "ab\r\ncd\nef"
        assertEquals(listOf("ab", "cd", "ef"), linesOf(text, 1000f))
        // line-break clusters are never emitted into output lines
        val lines = wrapClusters(text, clusters(text), 1000f) { it.length * 10f }
        assertTrue(lines.flatten().none { it.text == "\n" || it.text == "\r" || it.text == "\r\n" })
    }

    // 14
    @Test
    fun `wrapClusters hard-wraps spaceless long words and CJK strings exceeding maxLineWidthPx`() {
        assertEquals(listOf("ab", "cd", "ef"), linesOf("abcdef", 25f))
        assertEquals(listOf("你好", "世界"), linesOf("你好世界", 25f))
    }

    // 15
    @Test
    fun `TextRangeSelector single unit count equals 1 honors selector start and end bounds`() {
        assertEquals(1f, TextRangeSelector.weight(0, 1, 0f, 1f, 0f))
        assertEquals(0f, TextRangeSelector.weight(0, 1, 0f, 0.2f, 0f))
        assertEquals(0f, TextRangeSelector.weight(0, 1, 0.6f, 1f, 0f))
        assertEquals(1f, TextRangeSelector.weight(0, 1, 0.4f, 0.6f, 0f))
        assertEquals(1f, TextRangeSelector.weights("x", TextRangeMode.CHARACTER).first())
        assertEquals(0f, TextRangeSelector.weights("x", TextRangeMode.CHARACTER, 0.6f, 1f).first())
    }

    // 16
    @Test
    fun `TextRangeSelector guards NaN and Inf selector inputs`() {
        val nan = TextRangeSelector.weight(0, 5, Float.NaN, 1f, 0f)
        assertTrue(nan.isFinite() && nan in 0f..1f)
        val inf = TextRangeSelector.weight(0, 5, 0f, 1f, Float.POSITIVE_INFINITY)
        assertTrue(inf.isFinite() && inf in 0f..1f)
        val ws =
            TextRangeSelector.weights(
                "abcde",
                TextRangeMode.CHARACTER,
                Float.NEGATIVE_INFINITY,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                TextRangeSelector.STAGGER_RANDOM,
                seed = 3,
                rampWidth = Float.NaN,
            )
        assertTrue(ws.all { it.isFinite() && it in 0f..1f })
        val ts = TextRangeSelector.charTransforms("ab", rampWidth = Float.NaN, selectorStart = Float.NaN)
        assertTrue(ts.all { it.opacity.isFinite() })
    }

    // 17
    @Test
    fun `TextRangeSelector WORD mode assigns zero weight to intervening spaces`() {
        val transforms =
            TextRangeSelector.charTransforms(
                "one two",
                TextRangeMode.WORD,
                0f,
                1f,
                opacityTarget = 0f,
            )
        assertEquals(7, transforms.size)
        assertEquals(0f, transforms[0].opacity)
        // the space is outside every WORD unit: w = 0 -> identity
        assertEquals(1f, transforms[3].opacity)
        assertEquals(0f, transforms[4].opacity)
    }

    // 18
    @Test
    fun `TextRangeSelector randomRanks produces deterministic bijective permutation in O N log N`() {
        val ranks = TextRangeSelector.randomRanks(64, 42)
        assertEquals(64, ranks.size)
        assertEquals((0 until 64).toList(), ranks.sorted())
        assertEquals(ranks.toList(), TextRangeSelector.randomRanks(64, 42).toList())
        assertTrue(!ranks.contentEquals(TextRangeSelector.randomRanks(64, 7)))
        assertTrue(TextRangeSelector.randomRanks(0, 1).isEmpty())
    }
}
