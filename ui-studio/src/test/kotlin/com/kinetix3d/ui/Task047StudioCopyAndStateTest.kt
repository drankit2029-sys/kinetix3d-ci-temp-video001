package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** TASK-047 WS-1: dogfooding copy, persistence status and compact landscape scroll polish. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task047StudioCopyAndStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repoRoot: File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("repository root not found from ${System.getProperty("user.dir")}")

    private fun setOverlay(
        kind: PermissionKind,
        stage: PermissionPromptStage,
    ) {
        composeRule.setContent {
            KinetixTheme {
                PermissionGuideOverlay(
                    guideState = remember { mutableStateOf(PermissionGuideState(kind, stage)) },
                    onAllowPermission = {},
                    onOpenAppSettings = {},
                    onDismiss = { _, _ -> },
                )
            }
        }
    }

    @Test
    fun persistence_status_starts_unsaved() {
        val status = StudioStateHolder().persistenceStatusState.value
        assertEquals("unsaved", status)
        assertFalse(status.contains("in-memory demo"))
    }

    @Test
    fun rationale_copy_is_studio_branded() {
        setOverlay(PermissionKind.EXPORT_NOTIFICATIONS, PermissionPromptStage.RATIONALE)
        composeRule.onNodeWithText("Kinetix3D Studio shows export progress", substring = true).assertExists()
        composeRule.onNodeWithText("Kinetix3D shows", substring = true).assertDoesNotExist()
    }

    @Test
    fun permanently_denied_one_ui_steps_exist_at_1_3x_compact_height() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f),
            ) {
                KinetixTheme {
                    Box(Modifier.height(360.dp)) {
                        PermissionGuideOverlay(
                            guideState =
                                remember {
                                    mutableStateOf(
                                        PermissionGuideState(
                                            PermissionKind.EXPORT_NOTIFICATIONS,
                                            PermissionPromptStage.PERMANENTLY_DENIED,
                                        ),
                                    )
                                },
                            onAllowPermission = {},
                            onOpenAppSettings = {},
                            onDismiss = { _, _ -> },
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("2. Tap Notifications (or Permissions → Notifications)").assertExists()
        composeRule.onNodeWithText("4. Return to Kinetix3D Studio").assertExists()
    }

    @Test
    fun hub_copy_drops_sdk_jargon() {
        composeRule.setContent {
            KinetixTheme {
                PermissionCompactStatusRow(
                    PermissionSnapshot(
                        notificationsGranted = false,
                        notificationsApplicable = true,
                        legacyStorageGranted = true,
                        legacyStorageApplicable = false,
                    ),
                )
            }
        }
        composeRule.onNodeWithText("Permissions").assertExists()
        val source =
            File(repoRoot, "ui-studio/src/main/kotlin/com/kinetix3d/ui/PermissionHubComponents.kt")
                .readText(encoding = "utf-8")
        assertTrue(source.contains("System File Picker"))
        assertFalse(source.contains("Photo Picker & SAF"))
        assertTrue(source.contains("Kinetix3D Studio is backgrounded"))
        assertFalse(source.contains("\"Kinetix3D is backgrounded"))
    }
}
