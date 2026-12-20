/*
 * Kinetix3D Studio — :ui-studio
 * Extracted AI tracking / cutout card, audio-reactive preset card and beat
 * detection card. AI jobs live in AiTrackingJobs.kt; this file is pure UI.
 */

package com.kinetix3d.ui.inspector

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.ui.AudioReactivePresets
import com.kinetix3d.ui.applyAudioPreset
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.theme.LocalKinetixColors
import com.kinetix3d.ui.theme.StudioCapsuleSlider
import com.kinetix3d.ui.theme.StudioCard
import kotlinx.coroutines.CoroutineScope

/** Clamps finite values to 0..1 and maps non-finite values to [fallback] (NaN.coerceIn is NaN). */
private fun finiteUnit(
    value: Float,
    fallback: Float = 0f,
): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else fallback

/** Shared >= 44.dp tonal action button used by the AI and audio-reactive cards. */
@Composable
internal fun AiCardActionButton(
    label: String,
    testTag: String,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalKinetixColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
                .testTag(testTag),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colors.surfaceElevated,
                contentColor = colors.accentPrimary,
            ),
    ) {
        Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** AI motion tracking + offline subject cutout card (Inspector FX Stack pill). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiTrackingCutoutCard(
    holder: StudioStateHolder,
    fxClipId: String?,
    platformApi: PlatformApi? = null,
) {
    val colors = LocalKinetixColors.current
    val context = LocalContext.current
    val isTracking = holder.isTrackingMotionState.value
    val isGeneratingMatte = holder.isGeneratingMatteState.value
    val aiBusy = isTracking || isGeneratingMatte
    val hasClip = fxClipId != null
    StudioCard {
        Text(
            "AI Tracking & Cutout",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!hasClip) {
            Text(
                "Select a video clip first",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiCardActionButton(
                label = "Track Point",
                testTag = "ai_track_point",
                contentDescription = "Track point motion",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchMotionTrackingJob(holder, context, it, "point") } },
            )
            AiCardActionButton(
                label = "Track Planar",
                testTag = "ai_track_planar",
                contentDescription = "Track planar surface",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchMotionTrackingJob(holder, context, it, "planar") } },
            )
            AiCardActionButton(
                label = "Auto Cutout",
                testTag = "ai_auto_cutout",
                contentDescription = "Auto subject cutout",
                enabled = hasClip && !aiBusy,
                onClick = { fxClipId?.let { launchAutoCutoutJob(holder, context, it, platformApi) } },
            )
            if (aiBusy) {
                AiCardActionButton(
                    label = "Cancel",
                    testTag = "ai_cancel_job",
                    contentDescription = "Cancel AI job",
                    enabled = true,
                    onClick = { holder.cancelAiJobs() },
                )
            }
        }
        if (aiBusy) {
            if (isTracking) {
                LinearProgressIndicator(
                    progress = { finiteUnit(holder.trackingProgressState.floatValue) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Motion tracking progress" }
                            .testTag("ai_tracking_progress"),
                )
            } else {
                LinearProgressIndicator(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Generating cutout matte" }
                            .testTag("ai_matte_progress"),
                )
            }
        }
        holder.trackingStatusMessageState.value?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        holder.matteStatusMessageState.value?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** Audio-reactive preset card (FX Stack pill + below the beat card elsewhere). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioReactiveCard(
    holder: StudioStateHolder,
    fxClipId: String?,
    beatDetectionScope: CoroutineScope? = null,
    showDetectBeatsCta: Boolean = true,
) {
    val colors = LocalKinetixColors.current
    val context = LocalContext.current
    val hasClip = fxClipId != null
    val bands = holder.audioBandsState.value
    StudioCard {
        Text(
            "Audio Reactive",
            color = colors.inkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (!hasClip) {
            Text(
                "Select a video clip first",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AiCardActionButton(
                label = "Bass Pulse",
                testTag = "audio_preset_bass_pulse",
                contentDescription = "Apply Bass Pulse audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.BASS_PULSE) },
            )
            AiCardActionButton(
                label = "Beat Shake",
                testTag = "audio_preset_beat_shake",
                contentDescription = "Apply Beat Shake audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.BEAT_SHAKE) },
            )
            AiCardActionButton(
                label = "Highs Glow",
                testTag = "audio_preset_highs_glow",
                contentDescription = "Apply Highs Glow audio reactive preset",
                enabled = hasClip,
                onClick = { applyAudioPreset(holder, fxClipId, AudioReactivePresets.HIGHS_GLOW) },
            )
        }
        if (showDetectBeatsCta && bands == null) {
            Text(
                "Detect Beats first for live audio reactivity",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val isDetecting = holder.isDetectingBeatsState.value
            Button(
                onClick = {
                    holder.launchBeatDetection(beatDetectionScope ?: holder.mediaImport.scope, context)
                },
                enabled = !isDetecting,
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            contentDescription =
                                if (isDetecting) "Detecting audio beats" else "Detect audio beats"
                        }.testTag("audio_reactive_detect_beats"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    if (isDetecting) "Detecting\u2026" else "Detect Beats",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (!showDetectBeatsCta && bands == null) {
            Text(
                "Run Detect Beats above to bind audio bands",
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Beat detection controls (audio tab / media tab). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BeatDetectionCard(
    holder: StudioStateHolder,
    beatDetectionScope: CoroutineScope? = null,
) {
    val colors = LocalKinetixColors.current
    val fallbackScope = rememberCoroutineScope()
    val effectiveScope = beatDetectionScope ?: fallbackScope
    val context = LocalContext.current
    val isDetecting = holder.isDetectingBeatsState.value
    val bpm = holder.detectedBpmState.value
    val safeBpm = if (bpm.isFinite() && bpm > 0f) bpm else 0f
    val tnumStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Beat Detection",
            color = colors.inkSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        Button(
            onClick = { holder.launchBeatDetection(effectiveScope, context) },
            enabled = !isDetecting,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription =
                            when {
                                isDetecting -> "Detecting audio beats"
                                safeBpm > 0f -> "Detect audio beats, current ${safeBpm.toInt()} BPM"
                                else -> "Detect audio beats"
                            }
                    }.testTag("btn_detect_beats"),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.accentPrimary,
                ),
        ) {
            Text(
                when {
                    isDetecting -> "Detecting\u2026"
                    safeBpm > 0f -> "Detect Beats (${safeBpm.toInt()} BPM)"
                    else -> "Detect Beats"
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                style = tnumStyle,
            )
        }
        if (isDetecting) {
            Button(
                onClick = { holder.cancelBeatDetection() },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "Cancel beat detection" }
                        .testTag("btn_cancel_beat_detect"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text("Cancel", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
        val safeSensitivity = finiteUnit(holder.beatSensitivityState.floatValue)
        StudioCapsuleSlider(
            label = "Beat sensitivity",
            value = safeSensitivity,
            valueRange = 0f..1f,
            formattedValue = "${(safeSensitivity * 100).toInt()}%",
            onValueChange = { holder.beatSensitivityState.floatValue = finiteUnit(it) },
            onValueChangeFinished = {},
            modifier = Modifier.fillMaxWidth().testTag("slider_beat_sensitivity"),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val showBeats = holder.showBeatMarkersState.value
            Button(
                onClick = { holder.showBeatMarkersState.value = !showBeats },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = androidx.compose.ui.semantics.Role.Checkbox
                            toggleableState = ToggleableState(showBeats)
                            stateDescription = if (showBeats) "Shown" else "Hidden"
                        }.testTag("chip_toggle_beat_markers"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text(
                    if (showBeats) "Beats Shown" else "Beats Hidden",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val snapEnabled = holder.beatSnapEnabledState.value
            Button(
                onClick = { holder.beatSnapEnabledState.value = !snapEnabled },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) {
                            role = androidx.compose.ui.semantics.Role.Checkbox
                            toggleableState = ToggleableState(snapEnabled)
                            stateDescription = if (snapEnabled) "Enabled" else "Disabled"
                        }.testTag("chip_toggle_beat_snap"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text("Snap to Beats", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = {
                    holder.beatMarkersUsState.value = emptyList()
                    holder.detectedBpmState.value = 0f
                    holder.beatDetectStatusMessageState.value = "Beats cleared"
                    holder.audioBandsState.value = null
                },
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "Clear beats" }
                        .testTag("chip_clear_beats"),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = colors.surfaceElevated,
                        contentColor = colors.accentPrimary,
                    ),
            ) {
                Text("Clear Beats", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
        val statusMessage = holder.beatDetectStatusMessageState.value
        if (statusMessage.isNotEmpty()) {
            Text(
                statusMessage,
                color = colors.inkSecondary,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("beat_detect_status_message"),
            )
        }
    }
}
