package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.sync.LanSyncAndDeltaPanel
import com.kinetix3d.ui.sync.LanSyncUiState
import com.kinetix3d.ui.sync.PeerSummary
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

@RunWith(AndroidJUnit4::class)
class Task062bUiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_062b_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun privacy_sheet_shows_local_lan_p2p_copy() {
        rule.setContent {
            KinetixTheme {
                PrivacyComplianceSheet(visible = true, onDismiss = {}, onShareDiagnostics = {})
            }
        }
        rule.onNodeWithText("Local LAN P2P Only (Zero Cloud)").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("LAN P2P ONLY").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Zero Network Permissions").assertDoesNotExist()
        verifiedChecks += "privacy_sheet_shows_local_lan_p2p_copy"
    }

    @Test
    fun privacy_sheet_controls_meet_48dp() {
        rule.setContent {
            KinetixTheme {
                PrivacyComplianceSheet(visible = true, onDismiss = {}, onShareDiagnostics = {})
            }
        }
        rule.onNodeWithText("Share PII-Redacted Diagnostics").performScrollTo().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithText("Close").performScrollTo().assertHeightIsAtLeast(48.dp)
        verifiedChecks += "privacy_sheet_controls_meet_48dp"
    }

    @Test
    fun lan_sync_panel_renders_lan_peer_and_note() {
        rule.setContent {
            KinetixTheme {
                LanSyncAndDeltaPanel(
                    state =
                        LanSyncUiState(
                            peers =
                                listOf(
                                    PeerSummary(
                                        peerId = "peer-1",
                                        displayName = "Studio Tablet",
                                        paired = false,
                                        transportLabel = "LAN Wi-Fi",
                                    ),
                                ),
                        ),
                    onPairingCodeChange = {},
                    onSelectPeer = {},
                    onStartPairing = {},
                    onSendDelta = {},
                    onGenerateDelta = {},
                    onDisconnectPeer = {},
                    onResetPairing = {},
                )
            }
        }
        rule.onNodeWithText("Studio Tablet").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("lan_sync_transport_note").performScrollTo().assertIsDisplayed()
        rule
            .onNodeWithText("Local Wi-Fi/LAN P2P active on private subnets only (zero cloud traffic).")
            .performScrollTo()
            .assertIsDisplayed()
        verifiedChecks += "lan_sync_panel_renders_lan_peer_and_note"
    }

    @Test
    fun ui_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        verifiedChecks += "ui_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
