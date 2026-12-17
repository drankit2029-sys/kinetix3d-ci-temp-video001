package com.kinetix3d.render.text

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-038 WS-1: pure-JVM leak guards for GlyphAtlasCache texture allocation,
 * placement-failure cleanup, and empty-page fit policy.
 */
class Task038GlyphAtlasLeakGuardTest {
    private val tightProfile: DeviceCapabilityProfile =
        DeviceCapabilityProfile.tier2Default().copy(tier = HardwareTier.TIER_3)

    @Test
    fun `failed textureCreator does not evict an existing page`() {
        val cache = GlyphAtlasCache(tightProfile)
        var nextTexture = 1
        cache.textureCreator = { nextTexture++ }
        cache.textureDeleter = { }
        cache.pixelUploader = { _, _, _, _, _, _ -> }
        val fullPagePixels = ByteArray(GlyphAtlasPolicy.PAGE_SIZE * GlyphAtlasPolicy.PAGE_SIZE)
        repeat(cache.maxPages) { index ->
            assertNotNull(
                cache.obtain(
                    "page$index",
                    GlyphAtlasPolicy.PAGE_SIZE,
                    GlyphAtlasPolicy.PAGE_SIZE,
                    fullPagePixels,
                ),
            )
        }
        assertEquals(cache.maxPages, cache.pageCount)

        var deleted = 0
        cache.textureDeleter = { deleted++ }
        cache.textureCreator = { 0 }

        assertNull(cache.obtain("overflow", 8, 8, ByteArray(64)))
        assertEquals(cache.maxPages, cache.pageCount)
        assertEquals(0, deleted)
        assertTrue(cache.contains("page0"))
    }

    @Test
    fun `placement failure deletes the new texture and removes the page`() {
        val cache = GlyphAtlasCache(tightProfile)
        val deleted = mutableListOf<Int>()
        var uploads = 0
        cache.textureCreator = { 41 }
        cache.textureDeleter = { deleted += it }
        cache.pixelUploader = { _, _, _, _, _, _ -> uploads++ }

        // Fill each page the moment obtain appends it, so the fresh page cannot place.
        val pagesField = GlyphAtlasCache::class.java.getDeclaredField("pages")
        pagesField.isAccessible = true
        val trap =
            object : ArrayList<Any>() {
                override fun add(element: Any): Boolean {
                    val allocatorField = element.javaClass.getDeclaredField("allocator")
                    allocatorField.isAccessible = true
                    val allocator = allocatorField.get(element) as ShelfAtlasAllocator
                    allocator.place(GlyphAtlasPolicy.PAGE_SIZE, GlyphAtlasPolicy.PAGE_SIZE)
                    return super.add(element)
                }
            }
        pagesField.set(cache, trap)

        assertNull(cache.obtain("glyph", 8, 8, ByteArray(64)))
        assertEquals(listOf(41), deleted)
        assertEquals(0, cache.pageCount)
        assertEquals(0, uploads)
    }

    @Test
    fun `canFitInEmptyPage enforces page bounds`() {
        assertTrue(GlyphAtlasPolicy.canFitInEmptyPage(1, 1))
        assertTrue(GlyphAtlasPolicy.canFitInEmptyPage(GlyphAtlasPolicy.PAGE_SIZE, GlyphAtlasPolicy.PAGE_SIZE))
        assertTrue(GlyphAtlasPolicy.canFitInEmptyPage(64, 32, pageSize = 64))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(0, 1))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(1, 0))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(-1, 5))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(GlyphAtlasPolicy.PAGE_SIZE + 1, 1))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(1, GlyphAtlasPolicy.PAGE_SIZE + 1))
        assertFalse(GlyphAtlasPolicy.canFitInEmptyPage(65, 1, pageSize = 64))
    }
}
