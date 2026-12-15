/*
 * Kinetix3D Studio — engine-render
 * Phase 6B pure-JVM export muxing policy: interleaved video/audio
 * MediaMuxer.start() barrier and t = 0 AAC priming. No android.*.
 */

package com.kinetix3d.render.export

/** Track kind for the muxer barrier. */
enum class MuxTrackKind {
    VIDEO,
    AUDIO,
}

/** Decision returned when a track format becomes available. */
enum class MuxerStartDecision {
    /** Track recorded; wait for more tracks. */
    WAIT,

    /** All expected tracks are present: start the muxer exactly once. */
    START,

    /** Muxer already started. */
    ALREADY_STARTED,
}

/**
 * Interleaved video/audio [android.media.MediaMuxer] start barrier.
 *
 * The muxer MUST NOT start until every expected track has been added
 * (`INFO_OUTPUT_FORMAT_CHANGED` from each encoder), otherwise samples from
 * the late track are silently dropped. This class is the pure decision core.
 */
class ExportMuxerGate {
    private var expectedVideo = false
    private var expectedAudio = false
    private var videoTrack = -1
    private var audioTrack = -1
    private var started = false
    private var videoUnavailable = false
    private var audioUnavailable = false

    /** Declare which tracks this export will produce. */
    fun expect(
        video: Boolean,
        audio: Boolean,
    ) {
        expectedVideo = video
        expectedAudio = audio
        videoUnavailable = false
        audioUnavailable = false
        if (!video) videoTrack = -1
        if (!audio) audioTrack = -1
    }

    /**
     * Signal that [kind] will never produce a track (silent/empty audio range,
     * encoder failure): drops it from the barrier so the other encoder can
     * start instead of deadlocking.
     */
    fun markTrackUnavailable(kind: MuxTrackKind): MuxerStartDecision {
        if (started) return MuxerStartDecision.ALREADY_STARTED
        when (kind) {
            MuxTrackKind.VIDEO -> {
                expectedVideo = false
                videoUnavailable = true
            }

            MuxTrackKind.AUDIO -> {
                expectedAudio = false
                audioUnavailable = true
            }
        }
        return if (allExpectedPresent()) MuxerStartDecision.START else MuxerStartDecision.WAIT
    }

    /** True when [kind] was explicitly marked unavailable for this muxer. */
    fun isTrackUnavailable(kind: MuxTrackKind): Boolean =
        when (kind) {
            MuxTrackKind.VIDEO -> videoUnavailable
            MuxTrackKind.AUDIO -> audioUnavailable
        }

    /** Record a track format; returns whether the muxer should start now. */
    fun onTrackAdded(
        kind: MuxTrackKind,
        trackIndex: Int,
    ): MuxerStartDecision {
        require(trackIndex >= 0) { "trackIndex must be >= 0" }
        if (started) return MuxerStartDecision.ALREADY_STARTED
        when (kind) {
            MuxTrackKind.VIDEO -> videoTrack = trackIndex
            MuxTrackKind.AUDIO -> audioTrack = trackIndex
        }
        return if (allExpectedPresent()) MuxerStartDecision.START else MuxerStartDecision.WAIT
    }

    /** Mark the muxer as started (call exactly once, after [onTrackAdded] returns START). */
    fun markStarted() {
        started = true
    }

    fun isStarted(): Boolean = started

    fun trackIndex(kind: MuxTrackKind): Int =
        when (kind) {
            MuxTrackKind.VIDEO -> videoTrack
            MuxTrackKind.AUDIO -> audioTrack
        }

    fun hasTrack(kind: MuxTrackKind): Boolean = trackIndex(kind) >= 0

    /** True when a sample of [kind] can be written (track present + muxer started). */
    fun canWrite(kind: MuxTrackKind): Boolean = started && hasTrack(kind)

    private fun allExpectedPresent(): Boolean {
        if (expectedVideo && videoTrack < 0) return false
        if (expectedAudio && audioTrack < 0) return false
        // At least one track must exist.
        return videoTrack >= 0 || audioTrack >= 0
    }
}

/**
 * t = 0 AAC priming policy.
 *
 * The first mixed audio frame is stamped at PTS 0, and the encoder's priming
 * delay is folded into the output timestamp so muxed AAC starts at t = 0 with
 * no negative PTS and no gap. Pure math, unit-testable.
 */
object AacPriming {
    /**
     * AAC-LC frame size in samples (one encoded packet per frame at any rate).
     */
    const val AAC_FRAME_SAMPLES: Int = 1024

    /**
     * AAC encoder delay in samples at 48 kHz.
     *
     * Measured on the SM-M366B `c2.android.aac.encoder`: with 145_408 PCM
     * frames fed for a 3.0 s range the encoder emitted 144 packets, and with
     * 96_256 frames fed for a 2.0 s range it emitted 96 packets. Both counts
     * solve to an effective delay in (1024, 2048] samples under
     * `ceil((fed + delay) / 1024)` (an impulse-onset device export confirms
     * the priming span), so the delay is two AAC frames, not one. The first
     * [primingPacketsToDrop] encoder packets are therefore priming-only and
     * must be dropped at mux time; shifting PTS by [primingUs] alone (the
     * previous policy) clamped the first two packets onto PTS 0 and left a
     * trailing priming packet inflating the container duration.
     */
    const val DEFAULT_ENCODER_DELAY_FRAMES: Int = 2048

    /** 48 kHz stereo reference. */
    const val REFERENCE_SAMPLE_RATE: Int = 48_000

    /** Encoder delay in frames at [sampleRate] (scaled from the 48 kHz default). */
    fun encoderDelayFrames(sampleRate: Int = REFERENCE_SAMPLE_RATE): Int =
        (
            DEFAULT_ENCODER_DELAY_FRAMES.toLong() *
                sampleRate.coerceAtLeast(
                    1,
                ) / REFERENCE_SAMPLE_RATE
        ).toInt().coerceAtLeast(0)

    /** Priming delay in microseconds at [sampleRate]. */
    fun primingUs(sampleRate: Int = REFERENCE_SAMPLE_RATE): Long =
        encoderDelayFrames(sampleRate).toLong() * 1_000_000L / sampleRate.coerceAtLeast(1)

    /**
     * Number of leading encoder packets that carry only priming samples and
     * must be dropped before muxing: the encoder delay rounded to whole
     * AAC frames at [sampleRate] (2 packets at 48 kHz).
     */
    fun primingPacketsToDrop(sampleRate: Int = REFERENCE_SAMPLE_RATE): Int =
        (
            encoderDelayFrames(sampleRate) + AAC_FRAME_SAMPLES / 2
        ) / AAC_FRAME_SAMPLES

    /** True when encoder packet [packetIndex] (0-based) is a priming-only packet to drop. */
    fun shouldDropPrimingPacket(
        packetIndex: Int,
        sampleRate: Int = REFERENCE_SAMPLE_RATE,
    ): Boolean = packetIndex >= 0 && packetIndex < primingPacketsToDrop(sampleRate)

    /**
     * Presentation shift (µs) applied to kept packets: exactly the duration
     * of the dropped priming packets at [sampleRate], so the first kept
     * packet lands at PTS 0 with no clamp collision.
     */
    fun primingDropUs(sampleRate: Int = REFERENCE_SAMPLE_RATE): Long =
        primingPacketsToDrop(sampleRate).toLong() * AAC_FRAME_SAMPLES.toLong() * 1_000_000L /
            sampleRate.coerceAtLeast(1)

    /**
     * Output PTS (us) for a buffer whose raw encoder PTS is [rawPtsUs],
     * primed at t = 0: subtract the priming delay, clamp at 0, stay strictly
     * monotonic against [lastWrittenPtsUs] (Long.MIN_VALUE = none yet).
     */
    fun adjustedOutputPtsUs(
        rawPtsUs: Long,
        sampleRate: Int = REFERENCE_SAMPLE_RATE,
        lastWrittenPtsUs: Long = Long.MIN_VALUE,
    ): Long {
        // Shift by the dropped priming packets' duration so callers that drop
        // packets via [shouldDropPrimingPacket] land the first kept packet at
        // exactly 0; equal to [primingUs] at the 48 kHz reference rate.
        val shifted = (rawPtsUs - primingDropUs(sampleRate)).coerceAtLeast(0L)
        return if (lastWrittenPtsUs == Long.MIN_VALUE) {
            shifted
        } else {
            maxOf(shifted, lastWrittenPtsUs + 1L)
        }
    }

    /** Input PTS for the Nth mixed PCM frame (t = 0 at frame 0). */
    fun inputPtsUs(
        frameIndex: Int,
        sampleRate: Int = REFERENCE_SAMPLE_RATE,
    ): Long = frameIndex.toLong().coerceAtLeast(0L) * 1_000_000L / sampleRate.coerceAtLeast(1)

    /** 64-bit input PTS for the Nth mixed PCM frame (prevents Int overflow past 12.4 h @ 48 kHz). */
    fun inputPtsUs(
        frameIndex: Long,
        sampleRate: Int = REFERENCE_SAMPLE_RATE,
    ): Long = frameIndex.coerceAtLeast(0L) * 1_000_000L / sampleRate.coerceAtLeast(1)

    /**
     * Drop the first [delayFrames] priming frames from interleaved PCM.
     * [channels] interleaved samples per frame; returns the trimmed array.
     */
    fun trimPriming(
        pcm: FloatArray,
        channels: Int,
        delayFrames: Int = DEFAULT_ENCODER_DELAY_FRAMES,
    ): FloatArray {
        val ch = channels.coerceAtLeast(1)
        val drop = delayFrames.coerceAtLeast(0) * ch
        if (drop <= 0) return pcm
        if (drop >= pcm.size) return FloatArray(0)
        return pcm.copyOfRange(drop, pcm.size)
    }
}
