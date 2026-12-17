package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import kotlin.math.round

/**
 * TASK-040 AVD UI smoke (API <= 36 only): StarterTemplateGallerySheet excludes
 * its header and Use Template buttons from the semantics tree while hidden,
 * restores them when shown and re-clears them on dismiss, and runCancellableIo
 * rethrows structured cancellation while still returning null on ordinary IO
 * failure. The failure-aware TestWatcher writes
 * files/task040_out/task040_ui_metrics.json.
 */
@RunWith(AndroidJUnit4::class)
class Task040UiSmokeAndroidTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task040_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task040_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun assertSheetExcluded() {
        composeRule.onNodeWithText("Starter Templates").assertDoesNotExist()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(0)
    }

    private fun assertSheetExposed() {
        composeRule.onNodeWithText("Starter Templates").assertExists()
        composeRule.onAllNodesWithText("Use Template").assertCountEquals(StarterTemplateCatalog.ALL.size)
    }

    @Test
    fun hiddenSheetClearsAccessibilitySemantics() {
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
        verifiedChecks += "hidden_sheet_clears_a11y"
    }

    @Test
    fun visibleSheetExposesAccessibilitySemantics() {
        composeRule.setContent {
            KinetixTheme {
                StarterTemplateGallerySheet(visible = true, onSelectTemplate = {}, onDismiss = {})
            }
        }
        assertSheetExposed()
        verifiedChecks += "visible_sheet_exposes_a11y"
    }

    @Test
    fun runCancellableIoRethrowsCancellation() {
        runBlocking {
            val outcome =
                runCatching {
                    runCancellableIo<Unit> { throw CancellationException("task040-cancel") }
                }
            assertTrue(
                "CancellationException must propagate, got ${outcome.exceptionOrNull()}",
                outcome.exceptionOrNull() is CancellationException,
            )
            val ioResult = runCancellableIo<Int> { throw IOException("io") }
            assertEquals("ordinary IO failure still maps to null", null, ioResult)
            assertEquals("success values pass through", 7, runCancellableIo { 7 })
        }
        verifiedChecks += "cancellable_io_rethrows"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
