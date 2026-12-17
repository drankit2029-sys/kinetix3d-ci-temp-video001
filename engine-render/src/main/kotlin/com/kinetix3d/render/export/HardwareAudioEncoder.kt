/*
 * Kinetix3D Studio — engine-render
 * Hardware AAC export encoding: feeds OfflineAudioMixer PCM into a MediaCodec
 * encoder on a dedicated feed thread, drains it on a second thread into the
 * shared ExportMuxerController, and owns the t = 0 priming + teardown.
 */

package com.kinetix3d.render.export

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.OfflineAudioMixer
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.render.MediaCodecInputSlotPolicy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/**
 * Feeds the 6A [OfflineAudioMixer] into an AAC [MediaCodec] and drains it into
 * [muxController]; worker lifetime is owned by [AudioEncodeCodecCoordinator].
 */
internal class HardwareAudioEncoder(
    private val audioMixer: OfflineAudioMixer,
    private val mixPlan: TimelineAudioMixPlan?,
    private val audioClips: List<AudioClipSource>,
    private val startUs: Long,
    private val rangeUs: Long,
    private val audioMimeType: String,
    private val audioBitRate: Int,
    private val audioSampleRate: Int,
    private val audioChannels: Int,
    private val muxController: ExportMuxerController,
    private val isCancelled: () -> Boolean,
) {
    /** Single reused direct PCM buffer for AAC feeding (TASK-P0D §3.2). */
    private val audioPcmBuffer: ByteBuffer = ByteBuffer.allocateDirect(2_048 * 2 * 2).order(ByteOrder.nativeOrder())

    private val audioPcmLock = Any()

    private var task: AudioEncodeTask? = null

    /**
     * Creates/configures/starts the AAC encoder and both worker threads.
     * Leak-free: a configure/start failure releases the codec before rethrowing.
     */
    fun start(): HardwareAudioEncoder {
        Log.d(TAG, "audio encode start clips=${audioClips.size} hasMixPlan=${mixPlan != null}")
        Log.d(
            "KinetixAudioDiag",
            "audioEncode start hasMixPlan=${mixPlan != null} " +
                "planTracks=${mixPlan?.tracks?.size ?: 0} " +
                "planClips=${mixPlan?.tracks?.sumOf { it.clips.size } ?: 0} " +
                "planPaths=${mixPlan?.tracks?.flatMap { t -> t.clips.map { it.sourcePath } }.orEmpty()} " +
                "legacyClips=${audioClips.map { it.sourcePath }}",
        )
        val format =
            MediaFormat.createAudioFormat(audioMimeType, audioSampleRate, audioChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, audioBitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_MAX_INPUT_SIZE)
            }
        val encoder = MediaCodec.createEncoderByType(audioMimeType)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
        } catch (t: Throwable) {
            runCatching { encoder.release() }
            throw t
        }
        val task = AudioEncodeTask(encoder).also { this.task = it }
        // Dedicated drain thread: output must drain while PCM is fed or feeding deadlocks.
        task.drainThread =
            task.coordinator.launchWorker("kinetix-audio-drain") {
                val info = MediaCodec.BufferInfo()
                var consecutiveTryAgain = 0
                try {
                    while (!task.isCancelled() && !Thread.currentThread().isInterrupted) {
                        val index = encoder.dequeueOutputBuffer(info, EOS_TIMEOUT_US)
                        when {
                            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                consecutiveTryAgain = 0
                                muxController.onTrackFormatChanged(MuxTrackKind.AUDIO, encoder.outputFormat)
                            }

                            index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                // Once input is done a live encoder must eventually emit EOS;
                                // a capped run of empty dequeues means it is wedged.
                                if (task.inputDone) {
                                    consecutiveTryAgain++
                                    if (HardwareAudioEncoderPolicy.isTryAgainExceeded(consecutiveTryAgain)) {
                                        throw IllegalStateException("Audio encoder dequeue try-again exceeded")
                                    }
                                }
                            }

                            index >= 0 -> {
                                consecutiveTryAgain = 0
                                val buffer = encoder.getOutputBuffer(index)
                                if (buffer != null) {
                                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                                    if (info.size > 0) {
                                        muxController.writeMuxedSample(
                                            kind = MuxTrackKind.AUDIO,
                                            buffer = buffer,
                                            info = info,
                                            isCancelled = { task.isCancelled() },
                                        )
                                    }
                                }
                                encoder.releaseOutputBuffer(index, false)
                                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return@launchWorker
                            }
                        }
                    }
                } catch (throwable: Throwable) {
                    if (!task.isCancelled()) {
                        task.setFailure(throwable)
                        // EXP-02: wake the video thread so it fails fast instead of waiting.
                        muxController.markTrackUnavailable(MuxTrackKind.AUDIO)
                    }
                }
            }
        task.thread =
            try {
                task.coordinator.launchWorker("kinetix-audio-export") {
                    try {
                        var fedFrames = 0L
                        val plan = mixPlan
                        val safeStartUs = HardwareAudioEncoderPolicy.sanitizeStartUs(startUs)
                        if (plan != null) {
                            // Shared StreamingMultiTrackMixer (preview-identical math, TASK-P0D §3.2).
                            audioMixer.mixToPcmConsumer(
                                plan = plan,
                                startUs = safeStartUs,
                                endUs = safeStartUs + rangeUs,
                                onBlockPcm16 = { bytes, offset, length ->
                                    if (task.isCancelled() || isCancelled()) {
                                        throw CancellationException("Export cancelled")
                                    }
                                    fedFrames += feedPcmBytes(encoder, bytes, offset, length, fedFrames, task)
                                },
                                isCancelled = { task.isCancelled() || isCancelled() },
                            )
                        } else {
                            audioMixer.mix(audioClips, safeStartUs, rangeUs) { block ->
                                if (task.isCancelled() || isCancelled()) throw CancellationException("Export cancelled")
                                fedFrames += feedAudioBlock(encoder, block, fedFrames, task)
                            }
                        }
                        Log.d(
                            "KinetixAudioDiag",
                            "audio fedFrames=$fedFrames rangeUs=$rangeUs hasMixPlan=${plan != null}",
                        )
                        // EXP-02: an empty/silent audio range produces no track.
                        if (fedFrames == 0L) muxController.markTrackUnavailable(MuxTrackKind.AUDIO)
                        queueAudioEos(task)
                    } catch (throwable: Throwable) {
                        if (!task.isCancelled()) {
                            task.setFailure(throwable)
                            muxController.markTrackUnavailable(MuxTrackKind.AUDIO)
                        }
                    } finally {
                        // Always unblock the drain thread: it only treats repeated
                        // try-again as a wedge once input is known to be finished.
                        task.inputDone = true
                    }
                }
            } catch (t: Throwable) {
                task.cancel()
                throw t
            }
        return this
    }

    fun throwIfFailed() {
        task?.throwIfFailed()
    }

    /** Joins both workers and returns the actual muxed audio sample count. */
    fun await(): Int = task?.await() ?: 0

    fun cancel() {
        task?.cancel()
    }

    /** Encoder task + worker lifetime; one per [HardwareAudioEncoder]. */
    inner class AudioEncodeTask(
        val encoder: MediaCodec,
    ) {
        val coordinator =
            AudioEncodeCodecCoordinator {
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
            }

        @Volatile var thread: Thread? = null

        @Volatile var drainThread: Thread? = null

        /** Set once input EOS is queued (or the feed worker exits): the drain may then give up. */
        @Volatile var inputDone: Boolean = false

        @Volatile private var failure: Throwable? = null

        @Volatile private var cancelled = false

        fun setFailure(t: Throwable) {
            failure = t
        }

        fun isCancelled(): Boolean = cancelled

        fun throwIfFailed() = failure?.let { throw IllegalStateException("Audio export failed", it) }

        fun await(): Int {
            thread?.join(AUDIO_ENCODE_JOIN_TIMEOUT_MS)
            drainThread?.join(AUDIO_ENCODE_JOIN_TIMEOUT_MS)
            throwIfFailed()
            // Never silently degrade to a video-only mux: a live thread here means
            // the encoder deadlocked or timed out mid-stream.
            check(thread?.isAlive != true && drainThread?.isAlive != true) { "Audio encode timed out" }
            return muxController.audioMuxedSamples
        }

        fun cancel() {
            cancelled = true
            // EXP-02: the coordinator releases the codec exactly once, after both
            // workers exit (or on the last worker exit if the join budget expires).
            coordinator.cancelAndAwait(thread, drainThread, AUDIO_CANCEL_JOIN_TIMEOUT_MS)
        }
    }

    /**
     * Queue [pcm] into [encoder] in whole-frame chunks with one monotonic PTS
     * per chunk. Shared by both audio feed paths, so 32-bit frame overflow,
     * duplicate per-chunk PTS, unaligned PCM splits and input slot leaks are
     * impossible. Returns the number of frames queued.
     */
    private fun queuePcmBuffer(
        encoder: MediaCodec,
        pcm: ByteBuffer,
        channels: Int,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val bytesPerFrame = channels * 2
        var queued = 0
        var consecutiveEmptyReclaims = 0
        var consecutiveTryAgain = 0
        while (queued < pcm.limit()) {
            if (task.isCancelled() || Thread.currentThread().isInterrupted) {
                throw CancellationException("Export cancelled")
            }
            val index = encoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) {
                consecutiveTryAgain = 0
                val input = encoder.getInputBuffer(index)
                val action = MediaCodecInputSlotPolicy.decideSlotAction(hasBuffer = input != null, sampleSize = 0)
                if (action == MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY) {
                    // Hand the slot back empty; a leaked slot starves the encoder.
                    encoder.queueInputBuffer(index, 0, 0, 0L, 0)
                    consecutiveEmptyReclaims++
                    if (consecutiveEmptyReclaims > EMPTY_RECLAIM_SPIN_CAP) {
                        throw IllegalStateException(
                            "Audio encoder input slot reclaim spin exceeded $EMPTY_RECLAIM_SPIN_CAP",
                        )
                    }
                    Thread.sleep(1L)
                    continue
                }
                consecutiveEmptyReclaims = 0
                input!!.clear()
                val chunkFramesOffset = (queued / bytesPerFrame).toLong()
                val chunkPtsUs = AacPriming.inputPtsUs(fedFrames + chunkFramesOffset, audioSampleRate)
                val chunk = (minOf(input.remaining(), pcm.limit() - queued) / bytesPerFrame) * bytesPerFrame
                if (chunk <= 0) {
                    runCatching { encoder.queueInputBuffer(index, 0, 0, chunkPtsUs, 0) }
                    break
                }
                val slice =
                    pcm.duplicate().apply {
                        position(queued)
                        limit(queued + chunk)
                    }
                input.put(slice)
                runCatching { encoder.queueInputBuffer(index, 0, chunk, chunkPtsUs, 0) }
                    .getOrElse { throw IllegalStateException("Audio encoder queue failed", it) }
                queued += chunk
            } else {
                consecutiveTryAgain++
                if (HardwareAudioEncoderPolicy.isTryAgainExceeded(consecutiveTryAgain)) {
                    throw IllegalStateException("Audio encoder input buffer unavailable x$consecutiveTryAgain")
                }
            }
        }
        return (queued / bytesPerFrame).toLong()
    }

    /** Feed one interleaved stereo float block; returns frames consumed. */
    private fun feedAudioBlock(
        encoder: MediaCodec,
        block: FloatArray,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val channels = audioChannels.coerceAtLeast(1)
        val frames = block.size / channels
        if (frames == 0) return 0L
        val pcm =
            synchronized(audioPcmLock) {
                val needed = frames * channels * 2
                val buf =
                    if (audioPcmBuffer.capacity() >= needed) {
                        audioPcmBuffer
                    } else {
                        ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                    }
                buf.clear()
                for (sample in block) buf.putShort(HardwareAudioEncoderPolicy.sanitizePcmSampleToShort(sample))
                buf.flip()
                buf
            }
        return queuePcmBuffer(encoder, pcm, channels, fedFrames, task)
    }

    /** Feed pre-packed PCM16 LE bytes (from StreamingMultiTrackMixer) to the AAC encoder. */
    private fun feedPcmBytes(
        encoder: MediaCodec,
        bytes: ByteArray,
        offset: Int,
        length: Int,
        fedFrames: Long,
        task: AudioEncodeTask,
    ): Long {
        val channels = audioChannels.coerceAtLeast(1)
        val frames = length / (channels * 2)
        if (frames == 0) return 0L
        val pcm =
            synchronized(audioPcmLock) {
                val needed = length
                val buf =
                    if (audioPcmBuffer.capacity() >= needed) {
                        audioPcmBuffer
                    } else {
                        ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
                    }
                buf.clear()
                buf.put(bytes, offset, length)
                buf.flip()
                buf
            }
        return queuePcmBuffer(encoder, pcm, channels, fedFrames, task)
    }

    private fun queueAudioEos(task: AudioEncodeTask) {
        val deadline = System.nanoTime() + EOS_DRAIN_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (task.isCancelled() || isCancelled() || Thread.currentThread().isInterrupted) {
                throw CancellationException("Export cancelled")
            }
            val index = task.encoder.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) {
                runCatching {
                    task.encoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                task.inputDone = true
                return
            }
        }
        throw IllegalStateException("Audio encoder EOS queue timed out")
    }

    private companion object {
        const val TAG = "KinetixExport"
        const val INPUT_TIMEOUT_US = 10_000L
        const val EOS_TIMEOUT_US = 10_000L
        const val EOS_DRAIN_TIMEOUT_MS = 10_000L
        const val AUDIO_ENCODE_JOIN_TIMEOUT_MS = 60_000L
        const val AUDIO_CANCEL_JOIN_TIMEOUT_MS = 2_500L
        const val AUDIO_MAX_INPUT_SIZE = 16_384
        const val EMPTY_RECLAIM_SPIN_CAP = 64
    }
}

/**
 * Pure-Kotlin guards for the hardware AAC path: bounded dequeue retries and
 * non-finite PCM/start sanitization. No android.*; JVM-testable.
 */
object HardwareAudioEncoderPolicy {
    const val MAX_DEQUEUE_TRY_AGAIN: Int = 512

    fun isTryAgainExceeded(
        consecutiveTryAgain: Int,
        maxTryAgain: Int = MAX_DEQUEUE_TRY_AGAIN,
    ): Boolean = consecutiveTryAgain >= maxTryAgain

    fun sanitizePcmSampleToShort(sample: Float): Short =
        if (!sample.isFinite()) 0 else (sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    fun sanitizeStartUs(rawStartUs: Long): Long = rawStartUs.coerceAtLeast(0L)
}
