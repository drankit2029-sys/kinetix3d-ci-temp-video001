/*
 * Kinetix3D Studio — :ui-studio
 * Pinned-header/footer Obsidian color picker: HSV pad + hue bar and Oklab
 * L/C/H modes, alpha slider, hex field, preset swatches. Sheet gestures are
 * disabled so pad drags never fight swipe-to-dismiss; previews stream through
 * the host's transient overrides, Apply commits atomically.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.OklabColor
import com.kinetix3d.ui.inspector.contrastInkFor
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Non-finite values collapse to [fallback]; finite values clamp to [0, 1] (bit-identical). */
private fun finiteUnit(
    value: Float,
    fallback: Float,
): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

internal data class HsvColor(
    val h: Float,
    val s: Float,
    val v: Float,
    val a: Float,
)

internal fun hsvFromColor4f(c: Color4f): HsvColor {
    val r = finiteUnit(c.r, 0f)
    val g = finiteUnit(c.g, 0f)
    val b = finiteUnit(c.b, 0f)
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val d = mx - mn
    var h = 0f
    when {
        d <= 1e-6f -> h = 0f
        mx == r -> h = (60f * ((g - b) / d) + 360f) % 360f
        mx == g -> h = 60f * ((b - r) / d) + 120f
        else -> h = 60f * ((r - g) / d) + 240f
    }
    val s = if (mx <= 1e-6f) 0f else d / mx
    return HsvColor(h, s, mx, finiteUnit(c.a, 1f))
}

internal fun color4fFromHsv(hsv: HsvColor): Color4f {
    val h = if (hsv.h.isFinite()) ((hsv.h % 360f) + 360f) % 360f else 0f
    val s = finiteUnit(hsv.s, 0f)
    val v = finiteUnit(hsv.v, 0f)
    val c = v * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (r, g, b) =
        when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
    return Color4f(r + m, g + m, b + m, finiteUnit(hsv.a, 1f))
}

internal fun composeColorToCompose(c: Color4f): Color =
    Color(finiteUnit(c.r, 0f), finiteUnit(c.g, 0f), finiteUnit(c.b, 0f), finiteUnit(c.a, 1f))

internal fun hexToColor4f(hex: String): Color4f? {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6 && clean.length != 8) return null
    val value = clean.toLongOrNull(16) ?: return null
    return if (clean.length == 6) {
        Color4f(
            ((value shr 16) and 0xFF) / 255f,
            ((value shr 8) and 0xFF) / 255f,
            (value and 0xFF) / 255f,
            1f,
        )
    } else {
        Color4f(
            ((value shr 24) and 0xFF) / 255f,
            ((value shr 16) and 0xFF) / 255f,
            ((value shr 8) and 0xFF) / 255f,
            (value and 0xFF) / 255f,
        )
    }
}

internal fun color4fToHex(c: Color4f): String {
    fun b(v: Float) = (finiteUnit(v, 0f) * 255f).roundToInt()
    return String.format(Locale.US, "#%02X%02X%02X%02X", b(c.r), b(c.g), b(c.b), b(c.a))
}

private val PRESET_SWATCHES: List<Pair<String, Color4f>> =
    listOf(
        "White" to Color4f(1f, 1f, 1f, 1f),
        "Black" to Color4f(0f, 0f, 0f, 1f),
        "Gray" to Color4f(0.5f, 0.5f, 0.5f, 1f),
        "Red" to Color4f(1f, 0f, 0f, 1f),
        "Chroma Green" to Color4f(0f, 0.69f, 0.25f, 1f),
        "Chroma Blue" to Color4f(0f, 0.28f, 0.73f, 1f),
        "Amber" to Color4f(0.96f, 0.62f, 0.04f, 1f),
        "Cyan" to Color4f(0.13f, 0.83f, 0.93f, 1f),
    )

@Composable
fun ObsidianColorPickerSheet(
    visible: Boolean,
    initialColor: Color4f,
    onDismiss: () -> Unit,
    onApply: (Color4f) -> Unit,
    modifier: Modifier = Modifier,
    onPreview: (Color4f) -> Unit = {},
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    val activeChange = rememberUpdatedState(onTextInputOrModalActiveChange)
    var fieldFocused by remember { mutableStateOf(false) }
    LaunchedEffect(visible, fieldFocused) {
        activeChange.value(visible || fieldFocused)
    }
    DisposableEffect(Unit) {
        onDispose { activeChange.value(false) }
    }
    if (!visible) return

    val safeInitial =
        Color4f(
            finiteUnit(initialColor.r, 0f),
            finiteUnit(initialColor.g, 0f),
            finiteUnit(initialColor.b, 0f),
            finiteUnit(initialColor.a, 1f),
        )

    var mode by remember(safeInitial) { mutableIntStateOf(0) } // 0 HSV, 1 Oklab
    var hue by remember(safeInitial) { mutableFloatStateOf(hsvFromColor4f(safeInitial).h) }
    var sat by remember(safeInitial) { mutableFloatStateOf(hsvFromColor4f(safeInitial).s) }
    var value by remember(safeInitial) { mutableFloatStateOf(hsvFromColor4f(safeInitial).v) }
    var alpha by remember(safeInitial) { mutableFloatStateOf(finiteUnit(safeInitial.a, 1f)) }
    var oklL by remember(safeInitial) { mutableFloatStateOf(oklchOf(safeInitial).l) }
    var oklC by remember(safeInitial) { mutableFloatStateOf(oklchOf(safeInitial).c) }
    var oklH by remember(safeInitial) { mutableFloatStateOf(oklchOf(safeInitial).h) }
    var hexText by remember(safeInitial) { mutableStateOf(color4fToHex(safeInitial)) }
    var feedbackMessage by remember(safeInitial) { mutableStateOf<String?>(null) }
    var feedbackNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(feedbackMessage, feedbackNonce) {
        if (feedbackMessage != null) {
            delay(2_000L)
            feedbackMessage = null
        }
    }
    DisposableEffect(Unit) {
        onDispose { feedbackMessage = null }
    }

    fun currentColor(): Color4f =
        if (mode == 0) {
            color4fFromHsv(HsvColor(hue, sat, value, alpha))
        } else {
            val linear = OklabColor.oklabToLinearSrgbClamped(OklabColor.oklchToOklab(oklL, oklC, oklH))
            OklabColor.linearToSrgbColor(linear).copy(a = alpha)
        }

    fun syncFromColor(c: Color4f) {
        val hsv = hsvFromColor4f(c)
        hue = hsv.h
        sat = hsv.s
        value = hsv.v
        alpha = hsv.a
        val oklch = oklchOf(c)
        oklL = oklch.l
        oklC = oklch.c
        oklH = oklch.h
        hexText = color4fToHex(c)
    }

    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val padHeight = if (screenHeightDp < 500) 112.dp else 168.dp
    val current = currentColor()
    val previewState = rememberUpdatedState(onPreview)
    LaunchedEffect(current) {
        previewState.value(current)
        hexText = color4fToHex(current)
    }

    fun dismiss() {
        activeChange.value(false)
        onDismiss()
    }

    StudioBottomSheet(
        show = visible,
        onDismiss = ::dismiss,
        title = "Color",
        sheetGesturesEnabled = false,
        maxHeightFraction = if (screenHeightDp < 480) 0.90f else 0.50f,
    ) {
        Column(modifier = modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ObsidianIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Close color picker",
                    onClick = ::dismiss,
                    minTouchTarget = 48.dp,
                )
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .background(composeColorToCompose(current), RoundedCornerShape(StudioShapeTokens.radiusSm)),
                )
                Text(
                    text = hexText,
                    color = LocalKinetixColors.current.inkSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Column(
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ObsidianSegmentedBar(
                    items = listOf("HSV", "Oklab"),
                    selectedIndex = mode,
                    onSelect = { idx ->
                        if (idx != mode) {
                            syncFromColor(currentColor())
                            mode = idx
                        }
                    },
                    minTouchTarget = 48.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (mode == 0) {
                    val safeHue = if (hue.isFinite()) ((hue % 360f) + 360f) % 360f else 0f
                    val hueColor = composeColorToCompose(color4fFromHsv(HsvColor(safeHue, 1f, 1f, 1f)))
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(padHeight)
                                .testTag("color_picker_sv_pad")
                                .semantics {
                                    contentDescription = "Saturation and brightness pad"
                                    stateDescription =
                                        "Saturation ${(sat * 100).roundToInt()}%, Brightness ${(value * 100).roundToInt()}%"
                                    customActions =
                                        listOf(
                                            CustomAccessibilityAction("Increase saturation") {
                                                sat = (sat + 0.05f).coerceIn(0f, 1f)
                                                true
                                            },
                                            CustomAccessibilityAction("Decrease saturation") {
                                                sat = (sat - 0.05f).coerceIn(0f, 1f)
                                                true
                                            },
                                            CustomAccessibilityAction("Increase brightness") {
                                                value = (value + 0.05f).coerceIn(0f, 1f)
                                                true
                                            },
                                            CustomAccessibilityAction("Decrease brightness") {
                                                value = (value - 0.05f).coerceIn(0f, 1f)
                                                true
                                            },
                                        )
                                }.pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change =
                                                event.changes.firstOrNull { it.pressed } ?: continue
                                            val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            sat = nx
                                            value = 1f - ny
                                            change.consume()
                                        }
                                    }
                                },
                    ) {
                        Canvas(Modifier.matchParentSize()) {
                            drawRect(Color.White)
                            drawRect(
                                brush =
                                    Brush.horizontalGradient(
                                        listOf(Color.White, hueColor),
                                    ),
                            )
                            drawRect(
                                brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)),
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 10f,
                                center = Offset(sat * size.width, (1f - value) * size.height),
                                style =
                                    androidx.compose.ui.graphics.drawscope
                                        .Stroke(width = 3f),
                            )
                        }
                    }
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                                .testTag("color_picker_hue_bar")
                                .semantics {
                                    contentDescription = "Hue slider"
                                    progressBarRangeInfo = ProgressBarRangeInfo(safeHue / 360f, 0f..1f)
                                    setProgress { p ->
                                        hue = p.coerceIn(0f, 1f) * 360f
                                        true
                                    }
                                }.pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change =
                                                event.changes.firstOrNull { it.pressed } ?: continue
                                            hue =
                                                (change.position.x / size.width.coerceAtLeast(1))
                                                    .coerceIn(0f, 1f) * 360f
                                            change.consume()
                                        }
                                    }
                                },
                    ) {
                        Canvas(Modifier.matchParentSize()) {
                            drawRect(
                                brush =
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color.Red,
                                            Color.Yellow,
                                            Color.Green,
                                            Color.Cyan,
                                            Color.Blue,
                                            Color.Magenta,
                                            Color.Red,
                                        ),
                                    ),
                            )
                            drawRect(
                                color = Color.White,
                                topLeft = Offset((safeHue / 360f) * size.width - 2f, 0f),
                                size =
                                    androidx.compose.ui.geometry
                                        .Size(4f, size.height),
                            )
                        }
                    }
                } else {
                    PickerSlider(
                        label = "Lightness",
                        value = oklL,
                        valueRange = 0f..1f,
                        onChange = { oklL = it },
                    )
                    PickerSlider(
                        label = "Chroma",
                        value = oklC,
                        valueRange = 0f..0.4f,
                        onChange = { oklC = it },
                    )
                    PickerSlider(
                        label = "Hue",
                        value = oklH,
                        valueRange = 0f..360f,
                        onChange = { oklH = it },
                    )
                }
                StudioCapsuleSlider(
                    label = "Alpha",
                    value = finiteUnit(alpha, 1f),
                    valueRange = 0f..1f,
                    formattedValue = "${(finiteUnit(alpha, 1f) * 100).roundToInt()}%",
                    onValueChange = { alpha = finiteUnit(it, 1f) },
                    onValueChangeFinished = {},
                    modifier = Modifier.fillMaxWidth(),
                )
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(
                                LocalKinetixColors.current.surfaceChrome,
                                RoundedCornerShape(StudioShapeTokens.radiusMd),
                            ).padding(horizontal = 10.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = hexText,
                        onValueChange = { hexText = it },
                        singleLine = true,
                        textStyle = TextStyle(color = LocalKinetixColors.current.inkPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(LocalKinetixColors.current.accentPrimary),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("color_picker_hex_field")
                                .semantics { contentDescription = "Hex color" }
                                .onFocusChanged { focus ->
                                    fieldFocused = focus.isFocused
                                    activeChange.value(visible || focus.isFocused)
                                    if (!focus.isFocused) {
                                        val parsed = hexToColor4f(hexText)
                                        if (parsed != null) {
                                            syncFromColor(parsed)
                                        } else {
                                            syncFromColor(currentColor())
                                            feedbackMessage = "Invalid hex — reverted"
                                            feedbackNonce++
                                        }
                                    }
                                },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PRESET_SWATCHES.chunked(4).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            rowItems.forEach { (name, preset) ->
                                Box(
                                    modifier =
                                        Modifier
                                            .size(48.dp)
                                            .background(
                                                composeColorToCompose(preset),
                                                RoundedCornerShape(StudioShapeTokens.radiusMd),
                                            ).clickable(role = Role.Button) {
                                                syncFromColor(preset)
                                                feedbackMessage = "Selected $name"
                                                feedbackNonce++
                                            }.testTag(
                                                "color_picker_swatch_${name.lowercase(Locale.US).replace(' ', '_')}",
                                            ).semantics(mergeDescendants = true) {
                                                contentDescription =
                                                    "Preset color: $name"
                                            },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = name.take(1),
                                        color = contrastInkFor(preset.r, preset.g, preset.b),
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            feedbackMessage?.let { msg ->
                Text(
                    text = msg,
                    color = LocalKinetixColors.current.accentPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .padding(top = if (screenHeightDp < 480) 2.dp else 6.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("color_picker_feedback"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickerFooterButton(
                    label = "Reset",
                    accent = false,
                    modifier = Modifier.weight(1f).testTag("color_picker_reset"),
                    onClick = {
                        syncFromColor(safeInitial)
                        previewState.value(safeInitial)
                        feedbackMessage = "Color reset"
                        feedbackNonce++
                    },
                )
                PickerFooterButton(
                    label = "Apply",
                    accent = true,
                    modifier = Modifier.weight(1f).testTag("color_picker_apply"),
                    onClick = {
                        onApply(currentColor())
                        dismiss()
                    },
                )
            }
        }
    }
}

private fun oklchOf(c: Color4f): com.kinetix3d.model.Oklch {
    val safe =
        Color4f(
            finiteUnit(c.r, 0f),
            finiteUnit(c.g, 0f),
            finiteUnit(c.b, 0f),
            finiteUnit(c.a, 1f),
        )
    val linear = OklabColor.srgbToLinearColor(safe)
    return OklabColor.oklabToOklch(OklabColor.linearSrgbToOklab(linear))
}

@Composable
private fun PickerSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val safeValue = if (value.isFinite()) value.coerceIn(valueRange) else valueRange.start
    StudioCapsuleSlider(
        label = label,
        value = safeValue,
        valueRange = valueRange,
        formattedValue = String.format(Locale.US, "%.2f", safeValue),
        onValueChange = onChange,
        onValueChangeFinished = {},
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PickerFooterButton(
    label: String,
    accent: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            modifier
                .defaultMinSize(minHeight = 48.dp)
                .background(
                    if (accent) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.surfaceControl,
                    RoundedCornerShape(StudioShapeTokens.radiusMd),
                ).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (accent) LocalKinetixColors.current.onAccent else LocalKinetixColors.current.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
