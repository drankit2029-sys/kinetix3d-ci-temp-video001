package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-047 WS-1: dedicated Wave-047 UI smoke (Compose-rule only, no UI-test-framework deps).
 * Verifies Studio-branded permission copy, One UI permanently-denied steps at
 * 1.3x font scale, Permissions hub consumer copy, and the 380 MB PSS ceiling.
 */
@RunWith(AndroidJUnit4::class)
class Task047UiSmokeAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = context.filesDir.resolve("wave_047_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun rationale_copy_is_studio_branded() {
        rule.setContent {
            KinetixTheme {
                PermissionGuideOverlay(
                    guideState =
                        remember {
                            mutableStateOf(
                                PermissionGuideState(
                                    PermissionKind.EXPORT_NOTIFICATIONS,
                                    PermissionPromptStage.RATIONALE,
                                ),
                            )
                        },
                    onAllowPermission = {},
                    onOpenAppSettings = {},
                    onDismiss = { _, _ -> },
                )
            }
        }
        rule.onNodeWithText("Kinetix3D Studio shows export progress", substring = true).assertExists()
        rule.onNodeWithText("Kinetix3D shows", substring = true).assertDoesNotExist()
        verifiedChecks += "rationale_copy_is_studio_branded"
    }

    @Test
    fun permanently_denied_steps_scroll_at_1_3x() {
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f),
            ) {
                KinetixTheme {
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
        rule
            .onNodeWithText("2. Tap Notifications (or Permissions → Notifications)")
            .performScrollTo()
            .assertExists()
        rule
            .onNodeWithText("4. Return to Kinetix3D Studio")
            .performScrollTo()
            .assertExists()
        rule
            .onNodeWithText("2. Tap Notifications (or Permissions → Notifications)")
            .performTouchInput { swipeUp() }
        verifiedChecks += "permanently_denied_steps_scroll_at_1_3x"
    }

    @Test
    fun permissions_hub_copy_is_consumer_friendly() {
        val snapshot =
            PermissionSnapshot(
                notificationsGranted = false,
                notificationsApplicable = true,
                legacyStorageGranted = true,
                legacyStorageApplicable = false,
            )
        rule.setContent {
            KinetixTheme {
                val holder =
                    remember {
                        StudioStateHolder(demoProjectState()).apply {
                            showPermissionsHubState.value =
                                true
                        }
                    }
                PermissionsHubDialog(
                    holder = holder,
                    permissionSnapshotState = remember { mutableStateOf(snapshot) },
                )
                PermissionCompactStatusRow(snapshot)
            }
        }
        rule.onNodeWithText("System File Picker").assertExists()
        rule.onNodeWithText("Android 13+", substring = true).assertExists()
        rule.onNodeWithText("Kinetix3D Studio is backgrounded", substring = true).assertExists()
        verifiedChecks += "permissions_hub_copy_is_consumer_friendly"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue("PSS ${info.totalPss} KB outside (0, 380 MB)", info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
