/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D)
 * Glyph shaping, STRICT NewApi lint compliance (lint.xml NewApi = error, minSdk 26).
 *
 * API 31+ (Build.VERSION_CODES.S):
 *   android.graphics.text.TextRunShaper.shapeTextRun(...) and Canvas.drawGlyphs(...)
 *   are isolated inside @RequiresApi(Build.VERSION_CODES.S) helper methods, only
 *   reached when `if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)`.
 *   Mixed-script runs are drawn as contiguous per-font runs (Latin + emoji + CJK).
 *
 * API 26-30 fallback:
 *   segment grapheme clusters with java.text.BreakIterator.getCharacterInstance()
 *   and rasterize each cluster with Canvas.drawTextRun(text, clusterStart, clusterEnd,
 *   contextStart, contextEnd, x, y, isRtl, paint) (API 23+, preserving
 *   Devanagari/Arabic contextual ligatures) — ZERO NewApi lint errors.
 */

package com.kinetix3d.render.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.RequiresApi
import java.text.BreakIterator

/** A shaped glyph ready for atlas rasterization + batched draw. */
data class ShapedGlyph(
    val clusterStart: Int,
    val clusterEnd: Int,
    val glyphId: Int,
    val advanceX: Float,
    val offsetX: Float,
    val offsetY: Float,
)

/** A grapheme cluster [start, end) in the source string. */
data class GraphemeCluster(
    val start: Int,
    val end: Int,
)

/**
 * Split `0 until count` into contiguous runs of equal `fontAt(i)` values.
 * Pure JVM: used by drawGlyphsApi31 to batch per-font drawGlyphs calls.
 */
internal fun <T> groupFontRuns(
    count: Int,
    fontAt: (Int) -> T,
): List<IntRange> {
    if (count <= 0) return emptyList()
    val runs = ArrayList<IntRange>()
    var start = 0
    var currentFont = fontAt(0)
    for (i in 1 until count) {
        val f = fontAt(i)
        if (f != currentFont) {
            runs += start until i
            start = i
            currentFont = f
        }
    }
    runs += start until count
    return runs
}

/** Shapes text runs into glyphs/clusters and rasterizes clusters into a Canvas. */
interface GlyphShaper {
    /** Grapheme clusters for [text]. API-independent (BreakIterator on all levels). */
    fun graphemeClusters(text: String): List<GraphemeCluster>

    /**
     * Rasterize [text] into [canvas] honoring contextual shaping.
     * On API 31+ uses TextRunShaper + Canvas.drawGlyphs; on API 26-30 draws each
     * grapheme cluster with Canvas.drawTextRun (context preserved). Returns true
     * if any ink was produced.
     */
    fun rasterize(
        canvas: Canvas,
        text: String,
        paint: Paint,
        x: Float,
        y: Float,
        isRtl: Boolean = false,
    ): Boolean
}

/** Default Android implementation; safe on API 26+. */
class AndroidGlyphShaper(
    private val typeface: Typeface? = null,
) : GlyphShaper {
    override fun graphemeClusters(text: String): List<GraphemeCluster> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<GraphemeCluster>()
        val it = BreakIterator.getCharacterInstance()
        it.setText(text)
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            out += GraphemeCluster(start, end)
            start = end
            end = it.next()
        }
        return out
    }

    override fun rasterize(
        canvas: Canvas,
        text: String,
        paint: Paint,
        x: Float,
        y: Float,
        isRtl: Boolean,
    ): Boolean {
        if (text.isEmpty()) return false
        val effectiveTypeface = typeface
        val prevTypeface = paint.typeface
        if (effectiveTypeface != null) paint.typeface = effectiveTypeface
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                rasterizeApi31(canvas, text, paint, x, y, isRtl)
            } else {
                rasterizeFallback(canvas, text, paint, x, y, isRtl)
            }
        } finally {
            if (effectiveTypeface != null) paint.typeface = prevTypeface
        }
    }

    // ---- API 31+ isolated helpers (only called behind a version check) ----

    @RequiresApi(Build.VERSION_CODES.S)
    private fun rasterizeApi31(
        canvas: Canvas,
        text: String,
        paint: Paint,
        x: Float,
        y: Float,
        isRtl: Boolean,
    ): Boolean {
        val shaped = shapeTextRunApi31(text, paint, x, y, isRtl)
        if (shaped.glyphCount() <= 0) return false
        drawGlyphsApi31(canvas, shaped, paint)
        return true
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun shapeTextRunApi31(
        text: String,
        paint: Paint,
        x: Float,
        y: Float,
        isRtl: Boolean,
    ): android.graphics.text.PositionedGlyphs =
        android.graphics.text.TextRunShaper.shapeTextRun(
            text,
            0,
            text.length,
            0,
            text.length,
            x,
            y,
            isRtl,
            paint,
        )

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawGlyphsApi31(
        canvas: Canvas,
        shaped: android.graphics.text.PositionedGlyphs,
        paint: Paint,
    ) {
        val count = shaped.glyphCount()
        if (count <= 0) return
        val glyphIds = IntArray(count) { shaped.getGlyphId(it) }
        val positions = FloatArray(count * 2)
        for (i in 0 until count) {
            positions[i * 2] = shaped.getGlyphX(i)
            positions[i * 2 + 1] = shaped.getGlyphY(i)
        }
        // A run may mix Latin + emoji/CJK fallback fonts: draw one call per font run.
        for (range in groupFontRuns(count) { shaped.getFont(it) }) {
            canvas.drawGlyphs(
                glyphIds,
                range.first,
                positions,
                range.first * 2,
                range.last - range.first + 1,
                shaped.getFont(range.first),
                paint,
            )
        }
    }

    // ---- API 26-30 fallback (grapheme clusters + drawTextRun, API 23+) ----

    private fun rasterizeFallback(
        canvas: Canvas,
        text: String,
        paint: Paint,
        x: Float,
        y: Float,
        isRtl: Boolean,
    ): Boolean {
        val clusters = graphemeClusters(text)
        if (clusters.isEmpty()) return false
        val contextStart = 0
        val contextEnd = text.length
        var penX = x
        for (cluster in clusters) {
            canvas.drawTextRun(
                text,
                cluster.start,
                cluster.end,
                contextStart,
                contextEnd,
                penX,
                y,
                isRtl,
                paint,
            )
            val clusterText = text.substring(cluster.start, cluster.end)
            penX += paint.measureText(clusterText)
        }
        return true
    }
}
