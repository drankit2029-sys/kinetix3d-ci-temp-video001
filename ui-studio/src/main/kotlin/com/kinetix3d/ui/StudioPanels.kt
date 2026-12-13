/*
 * Kinetix3D Studio — :ui-studio
 * Extracted studio panels / controls used by adaptive shells.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.render.RenderStats
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCard
import java.util.Locale

@Composable
fun RenderStatsBadge(
    statsProvider: () -> RenderStats,
    modifier: Modifier = Modifier,
) {
    val stats = statsProvider()
    Text(
        text =
            "preview ${stats.fps.toInt()} fps · " +
                "${String.format(Locale.US, "%.1f", stats.frameMillis)} ms · " +
                "${stats.tiles} tiles ${stats.format}",
        color = LocalKinetixColors.current.inkSecondary,
        fontSize = 11.sp,
        modifier = modifier,
    )
}

@Composable
fun StudioSectionTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text.uppercase(Locale.US),
        color = LocalKinetixColors.current.inkSecondary,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        modifier = modifier,
    )
}

@Composable
fun MediaPoolPanel(
    assets: List<com.kinetix3d.model.MediaAssetDescriptor>,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    StudioCard(modifier = modifier) {
        StudioSectionTitle("Media Pool (${assets.size})")
        content()
    }
}

@Composable
fun ExportSettingsPanel(
    minTouchTarget: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    StudioCard(modifier = modifier) {
        StudioSectionTitle("Export / Settings")
        content()
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
fun DeviceRecoveryPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    StudioCard(modifier = modifier) {
        StudioSectionTitle("Device / Safe Recovery / Modules")
        content()
    }
}

@Composable
fun PortraitBottomSheetHost(
    show: Boolean,
    onDismiss: () -> Unit,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    StudioBottomSheet(show = show, onDismiss = onDismiss, title = title, content = content)
}
