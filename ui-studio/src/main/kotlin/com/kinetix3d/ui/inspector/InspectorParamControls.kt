/*
 * Kinetix3D Studio — :ui-studio
 * Shared inspector parameter controls: pointer-stable capsule sliders with a
 * live draft readout, vector component sliders with explicit ranges, the WCAG
 * contrast ink helper and the read-only locked-track banner.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.UnitType
import com.kinetix3d.ui.OperatorInspectorModel
import com.kinetix3d.ui.PrecisionValuePill
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.LocalLargeTouchTargets
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import com.kinetix3d.ui.theme.studioTouchTarget
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Keyframe proximity tints consumed by [InspectorParamSlider] (values match the legacy constants). */
internal const val INSPECTOR_KEYFRAME_TINT_NONE = 0
internal const val INSPECTOR_KEYFRAME_TINT_AMBER = 1
internal const val INSPECTOR_KEYFRAME_TINT_CYAN = 2

/**
 * WCAG 2.x relative luminance for sRGB components in `0f..1f`
 * (`L = 0.2126 R + 0.7152 G + 0.0722 B` on linearized channels).
 */
internal fun wcagRelativeLuminance(
    r: Float,
    g: Float,
    b: Float,
): Float {
    fun linear(channel: Float): Float {
        val c = if (channel.isFinite()) channel.coerceIn(0f, 1f) else 0f
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * linear(r) + 0.7152f * linear(g) + 0.0722f * linear(b)
}

/** WCAG contrast ratio between two relative luminances (`1f..21f`). */
internal fun contrastRatio(
    firstLuminance: Float,
    secondLuminance: Float,
): Float {
    val a = if (firstLuminance.isFinite()) firstLuminance.coerceIn(0f, 1f) else 0f
    val b = if (secondLuminance.isFinite()) secondLuminance.coerceIn(0f, 1f) else 0f
    val lighter = maxOf(a, b)
    val darker = minOf(a, b)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * Picks near-black or near-white ink for an arbitrary swatch so the label keeps
 * the best possible WCAG contrast (`>= 4.5f` for every swatch color).
 */
internal fun contrastInkFor(
    r: Float,
    g: Float,
    b: Float,
): Color {
    val swatch = wcagRelativeLuminance(r, g, b)
    val onDark = contrastRatio(swatch, wcagRelativeLuminance(0f, 0f, 0f))
    val onLight = contrastRatio(swatch, wcagRelativeLuminance(1f, 1f, 1f))
    return if (onDark >= onLight) Color(0f, 0f, 0f) else Color(1f, 1f, 1f)
}

/** Compact numeric readout shared by sliders and color wheels. */
internal fun formatInspectorValue(
    value: Float,
    isInt: Boolean,
): String {
    val safe = if (value.isFinite()) value else 0f
    return if (isInt) "${safe.roundToInt()}" else String.format(Locale.US, "%.2f", safe)
}

/** Clamps and (for integer params) quantizes a raw slider value into `min..max`. */
internal fun normalizeSliderValue(
    raw: Float,
    isInt: Boolean,
    min: Float,
    max: Float,
): Float {
    val safeMin = if (min.isFinite()) min else 0f
    val safeMax = if (max.isFinite()) max else safeMin
    val lo = minOf(safeMin, safeMax)
    val hi = maxOf(safeMin, safeMax)
    val safeRaw = if (raw.isFinite()) raw else lo
    val quantized = if (isInt) safeRaw.roundToInt().toFloat() else safeRaw
    return quantized.coerceIn(lo, hi)
}

/**
 * Readout rule for [InspectorParamSlider]: while the finger is down the draft is
 * formatted live, otherwise the model-provided text wins (zero stale readouts).
 */
internal fun inspectorSliderReadout(
    dragging: Boolean,
    draft: Float,
    valueText: String,
    formatDraft: (Float) -> String,
): String = if (dragging) formatDraft(draft) else valueText

/**
 * Pointer-stable parameter slider: single-row 44.dp [StudioCapsuleSlider] with the embedded
 * label + tabular value readout, an optional inline precision pill (wired to
 * [onTextInputOrModalActiveChange]), an optional reset affordance (>= 44.dp, wired to
 * [onReset]) and an optional trailing keyframe diamond (>= 44.dp target).
 * Drags preview transiently; pointer release commits exactly once.
 */
@Composable
internal fun InspectorParamSlider(
    pointerKey: Any,
    tagKey: String,
    label: String,
    valueText: String,
    min: Float,
    max: Float,
    currentValue: Float,
    isInt: Boolean,
    keyframeTint: Int = INSPECTOR_KEYFRAME_TINT_NONE,
    showKeyframe: Boolean = false,
    onPreview: (Float) -> Unit = {},
    onCommit: (Float) -> Unit = {},
    onReset: () -> Unit = {},
    onToggleKeyframe: () -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    defaultValue: Float? = null,
    showReset: Boolean = false,
    showPrecisionInput: Boolean = false,
    minTouchTarget: Dp = 44.dp,
    formatValue: (Float) -> String = { formatInspectorValue(it, isInt) },
    onCancel: () -> Unit = {},
    keyframeSlot: (@Composable () -> Unit)? = null,
) {
    val colors = LocalKinetixColors.current
    val effectiveMinTouchTarget =
        if (LocalLargeTouchTargets.current) {
            minTouchTarget.coerceAtLeast(
                48.dp,
            )
        } else {
            minTouchTarget
        }
    val safeMin = if (min.isFinite()) min else 0f
    val safeMax = if (max.isFinite()) max else safeMin
    val lo = minOf(safeMin, safeMax)
    val hi = maxOf(safeMin, safeMax)
    var draft by remember(pointerKey) { mutableFloatStateOf(normalizeSliderValue(currentValue, isInt, min, max)) }
    var dragging by remember(pointerKey) { mutableStateOf(false) }
    LaunchedEffect(currentValue, min, max) {
        if (!dragging) draft = normalizeSliderValue(currentValue, isInt, min, max)
    }
    val livePreview by rememberUpdatedState(onPreview)
    val liveCommit by rememberUpdatedState(onCommit)
    val liveReset by rememberUpdatedState(onReset)
    val liveCancel by rememberUpdatedState(onCancel)
    val liveActiveChange by rememberUpdatedState(onTextInputOrModalActiveChange)
    val displayText = inspectorSliderReadout(dragging, draft, valueText, formatValue)
    val safeDefault = defaultValue?.takeIf { it.isFinite() }?.coerceIn(lo, hi)
    val displayReset =
        showReset || (safeDefault != null && currentValue.isFinite() && abs(currentValue - safeDefault) > 1e-4f)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StudioCapsuleSlider(
            label = label,
            value = draft,
            valueRange = lo..hi,
            formattedValue = displayText,
            enabled = enabled,
            defaultValue = safeDefault,
            onValueChange = { raw ->
                dragging = true
                val normalized = normalizeSliderValue(raw, isInt, min, max)
                draft = normalized
                livePreview(normalized)
            },
            onValueChangeFinished = {
                if (dragging) {
                    dragging = false
                    liveCommit(normalizeSliderValue(draft, isInt, min, max))
                }
            },
            onValueChangeCancelled = {
                dragging = false
                draft = normalizeSliderValue(currentValue, isInt, min, max)
                liveCancel()
            },
            modifier = Modifier.weight(1f).testTag("inspector_slider_$tagKey"),
        )
        if (showPrecisionInput) {
            PrecisionValuePill(
                label = label,
                valueText = displayText,
                minTouchTarget = effectiveMinTouchTarget,
                showLabel = false,
                onTextInputOrModalActiveChange = liveActiveChange,
                onCommit = { text ->
                    text.toFloatOrNull()?.takeIf { it.isFinite() }?.let { raw ->
                        liveCommit(normalizeSliderValue(raw, isInt, min, max))
                    }
                },
            )
        }
        if (displayReset) {
            ObsidianIconButton(
                icon = StudioIcons.Reset,
                contentDescription = "Reset $label",
                onClick = { liveReset() },
                minTouchTarget = effectiveMinTouchTarget,
                enabled = enabled && !dragging,
                tint = colors.inkSecondary,
                modifier = Modifier.testTag("inspector_reset_$tagKey"),
            )
        }
        if (keyframeSlot != null) {
            keyframeSlot()
        } else if (showKeyframe) {
            val tint =
                when (keyframeTint) {
                    INSPECTOR_KEYFRAME_TINT_CYAN -> colors.accentPrimary
                    INSPECTOR_KEYFRAME_TINT_AMBER -> colors.semanticWarn
                    else -> colors.inkSecondary
                }
            ObsidianIconButton(
                icon = StudioIcons.KeyframeDiamond,
                contentDescription = "Toggle keyframe for $label",
                onClick = onToggleKeyframe,
                minTouchTarget = effectiveMinTouchTarget,
                enabled = enabled,
                tint = tint,
                modifier = Modifier.testTag("inspector_keyframe_$tagKey"),
            )
        }
    }
}

/**
 * Single vector component slider with an explicit `min..max` window (Euler angles pass
 * `-180f..180f` so a full rotation never clamps at the ±1f default window).
 */
@Composable
internal fun VecComponentSlider(
    pointerKey: Any,
    tagKey: String,
    label: String,
    value: Float,
    min: Float,
    max: Float,
    modifier: Modifier = Modifier,
    unit: UnitType? = null,
    isInt: Boolean = false,
    enabled: Boolean = true,
    defaultValue: Float? = null,
    minTouchTarget: Dp = 44.dp,
    onPreview: (Float) -> Unit = {},
    onCommit: (Float) -> Unit = {},
    onReset: () -> Unit = {},
    onCancel: () -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    InspectorParamSlider(
        pointerKey = pointerKey,
        tagKey = tagKey,
        label = label,
        valueText = OperatorInspectorModel.formatParamValue(value, unit, isInt),
        min = min,
        max = max,
        currentValue = value,
        isInt = isInt,
        enabled = enabled,
        defaultValue = defaultValue,
        minTouchTarget = minTouchTarget,
        onPreview = onPreview,
        onCommit = onCommit,
        onReset = onReset,
        onCancel = onCancel,
        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
        formatValue = { OperatorInspectorModel.formatParamValue(it, unit, isInt) },
        modifier = modifier,
    )
}

/**
 * Tonal read-only banner shown inside every inspector surface when the selected
 * clip sits on a locked track (zero hairline borders, surfaceControl fill).
 */
@Composable
internal fun InspectorLockedTrackBanner(
    modifier: Modifier = Modifier,
    message: String = "Unlock track to edit",
) {
    val colors = LocalKinetixColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = studioTouchTarget(44.dp))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("inspector_locked_track_banner")
                .background(colors.surfaceControl, RoundedCornerShape(StudioShapeTokens.radiusSm))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = StudioIcons.Lock,
            contentDescription = null,
            tint = colors.semanticWarn,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = "Track locked",
            color = colors.semanticWarn,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = message,
            color = colors.inkSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
