package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.ui.sync.DeltaBundleSummary
import com.kinetix3d.ui.sync.LanSyncAndDeltaPanel
import com.kinetix3d.ui.sync.LanSyncUiPhase
import com.kinetix3d.ui.sync.LanSyncUiState
import com.kinetix3d.ui.sync.PeerSummary
import com.kinetix3d.ui.theme.KinetixTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task062UiSmokeAndroidTest {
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
                val dir = context.filesDir.resolve("wave_062_out").apply { mkdirs() }
                dir.resolve("wave_ui_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val summary =
        DeltaBundleSummary(
            projectId = "demo",
            baseHashHex = "a".repeat(64),
            targetHashHex = "b".repeat(64),
            fullProjectBytes = 64 * 1024,
            deltaWireBytes = 4 * 1024,
            changedEntityCount = 7,
            isNoOp = false,
        )

    private val peer = PeerSummary(peerId = "peer-1", displayName = "Editing Rig", paired = true)

    @Test
    fun lan_sync_panel_mounts_and_shows_delta() {
        rule.setContent {
            KinetixTheme {
                LanSyncAndDeltaPanel(
                    state =
                        LanSyncUiState(
                            phase = LanSyncUiPhase.OFFER_PENDING,
                            peers = listOf(peer),
                            activePeerId = peer.peerId,
                            deltaSummary = summary,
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
        rule.onNodeWithTag("lan_sync_phase_badge").assertIsDisplayed()
        rule.onNodeWithTag("lan_sync_delta_summary").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("lan_sync_transport_note").performScrollTo().assertIsDisplayed()
        verifiedChecks += "lan_sync_panel_mounts_and_shows_delta"
    }

    @Test
    fun lan_sync_touch_target_opt_in() {
        var largeTargets by mutableStateOf(false)
        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.0f),
            ) {
                KinetixTheme(largeTouchTargets = largeTargets) {
                    LanSyncAndDeltaPanel(
                        state = LanSyncUiState(peers = listOf(peer), activePeerId = peer.peerId),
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
        }
        rule.onNodeWithTag("lan_sync_generate_delta_button").performScrollTo().assertHeightIsEqualTo(32.dp)
        rule.onNodeWithTag("lan_sync_send_delta_button").performScrollTo().assertHeightIsEqualTo(32.dp)
        rule.runOnIdle { largeTargets = true }
        for (tag in listOf("lan_sync_generate_delta_button", "lan_sync_send_delta_button")) {
            rule
                .onNodeWithTag(tag)
                .performScrollTo()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        verifiedChecks += "lan_sync_touch_target_opt_in"
    }

    @Test
    fun lan_sync_two_tap_disconnect_and_pairing() {
        var state by
            mutableStateOf(
                LanSyncUiState(peers = listOf(peer), activePeerId = peer.peerId, deltaSummary = summary),
            )
        var disconnected = 0
        var paired = 0
        rule.setContent {
            KinetixTheme {
                LanSyncAndDeltaPanel(
                    state = state,
                    onPairingCodeChange = { state = state.copy(pairingCode = it) },
                    onSelectPeer = { state = state.copy(activePeerId = it) },
                    onStartPairing = { paired++ },
                    onSendDelta = {},
                    onGenerateDelta = {},
                    onDisconnectPeer = { disconnected++ },
                    onResetPairing = {},
                )
            }
        }
        rule.onNodeWithTag("lan_sync_pairing_code_input").performScrollTo().performTextInput("12ab3456")
        rule.waitForIdle()
        assertEquals("123456", state.pairingCode)
        rule.onNodeWithTag("lan_sync_pair_button").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, paired)
        rule.onNodeWithTag("lan_sync_disconnect_button").performScrollTo().performClick()
        rule.onNodeWithTag("lan_sync_disconnect_confirm_button").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, disconnected)
        verifiedChecks += "lan_sync_two_tap_disconnect_and_pairing"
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
