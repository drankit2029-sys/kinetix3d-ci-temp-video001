package com.kinetix3d.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertNotNull

/** TASK-043 WS-2: Low-RAM export progress is NaN/Infinity-safe and the cancel banner survives restoration. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043LowRamExportProgressTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var hostActivity: ComponentActivity? = null

    private fun Context.unwrapActivity(): ComponentActivity? =
        when (this) {
            is ComponentActivity -> this
            is ContextWrapper -> baseContext.unwrapActivity()
            else -> null
        }

    @Composable
    private fun Screen(flow: MutableStateFlow<ExportState>) {
        KinetixTheme {
            hostActivity = LocalContext.current.unwrapActivity()
            LowRamExportProgressScreen(exportStateFlow = flow, onCancel = {})
        }
    }

    @Test
    fun `running with NaN progress renders zero percent without crashing`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = Float.NaN))
        composeRule.setContent { Screen(flow) }
        composeRule.onNodeWithText("0%").assertExists()
    }

    @Test
    fun `running with positive infinity progress renders zero percent without crashing`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = Float.POSITIVE_INFINITY))
        composeRule.setContent { Screen(flow) }
        composeRule.onNodeWithText("0%").assertExists()
    }

    @Test
    fun `running with 0_65 progress renders 65 percent`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.65f))
        composeRule.setContent { Screen(flow) }
        composeRule.onNodeWithText("65%").assertExists()
    }

    @Test
    fun `state restoration preserves the cancel confirmation banner`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        val restore = StateRestorationTester(composeRule)
        restore.setContent { Screen(flow) }
        composeRule.runOnUiThread {
            assertNotNull(hostActivity).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithText("Cancel this export?").assertExists()

        restore.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("Cancel this export?").assertExists()
    }

    @Test
    fun `cancel confirmation banner clears when the export finishes`() {
        val flow = MutableStateFlow<ExportState>(ExportState.Running(progress = 0.4f))
        composeRule.setContent { Screen(flow) }
        composeRule.runOnUiThread {
            assertNotNull(hostActivity).onBackPressedDispatcher.onBackPressed()
        }
        composeRule.onNodeWithText("Cancel this export?").assertExists()

        composeRule.runOnIdle { flow.value = ExportState.Success(uri = "content://out.mp4", frames = 12) }

        composeRule.onNodeWithText("Cancel this export?").assertDoesNotExist()
    }
}
