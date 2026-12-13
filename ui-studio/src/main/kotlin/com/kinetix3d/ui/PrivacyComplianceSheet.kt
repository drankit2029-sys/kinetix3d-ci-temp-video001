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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianPillBadge
import com.kinetix3d.ui.theme.StudioBottomSheet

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
    StudioBottomSheet(
        show = visible,
        onDismiss = onDismiss,
        title = "Privacy & Data Safety",
    ) {
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text =
                    "Kinetix3D Studio is offline-first. Your media, presets, and project " +
                        "files stay on this device unless you explicitly share them.",
                color = LocalKinetixColors.current.inkSecondary,
                fontSize = 12.sp,
            )
            PrivacyCommitments.forEach { commitment ->
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(8.dp))
                            .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = commitment.title,
                            color = LocalKinetixColors.current.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = commitment.body,
                            color = LocalKinetixColors.current.inkSecondary,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            ObsidianPillBadge(text = "NO NETWORK PERMISSIONS", statusColor = LocalKinetixColors.current.accentPrimary)
            Button(
                onClick = onShareDiagnostics,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = LocalKinetixColors.current.accentPrimary,
                        contentColor = LocalKinetixColors.current.onAccent,
                    ),
            ) {
                Text(text = "Share PII-Redacted Diagnostics", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
