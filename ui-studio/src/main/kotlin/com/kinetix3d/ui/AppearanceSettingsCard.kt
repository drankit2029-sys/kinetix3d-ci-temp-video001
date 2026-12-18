package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.StudioSwitch
import com.kinetix3d.ui.theme.StudioThemeId
import com.kinetix3d.ui.theme.readAnimatorDurationScaleZero
import com.kinetix3d.ui.theme.studioPaletteFor

/** TASK-012C Settings -> Appearance: theme swatches, Reduce Motion and Accessibility toggles. */
@Composable
fun AppearanceSettingsCard(
    themeId: StudioThemeId,
    onSelectTheme: (StudioThemeId) -> Unit,
    reduceMotionOverride: Boolean?,
    onSetReduceMotionOverride: (Boolean?) -> Unit,
    modifier: Modifier = Modifier,
    largeTouchTargets: Boolean = false,
    onSetLargeTouchTargets: (Boolean) -> Unit = {},
) {
    val colors = LocalKinetixColors.current
    val context = LocalContext.current
    // OS state only feeds the subtitle; the switch itself is pinned to the explicit override so
    // it can never get stuck ON when the OS animator_duration_scale == 0f.
    val osReduceMotion = remember(context) { readAnimatorDurationScaleZero(context) }
    val cardShape = RoundedCornerShape(StudioShapeTokens.radiusLg)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Appearance",
            color = colors.inkSecondary,
            style = MaterialTheme.typography.labelMedium,
        )
        StudioThemeId.entries.forEach { option ->
            val palette = studioPaletteFor(option)
            val isSelected = option == themeId
            StudioCard(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            selected = isSelected
                            stateDescription = if (isSelected) "Selected" else "Not selected"
                        },
                containerColor = if (isSelected) palette.surfaceControl else palette.surfaceElevated,
                shape = cardShape,
                contentPadding = PaddingValues(10.dp),
                onClick = { onSelectTheme(option) },
                role = Role.RadioButton,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        MiniPaletteChip(palette.canvas)
                        MiniPaletteChip(palette.surfaceElevated)
                        MiniPaletteChip(palette.accentPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = option.displayName,
                            color = palette.inkPrimary,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                        Text(
                            text = option.subtitle,
                            color = palette.inkSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                    }
                    if (isSelected) {
                        Icon(
                            imageVector = StudioIcons.Check,
                            contentDescription = null,
                            tint = palette.accentPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Reduce motion",
                    color = colors.inkPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = reduceMotionSubtitle(reduceMotionOverride, osReduceMotion),
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            StudioSwitch(
                checked = reduceMotionOverride == true,
                onCheckedChange = { onSetReduceMotionOverride(if (it) true else null) },
            )
        }
        Text(
            text = "Accessibility",
            color = colors.inkSecondary,
            style = MaterialTheme.typography.labelMedium,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Large touch targets (48dp)",
                    color = colors.inkPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text =
                        if (largeTouchTargets) {
                            "48dp minimum targets (Accessibility)"
                        } else {
                            "Compact studio controls (Default)"
                        },
                    color = colors.inkSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            StudioSwitch(
                checked = largeTouchTargets,
                onCheckedChange = { onSetLargeTouchTargets(it) },
            )
        }
    }
}

private fun reduceMotionSubtitle(
    reduceMotionOverride: Boolean?,
    osReduceMotion: Boolean,
): String =
    when {
        reduceMotionOverride == true -> "Always On"
        reduceMotionOverride == null && osReduceMotion -> "Follow System (Active)"
        reduceMotionOverride == null -> "Follow System"
        else -> "Always Off"
    }

@Composable
private fun MiniPaletteChip(color: Color) {
    Box(
        modifier =
            Modifier
                .size(width = 18.dp, height = 24.dp)
                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                .background(color, RoundedCornerShape(StudioShapeTokens.radiusSm)),
    )
}
