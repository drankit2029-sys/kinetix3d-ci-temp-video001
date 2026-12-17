/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D, P0-C rework)
 * Text2D engine kernel. GLSL ES 3.00 sources live in Text2DShaders; pure layout
 * math lives in Text2DLayoutEngine. Zero rustybuzz, minSdk 26.
 *
 * Canonical TextSource (P0-0, 21 fields) is decoded from node inputs via
 * TextClipHelper; static fontSize/range fall back to the source unless an
 * explicit node param / transient override exists. Glyph coverage is cached
 * in the GL_R8 atlas (zero Bitmap allocation on cache hits), drawn in
 * painter's order (background pill -> shadow -> stroke -> fill) with
 * per-page texture bucketing, and composited over the input texture when
 * one is supplied by DagRenderExecutor.
 */

package com.kinetix3d.render.text

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TextAlignment
import com.kinetix3d.model.TextClipHelper
import com.kinetix3d.model.TextSource
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.DagParamResolver
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil

/** Resolved text-render parameters (see [Text2DKernel.Companion.resolveTextParams]). */
internal data class TextParams(
    val fontSizeSp: Float,
    val selectorStart: Float,
    val selectorEnd: Float,
    val selectorOffset: Float,
    val staggerMode: Int,
    val charOpacity: Float,
    val charOffsetY: Float,
    val charScale: Float,
    val tracking: Float,
    val rangeMode: TextRangeMode,
    val colorR: Float,
    val colorG: Float,
    val colorB: Float,
    val colorA: Float,
)

class Text2DKernel(
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
    private val shaper: GlyphShaper = AndroidGlyphShaper(),
) {
    private var program = 0
    private var copyProgram = 0
    private var pillProgram = 0
    private var vao = 0
    private var vbo = 0
    private var quadVao = 0
    private var quadVbo = 0
    private var uAtlasLoc = -1
    private var uColorLoc = -1
    private var uInputLoc = -1
    private var pillRectLoc = -1
    private var pillSizePxLoc = -1
    private var pillRadiusPxLoc = -1
    private var pillColorLoc = -1
    private val atlas = GlyphAtlasCache(profile)
    private var ready = false
    private var vertexBuffer: FloatBuffer? = null

    fun initialize(): Boolean {
        if (ready) return true
        program = Text2DShaders.compileProgram(Text2DShaders.VERTEX_SHADER, Text2DShaders.FRAGMENT_SHADER)
        if (program == 0) return false
        copyProgram = Text2DShaders.compileProgram(Text2DShaders.COPY_VERTEX_SHADER, Text2DShaders.COPY_FRAGMENT_SHADER)
        if (copyProgram == 0) {
            GLES20.glDeleteProgram(program)
            program = 0
            return false
        }
        pillProgram = Text2DShaders.compileProgram(Text2DShaders.PILL_VERTEX_SHADER, Text2DShaders.PILL_FRAGMENT_SHADER)
        if (pillProgram == 0) {
            GLES20.glDeleteProgram(copyProgram)
            GLES20.glDeleteProgram(program)
            copyProgram = 0
            program = 0
            return false
        }
        uAtlasLoc = GLES20.glGetUniformLocation(program, "uAtlas")
        uColorLoc = GLES20.glGetUniformLocation(program, "uColor")
        uInputLoc = GLES20.glGetUniformLocation(copyProgram, "uInput")
        pillRectLoc = GLES20.glGetUniformLocation(pillProgram, "uRect")
        pillSizePxLoc = GLES20.glGetUniformLocation(pillProgram, "uSizePx")
        pillRadiusPxLoc = GLES20.glGetUniformLocation(pillProgram, "uRadiusPx")
        pillColorLoc = GLES20.glGetUniformLocation(pillProgram, "uColor")
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        val vboArr = IntArray(1)
        GLES20.glGenBuffers(1, vboArr, 0)
        vbo = vboArr[0]
        // Static fullscreen quad (pos+uv) shared by the copy + pill programs.
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        quadVao = vaoArr[0]
        GLES20.glGenBuffers(1, vboArr, 0)
        quadVbo = vboArr[0]
        val quad =
            floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f) +
                floatArrayOf(1f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, -1f, 1f, 0f, 1f)
        val buf: FloatBuffer =
            ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(quad).position(0)
        GLES30.glBindVertexArray(quadVao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quad.size * 4, buf, GLES20.GL_STATIC_DRAW)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 4 * 4, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 4 * 4, 2 * 4)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
        ready = true
        return true
    }

    /**
     * Render a `kinetix.text2d` node. The canonical [TextSource] is decoded from
     * [nodeInputs] (or the graph node's inputs when omitted) so titles composite
     * over [inputTexture] when the executor supplies one.
     */
    fun render(
        graph: NodeGraph,
        nodeId: String,
        outputFramebuffer: Int,
        width: Int,
        height: Int,
        ptsUs: Long,
        overrides: TransientOverrideMap = TransientOverrideMap.EMPTY,
        timeSeconds: Float = 0f,
        nodeInputs: Map<String, NodeInput> = emptyMap(),
        inputTexture: Int = 0,
    ) {
        if (!ready || width <= 0 || height <= 0) return
        val effectiveInputs = nodeInputs.ifEmpty { graph.nodes[nodeId]?.inputs.orEmpty() }
        val source = TextClipHelper.decodeTextSourceFromInputs(effectiveInputs)
        val p = param(graph, nodeId, source, ptsUs, overrides)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outputFramebuffer)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (inputTexture != 0 && copyProgram != 0) {
            blitInputTexture(inputTexture)
        } else {
            // clear to transparent (premultiplied)
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }

        if (source.text.isNotEmpty()) {
            renderTextBatched(source, p, width, height)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun blitInputTexture(inputTexture: Int) {
        GLES20.glUseProgram(copyProgram)
        GLES30.glBindVertexArray(quadVao)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexture)
        GLES20.glUniform1i(uInputLoc, 0)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun param(
        graph: NodeGraph,
        nodeId: String,
        source: TextSource,
        ptsUs: Long,
        overrides: TransientOverrideMap,
    ): TextParams = resolveTextParams(graph, nodeId, source, ptsUs, overrides)

    private data class PlacedGlyph(
        val clusterText: String,
        val clusterStart: Int,
        val x0: Float,
        val y0: Float,
        val sizeW: Float,
        val sizeH: Float,
        val transform: CharTransform,
    )

    private data class LineEntry(
        val cluster: LayoutCluster,
        val transform: CharTransform,
        val trackingPx: Float,
    )

    private fun renderTextBatched(
        source: TextSource,
        p: TextParams,
        width: Int,
        height: Int,
    ) {
        val text = source.text
        val transforms =
            TextRangeSelector.charTransforms(
                text = text,
                mode = p.rangeMode,
                selectorStart = p.selectorStart,
                selectorEnd = p.selectorEnd,
                selectorOffset = p.selectorOffset,
                staggerMode = p.staggerMode,
                opacityTarget = p.charOpacity,
                offsetYTarget = p.charOffsetY,
                scaleTarget = p.charScale,
                trackingTarget = p.tracking,
            )
        val fontSizePx = sanitizeFontSizePx(p.fontSizeSp)
        val face = typefaceFor(source)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = fontSizePx
                typeface = face
                letterSpacing = 0f
            }
        val unitX = unitScaleX(width)
        val unitY = unitScaleY(height)
        val strokeWidthPx = sanitizeStrokeWidthPx(source.strokeWidthPx)
        val shadowBlurPx = sanitizeShadowBlurPx(source.shadowBlurPx)
        val padPx = ceil(strokeWidthPx + shadowBlurPx * 2f).toInt() + 4
        val maxLineWidthPx = width * 0.86f

        // ---- layout: split into wrapped lines of clusters ----
        val clusters = shaper.graphemeClusters(text)
        val lines = wrapClusters(text, clusters, maxLineWidthPx) { paint.measureText(it) }
        val lineHeightNorm = fontSizePx * source.lineHeightMultiplier * unitY

        val placed = ArrayList<PlacedGlyph>()
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        lines.forEachIndexed { lineIndex, lineClusters ->
            val entries =
                lineClusters.map { cluster ->
                    val t = transforms.getOrElse(transformsIndexFor(text, cluster.start)) { CharTransform() }
                    LineEntry(cluster, t, t.trackingOffset * fontSizePx)
                }
            val lineWidthPx =
                computeLineWidthPx(entries.map { it.cluster }, { i -> entries[i].trackingPx }) {
                    paint.measureText(it)
                }
            val lineWidthNorm = lineWidthPx * unitX
            var penX = alignedX(source.alignment, lineWidthNorm)
            // Vertically center the text block; lineTop is measured top-down in [0,1].
            val blockTop = centeredBlockTop(lines.size, lineHeightNorm)
            val lineTop = blockTop + lineIndex * lineHeightNorm
            entries.forEachIndexed { i, entry ->
                val cluster = entry.cluster
                if (cluster.text == "\n" || cluster.text == "\r\n" || cluster.text == "\r") return@forEachIndexed
                val t = entry.transform
                val advance = paint.measureText(cluster.text) * unitX
                val sizeW = advance * t.scale
                val sizeH = fontSizePx * 1.4f * unitY * t.scale
                val x0 = penX + t.offsetX
                val y0 = lineTop + t.offsetY
                placed.add(PlacedGlyph(cluster.text, cluster.start, x0, y0, sizeW, sizeH, t))
                minX = minOf(minX, x0)
                maxX = maxOf(maxX, x0 + sizeW)
                minY = minOf(minY, y0)
                maxY = maxOf(maxY, y0 + sizeH)
                penX += advance
                if (i < entries.lastIndex) penX += entry.trackingPx * unitX
            }
        }
        if (placed.isEmpty()) return

        // ---- pass 0: background pill (pixel-space SDF rounded rect) ----
        val bg = source.backgroundColor
        if (bg != null && bg.a > 0f && pillProgram != 0) {
            drawBackgroundPill(source, bg, minX, minY, maxX, maxY, width, height)
        }

        // ---- passes 1..3: shadow, stroke, fill (painter's order) ----
        val shadowEnabled =
            source.shadowColor.a > 0f &&
                (shadowBlurPx > 0f || source.shadowOffset.x != 0f || source.shadowOffset.y != 0f)
        if (shadowEnabled) {
            val shadowPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = fontSizePx
                    typeface = face
                    letterSpacing = 0f
                    style = Paint.Style.FILL
                    if (shadowBlurPx > 0f) {
                        maskFilter = BlurMaskFilter(shadowBlurPx, BlurMaskFilter.Blur.NORMAL)
                    }
                }
            val (shadowOffsetX, shadowOffsetY) =
                shadowOffsetUnit(source.shadowOffset.x, source.shadowOffset.y, unitX, unitY)
            drawLayer(
                placed = placed,
                kind = "shadow",
                paint = shadowPaint,
                padPx = padPx,
                offsetX = shadowOffsetX,
                offsetY = shadowOffsetY,
                keySuffix = ":$shadowBlurPx",
                colorR = source.shadowColor.r,
                colorG = source.shadowColor.g,
                colorB = source.shadowColor.b,
                colorA = source.shadowColor.a,
                fontFamily = source.fontFamily,
                fontAssetId = source.fontAssetId,
                bold = source.bold,
                italic = source.italic,
                fontSizePx = fontSizePx,
                unitX = unitX,
                unitY = unitY,
            )
        }
        if (strokeWidthPx > 0f && source.strokeColor.a > 0f) {
            val strokePaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = fontSizePx
                    typeface = face
                    letterSpacing = 0f
                    style = Paint.Style.STROKE
                    strokeWidth = strokeWidthPx
                    strokeJoin = Paint.Join.ROUND
                }
            drawLayer(
                placed = placed,
                kind = "stroke",
                paint = strokePaint,
                padPx = padPx,
                offsetX = 0f,
                offsetY = 0f,
                keySuffix = ":$strokeWidthPx",
                colorR = source.strokeColor.r,
                colorG = source.strokeColor.g,
                colorB = source.strokeColor.b,
                colorA = source.strokeColor.a,
                fontFamily = source.fontFamily,
                fontAssetId = source.fontAssetId,
                bold = source.bold,
                italic = source.italic,
                fontSizePx = fontSizePx,
                unitX = unitX,
                unitY = unitY,
            )
        }
        drawLayer(
            placed = placed,
            kind = "fill",
            paint = paint,
            padPx = padPx,
            offsetX = 0f,
            offsetY = 0f,
            keySuffix = "",
            colorR = p.colorR,
            colorG = p.colorG,
            colorB = p.colorB,
            colorA = p.colorA,
            fontFamily = source.fontFamily,
            fontAssetId = source.fontAssetId,
            bold = source.bold,
            italic = source.italic,
            fontSizePx = fontSizePx,
            unitX = unitX,
            unitY = unitY,
        )
    }

    private fun transformsIndexFor(
        text: String,
        clusterStart: Int,
    ): Int {
        var index = 0
        var i = 0
        while (i < clusterStart && i < text.length) {
            i +=
                if (Character.isHighSurrogate(text[i]) && i + 1 < text.length &&
                    Character.isLowSurrogate(text[i + 1])
                ) {
                    2
                } else {
                    1
                }
            index++
        }
        return index
    }

    private fun drawLayer(
        placed: List<PlacedGlyph>,
        kind: String,
        paint: Paint,
        padPx: Int,
        offsetX: Float,
        offsetY: Float,
        keySuffix: String,
        colorR: Float,
        colorG: Float,
        colorB: Float,
        colorA: Float,
        fontFamily: String,
        fontAssetId: String?,
        bold: Boolean,
        italic: Boolean,
        fontSizePx: Float,
        unitX: Float,
        unitY: Float,
    ) {
        val buckets = LinkedHashMap<Int, FloatVertexBuilder>()
        for (g in placed) {
            val key =
                glyphCacheKey(kind, g.clusterText, fontFamily, fontAssetId, bold, italic, fontSizePx, padPx, keySuffix)
            val glyph =
                atlas.get(key) ?: run {
                    val bmp = rasterizeCluster(g.clusterText, paint, padPx)
                    try {
                        val bytes = extractAlpha(bmp)
                        atlas.obtain(key, bmp.width, bmp.height, bytes)
                    } finally {
                        bmp.recycle()
                    }
                } ?: continue
            val bucket = buckets.getOrPut(glyph.pageTextureId) { FloatVertexBuilder() }
            val scale = g.transform.scale
            val quadW = glyph.width * unitX * scale
            val quadH = glyph.height * unitY * scale
            // Scaled glyphs stay anchored to (g.x0, g.y0): padding scales too.
            val padNormX = padPx * unitX * scale
            val padNormY = padPx * unitY * scale
            bucket.emitQuadCcw(
                x0 = g.x0 - padNormX + offsetX,
                y0 = g.y0 - padNormY + offsetY,
                widthNorm = quadW,
                heightNorm = quadH,
                u0 = glyph.u0,
                v0 = glyph.v0,
                u1 = glyph.u1,
                v1 = glyph.v1,
                opacity = g.transform.opacity,
            )
        }
        for ((pageTex, builder) in buckets) {
            drawBucket(builder, pageTex, colorR, colorG, colorB, colorA)
        }
    }

    private fun drawBucket(
        builder: FloatVertexBuilder,
        pageTextureId: Int,
        colorR: Float,
        colorG: Float,
        colorB: Float,
        colorA: Float,
    ) {
        if (builder.isEmpty) return
        val floats = builder.toFloatArray()
        val buf = ensureVertexBuffer(floats.size)
        buf.clear()
        buf.put(floats).position(0)

        GLES20.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, floats.size * 4, buf, GLES20.GL_DYNAMIC_DRAW)
        val stride = FloatVertexBuilder.VERTEX_STRIDE * 4
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, stride, 2 * 4)
        GLES20.glEnableVertexAttribArray(2)
        GLES20.glVertexAttribPointer(2, 1, GLES20.GL_FLOAT, false, stride, 4 * 4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pageTextureId)
        GLES20.glUniform1i(uAtlasLoc, 0)
        GLES20.glUniform4f(uColorLoc, colorR, colorG, colorB, colorA)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, floats.size / FloatVertexBuilder.VERTEX_STRIDE)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisableVertexAttribArray(0)
        GLES20.glDisableVertexAttribArray(1)
        GLES20.glDisableVertexAttribArray(2)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    /** Lazily grown direct FloatBuffer reused across glyph buckets/frames. */
    private fun ensureVertexBuffer(floatsNeeded: Int): FloatBuffer {
        val existing = vertexBuffer
        if (existing != null && existing.capacity() >= floatsNeeded) return existing
        return ByteBuffer.allocateDirect(floatsNeeded * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also {
            vertexBuffer = it
        }
    }

    private fun drawBackgroundPill(
        source: TextSource,
        bg: Color4f,
        minX: Float,
        minY: Float,
        maxX: Float,
        maxY: Float,
        width: Int,
        height: Int,
    ) {
        val bounds = computePillBoundsUnit(minX, minY, maxX, maxY, source.backgroundPaddingPx, width, height)
        if (!bounds.valid) return
        GLES20.glUseProgram(pillProgram)
        GLES30.glBindVertexArray(quadVao)
        GLES20.glUniform4f(pillRectLoc, bounds.ndcMinX, bounds.ndcBottom, bounds.ndcMaxX, bounds.ndcTop)
        GLES20.glUniform2f(
            pillSizePxLoc,
            bounds.pillWidthPx.coerceAtLeast(0.001f),
            bounds.pillHeightPx.coerceAtLeast(0.001f),
        )
        GLES20.glUniform1f(pillRadiusPxLoc, source.backgroundCornerRadiusPx)
        GLES20.glUniform4f(pillColorLoc, bg.r, bg.g, bg.b, bg.a)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES30.glBindVertexArray(0)
    }

    private fun rasterizeCluster(
        cluster: String,
        paint: Paint,
        padPx: Int,
    ): Bitmap {
        val w = maxOf(1, paint.measureText(cluster).toInt() + padPx * 2 + 4).coerceIn(1, 4096)
        val h = maxOf(1, (paint.textSize * 1.4f).toInt() + padPx * 2 + 4).coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        shaper.rasterize(canvas, cluster, paint, x = padPx + 2f, y = padPx + paint.textSize + 2f, isRtl = false)
        return bmp
    }

    /** Extract alpha channel as GL_R8 single-channel bytes. */
    private fun extractAlpha(bmp: Bitmap): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h)
        for (i in pixels.indices) {
            out[i] = ((pixels[i] ushr 24) and 0xFF).toByte()
        }
        return out
    }

    private fun typefaceStyleOf(source: TextSource): Int =
        when {
            source.bold && source.italic -> Typeface.BOLD_ITALIC
            source.bold -> Typeface.BOLD
            source.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }

    private fun typefaceFor(source: TextSource): Typeface {
        val style = typefaceStyleOf(source)
        return when (source.fontFamily) {
            "serif" -> Typeface.create(Typeface.SERIF, style)
            "monospace" -> Typeface.create(Typeface.MONOSPACE, style)
            "sans-serif-condensed" -> Typeface.create("sans-serif-condensed", style)
            "sans-serif-black" -> Typeface.create("sans-serif-black", style)
            else -> Typeface.create(Typeface.SANS_SERIF, style)
        }
    }

    /** Releases transient glyph atlas caches. */
    fun trimCaches() {
        atlas.trim()
    }

    fun release() {
        val hasGlHandles =
            program != 0 || copyProgram != 0 || pillProgram != 0 ||
                vao != 0 || vbo != 0 || quadVao != 0 || quadVbo != 0
        if (!ready && !hasGlHandles) {
            atlas.release()
            return
        }
        if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) {
            if (program != 0) GLES20.glDeleteProgram(program)
            if (copyProgram != 0) GLES20.glDeleteProgram(copyProgram)
            if (pillProgram != 0) GLES20.glDeleteProgram(pillProgram)
            if (vbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
            if (quadVbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
            if (vao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            if (quadVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0)
        }
        program = 0
        copyProgram = 0
        pillProgram = 0
        vbo = 0
        quadVbo = 0
        vao = 0
        quadVao = 0
        vertexBuffer = null
        atlas.release()
        ready = false
    }

    companion object {
        /** Clamp a requested font size to a finite, renderable pixel range. */
        fun sanitizeFontSizePx(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(1f, 512f) else 48f

        /** Clamp a requested stroke width; non-finite input disables the stroke. */
        fun sanitizeStrokeWidthPx(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(0f, 128f) else 0f

        /** Clamp a requested shadow blur; non-finite input disables the blur. */
        fun sanitizeShadowBlurPx(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(0f, 64f) else 0f

        /**
         * Pixel -> NDC scale for a [height]-px viewport. Retained for
         * Text2DKernelParamTest compatibility; layout uses unitScaleY.
         */
        internal fun ndcScaleForHeight(height: Int): Float = 2f / height.coerceAtLeast(1).toFloat()

        /** Horizontal origin in [0,1] for [alignment] and a [lineWidthNorm] line. */
        internal fun alignedX(
            alignment: TextAlignment,
            lineWidthNorm: Float,
        ): Float =
            com.kinetix3d.render.text
                .alignedX(alignment, lineWidthNorm)

        /** Top of a vertically centered text block in top-down [0,1] space. */
        internal fun centeredBlockTop(
            lineCount: Int,
            lineHeightNorm: Float,
        ): Float =
            com.kinetix3d.render.text
                .centeredBlockTop(lineCount, lineHeightNorm)

        /**
         * Resolve render params. The three TextSource-backed keys fall back to
         * the static source values unless an explicit transient override or
         * node ParamChannel exists, in which case DagParamResolver evaluates
         * curves/overrides normally (spec §3.2).
         */
        internal fun resolveTextParams(
            graph: NodeGraph,
            nodeId: String,
            source: TextSource,
            ptsUs: Long,
            overrides: TransientOverrideMap = TransientOverrideMap.EMPTY,
        ): TextParams {
            fun rTextSource(
                key: String,
                sourceDefault: Float,
            ): Float {
                val hasOverride = overrides[OverrideKey(targetId = nodeId, propertyPath = key)] != null
                val hasChannel = graph.nodes[nodeId]?.params?.containsKey(key) == true
                return if (hasOverride || hasChannel) {
                    DagParamResolver.resolve(graph, nodeId, key, sourceDefault, ptsUs, overrides)
                } else {
                    sourceDefault
                }
            }

            fun r(
                key: String,
                def: Float,
            ) = DagParamResolver.resolve(graph, nodeId, key, def, ptsUs, overrides)

            return TextParams(
                fontSizeSp = rTextSource("fontSizeSp", source.fontSizeSp),
                selectorStart = rTextSource("selectorStart", source.rangeStart),
                selectorEnd = rTextSource("selectorEnd", source.rangeEnd),
                selectorOffset = r("selectorOffset", 0f),
                staggerMode = r("staggerMode", 0f).toInt().coerceIn(0, 2),
                charOpacity = r("charOpacity", 1f),
                charOffsetY = r("charOffsetY", 0f),
                charScale = r("charScale", 1f),
                tracking = rTextSource("tracking", source.letterSpacingEm),
                rangeMode = source.rangeMode,
                colorR = rTextSource("color.r", source.fillColor.r),
                colorG = rTextSource("color.g", source.fillColor.g),
                colorB = rTextSource("color.b", source.fillColor.b),
                colorA = rTextSource("color.a", source.fillColor.a),
            )
        }
    }
}
