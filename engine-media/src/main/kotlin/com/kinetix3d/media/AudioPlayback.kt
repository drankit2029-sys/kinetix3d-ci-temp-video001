/*
 * Kinetix3D Studio — engine-media
 * Minimal audio playback: decodes the active media's audio track to PCM and
 * writes it to AudioTrack while the transport is playing.
 */

package com.kinetix3d.media

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

object AudioPrerollTrimmer {
    fun samplesToSkip(
        bufferPtsUs: Long,
        startPtsUs: Long,
        sampleRate: Int,
        channels: Int,
        totalShorts: Int,
    ): Int {
        if (bufferPtsUs >= startPtsUs || totalShorts <= 0 || sampleRate <= 0 || channels <= 0) return 0
        val totalFrames = totalShorts / channels
        val deltaUs = startPtsUs - bufferPtsUs
        // Avoid overflow for extreme deltas.
        val skipFramesLong =
            if (deltaUs >= Long.MAX_VALUE / sampleRate) {
                totalFrames.toLong()
            } else {
                ((deltaUs * sampleRate.toLong()) / 1_000_000L)
            }
        val skipFrames = skipFramesLong.coerceIn(0L, totalFrames.toLong()).toInt()
        return skipFrames * channels
    }
}

/**
 * Thread-safe monotonic guard for AudioTrack playback-head positions.
 *
 * `AudioTrack.stop()` resets `playbackHeadPosition` to 0; without a guard the
 * UI audio-master clock briefly reads 0 and forces a backward seek. This class
 * rejects such backward jumps (returns null) while allowing a fresh start after
 * [reset]. Pure Kotlin: JVM unit-testable without Android.
 */
class AudioClockGuard {
    @Volatile
    private var lastMonotonicUs: Long = 0L

    /** Last accepted monotonic position, in microseconds. */
    fun lastUs(): Long = lastMonotonicUs

    /** Allows a fresh start from 0 (called by AudioPlayback.start before playing). */
    fun reset() {
        lastMonotonicUs = 0L
    }

    /**
     * Returns the monotonic head position in microseconds, or null when the
     * track is not actively playing or the head went backwards (EOF reset).
     */
    @Synchronized
    fun computePositionUs(
        playState: Int,
        playingStateValue: Int,
        headFrames: Int,
        sampleRate: Int,
        isActive: Boolean,
    ): Long? {
        if (!isActive || playState != playingStateValue || sampleRate <= 0) return null
        val rawUs = (headFrames.toLong() and 0xFFFFFFFFL) * 1_000_000L / sampleRate
        if (rawUs < lastMonotonicUs) return null
        lastMonotonicUs = rawUs
        return rawUs
    }
}

/**
 * Exact audio frame → microsecond clock: frames accumulate since an anchor and
 * the position is recomputed in one rounded division, so the error never
 * exceeds half a microsecond regardless of block count. Naive per-block
 * truncation (`frames * 1_000_000L / rate` added every block) loses
 * 2/3 µs per 2048-frame block at 48 kHz: ~0.94 ms/min of cumulative drift.
 * Pure JVM, no Android.
 */
internal class ExactAudioFrameClock(
    sampleRateHz: Int = StreamingMultiTrackMixer.SAMPLE_RATE_HZ,
) {
    private val rate: Long = sampleRateHz.coerceAtLeast(1).toLong()
    private var anchorUs: Long = 0L
    private var framesSinceAnchor: Long = 0L

    fun reset(startUs: Long) {
        anchorUs = startUs.coerceAtLeast(0L)
        framesSinceAnchor = 0L
    }

    fun advance(frames: Int): Long {
        framesSinceAnchor += frames.coerceAtLeast(0).toLong()
        return positionUs()
    }

    fun positionUs(): Long = anchorUs + (framesSinceAnchor * 1_000_000L + rate / 2L) / rate
}

/**
 * Folds >2-channel interleaved PCM (e.g. 5.1) into exact-length stereo for
 * playback. Mono/stereo sources are returned unchanged; otherwise exactly
 * `frameCount * 2` downmixed samples are written into [scratch] (reallocated
 * only when its length differs), so steady-state playback allocates nothing
 * and the DSP chain never sees trailing stale/zero samples. Pure JVM.
 */
internal fun downmixForPlayback(
    samples: FloatArray,
    srcChannels: Int,
    scratch: FloatArray,
): FloatArray {
    if (srcChannels <= 2) return samples
    val ch = srcChannels.coerceAtLeast(1)
    val frameCount = samples.size / ch
    val needed = frameCount * 2
    val stereo = if (scratch.size == needed) scratch else FloatArray(needed)
    for (frame in 0 until frameCount) {
        val base = frame * ch
        val left = samples[base]
        val right = samples[base + 1]
        var extraSum = 0f
        for (i in 2 until ch) extraSum += samples[base + i]
        val extra = extraSum / (ch - 2).toFloat()
        // Same fold as OfflineAudioResampler.downmixFrame: preserve L/R, fold
        // the surround channels into both, renormalize (constant signal 1:1).
        stereo[frame * 2] = (left + extra) * 0.5f
        stereo[frame * 2 + 1] = (right + extra) * 0.5f
    }
    return stereo
}

class AudioPlayback(
    private val sourcePath: String,
    /** Android context for SAF `content://` sources (null in pure-JVM tests). */
    private val context: android.content.Context? = null,
) : AutoCloseable {
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var activeAfd: android.content.res.AssetFileDescriptor? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var startPtsUs = 0L

    @Volatile
    private var sampleRate = 48_000

    @Volatile
    private var hasAudioTrack = false

    private val wakeLock = Object()
    private val clockGuard = AudioClockGuard()
    private val compressorState = FloatArray(1)
    private val eqState = FloatArray(12)

    // Thread-safe teardown (TASK-021 EM-05): release is serialized and deferred
    // to the worker whenever stop() cannot join it, so decodeLoop() and stop()
    // can never release the same codec/AudioTrack concurrently.
    private val releaseLock = Any()

    @Volatile
    private var workerExited = true

    @Volatile
    private var releaseRequested = false

    /** Exact-length stereo scratch for >2ch downmix (zero steady-state allocation). */
    private var stereoDownmixScratch = FloatArray(0)

    @Volatile
    private var eqLowDb = 0f

    @Volatile
    private var eqMidDb = 0f

    @Volatile
    private var eqHighDb = 0f

    fun start(ptsUs: Long) {
        if (running) return
        startPtsUs = ptsUs.coerceAtLeast(0L)
        eqState.fill(0f)
        clockGuard.reset()
        running = true
        synchronized(releaseLock) {
            workerExited = false
            releaseRequested = false
        }
        thread =
            Thread({ decodeLoop() }, "KinetixAudioDecode").also { it.start() }
    }

    fun setVolume(volume: Float) {
        runCatching { audioTrack?.setVolume(AudioPlaybackSanitizer.sanitizeUnitGain(volume)) }
    }

    /** Three-band EQ gains in dB; 0 dB is flat. */
    fun setEq(
        lowDb: Float,
        midDb: Float,
        highDb: Float,
    ) {
        eqLowDb = AudioPlaybackSanitizer.sanitizeEqDb(lowDb)
        eqMidDb = AudioPlaybackSanitizer.sanitizeEqDb(midDb)
        eqHighDb = AudioPlaybackSanitizer.sanitizeEqDb(highDb)
    }

    /** Source timestamp the current playback started from. */
    fun startPtsUs(): Long = startPtsUs

    /** True while a decoded audio track is feeding AudioTrack. */
    fun isActive(): Boolean = running && hasAudioTrack && audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING

    /** Monotonic playback position in microseconds, or null when not advancing. */
    fun positionUsOrNull(): Long? {
        val track = audioTrack ?: return null
        return clockGuard.computePositionUs(
            playState = track.playState,
            playingStateValue = AudioTrack.PLAYSTATE_PLAYING,
            headFrames = track.playbackHeadPosition,
            sampleRate = sampleRate,
            isActive = isActive(),
        )
    }

    /** Frames played since [start], converted to microseconds (legacy Long API). */
    fun positionUs(): Long = positionUsOrNull() ?: clockGuard.lastUs()

    fun restart(ptsUs: Long) {
        stop()
        start(ptsUs)
    }

    fun stop() {
        running = false
        synchronized(wakeLock) { wakeLock.notifyAll() }
        // Unblock a worker parked in AudioTrack.write(WRITE_BLOCKING) before join.
        val track = audioTrack
        runCatching {
            track?.pause()
            track?.flush()
            track?.stop()
        }
        val worker = thread
        thread = null
        if (worker != null && worker !== Thread.currentThread()) {
            runCatching { worker.join(JOIN_TIMEOUT_MS) }
        }
        synchronized(releaseLock) {
            releaseRequested = true
            if (workerExited || worker == null) releaseInternalLocked()
        }
    }

    private fun decodeLoop() {
        try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            activeAfd = setExtractorDataSourceSaf(mediaExtractor, sourcePath, context)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (index in 0 until mediaExtractor.trackCount) {
                val candidate = mediaExtractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    trackIndex = index
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                Log.w(TAG, "no audio track in $sourcePath")
                return
            }
            mediaExtractor.selectTrack(trackIndex)
            val sampleRate =
                AudioFormatDecodeHelper
                    .intOrDefault(format, MediaFormat.KEY_SAMPLE_RATE, 48_000)
                    .coerceAtLeast(1)
            this.sampleRate = sampleRate
            val channels =
                AudioFormatDecodeHelper
                    .intOrDefault(format, MediaFormat.KEY_CHANNEL_COUNT, 2)
                    .coerceAtLeast(1)
            var pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(format)
            var activeChannels = channels
            var activeSampleRate = sampleRate
            var currentTrackRate = sampleRate
            val channelOut =
                if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val outChannels = if (channelOut == AudioFormat.CHANNEL_OUT_MONO) 1 else 2
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val minBuffer = AudioTrack.getMinBufferSize(sampleRate, channelOut, ENCODING)
            val track =
                AudioTrack(
                    AudioManager.STREAM_MUSIC,
                    sampleRate,
                    channelOut,
                    ENCODING,
                    maxOf(minBuffer, MIN_BUFFER_BYTES),
                    AudioTrack.MODE_STREAM,
                )
            audioTrack = track
            hasAudioTrack = true
            track.play()
            Log.d(TAG, "audio track playing: ${track.playState} ${sampleRate}Hz ${channels}ch")
            mediaExtractor.seekTo(startPtsUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var consecutiveNullInputBuffers = 0
            val inputPolicy = AudioPlaybackInputPolicy
            while (running && !Thread.currentThread().isInterrupted) {
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex)
                        if (buffer == null) {
                            consecutiveNullInputBuffers++
                            when (inputPolicy.decideInputBufferAction(false, -1, consecutiveNullInputBuffers)) {
                                AudioPlaybackInputAction.QUEUE_EOS_ABORT -> {
                                    // BUFFER_FLAG_END_OF_STREAM is never dequeued below,
                                    // so stop the loop ourselves if the queue fails.
                                    val eos = runCatching { decoder.queueInputBuffer(inputIndex, 0, 0, 0L, EOS_FLAG) }
                                    inputDone = true
                                    Log.w(TAG, "null input buffer x$consecutiveNullInputBuffers; aborting to EOS")
                                    if (eos.isFailure) break
                                }

                                else -> {
                                    // Transient null buffer: never EOF. Queue an empty
                                    // non-EOS buffer at the current PTS (clamped >= 0 so a
                                    // -1 sampleTime cannot rewind the clock) and retry.
                                    val ptsUs = mediaExtractor.sampleTime.coerceAtLeast(0L)
                                    val queued = runCatching { decoder.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0) }
                                    if (queued.isFailure) break
                                    if (runCatching { Thread.sleep(1L) }.isFailure) {
                                        Thread.currentThread().interrupt()
                                        inputDone = true
                                        break
                                    }
                                }
                            }
                        } else {
                            consecutiveNullInputBuffers = 0
                            val size = mediaExtractor.readSampleData(buffer, 0)
                            when (inputPolicy.decideInputBufferAction(true, size)) {
                                AudioPlaybackInputAction.END_OF_STREAM -> {
                                    decoder.queueInputBuffer(inputIndex, 0, 0, 0L, EOS_FLAG)
                                    inputDone = true
                                }

                                else -> {
                                    val queued =
                                        runCatching {
                                            decoder.queueInputBuffer(
                                                inputIndex,
                                                0,
                                                size,
                                                AudioPlaybackSanitizer.sanitizePtsUs(mediaExtractor.sampleTime),
                                                0,
                                            )
                                        }
                                    if (queued.isSuccess) mediaExtractor.advance()
                                }
                            }
                        }
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                if (outputIndex >= 0) {
                    val buffer = decoder.getOutputBuffer(outputIndex)
                    if (buffer != null && info.size > 0) {
                        val floats =
                            AudioFormatDecodeHelper.decodePcmBytesToFloats(
                                buffer,
                                info.offset,
                                info.size,
                                pcmEncoding,
                            )
                        val skipSamples =
                            AudioPrerollTrimmer.samplesToSkip(
                                info.presentationTimeUs,
                                startPtsUs,
                                activeSampleRate,
                                activeChannels,
                                floats.size,
                            )
                        if (skipSamples < floats.size) {
                            val trimmed =
                                if (skipSamples > 0) floats.copyOfRange(skipSamples, floats.size) else floats
                            // Normalize to the AudioTrack layout before DSP:
                            // mismatched stride desyncs frameCount, EQ and PCM framing.
                            val dspSamples =
                                when {
                                    activeChannels == 1 && outChannels == 2 -> {
                                        FloatArray(trimmed.size * 2) { i -> trimmed[i / 2] }
                                    }

                                    activeChannels > 2 && outChannels == 2 -> {
                                        downmixForPlayback(trimmed, activeChannels, stereoDownmixScratch).also {
                                            stereoDownmixScratch = it
                                        }
                                    }

                                    activeChannels > 2 && outChannels == 1 -> {
                                        val stereo =
                                            downmixForPlayback(trimmed, activeChannels, stereoDownmixScratch).also {
                                                stereoDownmixScratch = it
                                            }
                                        FloatArray(stereo.size / 2) { 0.5f * (stereo[it * 2] + stereo[it * 2 + 1]) }
                                    }

                                    activeChannels == 2 && outChannels == 1 -> {
                                        FloatArray(trimmed.size / 2) { 0.5f * (trimmed[it * 2] + trimmed[it * 2 + 1]) }
                                    }

                                    else -> {
                                        trimmed
                                    }
                                }
                            val frameCount = dspSamples.size / outChannels
                            KinetixAudioNative.applyEqSafe(
                                samples = dspSamples,
                                frameCount = frameCount,
                                lowDb = eqLowDb,
                                midDb = eqMidDb,
                                highDb = eqHighDb,
                                sampleRate = activeSampleRate.toFloat(),
                                channels = outChannels,
                                state = eqState,
                            )
                            runCatching {
                                KinetixAudioNative.applyCompressor(
                                    samples = dspSamples,
                                    threshold = 0.7f,
                                    ratio = 4f,
                                    attackSeconds = 0.01f,
                                    releaseSeconds = 0.1f,
                                    sampleRate = activeSampleRate.toFloat(),
                                    state = compressorState,
                                )
                            }
                            runCatching { KinetixAudioNative.applyGainAndLimit(dspSamples, 1f, 0.98f) }
                            val pcm = ByteBuffer.allocate(dspSamples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                            dspSamples.forEach { sample ->
                                pcm.putShort(AudioPlaybackSanitizer.sanitizePcmSampleToShort(sample))
                            }
                            track.write(pcm.array(), 0, pcm.capacity(), AudioTrack.WRITE_BLOCKING)
                        }
                    }
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = decoder.outputFormat
                    pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(outFmt)
                    activeSampleRate =
                        AudioFormatDecodeHelper
                            .intOrDefault(outFmt, MediaFormat.KEY_SAMPLE_RATE, activeSampleRate)
                            .coerceAtLeast(1)
                    this.sampleRate = activeSampleRate
                    activeChannels =
                        AudioFormatDecodeHelper
                            .intOrDefault(outFmt, MediaFormat.KEY_CHANNEL_COUNT, activeChannels)
                            .coerceAtLeast(1)
                    if (activeSampleRate != currentTrackRate) {
                        track.setPlaybackRate(activeSampleRate)
                        currentTrackRate = activeSampleRate
                    }
                }
            }
            hasAudioTrack = false
            running = false
            runCatching { if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop() }
        } catch (throwable: Throwable) {
            Log.w(TAG, "audio playback failed for $sourcePath", throwable)
        } finally {
            synchronized(releaseLock) {
                workerExited = true
                releaseInternalLocked()
            }
        }
    }

    // Caller must hold [releaseLock]. Idempotent: every handle is nulled.
    private fun releaseInternalLocked() {
        // Flags first: a concurrent stop()/restart() must never see a live
        // track after we begin tearing it down (no head-reset race, no ISE).
        hasAudioTrack = false
        running = false
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            }
            runCatching { track.release() }
        }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor?.release() }
        extractor = null
        // AFD strictly after the extractor that owns its fd.
        runCatching { activeAfd?.close() }
        activeAfd = null
    }

    override fun close() {
        stop()
    }

    companion object {
        private const val TAG = "KinetixAudioPlayback"
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val MIN_BUFFER_BYTES = 8192
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val JOIN_TIMEOUT_MS = 500L
        private const val EOS_FLAG = MediaCodec.BUFFER_FLAG_END_OF_STREAM
    }
}

/**
 * Lifecycle state machine for [TimelineAudioPlayback], extracted as a
 * pure-JVM testable unit: [beginStart] reports whether a render thread must be
 * spawned, and a start while already running resumes playback. This is what
 * keeps pause() -> start() safe: without it the render loop spins forever on
 * playing == false with running == true (a deadlock stop() can only break by
 * tearing the loop down).
 */
internal class TimelinePlaybackLifecycle {
    private val lock = Any()

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var playing: Boolean = false
        private set

    /** True when the caller must spawn a new render thread. */
    fun beginStart(): Boolean =
        synchronized(lock) {
            if (running) {
                playing = true
                false
            } else {
                running = true
                playing = true
                true
            }
        }

    fun pause() =
        synchronized(lock) {
            playing = false
        }

    fun stop() =
        synchronized(lock) {
            running = false
            playing = false
        }

    fun workerExited() =
        synchronized(lock) {
            running = false
            playing = false
        }
}

/**
 * Generation-guarded seek protocol for [TimelineAudioPlayback], pure JVM so the
 * barrier is unit-testable without an AudioTrack. [requestSeek] stores the
 * target before bumping the generation, and [consumePendingSeek] reads the
 * generation before the target: a consumer can never pair a fresh generation
 * with a stale target, and a seek requested mid-flight stays pending until its
 * own generation is committed.
 */
internal class TimelineSeekBarrier {
    private val seekGeneration = AtomicLong(0L)
    private val appliedSeekGeneration = AtomicLong(0L)
    private val pendingSeekUs = AtomicLong(0L)

    fun requestSeek(positionUs: Long) {
        // Target first, generation second: observing the new generation
        // guarantees observing the matching target.
        pendingSeekUs.set(positionUs.coerceAtLeast(0L))
        seekGeneration.incrementAndGet()
    }

    fun currentGeneration(): Long = seekGeneration.get()

    fun isSeekPending(): Boolean = seekGeneration.get() != appliedSeekGeneration.get()

    fun markInitialized(startUs: Long) {
        pendingSeekUs.set(startUs.coerceAtLeast(0L))
        appliedSeekGeneration.set(seekGeneration.get())
    }

    fun consumePendingSeek(): Pair<Long, Long>? {
        // Generation before target: if a newer request lands in between, the
        // old generation is committed and the newer one stays pending.
        val gen = seekGeneration.get()
        val target = pendingSeekUs.get()
        return if (gen != appliedSeekGeneration.get()) gen to target else null
    }

    fun commitAppliedSeek(gen: Long) {
        appliedSeekGeneration.set(gen)
    }
}

/**
 * Real-time multi-track preview playback (TASK-P0D §1.3): drives
 * [StreamingMultiTrackMixer] into an AudioTrack (USAGE_MEDIA, PCM16 stereo
 * 48 kHz, MODE_STREAM) on a THREAD_PRIORITY_AUDIO thread. Seek-safe via a
 * generation-guarded pause/flush/reset barrier (no AudioTrack teardown).
 */
class TimelineAudioPlayback(
    initialPlan: TimelineAudioMixPlan,
    /** Android context for SAF `content://` sources (null in pure-JVM tests). */
    private val context: android.content.Context? = null,
) : AutoCloseable {
    private val mixer =
        StreamingMultiTrackMixer(initialPlan, readerFactory = { MediaClipBlockReader(it, context = context) })
    private val seekBarrier = TimelineSeekBarrier()
    private val clockGuard = AudioClockGuard()
    private val frameClock = ExactAudioFrameClock()
    private val lifecycle = TimelinePlaybackLifecycle()
    private val lifecycleLock = Any()
    private val releaseLock = Any()

    @Volatile
    private var workerExited = true

    @Volatile
    private var releaseRequested = false

    @Volatile
    private var audioTrack: android.media.AudioTrack? = null

    @Volatile
    private var globalMuted: Boolean = false

    @Volatile
    private var userVolume: Float = 1f

    private var thread: Thread? = null

    @Volatile
    private var currentPosUs = 0L

    private val _vuSnapshot =
        kotlinx.coroutines.flow.MutableStateFlow(
            com.kinetix3d.media.AudioVuSnapshot(FloatArray(initialPlan.tracks.size), 0f, 0f),
        )
    val vuSnapshot: kotlinx.coroutines.flow.StateFlow<com.kinetix3d.media.AudioVuSnapshot> = _vuSnapshot

    fun updateMixPlan(plan: TimelineAudioMixPlan) = mixer.updateMixPlan(plan)

    fun updateMasterDsp(config: MasterDspConfig) = mixer.updateMasterDsp(config)

    fun start(startUs: Long) {
        val clamped = startUs.coerceAtLeast(0L)
        synchronized(lifecycleLock) {
            if (!lifecycle.beginStart()) {
                // Already running: resume (pause may have parked the loop) and seek.
                seekToUs(clamped)
                return
            }
            frameClock.reset(clamped)
            currentPosUs = frameClock.positionUs()
            // Under lifecycleLock: an off-main-thread seekToUs() can neither
            // race the reset nor be swallowed by it.
            seekBarrier.markInitialized(clamped)
            workerExited = false
            releaseRequested = false
            val t = Thread({ renderLoop() }, "KinetixTimelineAudio")
            thread = t
            t.start()
        }
    }

    fun seekToUs(positionUs: Long) {
        synchronized(lifecycleLock) { seekBarrier.requestSeek(positionUs) }
    }

    fun pause() {
        synchronized(lifecycleLock) {
            lifecycle.pause()
            runCatching { audioTrack?.pause() }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) { lifecycle.stop() }
        // Unblock a worker parked in AudioTrack.write(WRITE_BLOCKING) before join.
        val track = audioTrack
        runCatching {
            track?.pause()
            track?.flush()
            track?.stop()
        }
        val worker = thread
        thread = null
        if (worker != null && worker !== Thread.currentThread()) {
            runCatching { worker.join(500L) }
        }
        synchronized(releaseLock) {
            releaseRequested = true
            if (workerExited || worker == null) {
                releaseTrack()
                runCatching { mixer.close() }
            }
        }
    }

    override fun close() = stop()

    fun isActive(): Boolean = lifecycle.running && audioTrack?.playState == android.media.AudioTrack.PLAYSTATE_PLAYING

    /**
     * Current mixed timeline position for the transport clock, or null when
     * inactive or mid-seek: never hands out a stale position (e.g. the EOF
     * 1_000_000L) while the audio thread is paused/waking up.
     */
    fun positionUsOrNull(): Long? = if (isActive() && !seekBarrier.isSeekPending()) currentPosUs else null

    /** Live-preview volume (mute); idempotent and safe before the AudioTrack exists. */
    fun setVolume(volume: Float) {
        userVolume = volume.coerceIn(0f, 1f)
        runCatching { audioTrack?.setVolume(if (globalMuted) 0f else userVolume) }
    }

    /** Global mute overlay: never clobbers [userVolume], and vice versa. */
    fun setGlobalMuted(muted: Boolean) {
        globalMuted = muted
        runCatching { audioTrack?.setVolume(if (globalMuted) 0f else userVolume) }
    }

    private fun renderLoop() {
        // Priority belongs to the audio worker, never to the caller: the old
        // .apply { setThreadPriority } corrupted the Main/UI thread priority.
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
        val out = FloatArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 2)
        val pcmBytes = ByteArray(StreamingMultiTrackMixer.BLOCK_FRAMES * 4)
        try {
            val attrs =
                android.media.AudioAttributes
                    .Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            val format =
                android.media.AudioFormat
                    .Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                    .setSampleRate(StreamingMultiTrackMixer.SAMPLE_RATE_HZ)
                    .build()
            val minBuffer =
                android.media.AudioTrack.getMinBufferSize(
                    StreamingMultiTrackMixer.SAMPLE_RATE_HZ,
                    android.media.AudioFormat.CHANNEL_OUT_STEREO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT,
                )
            val track =
                android.media.AudioTrack
                    .Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(minBuffer * 2, StreamingMultiTrackMixer.BLOCK_FRAMES * 4 * 2))
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                    .build()
            audioTrack = track
            // Apply pre-start mute/volume state before play() so it is never raced.
            track.setVolume(if (globalMuted) 0f else userVolume)
            track.play()
            var wasPlaying = true
            while (lifecycle.running && !Thread.currentThread().isInterrupted) {
                if (!lifecycle.playing) {
                    wasPlaying = false
                    Thread.sleep(5L)
                    continue
                }
                // Seek barrier first: a paused -> resumed AudioTrack must be
                // flushed and re-anchored to the target before track.play().
                val seek = seekBarrier.consumePendingSeek()
                if (seek != null) {
                    val (gen, target) = seek
                    runCatching { track.pause() }
                    runCatching { track.flush() }
                    clockGuard.reset()
                    frameClock.reset(target)
                    currentPosUs = frameClock.positionUs()
                    mixer.seekToUs(target)
                    seekBarrier.commitAppliedSeek(gen)
                    runCatching { track.play() }
                }
                if (!wasPlaying) {
                    // pause() parked the AudioTrack; resume it before rendering so
                    // pause() -> start() never spins forever without audio.
                    wasPlaying = true
                    if (track.playState != android.media.AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { track.play() }
                    }
                }
                val blockGeneration = seekBarrier.currentGeneration()
                val frames = mixer.renderBlock(currentPosUs, out)
                if (frames <= 0) {
                    Thread.sleep(5L)
                    continue
                }
                if (seekBarrier.currentGeneration() != blockGeneration) continue // discard stale block
                for (i in 0 until frames * 2) {
                    val v = out[i].let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    val sShort = (v * 32767f).toInt().toShort()
                    pcmBytes[i * 2] = (sShort.toInt() and 0xFF).toByte()
                    pcmBytes[i * 2 + 1] = ((sShort.toInt() ushr 8) and 0xFF).toByte()
                }
                track.write(pcmBytes, 0, frames * 4, android.media.AudioTrack.WRITE_BLOCKING)
                // Never overwrite a concurrent seek's position: only advance
                // when the block's generation is still current and applied.
                if (!seekBarrier.isSeekPending() && seekBarrier.currentGeneration() == blockGeneration) {
                    currentPosUs = frameClock.advance(frames)
                }
                _vuSnapshot.value = mixer.vuSnapshot()
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "timeline audio playback failed", throwable)
            // Drop possibly broken readers here, on the render thread, so a
            // later start() reopens fresh codecs instead of reusing a wedged
            // reader whose codec may already be released.
            runCatching { mixer.close() }
        } finally {
            // Deferred teardown (TASK-021 EM-01/EM-05): when stop() could not
            // join this worker it only set releaseRequested. Releasing here,
            // serialized by releaseLock, guarantees stop() and the worker can
            // never release the AudioTrack/codecs concurrently.
            synchronized(releaseLock) {
                workerExited = true
                lifecycle.workerExited()
                releaseTrack()
                if (releaseRequested) runCatching { mixer.close() }
            }
        }
    }

    private fun releaseTrack() {
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching {
                if (track.playState == android.media.AudioTrack.PLAYSTATE_PLAYING ||
                    track.playState == android.media.AudioTrack.PLAYSTATE_PAUSED
                ) {
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    companion object {
        private const val TAG = "KinetixTimelineAudio"
    }
}

/** Input-buffer decision for [AudioPlayback]'s decode loop. */
enum class AudioPlaybackInputAction { RETRY_EMPTY_BUFFER, END_OF_STREAM, QUEUE_SAMPLE, QUEUE_EOS_ABORT }

/** Null input buffers are transient: retry up to [MAX_NULL_INPUT_BUFFERS], then abort to EOS. */
object AudioPlaybackInputPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): AudioPlaybackInputAction {
        val retry = !hasBuffer && consecutiveNullBuffers < MAX_NULL_INPUT_BUFFERS
        return when {
            retry -> AudioPlaybackInputAction.RETRY_EMPTY_BUFFER
            !hasBuffer -> AudioPlaybackInputAction.QUEUE_EOS_ABORT
            sampleSize < 0 -> AudioPlaybackInputAction.END_OF_STREAM
            else -> AudioPlaybackInputAction.QUEUE_SAMPLE
        }
    }
}

/**
 * Pure-Kotlin guards for [AudioPlayback]: non-finite gains/EQ/PCM samples must
 * never reach AudioTrack or the native DSP chain. JVM-testable, no android.*.
 */
object AudioPlaybackSanitizer {
    /** Clamps a gain to 0..1; a non-finite value falls back (itself sanitized) to 1f. */
    fun sanitizeUnitGain(
        value: Float,
        fallback: Float = 1f,
    ): Float {
        val safeFallback = if (fallback.isFinite()) fallback.coerceIn(0f, 1f) else 1f
        return if (value.isFinite()) value.coerceIn(0f, 1f) else safeFallback
    }

    /** Clamps an EQ band gain to +-12 dB; non-finite means flat (0 dB). */
    fun sanitizeEqDb(value: Float): Float = if (value.isFinite()) value.coerceIn(-12f, 12f) else 0f

    /** Float sample in -1..1 to PCM16; non-finite means silence. */
    fun sanitizePcmSampleToShort(sample: Float): Short =
        if (!sample.isFinite()) 0 else (sample.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    /** MediaCodec timestamps are unsigned-ish: a -1 sample time must never rewind the clock. */
    fun sanitizePtsUs(rawPtsUs: Long): Long = rawPtsUs.coerceAtLeast(0L)
}
