/*
 * Kinetix3D Studio — :ui-studio
 * Phase 7B offline-first / local-LAN P2P privacy & diagnostics sheet.
 *
 * Presents Kinetix3D Studio's offline-first Play Store Data Safety
 * commitments in an Obsidian bottom sheet. Hosted via StudioBottomSheet
 * (never stock Material3 AlertDialog), vertically scrollable, with
 * >= 44.dp touch targets.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay

private data class PrivacyCommitment(
    val title: String,
    val body: String,
)

private val PrivacyCommitments =
    listOf(
        PrivacyCommitment(
            title = "Local LAN P2P Only (Zero Cloud)",
            body =
                "INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE, and " +
                    "CHANGE_WIFI_MULTICAST_STATE are used strictly for user-initiated " +
                    "local-network peer discovery (mDNS/NSD) and .kproj delta transfers. " +
                    "Public internet hosts are blocked; there is no telemetry, analytics, " +
                    "or external cloud upload.",
        ),
        PrivacyCommitment(
            title = "100% On-Device Processing",
            body =
                "Video decoding, GPU effects, 3D staging, audio mixing, beat detection, " +
                    "and export run strictly on-device.",
        ),
        PrivacyCommitment(
            title = "User-Controlled Diagnostics",
            body =
                "Diagnostic .zip reports are generated only when you explicitly tap " +
                    "\"Share PII-Redacted Diagnostics\" and are automatically scrubbed of " +
                    "file paths, media filenames, emails, IPv4 addresses, and tokens " +
                    "via DiagnosticPiiRedactor before sharing.",
        ),
    )

@Composable
fun PrivacyComplianceSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    onShareDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalKinetixColors.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    var diagnosticsFeedback by remember { mutableStateOf<String?>(null) }
    var diagnosticsNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(diagnosticsFeedback, diagnosticsNonce) {
        if (diagnosticsFeedback != null) {
            delay(2_000L)
            diagnosticsFeedback = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { diagnosticsFeedback = null }
    }
    StudioBottomSheet(
        show = visible,
        onDismiss = onDismiss,
        title = "Privacy & Data Safety",
        maxHeightFraction = if (screenHeightDp < 480) 0.75f else 0.55f,
    ) {
        val bodyFraction = if (screenHeightDp < 480) 0.65f else 0.48f
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .heightIn(max = minOf(360.dp, (screenHeightDp * bodyFraction).dp))
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text =
                    "Kinetix3D Studio is offline-first. Your media, presets, and project " +
                        "files stay on this device unless you explicitly share them or " +
                        "start a local Wi-Fi/LAN sync.",
                color = colors.inkSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            PrivacyCommitments.forEach { commitment ->
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(colors.surfaceElevated, RoundedCornerShape(StudioShapeTokens.radiusMd))
                            .padding(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = commitment.title,
                            color = colors.inkPrimary,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = commitment.body,
                            color = colors.inkSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            ObsidianPillBadge(text = "LAN P2P ONLY", statusColor = colors.accentPrimary)
            diagnosticsFeedback?.let { feedback ->
                Text(
                    text = feedback,
                    color = colors.accentPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        onShareDiagnostics()
                        diagnosticsFeedback = "Preparing redacted diagnostics…"
                        diagnosticsNonce++
                    },
                    modifier = Modifier.widthIn(min = 96.dp).defaultMinSize(minHeight = 48.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.onAccent,
                        ),
                ) {
                    Text(
                        text = "Share PII-Redacted Diagnostics",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.widthIn(min = 96.dp).defaultMinSize(minHeight = 48.dp),
                    border = BorderStroke(1.dp, colors.dividerHairline),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceControl,
                            contentColor = colors.inkPrimary,
                        ),
                ) {
                    Text(text = "Close", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
