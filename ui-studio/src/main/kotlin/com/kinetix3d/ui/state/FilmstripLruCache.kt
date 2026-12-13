/*
 * Kinetix3D Studio — :ui-studio
 * TASK-012C: bounded filmstrip tile cache.
 *
 * Byte accounting, synchronized LRU eviction and onTrimMemory live in the pure-Kotlin
 * FilmstripByteLruStore so JVM tests never need android.util.LruCache or Robolectric;
 * FilmstripLruCache only adds the Android Bitmap -> RGB_565 ImageBitmap tile path.
 */

package com.kinetix3d.ui.state

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** Identity of one filmstrip tile: the source asset path plus the evenly spaced bucket index. */
data class FilmstripTileKey(
    val sourcePath: String,
    val bucketIndex: Int,
)

/**
 * Pure-Kotlin, synchronized LRU store with strict byte accounting.
 *
 * [map] is a LinkedHashMap in access order, so [get] promotes an entry and eviction always
 * removes the least recently used tile first. Every mutation happens under [lock].
 */
internal class FilmstripByteLruStore<T>(
    val maxBytes: Int = FilmstripLruCache.MAX_CACHE_BYTES,
) {
    internal data class Entry<T>(
        val value: T,
        val byteCount: Int,
    )

    private val lock = Any()
    private val map = LinkedHashMap<FilmstripTileKey, Entry<T>>(16, 0.75f, true)
    private var currentBytes: Int = 0

    fun get(key: FilmstripTileKey): T? =
        synchronized(lock) {
            map[key]?.value
        }

    fun put(
        key: FilmstripTileKey,
        value: T,
        byteCount: Int,
    ): T {
        val safeBytes = byteCount.coerceAtLeast(1)
        synchronized(lock) {
            map.remove(key)?.let { prev -> currentBytes -= prev.byteCount }
            if (safeBytes <= maxBytes) {
                map[key] = Entry(value, safeBytes)
                currentBytes += safeBytes
                trimToSizeLocked(maxBytes)
            }
        }
        return value
    }

    fun onTrimMemory(level: Int) {
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            evictAll()
        }
    }

    fun evictAll() {
        synchronized(lock) {
            map.clear()
            currentBytes = 0
        }
    }

    fun sizeBytes(): Int = synchronized(lock) { currentBytes }

    fun entryCount(): Int = synchronized(lock) { map.size }

    private fun trimToSizeLocked(limitBytes: Int) {
        val it = map.entries.iterator()
        while (currentBytes > limitBytes && it.hasNext()) {
            val eldest = it.next()
            currentBytes -= eldest.value.byteCount
            it.remove()
        }
        if (currentBytes < 0) currentBytes = 0
    }

    companion object {
        // Matches android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW without Android SDK coupling
        const val TRIM_MEMORY_RUNNING_LOW = 10
    }
}

/**
 * Filmstrip tile cache: 96×54 px RGB_565 tiles (10,368 B each) capped at a strict 12 MB ceiling.
 *
 * [putBitmap] bounds every incoming frame to the tile size and RGB_565, so intermediate
 * ARGB_8888 frames never stay resident. [onTrimMemory] and [evictForLowRamExport] drop all tiles.
 */
class FilmstripLruCache(
    val maxBytes: Int = MAX_CACHE_BYTES,
) {
    private val store = FilmstripByteLruStore<ImageBitmap>(maxBytes)

    fun get(
        sourcePath: String,
        bucketIndex: Int,
    ): ImageBitmap? = store.get(FilmstripTileKey(sourcePath, bucketIndex))

    fun putBitmap(
        sourcePath: String,
        bucketIndex: Int,
        bitmap: Bitmap,
    ): ImageBitmap {
        val scaled = ensureBoundedRgb565(bitmap)
        val byteCount = scaled.allocationByteCount.coerceAtLeast(TILE_ESTIMATED_BYTES)
        return store.put(FilmstripTileKey(sourcePath, bucketIndex), scaled.asImageBitmap(), byteCount)
    }

    fun onTrimMemory(level: Int) = store.onTrimMemory(level)

    fun evictForLowRamExport() = store.evictAll()

    fun sizeBytes(): Int = store.sizeBytes()

    fun entryCount(): Int = store.entryCount()

    companion object {
        const val TILE_WIDTH_PX = 96
        const val TILE_HEIGHT_PX = 54
        const val BYTES_PER_PIXEL_RGB_565 = 2
        const val TILE_ESTIMATED_BYTES = TILE_WIDTH_PX * TILE_HEIGHT_PX * BYTES_PER_PIXEL_RGB_565 // 10,368 B
        const val MAX_CACHE_BYTES = 12 * 1024 * 1024 // 12 MB strict ceiling

        fun ensureBoundedRgb565(src: Bitmap): Bitmap {
            val needsScale = src.width > TILE_WIDTH_PX || src.height > TILE_HEIGHT_PX
            val scaled =
                if (needsScale) {
                    Bitmap.createScaledBitmap(src, TILE_WIDTH_PX, TILE_HEIGHT_PX, true)
                } else {
                    src
                }
            if (scaled.config == Bitmap.Config.RGB_565) {
                return scaled
            }
            val converted = scaled.copy(Bitmap.Config.RGB_565, false)
            if (converted != null) {
                if (scaled !== src) scaled.recycle()
                return converted
            }
            return scaled
        }
    }
}
