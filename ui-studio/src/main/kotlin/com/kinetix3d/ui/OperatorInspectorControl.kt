/*
 * Kinetix3D Studio — :ui-studio
 * Operator inspector control renderer extracted from OperatorInspectorPanel.kt
 * (sliders, vectors, Euler angles, swatches, discrete choices, spline action).
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.UnitType
import com.kinetix3d.ui.inspector.InspectorParamSlider
import com.kinetix3d.ui.inspector.contrastInkFor
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioDensityTokens
import com.kinetix3d.ui.theme.StudioIcons
import com.kinetix3d.ui.theme.StudioShapeTokens
import kotlin.math.abs
import kotlin.math.roundToInt

/** S001-18: non-finite params fall back to the spec default (never NaN/Inf into Compose math). */
private fun finiteOr(
    v: Float,
    fallback: Float,
): Float {
    if (v.isFinite()) return v
    return if (fallback.isFinite()) fallback else 0f
}

/** S001-18: clamps 0..1 color components, replacing non-finite values with 0. */
private fun safeUnit(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

@Composable
internal fun InspectorControl(
    node: GraphNode,
    schema: KinetixOperatorSchema,
    control: InspectorControlSpec,
    playheadUsProvider: () -> Long,
    onSelectNode: (String) -> Unit,
    onSplineAction: () -> Unit,
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit,
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit,
    onToggleKeyframe: (String, String, Float) -> Unit,
    onColorPickRequest: (Color4f, (Color4f) -> Unit, (Color4f) -> Unit) -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
    onCancelPreviewOverrides: () -> Unit = {},
) {
    when (control) {
        is InspectorControlSpec.SliderControl -> {
            val spec = specByKey(schema, control.key)
            val raw = node.params[control.key]?.value ?: control.default
            val safeMin = minOf(control.min, control.max)
            val safeMax = maxOf(control.min, control.max)
            val current = finiteOr(raw, control.default).coerceIn(safeMin, safeMax)
            InspectorParamSlider(
                pointerKey = node.nodeId to control.key,
                tagKey = control.key,
                label = control.label,
                valueText = OperatorInspectorModel.formatParamValue(current, control.unit),
                min = safeMin,
                max = safeMax,
                currentValue = current,
                isInt = false,
                showKeyframe = false,
                keyframeSlot = {
                    KeyframeDiamondButton(
                        node = node,
                        paramKey = control.key,
                        label = control.label,
                        playheadUsProvider = playheadUsProvider,
                        onToggleKeyframe = { onToggleKeyframe(node.nodeId, control.key, current) },
                    )
                },
                defaultValue = spec?.let { OperatorInspectorModel.defaultValue(it) } ?: control.default,
                formatValue = { OperatorInspectorModel.formatParamValue(it, control.unit) },
                onCancel = onCancelPreviewOverrides,
                onPreview = { v ->
                    onPreviewOverrides(mapOf(OverrideKey(node.nodeId, control.key) to v))
                },
                onCommit = { v ->
                    onCommitChannels(node.nodeId, mapOf(control.key to ParamChannel.constant(v)))
                },
                onReset = {
                    onCommitChannels(
                        node.nodeId,
                        mapOf(
                            control.key to
                                ParamChannel.constant(
                                    spec?.let { OperatorInspectorModel.defaultValue(it) } ?: control.default,
                                ),
                        ),
                    )
                },
                onToggleKeyframe = { onToggleKeyframe(node.nodeId, control.key, current) },
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }

        is InspectorControlSpec.IntSliderControl -> {
            val raw = node.params[control.key]?.value ?: control.default.toFloat()
            val safeCurrent = finiteOr(raw, control.default.toFloat())
            val safeMin = minOf(control.min, control.max)
            val safeMax = maxOf(control.min, control.max)
            InspectorParamSlider(
                pointerKey = node.nodeId to control.key,
                tagKey = control.key,
                label = control.label,
                valueText = OperatorInspectorModel.formatParamValue(safeCurrent, null, isInt = true),
                min = safeMin.toFloat(),
                max = safeMax.toFloat(),
                currentValue = safeCurrent.coerceIn(safeMin.toFloat(), safeMax.toFloat()),
                isInt = true,
                showKeyframe = false,
                keyframeSlot = {
                    KeyframeDiamondButton(
                        node = node,
                        paramKey = control.key,
                        label = control.label,
                        playheadUsProvider = playheadUsProvider,
                        onToggleKeyframe = { onToggleKeyframe(node.nodeId, control.key, safeCurrent) },
                    )
                },
                defaultValue = control.default.toFloat(),
                formatValue = { OperatorInspectorModel.formatParamValue(it, null, isInt = true) },
                onCancel = onCancelPreviewOverrides,
                onPreview = { v ->
                    onPreviewOverrides(
                        mapOf(
                            OverrideKey(node.nodeId, control.key) to
                                (if (v.isFinite()) v.roundToInt() else control.default).toFloat(),
                        ),
                    )
                },
                onCommit = { v ->
                    onCommitChannels(
                        node.nodeId,
                        mapOf(
                            control.key to
                                ParamChannel.constant(
                                    (if (v.isFinite()) v.roundToInt() else control.default).toFloat(),
                                ),
                        ),
                    )
                },
                onReset = {
                    onCommitChannels(
                        node.nodeId,
                        mapOf(control.key to ParamChannel.constant(control.default.toFloat())),
                    )
                },
                onToggleKeyframe = { onToggleKeyframe(node.nodeId, control.key, safeCurrent) },
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }

        is InspectorControlSpec.DiscreteChoiceControl -> {
            val rawValue = node.params[control.key]?.value ?: control.default.toFloat()
            val safeRaw = finiteOr(rawValue, control.default.toFloat())
            val safeMin = minOf(control.min, control.max)
            val safeMax = maxOf(control.min, control.max)
            val current = (if (safeRaw.isFinite()) safeRaw.roundToInt() else safeMin).coerceIn(safeMin, safeMax)
            val offsetIndex = (current.toLong() - safeMin.toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = control.label,
                        color = LocalKinetixColors.current.inkPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = control.labels.getOrElse(offsetIndex) { "$current" },
                        color = LocalKinetixColors.current.accentPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 120.dp),
                    )
                }
                if (control.labels.isEmpty()) {
                    // S001-18: no segments to render; the value badge above is the fallback.
                } else if (control.labels.size <= 3) {
                    ObsidianSegmentedBar(
                        items = control.labels,
                        selectedIndex = offsetIndex.coerceIn(0, control.labels.lastIndex),
                        onSelect = { idx ->
                            val value = (safeMin.toLong() + idx.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            onCommitChannels(
                                node.nodeId,
                                mapOf(control.key to ParamChannel.constant(value.toFloat())),
                            )
                        },
                        minTouchTarget = 48.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        control.labels.forEachIndexed { idx, label ->
                            val value = (safeMin.toLong() + idx.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                            val selected = value == current
                            Box(
                                modifier =
                                    Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                                        .background(
                                            if (selected) {
                                                LocalKinetixColors.current.accentPrimary
                                            } else {
                                                LocalKinetixColors.current.surfaceControl
                                            },
                                            RoundedCornerShape(StudioShapeTokens.radiusSm),
                                        ).semantics { this.selected = selected }
                                        .clickable(role = Role.Button) {
                                            onCommitChannels(
                                                node.nodeId,
                                                mapOf(control.key to ParamChannel.constant(value.toFloat())),
                                            )
                                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color =
                                        if (selected) {
                                            LocalKinetixColors.current.onAccent
                                        } else {
                                            LocalKinetixColors.current.inkSecondary
                                        },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        is InspectorControlSpec.ToggleControl -> {
            val current = (node.params[control.key]?.value ?: if (control.default) 1f else 0f) != 0f
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .toggleable(
                            value = current,
                            role = Role.Switch,
                            onValueChange = { next ->
                                onCommitChannels(
                                    node.nodeId,
                                    mapOf(control.key to ParamChannel.constant(if (next) 1f else 0f)),
                                )
                            },
                        ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = control.label,
                    color = LocalKinetixColors.current.inkPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (current) "On" else "Off",
                    color =
                        if (current) {
                            LocalKinetixColors.current.accentPrimary
                        } else {
                            LocalKinetixColors.current.inkSecondary
                        },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        is InspectorControlSpec.ColorSwatchControl -> {
            val color = readColor(node, control)
            val safeR = safeUnit(color.r)
            val safeG = safeUnit(color.g)
            val safeB = safeUnit(color.b)
            val safeA = safeUnit(color.a)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = control.label,
                    color = LocalKinetixColors.current.inkPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier =
                        Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(StudioShapeTokens.radiusSm))
                            .background(
                                Color(safeR, safeG, safeB, safeA),
                                RoundedCornerShape(StudioShapeTokens.radiusSm),
                            ).clickable(role = Role.Button) {
                                onColorPickRequest(
                                    color,
                                    { picked ->
                                        onPreviewOverrides(
                                            OperatorInspectorModel.colorOverrideValues(
                                                node.nodeId,
                                                control.key,
                                                picked.r,
                                                picked.g,
                                                picked.b,
                                                picked.a,
                                            ),
                                        )
                                    },
                                ) { picked ->
                                    onCommitChannels(
                                        node.nodeId,
                                        OperatorInspectorModel.colorChannels(
                                            control.key,
                                            picked.r,
                                            picked.g,
                                            picked.b,
                                            picked.a,
                                        ),
                                    )
                                }
                            }.padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text =
                            "#%02X%02X%02X".format(
                                (safeR * 255).roundToInt(),
                                (safeG * 255).roundToInt(),
                                (safeB * 255).roundToInt(),
                            ),
                        color = contrastInkFor(safeR, safeG, safeB),
                        fontSize = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        is InspectorControlSpec.Vec2Control -> {
            val channel = node.params[control.key]
            val splitY = node.params["${control.key}.y"]
            val x = finiteOr(channel?.value ?: control.defaultX, control.defaultX)
            val y = finiteOr(splitY?.value ?: channel?.valueY ?: control.defaultY, control.defaultY)
            Column(verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap)) {
                Text(
                    text = control.label,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = StudioDensityTokens.childIndent),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    InspectorParamSlider(
                        pointerKey = node.nodeId to "${control.key}.x",
                        tagKey = control.key,
                        label = "${control.label}.x",
                        valueText = OperatorInspectorModel.formatParamValue(x, control.unit),
                        min = minOf(control.defaultX, x) - 1f,
                        max = maxOf(control.defaultX, x) + 1f,
                        currentValue = x,
                        isInt = false,
                        showKeyframe = false,
                        defaultValue = control.defaultX,
                        formatValue = { OperatorInspectorModel.formatParamValue(it, control.unit) },
                        onCancel = onCancelPreviewOverrides,
                        onPreview = { v -> onPreviewOverrides(mapOf(OverrideKey(node.nodeId, control.key) to v)) },
                        onCommit = { v ->
                            onCommitChannels(node.nodeId, mapOf(control.key to ParamChannel.constant(v, y)))
                        },
                        onReset = {
                            onCommitChannels(
                                node.nodeId,
                                mapOf(control.key to ParamChannel.constant(control.defaultX, y)),
                            )
                        },
                        onToggleKeyframe = {},
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                    InspectorParamSlider(
                        pointerKey = node.nodeId to "${control.key}.y",
                        tagKey = "${control.key}.y",
                        label = "${control.label}.y",
                        valueText = OperatorInspectorModel.formatParamValue(y, control.unit),
                        min = minOf(control.defaultY, y) - 1f,
                        max = maxOf(control.defaultY, y) + 1f,
                        currentValue = y,
                        isInt = false,
                        showKeyframe = false,
                        defaultValue = control.defaultY,
                        formatValue = { OperatorInspectorModel.formatParamValue(it, control.unit) },
                        onCancel = onCancelPreviewOverrides,
                        onPreview = { v ->
                            onPreviewOverrides(mapOf(OverrideKey(node.nodeId, "${control.key}.y") to v))
                        },
                        onCommit = { v ->
                            onCommitChannels(
                                node.nodeId,
                                if (splitY != null) {
                                    mapOf(
                                        control.key to ParamChannel.constant(x, v),
                                        "${control.key}.y" to ParamChannel.constant(v),
                                    )
                                } else {
                                    mapOf(control.key to ParamChannel.constant(x, v))
                                },
                            )
                        },
                        onReset = {
                            onCommitChannels(
                                node.nodeId,
                                if (splitY != null) {
                                    mapOf(
                                        control.key to ParamChannel.constant(x, control.defaultY),
                                        "${control.key}.y" to ParamChannel.constant(control.defaultY),
                                    )
                                } else {
                                    mapOf(control.key to ParamChannel.constant(x, control.defaultY))
                                },
                            )
                        },
                        onToggleKeyframe = {},
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                }
            }
        }

        is InspectorControlSpec.Vec3Control -> {
            val channel = node.params[control.key]
            val splitY = node.params["${control.key}.y"]
            val x = finiteOr(channel?.value ?: control.defaultX, control.defaultX)
            val y = finiteOr(splitY?.value ?: channel?.valueY ?: control.defaultY, control.defaultY)
            val z = finiteOr(node.params["${control.key}.z"]?.value ?: control.defaultZ, control.defaultZ)
            Column(verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap)) {
                Text(
                    text = control.label,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = StudioDensityTokens.childIndent),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    VecComponentSlider(
                        nodeId = node.nodeId,
                        tagKey = control.key,
                        label = "${control.label}.x",
                        value = x,
                        unit = control.unit,
                        defaultValue = control.defaultX,
                        onPreviewOverrides = onPreviewOverrides,
                        onCommitChannels = onCommitChannels,
                        channelsFor = { v -> mapOf(control.key to ParamChannel.constant(v, y)) },
                        onCancel = onCancelPreviewOverrides,
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                    VecComponentSlider(
                        nodeId = node.nodeId,
                        tagKey = "${control.key}.y",
                        label = "${control.label}.y",
                        value = y,
                        unit = control.unit,
                        overrideKey = "${control.key}.y",
                        defaultValue = control.defaultY,
                        onPreviewOverrides = onPreviewOverrides,
                        onCommitChannels = onCommitChannels,
                        channelsFor = { v ->
                            if (splitY != null) {
                                mapOf(
                                    control.key to ParamChannel.constant(x, v),
                                    "${control.key}.y" to ParamChannel.constant(v),
                                )
                            } else {
                                mapOf(control.key to ParamChannel.constant(x, v))
                            }
                        },
                        onCancel = onCancelPreviewOverrides,
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                    VecComponentSlider(
                        nodeId = node.nodeId,
                        tagKey = "${control.key}.z",
                        label = "${control.label}.z",
                        value = z,
                        unit = control.unit,
                        overrideKey = "${control.key}.z",
                        defaultValue = control.defaultZ,
                        onPreviewOverrides = onPreviewOverrides,
                        onCommitChannels = onCommitChannels,
                        channelsFor = { v -> mapOf("${control.key}.z" to ParamChannel.constant(v)) },
                        onCancel = onCancelPreviewOverrides,
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                }
            }
        }

        is InspectorControlSpec.EulerAnglesControl -> {
            Column(verticalArrangement = Arrangement.spacedBy(StudioDensityTokens.childRowGap)) {
                Text(
                    text = control.label,
                    color = LocalKinetixColors.current.inkSecondary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = StudioDensityTokens.childIndent),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (axis in listOf("x", "y", "z")) {
                        val v = finiteOr(node.params["${control.key}.$axis"]?.value ?: 0f, 0f)
                        VecComponentSlider(
                            nodeId = node.nodeId,
                            tagKey = "${control.key}.$axis",
                            label = "${control.label}.$axis",
                            value = v,
                            unit = UnitType.DEGREES,
                            overrideKey = "${control.key}.$axis",
                            defaultValue = 0f,
                            onPreviewOverrides = onPreviewOverrides,
                            onCommitChannels = onCommitChannels,
                            channelsFor = { nv -> mapOf("${control.key}.$axis" to ParamChannel.constant(nv)) },
                            onCancel = onCancelPreviewOverrides,
                            onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                        )
                    }
                }
            }
        }

        is InspectorControlSpec.SplineActionControl -> {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(StudioShapeTokens.radiusMd))
                        .background(
                            LocalKinetixColors.current.surfaceControl,
                            RoundedCornerShape(StudioShapeTokens.radiusMd),
                        ).clickable(role = Role.Button) {
                            onSelectNode(node.nodeId)
                            onSplineAction()
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "Edit ${control.label.lowercase()} path",
                    color = LocalKinetixColors.current.accentPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
