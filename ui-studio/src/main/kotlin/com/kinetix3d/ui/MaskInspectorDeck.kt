package com.kinetix3d.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.ParametricPolygons
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianSegmentedBar

@Composable
fun MaskInspectorDeck(
    modifier: Modifier = Modifier,
    clipId: String = "",
    currentShape: PolygonShape? = null,
    currentMode: String = "mask",
    currentInvert: Boolean = false,
    onPreset: (PolygonShape, String, Float, Boolean) -> Unit = { _, _, _, _ -> },
    onFeatherChange: (Float, Boolean) -> Unit = { _, _ -> },
    onOpacityChange: (Float, Boolean) -> Unit = { _, _ -> },
    onInvertToggle: (Boolean) -> Unit = {},
    onModeChange: (String) -> Unit = {},
    onClearMask: () -> Unit = {},
    onOpenPen: () -> Unit = {},
) {
    var feather by remember(currentShape?.polygonId, currentShape?.feather) {
        mutableFloatStateOf(currentShape?.feather ?: 0f)
    }
    var opacity by remember(currentShape?.polygonId, currentShape?.opacity) {
        mutableFloatStateOf(currentShape?.opacity ?: 1f)
    }
    var invert by remember(currentShape?.polygonId) { mutableStateOf(currentInvert) }
    var mode by remember(currentShape?.polygonId) { mutableStateOf(currentMode) }
    val id = currentShape?.polygonId ?: "mask-1"
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(
                    rememberScrollState(),
                ).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Mask",
            color = LocalKinetixColors.current.inkPrimary,
            fontSize = 13.sp,
            maxLines = 1,
            softWrap = false,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MaskPresetPill("Rect") {
                onPreset(
                    ParametricPolygons.roundedRect(id, 0.2f, 0.2f, 0.8f, 0.8f, cornerRadius = 0f),
                    "mask",
                    feather,
                    invert,
                )
            }
            MaskPresetPill("Ellipse") { onPreset(ParametricPolygons.ellipse(id), "mask", feather, invert) }
            MaskPresetPill("Rounded") {
                onPreset(ParametricPolygons.roundedRect(id, cornerRadius = 0.06f), "mask", feather, invert)
            }
            MaskPresetPill("Star") { onPreset(ParametricPolygons.star(id), "mask", feather, invert) }
            MaskPresetPill("Split") {
                val split =
                    PolygonShape(
                        polygonId = id,
                        vertices =
                            listOf(
                                com.kinetix3d.model.PolygonVertex(0f, 0f),
                                com.kinetix3d.model.PolygonVertex(0.5f, 0f),
                                com.kinetix3d.model.PolygonVertex(0.5f, 1f),
                                com.kinetix3d.model.PolygonVertex(0f, 1f),
                            ),
                        closed = true,
                    )
                onPreset(split, "mask", feather, invert)
            }
            MaskPresetPill("Pen") { onOpenPen() }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Feather",
                color = LocalKinetixColors.current.inkSecondary,
                maxLines = 1,
                softWrap = false,
                fontSize = 11.sp,
            )
            Box(Modifier.weight(1f)) {
                var sliderFeather by remember { mutableFloatStateOf(feather) }
                Slider(
                    value = sliderFeather,
                    onValueChange = {
                        sliderFeather = it
                        feather = it
                        onFeatherChange(it, false)
                    },
                    onValueChangeFinished = { onFeatherChange(feather, true) },
                    valueRange = 0f..0.12f,
                    modifier =
                        Modifier.semantics {
                            contentDescription = "Mask Feather Slider"
                        },
                )
            }
            Text(
                text = "%.2f".format(feather),
                color = LocalKinetixColors.current.inkPrimary,
                maxLines = 1,
                softWrap = false,
                fontSize = 11.sp,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Opacity",
                color = LocalKinetixColors.current.inkSecondary,
                maxLines = 1,
                softWrap = false,
                fontSize = 11.sp,
            )
            Box(Modifier.weight(1f)) {
                var sliderOpacity by remember { mutableFloatStateOf(opacity) }
                Slider(
                    value = sliderOpacity,
                    onValueChange = {
                        sliderOpacity = it
                        opacity = it
                        onOpacityChange(it, false)
                    },
                    onValueChangeFinished = { onOpacityChange(opacity, true) },
                    valueRange = 0f..1f,
                    modifier =
                        Modifier.semantics {
                            contentDescription = "Mask Opacity Slider"
                        },
                )
            }
            Text(
                text = "%.0f%%".format(opacity * 100f),
                color = LocalKinetixColors.current.inkPrimary,
                maxLines = 1,
                softWrap = false,
                fontSize = 11.sp,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clickable(role = Role.Button) {
                        invert = !invert
                        onInvertToggle(invert)
                    }.padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (invert) "Invert On" else "Invert",
                    color =
                        if (invert) {
                            LocalKinetixColors.current.accentPrimary
                        } else {
                            LocalKinetixColors.current.inkPrimary
                        },
                    maxLines = 1,
                    softWrap = false,
                    fontSize = 11.sp,
                )
            }
            ObsidianSegmentedBar(
                items = listOf("Mask", "Fill", "Stroke"),
                selectedIndex =
                    when (mode) {
                        "fill" -> 1
                        "stroke" -> 2
                        else -> 0
                    },
                onSelect = { idx ->
                    mode = listOf("mask", "fill", "stroke")[idx]
                    onModeChange(mode)
                },
                minTouchTarget = 44.dp,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 44.dp)
                .clickable(role = Role.Button) {
                    onClearMask()
                }.padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Clear Mask",
                color = LocalKinetixColors.current.inkPrimary,
                maxLines = 1,
                softWrap = false,
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun MaskPresetPill(
    label: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
            .background(LocalKinetixColors.current.surfaceElevated, RoundedCornerShape(8.dp))
            .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = LocalKinetixColors.current.inkPrimary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            fontSize = 11.sp,
        )
    }
}
