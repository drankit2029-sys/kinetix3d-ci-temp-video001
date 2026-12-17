package com.kinetix3d.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-040 WS-2: StarterTemplateGallerySheet hidden-sheet accessibility
 * exclusion (clearAndSetSemantics) and cancellation-safe kpreset IO
 * (runCancellableIo).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h915dp-420dpi")
class Task040SheetA11yAndCancellableIoTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val templateCount = StarterTemplateCatalog.ALL.size

    private fun assertSheetExcluded() {
        composeRule.onNodeWithText("Starter Templates").assertDoesNotExist()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(0)
    }

    private fun assertSheetExposed() {
        composeRule.onNodeWithText("Starter Templates").assertExists()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(templateCount)
    }

    // ---- StarterTemplateGallerySheet hidden-sheet a11y exclusion ----

    @Test
    fun `hidden sheet excludes header and template buttons from semantics`() {
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(visible = false, onSelectTemplate = {}, onDismiss = {})
            }
        }
        assertSheetExcluded()
    }

    @Test
    fun `visible sheet exposes header and template buttons`() {
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(visible = true, onSelectTemplate = {}, onDismiss = {})
            }
        }
        assertSheetExposed()
    }

    @Test
    fun `state toggle restores semantics when shown and re-clears on dismiss`() {
        val visible = mutableStateOf(false)
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(
                    visibleState = visible,
                    onSelectTemplate = {},
                    onDismiss = { visible.value = false },
                )
            }
        }
        composeRule.waitForIdle()
        assertSheetExcluded()

        composeRule.runOnIdle { visible.value = true }
        composeRule.waitForIdle()
        assertSheetExposed()

        composeRule.runOnIdle { visible.value = false }
        composeRule.waitForIdle()
        assertSheetExcluded()
    }

    // ---- runCancellableIo: cancellation/error propagation ----

    @Test
    fun `runCancellableIo rethrows CancellationException`() {
        runBlocking {
            val outcome =
                runCatching {
                    runCancellableIo<Unit> { throw CancellationException("task040-cancel") }
                }
            assertTrue(
                outcome.exceptionOrNull() is CancellationException,
                "outcome=${outcome.exceptionOrNull()}",
            )
        }
    }

    @Test
    fun `runCancellableIo rethrows Error`() {
        val oom =
            assertFailsWith<OutOfMemoryError> {
                runBlocking {
                    runCancellableIo<Unit> { throw OutOfMemoryError("task040-oom") }
                }
            }
        assertEquals("task040-oom", oom.message)
    }

    @Test
    fun `runCancellableIo returns null on IOException and passes through success`() {
        runBlocking {
            assertNull(runCancellableIo<Int> { throw IOException("task040-io") })
            assertEquals(7, runCancellableIo { 7 })
        }
    }
}
