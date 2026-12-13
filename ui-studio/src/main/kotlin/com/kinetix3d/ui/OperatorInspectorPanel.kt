/*
 * Kinetix3D Studio — :ui-studio
 * Schema-driven operator inspector: compact 2-action header + More overflow,
 * mode chips, pointer-stable sliders (transient preview, 1-Undo commit),
 * inline ColorSuite Lift/Gamma/Gain wheels, keyframe diamonds.
 */

package com.kinetix3d.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.model.Color4f
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.KinetixOperatorCatalog
import com.kinetix3d.model.KinetixOperatorSchema
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.ParamSpec
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.model.UnitType
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.ObsidianIconButton
import com.kinetix3d.ui.theme.ObsidianSegmentedBar
import com.kinetix3d.ui.theme.StudioCard
import com.kinetix3d.ui.theme.StudioIcons
import kotlin.math.abs
import kotlin.math.roundToInt

private const val KEYFRAME_TINT_NONE = 0
private const val KEYFRAME_TINT_AMBER = 1
private const val KEYFRAME_TINT_CYAN = 2

@Composable
fun OperatorInspectorPanel(
    node: GraphNode,
    modifier: Modifier = Modifier,
    playheadUsProvider: () -> Long = { 0L },
    onSelectNode: (String) -> Unit = {},
    onToggleBypass: (String) -> Unit = {},
    onDeleteNode: (String) -> Unit = {},
    onMoveNode: (String, Int) -> Unit = { _, _ -> },
    onCopyFx: (String) -> Unit = {},
    onResetParams: (String) -> Unit = {},
    onModeChanged: (String, String?) -> Unit = { _, _ -> },
    onOpenGlslEditor: () -> Unit = {},
    onSplineAction: () -> Unit = {},
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit = {},
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit = { _, _ -> },
    onToggleKeyframe: (String, String, Float) -> Unit = { _, _, _ -> },
    onColorPickRequest: (Color4f, (Color4f) -> Unit, (Color4f) -> Unit) -> Unit = { _, _, _ -> },
    onTextInputOrModalActiveChange: (Boolean) -> Unit = {},
) {
    val schema = KinetixOperatorCatalog.byId(node.schemaId)
    var menuOpen by remember(node.nodeId) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = schema?.displayName ?: node.schemaId,
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ObsidianIconButton(
                icon = if (node.enabled) StudioIcons.EyeOpen else StudioIcons.EyeClosed,
                contentDescription =
                    if (node.enabled) {
                        "Bypass ${schema?.displayName ?: node.schemaId}"
                    } else {
                        "Enable ${schema?.displayName ?: node.schemaId}"
                    },
                onClick = { onToggleBypass(node.nodeId) },
                minTouchTarget = 44.dp,
                tint =
                    if (node.enabled) {
                        LocalKinetixColors.current.accentPrimary
                    } else {
                        LocalKinetixColors.current.inkSecondary
                    },
            )
            Box {
                ObsidianIconButton(
                    icon = StudioIcons.MoreVert,
                    contentDescription = "More actions",
                    onClick = { menuOpen = true },
                    minTouchTarget = 44.dp,
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Move Up", maxLines = 1) },
                        onClick = {
                            menuOpen = false
                            onMoveNode(node.nodeId, -1)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Move Down", maxLines = 1) },
                        onClick = {
                            menuOpen = false
                            onMoveNode(node.nodeId, 1)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Copy FX", maxLines = 1) },
                        onClick = {
                            menuOpen = false
                            onCopyFx(node.nodeId)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Reset Defaults", maxLines = 1) },
                        onClick = {
                            menuOpen = false
                            onResetParams(node.nodeId)
                        },
                    )
                    if (node.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID) {
                        DropdownMenuItem(
                            text = { Text("GLSL Code", maxLines = 1) },
                            onClick = {
                                menuOpen = false
                                onOpenGlslEditor()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Delete", color = LocalKinetixColors.current.semanticDanger, maxLines = 1) },
                        onClick = {
                            menuOpen = false
                            onDeleteNode(node.nodeId)
                        },
                    )
                }
            }
        }

        if (node.schemaId == Stage3DAndSimSchemas.GLSL_SANDBOX_ID) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(LocalKinetixColors.current.surfaceControl, RoundedCornerShape(8.dp))
                        .border(1.dp, LocalKinetixColors.current.accentPrimary, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onOpenGlslEditor)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        StudioIcons.Code,
                        contentDescription = null,
                        tint = LocalKinetixColors.current.accentPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        "GLSL Code",
                        color = LocalKinetixColors.current.accentPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        if (schema == null) {
            Text(
                node.schemaId,
                color = LocalKinetixColors.current.inkSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false,
            )
            return@Column
        }

        val activeModeId = node.modeId ?: schema.modes.firstOrNull()?.modeId
        if (schema.modes.size > 1) {
            val labels = schema.modes.map { it.label }
            val selected = schema.modes.indexOfFirst { it.modeId == activeModeId }.coerceAtLeast(0)
            ObsidianSegmentedBar(
                items = labels,
                selectedIndex = selected,
                onSelect = { idx -> onModeChanged(node.nodeId, schema.modes[idx].modeId) },
                minTouchTarget = 44.dp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (node.schemaId == "kinetix.color-suite" && activeModeId == "cdl") {
            ColorWheelsSection(
                node = node,
                onPreviewOverrides = onPreviewOverrides,
                onCommitChannels = onCommitChannels,
            )
        }

        val controls = OperatorInspectorModel.controlSpecsFor(schema, node.modeId)
        for (control in controls) {
            InspectorControl(
                node = node,
                schema = schema,
                control = control,
                playheadUsProvider = playheadUsProvider,
                onSelectNode = onSelectNode,
                onSplineAction = onSplineAction,
                onPreviewOverrides = onPreviewOverrides,
                onCommitChannels = onCommitChannels,
                onToggleKeyframe = onToggleKeyframe,
                onColorPickRequest = onColorPickRequest,
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }
    }
}

@Composable
private fun InspectorControl(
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
) {
    when (control) {
        is InspectorControlSpec.SliderControl -> {
            val spec = specByKey(schema, control.key)
            val current = node.params[control.key]?.value ?: control.default
            InspectorParamSlider(
                pointerKey = node.nodeId to control.key,
                tagKey = control.key,
                label = control.label,
                valueText = OperatorInspectorModel.formatParamValue(current, control.unit),
                min = control.min,
                max = control.max,
                currentValue = current,
                isInt = false,
                keyframeTint = keyframeTint(node, control.key, playheadUsProvider),
                showKeyframe = true,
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
            val current = node.params[control.key]?.value ?: control.default.toFloat()
            InspectorParamSlider(
                pointerKey = node.nodeId to control.key,
                tagKey = control.key,
                label = control.label,
                valueText = OperatorInspectorModel.formatParamValue(current, null, isInt = true),
                min = control.min.toFloat(),
                max = control.max.toFloat(),
                currentValue = current,
                isInt = true,
                keyframeTint = keyframeTint(node, control.key, playheadUsProvider),
                showKeyframe = true,
                onPreview = { v ->
                    onPreviewOverrides(mapOf(OverrideKey(node.nodeId, control.key) to v.roundToInt().toFloat()))
                },
                onCommit = { v ->
                    onCommitChannels(
                        node.nodeId,
                        mapOf(control.key to ParamChannel.constant(v.roundToInt().toFloat())),
                    )
                },
                onReset = {
                    onCommitChannels(
                        node.nodeId,
                        mapOf(control.key to ParamChannel.constant(control.default.toFloat())),
                    )
                },
                onToggleKeyframe = { onToggleKeyframe(node.nodeId, control.key, current) },
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
            )
        }

        is InspectorControlSpec.DiscreteChoiceControl -> {
            val current =
                (node.params[control.key]?.value ?: control.default.toFloat())
                    .roundToInt()
                    .coerceIn(control.min, control.max)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                        text = control.labels.getOrElse(current - control.min) { "$current" },
                        color = LocalKinetixColors.current.accentPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (control.labels.size <= 3) {
                    ObsidianSegmentedBar(
                        items = control.labels,
                        selectedIndex = (current - control.min).coerceIn(0, control.labels.lastIndex),
                        onSelect = { idx ->
                            onCommitChannels(
                                node.nodeId,
                                mapOf(control.key to ParamChannel.constant((control.min + idx).toFloat())),
                            )
                        },
                        minTouchTarget = 44.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        control.labels.forEachIndexed { idx, label ->
                            val value = control.min + idx
                            val selected = value == current
                            Box(
                                modifier =
                                    Modifier
                                        .defaultMinSize(minHeight = 44.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (selected) {
                                                LocalKinetixColors.current.accentPrimary
                                            } else {
                                                LocalKinetixColors.current.surfaceControl
                                            },
                                            RoundedCornerShape(8.dp),
                                        ).border(
                                            1.dp,
                                            if (selected) {
                                                LocalKinetixColors.current.accentPrimary
                                            } else {
                                                LocalKinetixColors.current.dividerHairline
                                            },
                                            RoundedCornerShape(8.dp),
                                        ).clickable(role = Role.Button) {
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
                        .defaultMinSize(minHeight = 44.dp)
                        .clickable(role = Role.Switch) {
                            onCommitChannels(
                                node.nodeId,
                                mapOf(control.key to ParamChannel.constant(if (current) 0f else 1f)),
                            )
                        },
                verticalAlignment = Alignment.CenterVertically,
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
                )
            }
        }

        is InspectorControlSpec.ColorSwatchControl -> {
            val color = readColor(node, control)
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                            .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                Color(
                                    color.r.coerceIn(0f, 1f),
                                    color.g.coerceIn(0f, 1f),
                                    color.b.coerceIn(0f, 1f),
                                    color.a.coerceIn(0f, 1f),
                                ),
                                RoundedCornerShape(8.dp),
                            ).border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) {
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
                                (color.r.coerceIn(0f, 1f) * 255).roundToInt(),
                                (color.g.coerceIn(0f, 1f) * 255).roundToInt(),
                                (color.b.coerceIn(0f, 1f) * 255).roundToInt(),
                            ),
                        color = Color.White,
                        fontSize = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        is InspectorControlSpec.Vec2Control -> {
            val channel = node.params[control.key]
            val x = channel?.value ?: control.defaultX
            val y = channel?.valueY ?: control.defaultY
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                InspectorParamSlider(
                    pointerKey = node.nodeId to "${control.key}.x",
                    tagKey = control.key,
                    label = "${control.label}.x",
                    valueText = OperatorInspectorModel.formatParamValue(x, control.unit),
                    min = minOf(control.defaultX, x) - 1f,
                    max = maxOf(control.defaultX, x) + 1f,
                    currentValue = x,
                    isInt = false,
                    keyframeTint = KEYFRAME_TINT_NONE,
                    showKeyframe = false,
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
                    keyframeTint = KEYFRAME_TINT_NONE,
                    showKeyframe = false,
                    onPreview = { v -> onPreviewOverrides(mapOf(OverrideKey(node.nodeId, "${control.key}.y") to v)) },
                    onCommit = { v ->
                        onCommitChannels(node.nodeId, mapOf(control.key to ParamChannel.constant(x, v)))
                    },
                    onReset = {
                        onCommitChannels(
                            node.nodeId,
                            mapOf(control.key to ParamChannel.constant(x, control.defaultY)),
                        )
                    },
                    onToggleKeyframe = {},
                    onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                )
            }
        }

        is InspectorControlSpec.Vec3Control -> {
            val channel = node.params[control.key]
            val x = channel?.value ?: control.defaultX
            val y = channel?.valueY ?: control.defaultY
            val z = node.params["${control.key}.z"]?.value ?: control.defaultZ
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VecComponentSlider(
                    nodeId = node.nodeId,
                    tagKey = control.key,
                    label = "${control.label}.x",
                    value = x,
                    unit = control.unit,
                    onPreviewOverrides = onPreviewOverrides,
                    onCommitChannels = onCommitChannels,
                    channelsFor = { v -> mapOf(control.key to ParamChannel.constant(v, y)) },
                    onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                )
                VecComponentSlider(
                    nodeId = node.nodeId,
                    tagKey = "${control.key}.y",
                    label = "${control.label}.y",
                    value = y,
                    unit = control.unit,
                    overrideKey = "${control.key}.y",
                    onPreviewOverrides = onPreviewOverrides,
                    onCommitChannels = onCommitChannels,
                    channelsFor = { v -> mapOf(control.key to ParamChannel.constant(x, v)) },
                    onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                )
                VecComponentSlider(
                    nodeId = node.nodeId,
                    tagKey = "${control.key}.z",
                    label = "${control.label}.z",
                    value = z,
                    unit = control.unit,
                    overrideKey = "${control.key}.z",
                    onPreviewOverrides = onPreviewOverrides,
                    onCommitChannels = onCommitChannels,
                    channelsFor = { v -> mapOf("${control.key}.z" to ParamChannel.constant(v)) },
                    onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                )
            }
        }

        is InspectorControlSpec.EulerAnglesControl -> {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (axis in listOf("x", "y", "z")) {
                    val v = node.params["${control.key}.$axis"]?.value ?: 0f
                    VecComponentSlider(
                        nodeId = node.nodeId,
                        tagKey = "${control.key}.$axis",
                        label = "${control.label}.$axis",
                        value = v,
                        unit = UnitType.DEGREES,
                        overrideKey = "${control.key}.$axis",
                        onPreviewOverrides = onPreviewOverrides,
                        onCommitChannels = onCommitChannels,
                        channelsFor = { nv -> mapOf("${control.key}.$axis" to ParamChannel.constant(nv)) },
                        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                    )
                }
            }
        }

        is InspectorControlSpec.SplineActionControl -> {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(LocalKinetixColors.current.surfaceControl, RoundedCornerShape(8.dp))
                        .border(1.dp, LocalKinetixColors.current.dividerHairline, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) {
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

@Composable
private fun VecComponentSlider(
    nodeId: String,
    tagKey: String,
    label: String,
    value: Float,
    unit: UnitType?,
    overrideKey: String = tagKey,
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit,
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit,
    channelsFor: (Float) -> Map<String, ParamChannel>,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
) {
    InspectorParamSlider(
        pointerKey = nodeId to tagKey,
        tagKey = tagKey,
        label = label,
        valueText = OperatorInspectorModel.formatParamValue(value, unit),
        min = value - 1f,
        max = value + 1f,
        currentValue = value,
        isInt = false,
        keyframeTint = KEYFRAME_TINT_NONE,
        showKeyframe = false,
        onPreview = { v -> onPreviewOverrides(mapOf(OverrideKey(nodeId, overrideKey) to v)) },
        onCommit = { v -> onCommitChannels(nodeId, channelsFor(v)) },
        onReset = { onCommitChannels(nodeId, channelsFor(value)) },
        onToggleKeyframe = {},
        onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
    )
}

private fun specByKey(
    schema: KinetixOperatorSchema,
    key: String,
): ParamSpec? = schema.params.firstOrNull { it.key == key }

private fun readColor(
    node: GraphNode,
    control: InspectorControlSpec.ColorSwatchControl,
): Color4f =
    Color4f(
        node.params["${control.key}.r"]?.value ?: control.defaultR,
        node.params["${control.key}.g"]?.value ?: control.defaultG,
        node.params["${control.key}.b"]?.value ?: control.defaultB,
        node.params["${control.key}.a"]?.value ?: control.defaultA,
    )

@Composable
private fun keyframeTint(
    node: GraphNode,
    key: String,
    playheadUsProvider: () -> Long,
): Int {
    val provider = rememberUpdatedState(playheadUsProvider)
    val playhead = provider.value()
    val curve = node.params[key]?.curve
    if (curve == null || curve.isEmpty) return KEYFRAME_TINT_NONE
    val near = curve.keyframes.any { abs(it.timeUs - playhead) <= 16_667L }
    return if (near) KEYFRAME_TINT_CYAN else KEYFRAME_TINT_AMBER
}

/**
 * Pointer-stable parameter slider: [pointerInput] keys only on node+param
 * identity (never the live value); drags preview transiently, pointer-up
 * commits exactly once, double-tap resets to the spec default.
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
    keyframeTint: Int,
    showKeyframe: Boolean,
    onPreview: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    onReset: () -> Unit,
    onToggleKeyframe: () -> Unit,
    onTextInputOrModalActiveChange: (Boolean) -> Unit,
) {
    val range = (max - min).takeIf { it > 0f } ?: 1f

    fun fractionOf(v: Float): Float = ((v - min) / range).coerceIn(0f, 1f)

    fun valueFor(f: Float): Float {
        val v = min + f.coerceIn(0f, 1f) * range
        return if (isInt) v.roundToInt().toFloat() else v
    }
    var frac by remember(pointerKey) { mutableFloatStateOf(fractionOf(currentValue)) }
    var dragging by remember(pointerKey) { mutableStateOf(false) }
    var lastTapUptime by remember(pointerKey) { mutableLongStateOf(0L) }
    LaunchedEffect(currentValue, min, max) {
        if (!dragging) frac = fractionOf(currentValue)
    }
    val livePreview by rememberUpdatedState(onPreview)
    val liveCommit by rememberUpdatedState(onCommit)
    val liveReset by rememberUpdatedState(onReset)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                color = LocalKinetixColors.current.inkPrimary,
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PrecisionValuePill(
                label = label,
                valueText = valueText,
                showLabel = false,
                minTouchTarget = 44.dp,
                onTextInputOrModalActiveChange = onTextInputOrModalActiveChange,
                onCommit = { text ->
                    text.toFloatOrNull()?.let { parsed -> liveCommit(parsed.coerceIn(min, max)) }
                },
            )
            if (showKeyframe) {
                val tint =
                    when (keyframeTint) {
                        KEYFRAME_TINT_CYAN -> LocalKinetixColors.current.accentPrimary
                        KEYFRAME_TINT_AMBER -> LocalKinetixColors.current.semanticWarn
                        else -> LocalKinetixColors.current.inkSecondary
                    }
                ObsidianIconButton(
                    icon = StudioIcons.KeyframeDiamond,
                    contentDescription = "Toggle keyframe for $label",
                    onClick = onToggleKeyframe,
                    minTouchTarget = 44.dp,
                    tint = tint,
                )
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .testTag("inspector_slider_$tagKey")
                    .pointerInput(pointerKey) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val downUptime = down.uptimeMillis
                            var f = (down.position.x / w).coerceIn(0f, 1f)
                            frac = f
                            dragging = true
                            livePreview(valueFor(f))
                            var movedFar = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.pressed } ?: break
                                f = (change.position.x / w).coerceIn(0f, 1f)
                                if (abs(change.position.x - down.position.x) > 24f) movedFar = true
                                frac = f
                                livePreview(valueFor(f))
                                change.consume()
                            }
                            dragging = false
                            val isDoubleTap =
                                !movedFar &&
                                    (downUptime - lastTapUptime) in 0..400 &&
                                    lastTapUptime != 0L
                            lastTapUptime = downUptime
                            if (isDoubleTap) {
                                liveReset()
                            } else {
                                liveCommit(valueFor(f))
                            }
                        }
                    },
        ) {
            val inspectorSliderColors = LocalKinetixColors.current
            Canvas(Modifier.matchParentSize()) {
                val cy = size.height / 2f
                val thumbX = frac * size.width
                drawLine(
                    color = inspectorSliderColors.dividerHairline,
                    start = Offset(0f, cy),
                    end = Offset(size.width, cy),
                    strokeWidth = 6f,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = inspectorSliderColors.accentPrimary,
                    start = Offset(0f, cy),
                    end = Offset(thumbX, cy),
                    strokeWidth = 6f,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = inspectorSliderColors.accentPrimary, radius = 11f, center = Offset(thumbX, cy))
                drawCircle(color = inspectorSliderColors.onAccent, radius = 5f, center = Offset(thumbX, cy))
            }
        }
    }
}

/** Inline Lift/Gamma/Gain chromatic wheels for ColorSuite CDL mode. */
@Composable
private fun ColorWheelsSection(
    node: GraphNode,
    onPreviewOverrides: (Map<OverrideKey, Float>) -> Unit,
    onCommitChannels: (String, Map<String, ParamChannel>) -> Unit,
) {
    var wheelIndex by remember(node.nodeId) { mutableStateOf(1) } // 0 Lift, 1 Gamma, 2 Gain
    val wheelKeys = listOf("lift", "gamma", "gain")
    val wheelKey = wheelKeys[wheelIndex]
    val defaults =
        when (wheelKey) {
            "lift" -> Triple(0f, 0f, 0f)
            "gamma" -> Triple(0.5f, 0.5f, 0.5f)
            else -> Triple(1f, 1f, 1f)
        }
    val range = if (wheelKey == "gain") 1.2f else 0.8f
    val curR = node.params["$wheelKey.r"]?.value ?: defaults.first
    val curG = node.params["$wheelKey.g"]?.value ?: defaults.second
    val curB = node.params["$wheelKey.b"]?.value ?: defaults.third
    val curA = node.params["$wheelKey.a"]?.value ?: 1f

    fun rgbFor(
        fx: Float,
        fy: Float,
    ): Triple<Float, Float, Float> {
        val dx = (fx - 0.5f) * range
        val dy = (fy - 0.5f) * range
        return Triple(
            (defaults.first + dx).coerceIn(0f, 2f),
            (defaults.second - (dx + dy) * 0.5f).coerceIn(0f, 2f),
            (defaults.third + dy).coerceIn(0f, 2f),
        )
    }

    StudioCard(modifier = Modifier.fillMaxWidth()) {
        ObsidianSegmentedBar(
            items = listOf("Lift", "Gamma", "Gain"),
            selectedIndex = wheelIndex,
            onSelect = { wheelIndex = it },
            minTouchTarget = 44.dp,
            modifier = Modifier.fillMaxWidth(),
        )
        val previewState by rememberUpdatedState(onPreviewOverrides)
        val commitState by rememberUpdatedState(onCommitChannels)
        Box(
            modifier =
                Modifier
                    .size(136.dp)
                    .align(Alignment.CenterHorizontally)
                    .testTag("color_wheel_$wheelKey")
                    .pointerInput(node.nodeId, wheelKey) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()

                            fun applyAt(pos: Offset) {
                                val fx = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val fy = (pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val (r, g, b) = rgbFor(fx, fy)
                                previewState(
                                    OperatorInspectorModel.colorOverrideValues(
                                        node.nodeId,
                                        wheelKey,
                                        r,
                                        g,
                                        b,
                                        curA,
                                    ),
                                )
                            }
                            applyAt(down.position)
                            var last = down.position
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.pressed } ?: break
                                last = change.position
                                applyAt(last)
                                change.consume()
                            }
                            val fx = (last.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val fy = (last.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val (r, g, b) = rgbFor(fx, fy)
                            commitState(
                                node.nodeId,
                                OperatorInspectorModel.colorChannels(wheelKey, r, g, b, curA),
                            )
                        }
                    },
        ) {
            val knobFx = ((curR - defaults.first) / range + 0.5f).coerceIn(0f, 1f)
            val knobFy = ((curB - defaults.third) / range + 0.5f).coerceIn(0f, 1f)
            val inspectorWheelColors = LocalKinetixColors.current
            Canvas(Modifier.matchParentSize()) {
                drawCircle(
                    color = inspectorWheelColors.surfaceControl,
                    radius = size.minDimension / 2f,
                    center = center,
                )
                drawCircle(
                    color = inspectorWheelColors.accentPrimary,
                    radius = size.minDimension / 2f,
                    center = center,
                    style =
                        androidx.compose.ui.graphics.drawscope
                            .Stroke(width = 2f),
                )
                drawLine(
                    color = inspectorWheelColors.dividerHairline,
                    start = Offset(center.x, 0f),
                    end = Offset(center.x, size.height),
                    strokeWidth = 1.5f,
                )
                drawLine(
                    color = inspectorWheelColors.dividerHairline,
                    start = Offset(0f, center.y),
                    end = Offset(size.width, center.y),
                    strokeWidth = 1.5f,
                )
                drawCircle(
                    color = inspectorWheelColors.accentPrimary,
                    radius = 9f,
                    center = Offset(knobFx * size.width, knobFy * size.height),
                )
                drawCircle(
                    color = inspectorWheelColors.onAccent,
                    radius = 4f,
                    center = Offset(knobFx * size.width, knobFy * size.height),
                )
            }
        }
        // Master level slider (green channel anchor; shifts RGB together).
        var masterStart by remember(node.nodeId, wheelKey) { mutableStateOf(Triple(curR, curG, curB)) }
        InspectorParamSlider(
            pointerKey = node.nodeId to "$wheelKey.master",
            tagKey = "$wheelKey.master",
            label = "${wheelKey.replaceFirstChar { it.uppercase() }} Master",
            valueText = OperatorInspectorModel.formatParamValue(curG, null),
            min = defaults.second - range,
            max = defaults.second + range,
            currentValue = curG,
            isInt = false,
            keyframeTint = KEYFRAME_TINT_NONE,
            showKeyframe = false,
            onPreview = { v ->
                val delta = v - masterStart.second
                onPreviewOverrides(
                    OperatorInspectorModel.colorOverrideValues(
                        node.nodeId,
                        wheelKey,
                        (masterStart.first + delta).coerceIn(0f, 2f),
                        v.coerceIn(0f, 2f),
                        (masterStart.third + delta).coerceIn(0f, 2f),
                        curA,
                    ),
                )
            },
            onCommit = { v ->
                val delta = v - masterStart.second
                onCommitChannels(
                    node.nodeId,
                    OperatorInspectorModel.colorChannels(
                        wheelKey,
                        (masterStart.first + delta).coerceIn(0f, 2f),
                        v.coerceIn(0f, 2f),
                        (masterStart.third + delta).coerceIn(0f, 2f),
                        curA,
                    ),
                )
                masterStart = Triple(curR + delta, v, curB + delta)
            },
            onReset = {
                onCommitChannels(
                    node.nodeId,
                    OperatorInspectorModel.colorChannels(
                        wheelKey,
                        defaults.first,
                        defaults.second,
                        defaults.third,
                        curA,
                    ),
                )
            },
            onToggleKeyframe = {},
            onTextInputOrModalActiveChange = {},
        )
    }
}
