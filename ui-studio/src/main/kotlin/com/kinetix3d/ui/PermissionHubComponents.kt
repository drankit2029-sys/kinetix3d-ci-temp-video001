/*
 * Kinetix3D Studio — :ui-studio
 * Permissions & Restrictions hub components extracted from
 * StudioDialogOverlayHost.kt (zero behavior change).
 */

package com.kinetix3d.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioDialog

@Composable
internal fun PermissionStatusPill(
    text: String,
    color: Color,
) {
    Box(
        modifier =
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(color.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionCompactStatusRow(snapshot: PermissionSnapshot) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Permissions",
            color = LocalKinetixColors.current.inkSecondary,
            fontSize = 11.sp,
        )
        PermissionStatusPill(
            text =
                if (snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS)) {
                    "Notifications OK"
                } else {
                    "Notifications off"
                },
            color =
                if (snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS)) {
                    LocalKinetixColors.current.semanticSuccess
                } else {
                    LocalKinetixColors.current.semanticWarn
                },
        )
        PermissionStatusPill(
            text =
                if (snapshot.isGranted(PermissionKind.LEGACY_STORAGE)) {
                    "Storage OK"
                } else {
                    "Storage off"
                },
            color =
                if (snapshot.isGranted(PermissionKind.LEGACY_STORAGE)) {
                    LocalKinetixColors.current.semanticSuccess
                } else {
                    LocalKinetixColors.current.semanticWarn
                },
        )
    }
}

@Composable
internal fun PermissionHubStatusCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    applicable: Boolean,
    onGrant: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            PermissionStatusPill(
                text =
                    when {
                        !applicable -> "N/A"
                        granted -> "Granted"
                        else -> "Not granted"
                    },
                color =
                    when {
                        !applicable -> LocalKinetixColors.current.inkSecondary
                        granted -> LocalKinetixColors.current.semanticSuccess
                        else -> LocalKinetixColors.current.semanticWarn
                    },
            )
        }
        Text(
            text = subtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        if (applicable && !granted) {
            TextButton(
                onClick = onGrant,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text("Grant", color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun PermissionHubInfoCard(
    title: String,
    body: String,
    statusText: String,
    statusColor: Color,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            PermissionStatusPill(text = statusText, color = statusColor)
        }
        Text(
            text = body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text(actionLabel, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun PermissionsHubDialog(
    holder: StudioStateHolder,
    permissionSnapshotState: State<PermissionSnapshot>? = null,
    deviceProfile: DeviceCapabilityProfile? = null,
    onRequestPermission: (PermissionKind) -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
) {
    if (holder.showPermissionsHubState.value) {
        val snapshot = permissionSnapshotState?.value ?: PermissionSnapshot.allGranted()
        val sdkInt = Build.VERSION.SDK_INT
        StudioDialog(
            onDismissRequest = { holder.showPermissionsHubState.value = false },
            title = { Text("Permissions & Restrictions") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Export permissions",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    PermissionHubStatusCard(
                        title = "Export Notifications",
                        subtitle =
                            if (PermissionFlowController.isNotificationsApplicable(sdkInt)) {
                                "Android 13+ · export progress + completion alerts"
                            } else {
                                "Not required on this Android version"
                            },
                        granted = snapshot.isGranted(PermissionKind.EXPORT_NOTIFICATIONS),
                        applicable = snapshot.notificationsApplicable,
                        onGrant = { onRequestPermission(PermissionKind.EXPORT_NOTIFICATIONS) },
                    )
                    PermissionHubStatusCard(
                        title = "Legacy Gallery Storage",
                        subtitle =
                            if (PermissionFlowController.isLegacyStorageApplicable(sdkInt)) {
                                "Android 8–9 · save exported MP4 to Gallery"
                            } else {
                                "Not required on this Android version"
                            },
                        granted = snapshot.isGranted(PermissionKind.LEGACY_STORAGE),
                        applicable = snapshot.legacyStorageApplicable,
                        onGrant = { onRequestPermission(PermissionKind.LEGACY_STORAGE) },
                    )
                    PermissionHubInfoCard(
                        title = "System File Picker",
                        body = "Active · Zero Broad Storage Access",
                        statusText = "Active",
                        statusColor = LocalKinetixColors.current.semanticSuccess,
                    )
                    Text(
                        "Device & export restrictions",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                    )
                    PermissionHubInfoCard(
                        title = "Media processing (Android 15+)",
                        body =
                            if (sdkInt >= 35) {
                                "Foreground exports use Android's media processing service."
                            } else {
                                "Not applicable below Android 15."
                            },
                        statusText = if (sdkInt >= 35) "Required" else "N/A",
                        statusColor =
                            if (sdkInt >=
                                35
                            ) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                LocalKinetixColors.current.inkSecondary
                            },
                    )
                    PermissionHubInfoCard(
                        title = "Device capability profile",
                        body =
                            if (deviceProfile != null) {
                                "Tier ${deviceProfile.tier} · safe VRAM ${deviceProfile.safeVramBudgetMb} MB " +
                                    "· max HW decoders ${deviceProfile.maxHwDecoders}"
                            } else {
                                "Profile not yet probed on this device."
                            },
                        statusText = deviceProfile?.tier?.name ?: "Pending",
                        statusColor =
                            if (deviceProfile !=
                                null
                            ) {
                                LocalKinetixColors.current.semanticSuccess
                            } else {
                                LocalKinetixColors.current.inkSecondary
                            },
                    )
                    PermissionHubInfoCard(
                        title = "OEM background restrictions",
                        body =
                            "Some vendors kill background exports. If an export stops while " +
                                "Kinetix3D Studio is backgrounded, allow unrestricted battery use.",
                        statusText = "Check",
                        statusColor = LocalKinetixColors.current.inkSecondary,
                        actionLabel = "Open App Settings",
                        onAction = onOpenAppSettings,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { holder.showPermissionsHubState.value = false },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text("Done") }
            },
        )
    }
}
