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
import androidx.compose.foundation.border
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
import androidx.compose.material3.Slider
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.OklabColor
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioBottomSheet
import com.kinetix3d.ui.theme.StudioIcons
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class HsvColor(
    val h: Float,
    val s: Float,
    val v: Float,
    val a: Float,
)

internal fun hsvFromColor4f(c: Color4f): HsvColor {
    val r = c.r.coerceIn(0f, 1f)
    val g = c.g.coerceIn(0f, 1f)
    val b = c.b.coerceIn(0f, 1f)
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
    return HsvColor(h, s, mx, c.a.coerceIn(0f, 1f))
}

internal fun color4fFromHsv(hsv: HsvColor): Color4f {
    val h = ((hsv.h % 360f) + 360f) % 360f
    val s = hsv.s.coerceIn(0f, 1f)
    val v = hsv.v.coerceIn(0f, 1f)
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
    return Color4f(r + m, g + m, b + m, hsv.a.coerceIn(0f, 1f))
}

internal fun composeColorToCompose(c: Color4f): Color =
    Color(c.r.coerceIn(0f, 1f), c.g.coerceIn(0f, 1f), c.b.coerceIn(0f, 1f), c.a.coerceIn(0f, 1f))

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
    fun b(v: Float) = (v.coerceIn(0f, 1f) * 255f).roundToInt()
    return "#%02X%02X%02X%02X".format(b(c.r), b(c.g), b(c.b), b(c.a))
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

    var mode by remember(initialColor) { mutableIntStateOf(0) } // 0 HSV, 1 Oklab
    var hue by remember(initialColor) { mutableFloatStateOf(hsvFromColor4f(initialColor).h) }
    var sat by remember(initialColor) { mutableFloatStateOf(hsvFromColor4f(initialColor).s) }
    var value by remember(initialColor) { mutableFloatStateOf(hsvFromColor4f(initialColor).v) }
    var alpha by remember(initialColor) { mutableFloatStateOf(initialColor.a.coerceIn(0f, 1f)) }
    var oklL by remember(initialColor) { mutableFloatStateOf(oklchOf(initialColor).l) }
    var oklC by remember(initialColor) { mutableFloatStateOf(oklchOf(initialColor).c) }
    var oklH by remember(initialColor) { mutableFloatStateOf(oklchOf(initialColor).h) }
    var hexText by remember(initialColor) { mutableStateOf(color4fToHex(initialColor)) }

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
    ) {
        Column(modifier = modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ObsidianIconButton(
                    icon = StudioIcons.Close,
                    contentDescription = "Close color picker",
                    onClick = ::dismiss,
                    minTouchTarget = 44.dp,
                )
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .background(composeColorToCompose(current), RoundedCornerShape(6.dp))
                            .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(6.dp)),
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
                    minTouchTarget = 44.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (mode == 0) {
                    val hueColor = composeColorToCompose(color4fFromHsv(HsvColor(hue, 1f, 1f, 1f)))
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(padHeight)
                                .testTag("color_picker_sv_pad")
                                .pointerInput(Unit) {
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
                                .height(44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .testTag("color_picker_hue_bar")
                                .pointerInput(Unit) {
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
                                topLeft = Offset((hue / 360f) * size.width - 2f, 0f),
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Alpha", color = LocalKinetixColors.current.inkSecondary, fontSize = 12.sp, maxLines = 1)
                    Slider(
                        value = alpha,
                        onValueChange = { alpha = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                    )
                    Text(
                        text = "${(alpha * 100).roundToInt()}%",
                        color = LocalKinetixColors.current.inkPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(8.dp))
                            .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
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
                                .onFocusChanged { focus ->
                                    fieldFocused = focus.isFocused
                                    activeChange.value(visible || focus.isFocused)
                                    if (!focus.isFocused) {
                                        hexToColor4f(hexText)?.let { syncFromColor(it) }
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
                                            .size(44.dp)
                                            .background(
                                                composeColorToCompose(preset),
                                                RoundedCornerShape(8.dp),
                                            ).border(
                                                1.dp,
                                                LocalKinetixColors.current.dividerHairline,
                                                RoundedCornerShape(8.dp),
                                            ).clickable(role = Role.Button) { syncFromColor(preset) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = name.take(1),
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickerFooterButton(
                    label = "Reset",
                    accent = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        syncFromColor(initialColor)
                        previewState.value(initialColor)
                    },
                )
                PickerFooterButton(
                    label = "Apply",
                    accent = true,
                    modifier = Modifier.weight(1f),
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
    val linear = OklabColor.srgbToLinearColor(c)
    return OklabColor.oklabToOklch(OklabColor.linearSrgbToOklab(linear))
}

@Composable
private fun PickerSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.defaultMinSize(minWidth = 84.dp),
        )
        Slider(
            value = value.coerceIn(valueRange),
            onValueChange = onChange,
            valueRange = valueRange,
            modifier = Modifier.weight(1f),
        )
    }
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
                .defaultMinSize(minHeight = 44.dp)
                .background(
                    if (accent) LocalKinetixColors.current.accentPrimary else LocalKinetixColors.current.surfaceControl,
                    RoundedCornerShape(8.dp),
                ).border(
                    1.dp,
                    if (accent) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.dividerHairline
                    },
                    RoundedCornerShape(8.dp),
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
        )
    }
}
