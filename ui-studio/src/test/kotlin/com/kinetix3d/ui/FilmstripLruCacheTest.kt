package com.kinetix3d.ui

import com.kinetix3d.ui.state.FilmstripByteLruStore
import com.kinetix3d.ui.state.FilmstripLruCache
import com.kinetix3d.ui.state.FilmstripTileKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM TASK-012C WS-C tests: exercises FilmstripByteLruStore<String> directly (zero
 * android.util.LruCache / Robolectric) plus the narrow-clip trim-grip arbitration math.
 */
class FilmstripLruCacheTest {
    private fun key(name: String): FilmstripTileKey = FilmstripTileKey(sourcePath = name, bucketIndex = 0)

    @Test
    fun `rgb565 tile byte size is 96x54x2`() {
        assertEquals(96 * 54 * 2, FilmstripLruCache.TILE_ESTIMATED_BYTES)
        assertEquals(10_368, FilmstripLruCache.TILE_ESTIMATED_BYTES)
        assertEquals(12 * 1024 * 1024, FilmstripLruCache.MAX_CACHE_BYTES)
    }

    @Test
    fun `strict byte ceiling evicts until within budget`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 12 * 1024 * 1024)
        val eightMb = 8 * 1024 * 1024
        store.put(key("a"), "a", eightMb)
        store.put(key("b"), "b", eightMb)
        // 16 MB exceeds the 12 MB ceiling: the eldest tile is evicted.
        assertEquals(1, store.entryCount())
        assertEquals(eightMb, store.sizeBytes())
        assertNull(store.get(key("a")))
        assertEquals("b", store.get(key("b")))
        // Exactly 12 MB fits without further eviction.
        store.put(key("c"), "c", 4 * 1024 * 1024)
        assertEquals(2, store.entryCount())
        assertEquals(12 * 1024 * 1024, store.sizeBytes())
        // One extra byte evicts the eldest 8 MB tile.
        store.put(key("d"), "d", 1)
        assertEquals(2, store.entryCount())
        assertNull(store.get(key("b")))
        assertEquals("c", store.get(key("c")))
        assertEquals("d", store.get(key("d")))
    }

    @Test
    fun `entries larger than the whole budget are rejected`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 100)
        val returned = store.put(key("huge"), "huge", 101)
        assertEquals("huge", returned)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.sizeBytes())
    }

    @Test
    fun `access order keeps a touched eldest tile alive`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 30)
        store.put(key("a"), "a", 10)
        store.put(key("b"), "b", 10)
        store.put(key("c"), "c", 10)
        // Touch "a": the LRU order becomes b, c, a.
        assertEquals("a", store.get(key("a")))
        store.put(key("d"), "d", 10)
        assertNull(store.get(key("b")))
        assertEquals("a", store.get(key("a")))
        assertEquals("c", store.get(key("c")))
        assertEquals("d", store.get(key("d")))
    }

    @Test
    fun `replacing a key updates byte accounting`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 100)
        store.put(key("a"), "first", 10)
        store.put(key("a"), "second", 20)
        assertEquals(1, store.entryCount())
        assertEquals(20, store.sizeBytes())
        assertEquals("second", store.get(key("a")))
        // Zero byte counts are coerced to one so accounting can never underflow.
        store.put(key("zero"), "zero", 0)
        assertEquals(21, store.sizeBytes())
    }

    @Test
    fun `trim memory running low evicts but lower levels preserve`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 100)
        store.put(key("a"), "a", 10)
        store.onTrimMemory(5)
        assertEquals(1, store.entryCount())
        store.onTrimMemory(FilmstripByteLruStore.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(0, store.entryCount())
        assertEquals(0, store.sizeBytes())
    }

    @Test
    fun `evict all clears tiles and byte accounting for low ram export`() {
        val store = FilmstripByteLruStore<String>(maxBytes = 100)
        store.put(key("a"), "a", 10)
        store.put(key("b"), "b", 20)
        assertEquals(30, store.sizeBytes())
        store.evictAll()
        assertEquals(0, store.entryCount())
        assertEquals(0, store.sizeBytes())
        assertNull(store.get(key("a")))
    }

    @Test
    fun `narrow clip trim grip arbitration between 56 and 112 dp`() {
        assertFalse(resolveTrimGripSpec(40f).enabled)
        assertFalse(resolveTrimGripSpec(55.9f).enabled)
        assertEquals(0f, resolveTrimGripSpec(55.9f).inwardDp, 0.01f)

        val atMin = resolveTrimGripSpec(56f)
        assertTrue(atMin.enabled)
        assertEquals(6f, atMin.inwardDp, 0.01f)
        assertEquals(42f, atMin.outwardDp, 0.01f)

        val mid = resolveTrimGripSpec(76f)
        assertEquals(16f, mid.inwardDp, 0.01f)
        assertEquals(32f, mid.outwardDp, 0.01f)

        val atMax = resolveTrimGripSpec(112f)
        assertTrue(atMax.enabled)
        assertEquals(24f, atMax.inwardDp, 0.01f)
        assertEquals(24f, atMax.outwardDp, 0.01f)

        for (width in listOf(56f, 72f, 80f, 96f, 112f, 120f)) {
            val zone = resolveTrimGripSpec(width)
            assertEquals(48f, zone.inwardDp + zone.outwardDp, 0.01f)
        }
        assertEquals(24f, resolveTrimGripSpec(240f).inwardDp, 0.01f)
    }
}
