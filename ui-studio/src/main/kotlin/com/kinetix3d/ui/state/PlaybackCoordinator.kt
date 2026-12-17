/*
 * Kinetix3D Studio — :ui-studio
 * Playback owner: hoisted PlaybackClock, transport flags, audio lifecycle and
 * the per-frame tick advance. The playhead lives in a non-delegated
 * MutableLongState owned by [StudioStateHolder] so root recomposition stays 0.
 */

package com.kinetix3d.ui.state

import android.content.Context
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import com.kinetix3d.media.AudioPlayback
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.media.TimelineAudioPlayback
import com.kinetix3d.model.ProjectState
import com.kinetix3d.render.playback.PlaybackClock

/**
 * Centralized EOF rewind: starting playback at or past the timeline end restarts
 * from 0 so audio/clock never stall at durationUs; negatives clamp to 0.
 */
internal fun resolvePlaybackStartUs(
    currentPlayheadUs: Long,
    durationUs: Long,
): Long = if (durationUs > 0L && currentPlayheadUs >= durationUs) 0L else currentPlayheadUs.coerceAtLeast(0L)

/**
 * Audio-master position gate: an inactive transport (paused/stopped) or a
 * seek-pending null position must never be treated as a valid master clock.
 */
internal fun resolveAudioMasterPositionUs(
    isActive: Boolean,
    positionUsOrNull: () -> Long?,
): Long? = if (isActive) positionUsOrNull() else null

@Stable
class PlaybackCoordinator(
    /** Non-delegated hot playhead state (only read in leaf scopes). */
    val playheadUsState: MutableLongState = mutableLongStateOf(0L),
    durationUs: Long = 1L,
    frameRate: Double = 60.0,
) {
    /** Hoisted monotonic clock: survives Timeline <-> Trackpad <-> Curve <-> Node Studio swaps. */
    val clock: PlaybackClock = PlaybackClock(durationUs, frameRate)

    val isPlayingState = mutableStateOf(false)
    val mutedState = mutableStateOf(false)
    val audioPlaybackState = mutableStateOf<AudioPlayback?>(null)

    /** Multi-track preview engine (TASK-P0D §1.3); null until opened from ProjectState. */
    val timelineAudioState = mutableStateOf<TimelineAudioPlayback?>(null)

    /**
     * Open/replace the multi-track preview from the current project state.
     * [duckingByClipId] carries the sidecar fade-curve/sidechain metadata and
     * [context] enables SAF `content://` sources (null in pure-JVM tests).
     */
    fun openTimelineAudio(
        state: ProjectState,
        context: Context? = null,
        duckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
    ): TimelineAudioPlayback {
        val playback =
            TimelineAudioPlayback(
                TimelineAudioMixPlan.fromProjectState(state, duckingByClipId),
                context,
            )
        timelineAudioState.value?.close()
        timelineAudioState.value = playback
        return playback
    }

    /** Close the multi-track preview engine (idempotent). */
    fun closeTimelineAudio() {
        timelineAudioState.value?.close()
        timelineAudioState.value = null
    }

    /** Keep the clock bounds in sync with the edited timeline. */
    fun updateTimeline(
        durationUs: Long,
        fps: Double,
    ) {
        clock.durationUs = durationUs
        clock.frameRate = fps
    }

    /** User scrub / keyboard seek only: this is the ONLY path that re-anchors the clock. */
    fun onPlayheadChange(ptsUs: Long) {
        val clamped = ptsUs.coerceIn(0L, clock.durationUs.coerceAtLeast(0L))
        playheadUsState.longValue = clamped
        clock.seekTo(clamped, System.nanoTime())
    }

    /**
     * Centralized transport toggle (timeline transport, hardware Spacebar/L):
     * rewinds the playhead to 0 before isPlaying becomes true when starting at
     * or past the timeline end, so audio sync never starts at durationUs.
     */
    fun setPlaying(playing: Boolean) {
        if (playing && clock.durationUs > 0L && playheadUsState.longValue >= clock.durationUs) {
            onPlayheadChange(0L)
        }
        isPlayingState.value = playing
    }

    fun togglePlayback() = setPlaying(!isPlayingState.value)

    /** Audio-master position (absolute timeline us) or null when silent. */
    fun audioPositionUs(audioPlayback: AudioPlayback?): Long? {
        val playback = audioPlayback ?: return null
        return resolveAudioMasterPositionUs(playback.isActive()) {
            playback.positionUsOrNull()?.let { playback.startPtsUs() + it }
        }
    }

    /**
     * One frame of the playback loop. Audio is the master clock and re-syncs the
     * wall clock; otherwise the monotonic wall clock is read via
     * [PlaybackClock.framePtsUsAt] and NEVER seekTo/reset.
     */
    fun advanceFrame(
        frameNanos: Long,
        audioPositionUs: Long?,
    ): Long {
        val nextPts =
            if (audioPositionUs != null) {
                clock.seekTo(audioPositionUs, frameNanos)
                // seekTo clamps the clock anchor, but the audio master keeps
                // rendering silence past the timeline end; returning the raw
                // audio position would push the playhead (and every ticket)
                // unboundedly past durationUs with loop off.
                audioPositionUs.coerceIn(0L, clock.durationUs)
            } else {
                clock.framePtsUsAt(frameNanos)
            }
        playheadUsState.longValue = nextPts
        return nextPts
    }

    fun play(nowNanos: Long = System.nanoTime()) {
        clock.play(nowNanos)
    }

    fun pause(nowNanos: Long = System.nanoTime()) {
        clock.pause(nowNanos)
    }

    /**
     * Opens the audio source (original clip, never the video-only proxy).
     * [context] is forwarded for SAF `content://` sources (null in pure-JVM tests).
     */
    fun openAudioSource(
        sourcePath: String?,
        context: Context? = null,
    ): AudioPlayback? {
        audioPlaybackState.value?.close()
        val playback = sourcePath?.let { AudioPlayback(it, context) }
        audioPlaybackState.value = playback
        return playback
    }

    /** Closes the active audio source (idempotent). */
    fun closeAudioSource() {
        audioPlaybackState.value?.close()
        audioPlaybackState.value = null
        closeTimelineAudio()
    }

    /** Applies the 3-band EQ to the active audio source. */
    fun applyEq(
        lowDb: Float,
        midDb: Float,
        highDb: Float,
    ) {
        audioPlaybackState.value?.setEq(lowDb, midDb, highDb)
    }

    /** Starts/stops audio transport in lockstep with video playback. */
    fun syncAudioTransport(
        playing: Boolean,
        muted: Boolean,
        playheadUs: Long,
    ) {
        val playback = audioPlaybackState.value
        if (playing) {
            playback?.start(resolvePlaybackStartUs(playheadUs, clock.durationUs))
            playback?.setVolume(if (muted) 0f else 1f)
        } else {
            playback?.stop()
        }
    }

    /**
     * Playback tick loop: audio is the master clock when present; otherwise the
     * wall clock advances monotonically (no seekTo reset per frame).
     */
    suspend fun runPlaybackTickLoop(
        isPlaying: () -> Boolean,
        stop: () -> Unit,
        playheadUs: () -> Long,
        audioPositionUs: () -> Long?,
    ) {
        if (!isPlaying()) {
            pause()
            return
        }
        val startNanos = System.nanoTime()
        val startUs = resolvePlaybackStartUs(playheadUs(), clock.durationUs)
        // EOF rewind must be visible to the first frame: the stale durationUs
        // playhead would otherwise re-park the transport on the next tick.
        playheadUsState.longValue = startUs
        clock.seekTo(startUs, startNanos)
        try {
            clock.play(startNanos)
            while (isPlaying()) {
                androidx.compose.runtime.withFrameNanos { frameNanos ->
                    val audio = audioPositionUs()
                    val nextPts = advanceFrame(frameNanos, audio)
                    // Audio-master EOF: the clamped playhead reaches durationUs
                    // while clock.isPlaying stays true (seekTo re-anchors), so
                    // stop on the playhead bound for both clock sources.
                    if ((audio == null && !clock.isPlaying) || nextPts >= clock.durationUs) stop()
                }
            }
        } finally {
            pause()
        }
    }
}
