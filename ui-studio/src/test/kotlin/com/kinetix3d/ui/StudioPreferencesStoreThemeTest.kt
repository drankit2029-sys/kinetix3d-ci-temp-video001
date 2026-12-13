package com.kinetix3d.ui

import com.kinetix3d.ui.state.StudioPreferencesBackend
import com.kinetix3d.ui.state.StudioPreferencesStore
import com.kinetix3d.ui.theme.StudioThemeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * TASK-012C §1.5: pure-JVM StudioPreferencesStore coverage with an in-memory backend fake
 * (zero Android framework calls): enum parsing, OBSIDIAN_PRO default, corrupt-key fallback
 * and reduceMotionOverride round-trips.
 */
class StudioPreferencesStoreThemeTest {
    private class InMemoryBackend : StudioPreferencesBackend {
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()

        override fun getString(key: String): String? = strings[key]

        override fun putString(
            key: String,
            value: String,
        ) {
            strings[key] = value
        }

        override fun getBooleanOrNull(key: String): Boolean? = booleans[key]

        override fun putBoolean(
            key: String,
            value: Boolean,
        ) {
            booleans[key] = value
        }

        override fun remove(key: String) {
            strings.remove(key)
            booleans.remove(key)
        }
    }

    private fun newStore(backend: InMemoryBackend = InMemoryBackend()) =
        StudioPreferencesStore(backend, Dispatchers.Unconfined)

    @Test
    fun `theme enum parsing maps every storage key`() {
        assertEquals(StudioThemeId.OBSIDIAN_PRO, StudioThemeId.fromStorageKey("obsidian_pro"))
        assertEquals(StudioThemeId.GRAPHITE_MONO, StudioThemeId.fromStorageKey("graphite_mono"))
        assertEquals(StudioThemeId.CINEMA_TUNGSTEN, StudioThemeId.fromStorageKey("cinema_tungsten"))
        assertEquals(StudioThemeId.OBSIDIAN_PRO, StudioThemeId.fromStorageKey(null))
        assertEquals(3, StudioThemeId.entries.size)
    }

    @Test
    fun `default theme is obsidian pro when unset`() =
        runBlocking {
            val store = newStore()
            assertEquals(StudioThemeId.OBSIDIAN_PRO, store.loadThemeId())
            assertNull(store.loadReduceMotionOverride())
        }

    @Test
    fun `corrupt theme key falls back to obsidian pro`() =
        runBlocking {
            val backend = InMemoryBackend()
            backend.strings[StudioPreferencesStore.KEY_THEME_ID] = "not_a_theme"
            assertEquals(StudioThemeId.OBSIDIAN_PRO, newStore(backend).loadThemeId())
            backend.strings[StudioPreferencesStore.KEY_THEME_ID] = ""
            assertEquals(StudioThemeId.OBSIDIAN_PRO, newStore(backend).loadThemeId())
        }

    @Test
    fun `theme and reduce motion override round trip`() =
        runBlocking {
            val backend = InMemoryBackend()
            val store = newStore(backend)

            store.setTheme(StudioThemeId.CINEMA_TUNGSTEN)
            assertEquals(StudioThemeId.CINEMA_TUNGSTEN, store.loadThemeId())
            assertEquals("cinema_tungsten", backend.strings[StudioPreferencesStore.KEY_THEME_ID])

            store.setReduceMotionOverride(true)
            assertEquals(true, store.loadReduceMotionOverride())
            store.setReduceMotionOverride(false)
            assertEquals(false, store.loadReduceMotionOverride())
            store.setReduceMotionOverride(null)
            assertNull(store.loadReduceMotionOverride())
            assertEquals(false, backend.booleans.containsKey(StudioPreferencesStore.KEY_REDUCE_MOTION))
        }
}
