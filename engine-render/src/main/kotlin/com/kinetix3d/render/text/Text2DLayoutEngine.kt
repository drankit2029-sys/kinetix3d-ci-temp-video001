/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D)
 * Pure-JVM text layout math extracted from Text2DKernel: unit scaling,
 * alignment, word/CJK wrapping, tracking-aware line measurement, pill bounds,
 * a primitive vertex builder and the glyph cache key. ZERO android imports.
 */

package com.kinetix3d.render.text

import com.kinetix3d.model.TextAlignment
import kotlin.math.max

/** Horizontal unit scale: 1 px maps to 1/[width] of the [0,1] space (aspect-correct). */
internal fun unitScaleX(width: Int): Float = 1f / width.coerceAtLeast(1).toFloat()

/** Vertical unit scale: 1 px maps to 1/[height] of the [0,1] space (aspect-correct). */
internal fun unitScaleY(height: Int): Float = 1f / height.coerceAtLeast(1).toFloat()

/** Horizontal origin in [0,1] for [alignment] and a [lineWidthNorm] line. */
internal fun alignedX(
    alignment: TextAlignment,
    lineWidthNorm: Float,
): Float =
    when (alignment) {
        TextAlignment.LEFT -> 0f
        TextAlignment.CENTER -> (1f - lineWidthNorm) / 2f
        TextAlignment.RIGHT -> 1f - lineWidthNorm
    }

/** Top of a vertically centered text block in top-down [0,1] space. */
internal fun centeredBlockTop(
    lineCount: Int,
    lineHeightNorm: Float,
): Float = (1f - lineCount * lineHeightNorm) / 2f

/** One laid-out cluster: its text slice and source start index. */
internal data class LayoutCluster(
    val text: String,
    val start: Int,
)

/**
 * Word-aware + hard-wrap layout of [clusters] (grapheme clusters of [text]).
 * "\n", "\r\n" and "\r" are explicit line breaks and are omitted from output
 * lines. When a word overflows and a preceding space exists, the line is split
 * at that space; spaceless long words / CJK runs hard-wrap instead.
 */
internal fun wrapClusters(
    text: String,
    clusters: List<GraphemeCluster>,
    maxLineWidthPx: Float,
    measurePx: (String) -> Float,
): List<List<LayoutCluster>> {
    val lines = ArrayList<MutableList<LayoutCluster>>()
    var current = ArrayList<LayoutCluster>()
    var lineWidthPx = 0f
    val wraps = maxLineWidthPx.isFinite() && maxLineWidthPx > 0f

    fun flush() {
        lines.add(current)
        current = ArrayList()
        lineWidthPx = 0f
    }
    for (cluster in clusters) {
        val clusterText = text.substring(cluster.start, cluster.end)
        if (clusterText == "\n" || clusterText == "\r\n" || clusterText == "\r") {
            flush()
            continue
        }
        val w = measurePx(clusterText)
        val isSpace = clusterText.isNotEmpty() && clusterText.all { it.isWhitespace() }
        if (wraps && !isSpace && lineWidthPx > 0f && lineWidthPx + w > maxLineWidthPx && current.isNotEmpty()) {
            val lastSpace = current.indexOfLast { c -> c.text.isNotEmpty() && c.text.all { it.isWhitespace() } }
            if (lastSpace >= 0) {
                val head = ArrayList(current.subList(0, lastSpace))
                if (head.isNotEmpty()) lines.add(head)
                current = ArrayList(current.subList(lastSpace + 1, current.size))
                lineWidthPx = current.sumOf { measurePx(it.text).toDouble() }.toFloat()
            } else {
                flush()
            }
        }
        current.add(LayoutCluster(clusterText, cluster.start))
        lineWidthPx += w
    }
    if (current.isNotEmpty() || lines.isEmpty()) lines.add(current)
    return lines
}

/**
 * Width of a laid-out line in px: cluster advances plus tracking applied once
 * between adjacent clusters (never doubled).
 */
internal fun computeLineWidthPx(
    lineClusters: List<LayoutCluster>,
    trackingPxAt: (Int) -> Float,
    measurePx: (String) -> Float,
): Float {
    var width = 0f
    for (i in lineClusters.indices) {
        width += measurePx(lineClusters[i].text)
        if (i < lineClusters.lastIndex) width += trackingPxAt(i)
    }
    return width
}

/** Convenience overload for uniform tracking. */
internal fun computeLineWidthPx(
    lineClusters: List<LayoutCluster>,
    trackingPx: Float,
    measurePx: (String) -> Float,
): Float = computeLineWidthPx(lineClusters, { trackingPx }, measurePx)

/** Unit-space pill rect plus exact pixel-space size. */
internal data class PillBounds(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val ndcMinX: Float,
    val ndcMaxX: Float,
    val ndcTop: Float,
    val ndcBottom: Float,
    val pillWidthPx: Float,
    val pillHeightPx: Float,
    val valid: Boolean,
)

/**
 * Expand the glyph box by exactly [padPx] on each side (no 2x/4x inflation),
 * aspect-corrected per axis, and return both the NDC rect and the exact
 * pixel-space pill size.
 */
internal fun computePillBoundsUnit(
    minX: Float,
    minY: Float,
    maxX: Float,
    maxY: Float,
    padPx: Float,
    width: Int,
    height: Int,
): PillBounds {
    val empty =
        PillBounds(0f, 0f, 0f, 0f, -1f, 1f, 1f, -1f, 0f, 0f, valid = false)
    if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) return empty
    val w = width.coerceAtLeast(1).toFloat()
    val h = height.coerceAtLeast(1).toFloat()
    val pad = if (padPx.isFinite()) max(padPx, 0f) else 0f
    val padNormX = pad * unitScaleX(width)
    val padNormY = pad * unitScaleY(height)
    val x0 = minX - padNormX
    val y0 = minY - padNormY
    val x1 = maxX + padNormX
    val y1 = maxY + padNormY
    return PillBounds(
        x0 = x0,
        y0 = y0,
        x1 = x1,
        y1 = y1,
        ndcMinX = x0 * 2f - 1f,
        ndcMaxX = x1 * 2f - 1f,
        ndcTop = 1f - y0 * 2f,
        ndcBottom = 1f - y1 * 2f,
        pillWidthPx = (x1 - x0) * w,
        pillHeightPx = (y1 - y0) * h,
        valid = true,
    )
}

/** Positive-Y shadow offsets stay positive in top-down unit space. */
internal fun shadowOffsetUnit(
    dx: Float,
    dy: Float,
    unitScaleX: Float,
    unitScaleY: Float,
): Pair<Float, Float> {
    val x = if (dx.isFinite()) dx else 0f
    val y = if (dy.isFinite()) dy else 0f
    return (x * unitScaleX) to (y * unitScaleY)
}

/** Cache key for a rasterized glyph bucket; padPx separates stroke/blur variants. */
internal fun glyphCacheKey(
    kind: String,
    clusterText: String,
    fontFamily: String,
    fontAssetId: String?,
    bold: Boolean,
    italic: Boolean,
    fontSizePx: Float,
    padPx: Int,
    keySuffix: String,
): String = "$kind:$clusterText:$fontFamily:$fontAssetId:$bold:$italic:$fontSizePx:$padPx$keySuffix"

/**
 * Primitive growable float buffer for text quads (stride 5: x, y, u, v, opacity).
 * Emits strict CCW triangles so quads survive GL_CULL_FACE.
 */
internal class FloatVertexBuilder(
    initialVertices: Int = 64,
) {
    private var data = FloatArray(max(initialVertices, 1) * VERTEX_STRIDE)
    private var size = 0

    val isEmpty: Boolean get() = size == 0

    val vertexCount: Int get() = size / VERTEX_STRIDE

    fun clear() {
        size = 0
    }

    fun toFloatArray(): FloatArray = data.copyOf(size)

    /** Unit-space top-left rect -> CCW NDC triangles. */
    fun emitQuadCcw(
        x0: Float,
        y0: Float,
        widthNorm: Float,
        heightNorm: Float,
        u0: Float,
        v0: Float,
        u1: Float,
        v1: Float,
        opacity: Float,
    ) {
        val l = x0 * 2f - 1f
        val r = (x0 + widthNorm) * 2f - 1f
        val tp = 1f - y0 * 2f
        val b = 1f - (y0 + heightNorm) * 2f
        emit(l, tp, u0, v0, opacity)
        emit(l, b, u0, v1, opacity)
        emit(r, tp, u1, v0, opacity)
        emit(r, tp, u1, v0, opacity)
        emit(l, b, u0, v1, opacity)
        emit(r, b, u1, v1, opacity)
    }

    fun emit(
        x: Float,
        y: Float,
        u: Float,
        v: Float,
        opacity: Float,
    ) {
        ensure(size + VERTEX_STRIDE)
        data[size++] = x
        data[size++] = y
        data[size++] = u
        data[size++] = v
        data[size++] = opacity
    }

    private fun ensure(required: Int) {
        if (required > data.size) data = data.copyOf(max(required, data.size * 2))
    }

    companion object {
        const val VERTEX_STRIDE: Int = 5
    }
}
