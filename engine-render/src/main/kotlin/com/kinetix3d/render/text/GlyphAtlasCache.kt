/*
 * Kinetix3D Studio — engine-render (Phase 5B Text2D)
 * Skyline/shelf bin-packed GL_R8 1024x1024 (1 MB/page) LRU glyph atlas.
 *
 * GlyphAtlasPolicy is pure Kotlin (JVM-testable). GlyphAtlasCache holds GL_R8
 * textures; release() deletes all textures on EGL teardown; trim() evicts pages
 * on LOW_MEMORY. ShelfAtlasAllocator/validateUploadBuffer are pure-JVM seams.
 */

package com.kinetix3d.render.text

import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pure-Kotlin VRAM policy for the glyph atlas. */
object GlyphAtlasPolicy {
    /** Atlas page edge in texels. */
    const val PAGE_SIZE: Int = 1024

    /** Bytes per GL_R8 page (1 byte/texel). */
    const val PAGE_BYTES: Int = PAGE_SIZE * PAGE_SIZE

    /** Tight pages (4 MB). */
    const val MAX_PAGES_TIGHT: Int = 4

    /** Relaxed pages (16 MB). */
    const val MAX_PAGES_RELAXED: Int = 16

    /** <= 4 pages (4 MB) on TIER_3 or low large-memory-class; else <= 16 pages (16 MB). */
    fun maxPages(profile: DeviceCapabilityProfile): Int =
        if (profile.tier == HardwareTier.TIER_3 || profile.largeMemoryClassMb in 1..191) {
            MAX_PAGES_TIGHT
        } else {
            MAX_PAGES_RELAXED
        }

    /** Max atlas VRAM in bytes. */
    fun maxBytes(profile: DeviceCapabilityProfile): Int = maxPages(profile) * PAGE_BYTES

    /** True when a [width]x[height] glyph fits on a fresh page of [pageSize]. */
    fun canFitInEmptyPage(
        width: Int,
        height: Int,
        pageSize: Int = PAGE_SIZE,
    ): Boolean = width in 1..pageSize && height in 1..pageSize
}

/**
 * Pure-JVM shelf bin-packer for one atlas page. Every placement reserves a
 * [gutter]-texel margin around the glyph so bilinear sampling cannot bleed
 * between neighbours, while the returned origin is the exact un-guttered
 * top-left used for UV calculation.
 */
internal class ShelfAtlasAllocator(
    private val pageSize: Int = GlyphAtlasPolicy.PAGE_SIZE,
    private val gutter: Int = 1,
) {
    private var nextX: Int = 0
    private var nextY: Int = 0
    private var shelfHeight: Int = 0

    /** Try to place [w]x[h]; returns the exact un-guttered origin or null. */
    fun place(
        w: Int,
        h: Int,
    ): Pair<Int, Int>? {
        if (w <= 0 || h <= 0 || w > pageSize || h > pageSize) return null
        // A glyph spanning the full page can only sit at (0, 0); clamp its gutter.
        val gutterX = if (w == pageSize) 0 else gutter
        val gutterY = if (h == pageSize) 0 else gutter
        val allocW = w + gutterX
        val allocH = h + gutterY
        // current shelf
        if (nextX + allocW <= pageSize && nextY + maxOf(shelfHeight, allocH) <= pageSize) {
            val px = nextX
            val py = nextY
            nextX += allocW
            shelfHeight = maxOf(shelfHeight, allocH)
            return px to py
        }
        // new shelf
        val newY = nextY + shelfHeight
        if (newY + allocH <= pageSize) {
            nextX = allocW
            nextY = newY
            shelfHeight = allocH
            return 0 to newY
        }
        return null
    }

    fun reset() {
        nextX = 0
        nextY = 0
        shelfHeight = 0
    }
}

/**
 * Required GL_R8 upload byte count for a [w]x[h] glyph backed by [pixelsSize]
 * bytes, or 0 when the dimensions are non-positive, the product overflows, or
 * the pixel buffer is too small.
 */
internal fun validateUploadBuffer(
    w: Int,
    h: Int,
    pixelsSize: Int,
): Int {
    if (w <= 0 || h <= 0 || pixelsSize <= 0) return 0
    val required = w.toLong() * h.toLong()
    if (required > Int.MAX_VALUE || required > pixelsSize) return 0
    return required.toInt()
}

/** One placed glyph in the atlas. */
data class AtlasGlyph(
    val page: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val pageTextureId: Int,
    val u0: Float,
    val v0: Float,
    val u1: Float,
    val v1: Float,
)

/** Skyline/shelf bin-packed LRU glyph atlas (GL_R8 pages). */
class GlyphAtlasCache(
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
) {
    /** One atlas page: a GL texture plus its shelf allocator. */
    private class AtlasPage {
        var textureId: Int = 0
        val allocator = ShelfAtlasAllocator()
    }

    private val pages = ArrayList<AtlasPage>()
    private val keyToGlyph = HashMap<String, AtlasGlyph>()

    /** LRU access order: most-recent at end; LinkedHashSet gives O(1) touch/evict. */
    private val lruOrder = LinkedHashSet<String>()
    private var released = false
    private var uploadBuffer: ByteBuffer? = null

    // Explicit test seams: default to the real GL helpers, so production callers are unchanged.
    internal var textureCreator: () -> Int = ::createPageTexture
    internal var textureDeleter: (Int) -> Unit = ::deletePageTexture
    internal var pixelUploader: (textureId: Int, x: Int, y: Int, w: Int, h: Int, pixels: ByteArray) -> Unit =
        ::uploadToPage

    val maxPages: Int get() = GlyphAtlasPolicy.maxPages(profile)

    val pageCount: Int get() = pages.size

    /** Get or insert a glyph bitmap (single-channel GL_R8, [w]x[h], [pixels] len = w*h). */
    fun obtain(
        key: String,
        w: Int,
        h: Int,
        pixels: ByteArray,
    ): AtlasGlyph? {
        if (released || w <= 0 || h <= 0 || w > GlyphAtlasPolicy.PAGE_SIZE || h > GlyphAtlasPolicy.PAGE_SIZE) {
            return null
        }
        if (validateUploadBuffer(w, h, pixels.size) == 0) return null
        keyToGlyph[key]?.let {
            touch(key)
            return it
        }

        // try existing pages
        for ((pi, page) in pages.withIndex()) {
            val pos = page.allocator.place(w, h) ?: continue
            pixelUploader(page.textureId, pos.first, pos.second, w, h, pixels)
            val glyph = makeGlyph(pi, page.textureId, pos.first, pos.second, w, h)
            insert(key, glyph)
            return glyph
        }
        // new page: allocate the texture first and evict only when a page will really be added
        val texId = textureCreator()
        if (texId == 0) return null
        if (pages.size >= maxPages) evictOnePage()
        val page = AtlasPage()
        page.textureId = texId
        pages += page
        val pos =
            page.allocator.place(w, h) ?: run {
                textureDeleter(page.textureId)
                page.textureId = 0
                pages.removeAt(pages.size - 1)
                return null
            }
        pixelUploader(page.textureId, pos.first, pos.second, w, h, pixels)
        val glyph = makeGlyph(pages.size - 1, page.textureId, pos.first, pos.second, w, h)
        insert(key, glyph)
        return glyph
    }

    fun get(key: String): AtlasGlyph? {
        val g = keyToGlyph[key] ?: return null
        touch(key)
        return g
    }

    /** Cache-hit probe without LRU promotion (zero-churn steady-state checks). */
    fun contains(key: String): Boolean = key in keyToGlyph

    /** Distinct live page texture ids — multi-page batching metadata. */
    fun pageTextureIds(): Set<Int> = pages.mapNotNull { it.textureId.takeIf { id -> id != 0 } }.toSet()

    /** Evict all pages on LOW_MEMORY. */
    fun trim() {
        val textures = pages.map { it.textureId }
        pages.clear()
        keyToGlyph.clear()
        lruOrder.clear()
        uploadBuffer = null
        for (textureId in textures) {
            textureDeleter(textureId)
        }
    }

    /** Delete all GL_R8 textures on EGL teardown. */
    fun release() {
        if (released) return
        trim()
        released = true
    }

    private fun insert(
        key: String,
        glyph: AtlasGlyph,
    ) {
        keyToGlyph[key] = glyph
        touch(key)
    }

    private fun touch(key: String) {
        lruOrder.remove(key)
        lruOrder.add(key)
    }

    private fun evictOnePage() {
        // drop the page holding the least-recently-used glyph key
        val victimKey = lruOrder.firstOrNull()
        val victimPage = victimKey?.let { keyToGlyph[it]?.page } ?: if (pages.isNotEmpty()) 0 else return
        if (victimPage !in pages.indices) return
        val page = pages.removeAt(victimPage)
        textureDeleter(page.textureId)
        // remove keys referencing victim page; reindex pages after victimPage
        val keys = keyToGlyph.keys.toList()
        for (k in keys) {
            val g = keyToGlyph[k] ?: continue
            when {
                g.page == victimPage -> {
                    keyToGlyph.remove(k)
                    lruOrder.remove(k)
                }

                g.page > victimPage -> {
                    keyToGlyph[k] = g.copy(page = g.page - 1)
                }
            }
        }
    }

    private fun makeGlyph(
        page: Int,
        textureId: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ): AtlasGlyph {
        val size = GlyphAtlasPolicy.PAGE_SIZE.toFloat()
        return AtlasGlyph(
            page = page,
            x = x,
            y = y,
            width = w,
            height = h,
            pageTextureId = textureId,
            u0 = x / size,
            v0 = y / size,
            u1 = (x + w) / size,
            v1 = (y + h) / size,
        )
    }

    private fun createPageTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val tex = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES30.GL_R8,
            GlyphAtlasPolicy.PAGE_SIZE,
            GlyphAtlasPolicy.PAGE_SIZE,
            0,
            GLES30.GL_RED,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return tex
    }

    /** Single deletion path: never touches GL without a current EGL context. */
    private fun deletePageTexture(textureId: Int) {
        if (textureId != 0 && EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
        }
    }

    /** Lazily grown direct buffer reused across uploads (no per-glyph allocation). */
    private fun ensureUploadBuffer(bytesNeeded: Int): ByteBuffer {
        val existing = uploadBuffer
        if (existing != null && existing.capacity() >= bytesNeeded) return existing
        return ByteBuffer.allocateDirect(bytesNeeded).order(ByteOrder.nativeOrder()).also { uploadBuffer = it }
    }

    private fun uploadToPage(
        textureId: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        pixels: ByteArray,
    ) {
        val required = validateUploadBuffer(w, h, pixels.size)
        if (required == 0) return
        val buf = ensureUploadBuffer(required)
        buf.clear()
        buf.put(pixels, 0, required)
        buf.position(0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        try {
            GLES30.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                x,
                y,
                w,
                h,
                GLES30.GL_RED,
                GLES20.GL_UNSIGNED_BYTE,
                buf,
            )
        } finally {
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
    }
}
