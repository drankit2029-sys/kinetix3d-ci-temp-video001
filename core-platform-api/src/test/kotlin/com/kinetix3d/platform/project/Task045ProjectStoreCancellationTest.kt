package com.kinetix3d.platform.project

import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.InMemoryWalJournal
import com.kinetix3d.model.ProjectState
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** TASK-045 WS-1: cancellation-transparent project loads. */
class Task045ProjectStoreCancellationTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun state(): ProjectState =
        ProjectState(
            projectId = "demo",
            settings = settings,
            compositions =
                persistentMapOf(
                    "main" to CompositionGraph(compositionId = "main", name = "Main", settings = settings),
                ),
            activeCompId = "main",
        )

    private fun withTempDir(block: suspend (File) -> Unit) =
        runBlocking {
            val directory = Files.createTempDirectory("kproj-cancel").toFile()
            try {
                block(directory)
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun `executeLoad rethrows cancellation and errors without onCorrupt`() {
        var corruptCalls = 0
        assertFailsWith<CancellationException> {
            ProjectStoreLoadPolicy.executeLoad<Unit>(
                load = { throw CancellationException("cancel") },
                onCorrupt = { corruptCalls++ },
            )
        }
        assertFailsWith<OutOfMemoryError> {
            ProjectStoreLoadPolicy.executeLoad<Unit>(
                load = { throw OutOfMemoryError("oom") },
                onCorrupt = { corruptCalls++ },
            )
        }
        assertEquals(0, corruptCalls)
        assertEquals(7, ProjectStoreLoadPolicy.executeLoad(load = { 7 }, onCorrupt = { -1 }))
        val recovered =
            ProjectStoreLoadPolicy.executeLoad<Int>(
                load = { throw IllegalArgumentException("bad") },
                onCorrupt = { -1 },
            )
        assertEquals(-1, recovered)
    }

    @Test
    fun `pre cancelled job preserves the kproj snapshot`() =
        withTempDir { directory ->
            val store = ProjectStore(directory, InMemoryWalJournal(), "demo")
            store.save(state())
            val job = Job().apply { cancel() }
            assertFailsWith<CancellationException> {
                runBlocking {
                    withContext(job + Dispatchers.IO) { store.loadResult() }
                }
            }
            assertTrue(File(directory, "demo.kproj").isFile)
            assertFalse(File(directory, "demo.kproj.corrupt").exists())
        }

    @Test
    fun `corrupt snapshot is renamed aside and valid snapshot loads`() =
        withTempDir { directory ->
            val store = ProjectStore(directory, InMemoryWalJournal(), "demo")
            File(directory, "demo.kproj").writeText("not a project file")
            assertIs<LoadResult.Corrupt>(store.loadResult())
            assertTrue(File(directory, "demo.kproj.corrupt").isFile)
            assertFalse(File(directory, "demo.kproj").exists())
            val saved = state()
            store.save(saved)
            val loaded = assertIs<LoadResult.Loaded>(store.loadResult())
            assertEquals(saved, loaded.state)
        }
}
