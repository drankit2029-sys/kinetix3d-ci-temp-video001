/*
 * Kinetix3D Studio — :ui-studio
 * Phase 7B 100% offline privacy & diagnostics sheet.
 *
 * Presents Kinetix3D Studio's offline-first Play Store Data Safety
 * commitments in an Obsidian bottom sheet. Hosted via StudioBottomSheet
 * (never stock Material3 AlertDialog), vertically scrollable, with
 * >= 44.dp touch targets.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioShapeTokens

private data class PrivacyCommitment(
    val title: String,
    val body: String,
)

private val PrivacyCommitments =
    listOf(
        PrivacyCommitment(
            title = "Zero Network Permissions",
            body =
                "No INTERNET or ACCESS_NETWORK_STATE permission is requested. " +
                    "There are no analytics, tracking SDKs, or background cloud uploads.",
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
                        "files stay on this device unless you explicitly share them.",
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
                        )
                        Text(
                            text = commitment.body,
                            color = colors.inkSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            ObsidianPillBadge(text = "NO NETWORK PERMISSIONS", statusColor = colors.accentPrimary)
            Button(
                onClick = onShareDiagnostics,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp),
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
                )
            }
        }
    }
}
