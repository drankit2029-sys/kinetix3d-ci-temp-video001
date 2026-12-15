/*
 * Kinetix3D Studio — engine-render
 * Shared export muxer controller: owns the interleaved video/audio
 * MediaMuxer start barrier, encoder draining, and muxed-sample accounting.
 */

package com.kinetix3d.render.export

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Serializes every access to one export [MediaMuxer]. The muxer starts exactly
 * once, only after each expected track has been added (or explicitly marked
 * unavailable), and every encoder sample waits on that barrier instead of
 * silently dropping or starting prematurely.
 */
internal class ExportMuxerController(
    private val muxer: MediaMuxer,
    expectVideo: Boolean,
    expectAudio: Boolean,
    private val audioSampleRate: Int,
) {
    private val lock = ReentrantLock()
    private val condition = lock.newCondition()
    private val gate = ExportMuxerGate().apply { expect(expectVideo, expectAudio) }
    private var videoLastPtsUs: Long = Long.MIN_VALUE
    private var audioLastPtsUs: Long = Long.MIN_VALUE
    private var videoSamples: Int = 0
    private var audioSamples: Int = 0

    /** Encoder audio packets seen (including dropped priming packets). */
    private var audioEncoderPacketsSeen: Int = 0

    /** Samples actually written to the muxer (post priming-packet drop). */
    val audioMuxedSamples: Int get() = audioSamples

    val videoMuxedSamples: Int get() = videoSamples

    /**
     * Drop [kind] from the start barrier (empty audio range / encoder failure)
     * and wake every waiter so the other track can start immediately.
     */
    fun markTrackUnavailable(kind: MuxTrackKind) {
        lock.withLock {
            val decision = gate.markTrackUnavailable(kind)
            if (decision == MuxerStartDecision.START) {
                muxer.start()
                gate.markStarted()
            }
            condition.signalAll()
        }
    }

    /**
     * Record an encoder output format. A late or unavailable track is ignored:
     * adding a track after [MediaMuxer.start] throws IllegalStateException.
     */
    fun onTrackFormatChanged(
        kind: MuxTrackKind,
        format: MediaFormat,
    ) {
        lock.withLock {
            if (gate.hasTrack(kind) || gate.isStarted() || gate.isTrackUnavailable(kind)) return
            val track = muxer.addTrack(format)
            if (gate.onTrackAdded(kind, track) == MuxerStartDecision.START) {
                muxer.start()
                gate.markStarted()
            }
            condition.signalAll()
        }
    }

    /**
     * Drain one encoder into the muxer, participating in the interleaved start
     * barrier. [failureCheck] runs on every barrier wake so a failed peer
     * encoder surfaces instead of deadlocking.
     */
    fun drainEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        kind: MuxTrackKind,
        endOfStream: Boolean,
        isCancelled: () -> Boolean,
        failureCheck: () -> Unit = {},
    ) {
        val timeoutUs = if (endOfStream) EOS_TIMEOUT_US else 0L
        val deadline = if (endOfStream) System.nanoTime() + EOS_DRAIN_TIMEOUT_MS * 1_000_000L else Long.MAX_VALUE
        while (true) {
            if (isCancelled()) throw CancellationException("Export cancelled")
            if (endOfStream && System.nanoTime() > deadline) {
                throw IllegalStateException("Export encoder EOS drain timed out")
            }
            val outputIndex = encoder.dequeueOutputBuffer(info, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    onTrackFormatChanged(kind, encoder.outputFormat)
                }

                outputIndex >= 0 -> {
                    val buffer = encoder.getOutputBuffer(outputIndex)
                    if (buffer != null) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            info.size = 0
                        }
                        if (info.size > 0) {
                            writeMuxedSample(kind, buffer, info, isCancelled, failureCheck)
                        }
                    }
                    encoder.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /**
     * Write one encoded sample once its track can be written. Bounded wait on
     * the barrier: never returns silently while the peer encoder is merely
     * late, and never starts the muxer prematurely.
     */
    fun writeMuxedSample(
        kind: MuxTrackKind,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        isCancelled: () -> Boolean = { false },
        failureCheck: () -> Unit = {},
    ) {
        lock.withLock {
            if (kind == MuxTrackKind.AUDIO) {
                // Drop priming-only encoder packets (see AacPriming): shifting
                // their PTS instead clamped two packets onto PTS 0 and kept a
                // trailing priming packet, inflating the container duration
                // by one AAC frame beyond the exact fed PCM duration.
                val packetIndex = audioEncoderPacketsSeen++
                if (AacPriming.shouldDropPrimingPacket(packetIndex, audioSampleRate)) return
            }
            if (isUnwritable(kind)) return
            val waitDeadline = System.nanoTime() + MUXER_START_WAIT_MS * 1_000_000L
            while (!gate.canWrite(kind) && System.nanoTime() < waitDeadline) {
                if (isCancelled()) throw CancellationException("Export cancelled")
                failureCheck()
                condition.await(20L, TimeUnit.MILLISECONDS)
                if (isUnwritable(kind)) return
            }
            if (!gate.canWrite(kind)) {
                throw IllegalStateException("Muxer start barrier timed out waiting for ${otherKind(kind)}")
            }
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val lastPts = if (kind == MuxTrackKind.VIDEO) videoLastPtsUs else audioLastPtsUs
            val candidate =
                if (kind == MuxTrackKind.AUDIO) {
                    AacPriming.adjustedOutputPtsUs(info.presentationTimeUs, audioSampleRate, lastPts)
                } else {
                    if (lastPts == Long.MIN_VALUE) {
                        info.presentationTimeUs.coerceAtLeast(0L)
                    } else {
                        maxOf(info.presentationTimeUs, lastPts + 1L)
                    }
                }
            info.presentationTimeUs = candidate
            if (kind == MuxTrackKind.VIDEO) {
                videoLastPtsUs = candidate
                videoSamples++
            } else {
                audioLastPtsUs = candidate
                audioSamples++
            }
            muxer.writeSampleData(gate.trackIndex(kind), buffer, info)
        }
    }

    /** Unavailable track, or a late track that can never be added after start. */
    private fun isUnwritable(kind: MuxTrackKind): Boolean =
        gate.isTrackUnavailable(kind) || (gate.isStarted() && !gate.hasTrack(kind))

    private fun otherKind(kind: MuxTrackKind): MuxTrackKind =
        if (kind == MuxTrackKind.VIDEO) MuxTrackKind.AUDIO else MuxTrackKind.VIDEO

    private companion object {
        const val EOS_TIMEOUT_US = 10_000L
        const val EOS_DRAIN_TIMEOUT_MS = 10_000L
        const val MUXER_START_WAIT_MS = 15_000L
    }
}
