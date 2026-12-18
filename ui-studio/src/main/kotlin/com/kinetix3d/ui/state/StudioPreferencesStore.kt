package com.kinetix3d.ui.state

import android.content.SharedPreferences
import com.kinetix3d.ui.theme.StudioThemeId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TASK-012C: pure-JVM testable persistence seam. The Android runtime implementation is
 * [SharedPreferencesBackend]; StudioPreferencesStoreThemeTest injects an in-memory fake so
 * every parsing / round-trip test runs with zero Android framework calls.
 */
internal interface StudioPreferencesBackend {
    fun getString(key: String): String?

    fun putString(
        key: String,
        value: String,
    )

    fun getBooleanOrNull(key: String): Boolean?

    fun putBoolean(
        key: String,
        value: Boolean,
    )

    fun remove(key: String)
}

internal class SharedPreferencesBackend(
    private val prefs: SharedPreferences,
) : StudioPreferencesBackend {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(
        key: String,
        value: String,
    ) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getBooleanOrNull(key: String): Boolean? =
        if (prefs.contains(key)) prefs.getBoolean(key, false) else null

    override fun putBoolean(
        key: String,
        value: Boolean,
    ) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * TASK-012C: StrictMode-safe theme / reduce-motion persistence. Every disk read and write is
 * dispatched onto [ioDispatcher] (defaults to [Dispatchers.IO]) so SharedPreferences is never
 * touched on Dispatchers.Main.
 *
 * - [KEY_THEME_ID] stores a [StudioThemeId.storageKey]; absent/corrupt values fall back to
 *   [StudioThemeId.OBSIDIAN_PRO].
 * - [KEY_REDUCE_MOTION] absent = follow OS, present = explicit override (true/false).
 *
 * The constructor is internal because the backend seam is internal; production code obtains
 * the store via [create] (tests in this module use the constructor directly with a fake).
 */
class StudioPreferencesStore internal constructor(
    private val backend: StudioPreferencesBackend,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val KEY_THEME_ID = "studio_theme_id"
        const val KEY_REDUCE_MOTION = "reduce_motion_override"
        const val KEY_LARGE_TOUCH_TARGETS = "large_touch_targets"

        /** Production entry point with the Android SharedPreferences backend. */
        fun create(prefs: SharedPreferences): StudioPreferencesStore =
            StudioPreferencesStore(SharedPreferencesBackend(prefs), Dispatchers.IO)
    }

    /** Synchronous parse of the persisted theme id (IO-context / test use only). */
    internal fun readThemeId(): StudioThemeId = StudioThemeId.fromStorageKey(backend.getString(KEY_THEME_ID))

    /** Synchronous parse of the persisted override (null = follow OS; IO-context / test use). */
    internal fun readReduceMotionOverride(): Boolean? = backend.getBooleanOrNull(KEY_REDUCE_MOTION)

    /** Synchronous parse of the persisted accessibility opt-in (default false). */
    internal fun readLargeTouchTargets(): Boolean = backend.getBooleanOrNull(KEY_LARGE_TOUCH_TARGETS) ?: false

    suspend fun loadThemeId(): StudioThemeId = withContext(ioDispatcher) { readThemeId() }

    suspend fun loadReduceMotionOverride(): Boolean? = withContext(ioDispatcher) { readReduceMotionOverride() }

    suspend fun setTheme(id: StudioThemeId) =
        withContext(ioDispatcher) {
            backend.putString(KEY_THEME_ID, id.storageKey)
        }

    suspend fun setReduceMotionOverride(override: Boolean?) =
        withContext(ioDispatcher) {
            if (override == null) {
                backend.remove(KEY_REDUCE_MOTION)
            } else {
                backend.putBoolean(KEY_REDUCE_MOTION, override)
            }
        }

    suspend fun loadLargeTouchTargets(): Boolean = withContext(ioDispatcher) { readLargeTouchTargets() }

    suspend fun setLargeTouchTargets(enabled: Boolean) =
        withContext(ioDispatcher) {
            backend.putBoolean(KEY_LARGE_TOUCH_TARGETS, enabled)
        }
}
