/*
 * Kinetix3D Studio — engine-render
 * MediaCodec video source: a dedicated decode thread feeds a SurfaceTexture
 * (GL_TEXTURE_EXTERNAL_OES) while the render thread only latches the newest
 * frame. Seek requests are coalesced and decoded to the exact target frame.
 */

package com.kinetix3d.render

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.PtsIndexRepository
import com.kinetix3d.model.GpuCodecQuirks
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MediaCodecSource(
    private val path: String,
    private val decoderPool: DecoderPool? = null,
    private val onFrameAvailable: (() -> Unit)? = null,
    private val onSourceError: ((String) -> Unit)? = null,
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
    private val ptsIndexRepository: PtsIndexRepository? = null,
) : SourceTexture {
    override var textureId = 0
        private set

    // TASK-008A §1: display-oriented (post-rotation) source dimensions,
    // written on the decode thread once the track format is known.
    @Volatile
    private var latchedSourceWidth = 0

    @Volatile
    private var latchedSourceHeight = 0

    override val sourceWidth: Int get() = latchedSourceWidth

    override val sourceHeight: Int get() = latchedSourceHeight

    /** Active HDR tone-mapping mode (0=SDR, 1=HLG, 2=PQ), latched from the decoder. */
    @Volatile
    private var activeHdrMode = HdrToneMapPolicy.HDR_MODE_SDR

    override val hdrMode: Int get() = activeHdrMode

    /** Whether the active decoder config actually requested OS SDR transfer. */
    @Volatile
    private var requestedSdrTransfer = false

    /** Input track color transfer (null when unspecified). */
    @Volatile
    private var inputColorTransfer: Int? = null

    override val isExternal: Boolean = true

    private val frameAvailable = AtomicBoolean(false)

    @Volatile
    private var hasLatchedFrame = false

    override val isFrameReady: Boolean
        get() = hasLatchedFrame

    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var lease: DecoderPool.Lease? = null

    @Volatile
    private var decodeThread: Thread? = null

    @Volatile
    private var running = false

    @Volatile
    private var playing = false

    private val seekTargetUs = AtomicLong(NO_SEEK)
    private val pendingSeekTargetUs = AtomicLong(NO_SEEK)

    @Volatile
    private var decodedPtsUs = -1L

    @Volatile
    private var lastTargetUs = -1L

    @Volatile
    private var ready = false

    private val readyLatch = CountDownLatch(1)

    @Volatile
    private var eofReached = false

    @Volatile
    private var lastFailedSeekTargetUs = NO_SEEK

    @Volatile
    private var consecutiveSeekFailures = 0

    /** Monotonic seek-retry deadline; guarded by [seekStateLock]. */
    private var nextSeekAllowedNanos = 0L

    private val seekStateLock = Any()

    /** Bounded `updateTexImage()` latch failures; single-writer on the render thread. */
    @Volatile
    private var latchFailureCount = 0

    private val releaseLock = Any()
    private var decodeLoopExited = false
    private var releaseRequested = false

    private val wakeLock = Object()
    private val transform = FloatArray(16)

    init {
        // start from identity; SurfaceTexture.getTransformMatrix overwrites on first latch
        Matrix.setIdentityM(transform, 0)
    }

    override fun initialize(): Boolean {
        try {
            val file = File(path)
            if (!file.isFile) {
                Log.w(TAG, "MediaCodecSource.initialize: not a file for $path")
                return false
            }
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            if (textureId == 0) {
                Log.w(TAG, "MediaCodecSource.initialize: glGenTextures returned 0 for $path")
                return false
            }
            configureTexture(textureId)
            val st = SurfaceTexture(textureId)
            st.setOnFrameAvailableListener {
                frameAvailable.set(true)
                onFrameAvailable?.invoke()
            }
            surfaceTexture = st
            surface = Surface(st)
            if (decoderPool != null) {
                lease = decoderPool.acquire(path)
                if (lease == null) {
                    Log.w(TAG, "decoder pool exhausted for $path")
                    release()
                    return false
                }
            }
            running = true
            val thread = Thread({ decodeLoop() }, "KinetixDecode")
            decodeThread = thread
            thread.start()
            readyLatch.await(READY_TIMEOUT_NANOS, TimeUnit.NANOSECONDS)
            if (!ready) {
                Log.w(TAG, "decoder did not become ready for $path")
                release()
                return false
            }
            Log.d(TAG, "decoder ready for $path")
            return true
        } catch (t: Throwable) {
            Log.e(TAG, "MediaCodecSource.initialize failed for $path", t)
            release()
            return false
        }
    }

    override fun setPlaying(playing: Boolean) {
        if (this.playing == playing) return
        this.playing = playing
        if (playing) {
            val target = lastTargetUs
            val seekCooldownElapsed =
                synchronized(seekStateLock) {
                    consecutiveSeekFailures < MAX_CONSECUTIVE_SEEK_FAILURES ||
                        System.nanoTime() - nextSeekAllowedNanos >= 0L
                }
            if (target >= 0L &&
                PlaybackSeekPolicy.needsSeek(target, decodedPtsUs, lastTargetUs, true, eofReached = eofReached) &&
                !PlaybackSeekPolicy.shouldSuppressSeek(target, pendingSeekTargetUs.get(), true) &&
                seekCooldownElapsed
            ) {
                pendingSeekTargetUs.set(target)
                seekTargetUs.set(target)
            }
            wake()
        }
    }

    override fun update(ptsUs: Long) {
        val st = surfaceTexture ?: return
        val target = ptsUs.coerceAtLeast(0L)
        val needsSeek =
            PlaybackSeekPolicy.needsSeek(target, decodedPtsUs, lastTargetUs, playing, eofReached = eofReached)
        val suppressed = PlaybackSeekPolicy.shouldSuppressSeek(target, pendingSeekTargetUs.get(), playing)
        val seekCooldownElapsed =
            synchronized(seekStateLock) {
                // A paused scrub more than 1 s away from the failed target retires the cooldown.
                if (!playing && lastFailedSeekTargetUs != NO_SEEK &&
                    kotlin.math.abs(target - lastFailedSeekTargetUs) > PlaybackSeekPolicy.SEEK_THRESHOLD_US
                ) {
                    consecutiveSeekFailures = 0
                    lastFailedSeekTargetUs = NO_SEEK
                    nextSeekAllowedNanos = 0L
                }
                consecutiveSeekFailures < MAX_CONSECUTIVE_SEEK_FAILURES ||
                    System.nanoTime() - nextSeekAllowedNanos >= 0L
            }
        if (needsSeek && !suppressed && seekCooldownElapsed) {
            pendingSeekTargetUs.set(target)
            seekTargetUs.set(target)
            latchFailureCount = 0
            wake()
        } else if (playing && !eofReached &&
            (decodedPtsUs < 0L || target + PlaybackSeekPolicy.PLAYBACK_LEAD_US >= decodedPtsUs)
        ) {
            // keep the decode thread fed while playing (incl. before first frame latch)
            wake()
        }
        lastTargetUs = target
        // only latch a real frame when one is available; never sample an unlatched OES texture
        if (frameAvailable.getAndSet(false)) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(transform)
                hasLatchedFrame = true
                latchFailureCount = 0
            }.onFailure {
                // Bounded re-latch: retry a few times instead of parking the paused decoder.
                if (!hasLatchedFrame && latchFailureCount < MAX_LATCH_RETRIES) {
                    latchFailureCount++
                    frameAvailable.set(true)
                    wake()
                }
            }
        }
    }

    override fun textureMatrix(): FloatArray? = transform

    override fun release() {
        running = false
        playing = false
        wake()
        readyLatch.countDown()
        // Drain the consumer queue so a producer blocked in releaseOutputBuffer
        // can observe running=false and exit.
        repeat(RELEASE_DRAIN_ATTEMPTS) {
            runCatching { surfaceTexture?.updateTexImage() }
        }
        val thread = decodeThread
        decodeThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(RELEASE_JOIN_MS) }
            if (thread.isAlive) {
                Log.w(TAG, "decode thread still alive; deferring surface release")
            }
        }
        synchronized(releaseLock) {
            releaseRequested = true
            if (decodeLoopExited || thread == null) {
                releaseLeaseAndSurfaceLocked(deleteGlTexture = true)
            } else {
                // The decode thread owns surface/surfaceTexture/lease teardown, but
                // the OES texture belongs to this GL context: delete it HERE on the
                // GL thread so it can never leak when the decode thread exits later.
                runCatching { surfaceTexture?.detachFromGLContext() }
                if (textureId != 0) {
                    GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                    textureId = 0
                }
            }
        }
    }

    private fun releaseLeaseAndSurfaceLocked(deleteGlTexture: Boolean) {
        runCatching { surface?.release() }
        surface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        lease?.let { decoderPool?.release(it) }
        lease = null
        if (deleteGlTexture && textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    private fun decodeLoop() {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            mediaExtractor.setDataSource(File(path).absolutePath)
            ptsIndexRepository?.lookupOrScheduleBuild(path)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (index in 0 until mediaExtractor.trackCount) {
                val candidate = mediaExtractor.getTrackFormat(index)
                val mime = candidate.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    trackIndex = index
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                Log.w(TAG, "no video track in $path")
                return
            }
            mediaExtractor.selectTrack(trackIndex)
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            // Codec buffer size stays RAW (unswapped); only the exposed
            // display-oriented sourceWidth/sourceHeight swap on 90/270.
            surfaceTexture?.setDefaultBufferSize(width, height)
            val rotation =
                if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                    format.getInteger(MediaFormat.KEY_ROTATION)
                } else {
                    0
                }
            val (displayWidth, displayHeight) =
                AspectFitMath.rotatedDimensions(width, height, rotation)
            latchedSourceWidth = displayWidth
            latchedSourceHeight = displayHeight
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return
            val inputColorTransfer =
                if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                    format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                } else {
                    null
                }
            val videoSurface = surface
            if (videoSurface == null) {
                Log.w(TAG, "decode loop has no output surface for $path")
                return
            }
            val configured = configureDecoderWithFallback(mime, format, videoSurface) ?: return
            val (decoder, requestedSdrTransfer) = configured
            codec = decoder
            this.requestedSdrTransfer = requestedSdrTransfer
            this.inputColorTransfer = inputColorTransfer
            refreshActiveHdrMode(decoder)
            ready = true
            readyLatch.countDown()
            val state = DecodeState()
            val info = MediaCodec.BufferInfo()
            var unlatchedRecoveryAttempts = 0
            var prevObservedTargetUs = NO_SEEK
            while (running) {
                val target = seekTargetUs.getAndSet(NO_SEEK)
                if (target != NO_SEEK) {
                    Log.d(TAG, "seek target=$target decoded=$decodedPtsUs playing=$playing")
                    eofReached = false
                    val seekAnchorUs = ptsIndexRepository?.resolveSeekSyncPtsUs(path, target) ?: target
                    mediaExtractor.seekTo(seekAnchorUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    decoder.flush()
                    state.reset()
                    val result = decodeToTarget(decoder, mediaExtractor, target, info, state)
                    synchronized(seekStateLock) {
                        if (result >= 0L) {
                            decodedPtsUs = result
                            consecutiveSeekFailures = 0
                            lastFailedSeekTargetUs = NO_SEEK
                            nextSeekAllowedNanos = 0L
                        } else {
                            consecutiveSeekFailures++
                            lastFailedSeekTargetUs = target
                            if (consecutiveSeekFailures >= MAX_CONSECUTIVE_SEEK_FAILURES) {
                                nextSeekAllowedNanos =
                                    MediaCodecProxyLatchPolicy.computeNextSeekAllowedNanos(
                                        consecutiveSeekFailures,
                                        System.nanoTime(),
                                    )
                            }
                        }
                    }
                    pendingSeekTargetUs.compareAndSet(target, NO_SEEK)
                    if (!playing) continue
                }
                if (eofReached && seekTargetUs.get() == NO_SEEK) {
                    waitForWake(IDLE_WAIT_MS)
                    continue
                }
                if (!playing) {
                    // External target changes reset the recovery budget; our own seed does not.
                    if (hasLatchedFrame || lastTargetUs != prevObservedTargetUs) unlatchedRecoveryAttempts = 0
                    prevObservedTargetUs = lastTargetUs
                    val allowUnlatchedRecovery =
                        !hasLatchedFrame && latchFailureCount > 0 &&
                            unlatchedRecoveryAttempts < MAX_LATCH_RETRIES
                    if (MediaCodecProxyLatchPolicy.shouldAutoSeedInitialSeek(
                            playing = playing,
                            hasLatchedFrame = hasLatchedFrame,
                            decodedPtsUs = decodedPtsUs,
                            eofReached = eofReached,
                            consecutiveSeekFailures = consecutiveSeekFailures,
                            allowUnlatchedRecovery = allowUnlatchedRecovery,
                        )
                    ) {
                        val seedUs = lastTargetUs.coerceAtLeast(0L)
                        if (seekTargetUs.compareAndSet(NO_SEEK, seedUs)) {
                            pendingSeekTargetUs.set(seedUs)
                            if (allowUnlatchedRecovery) {
                                unlatchedRecoveryAttempts++
                                waitForWake(LATCH_RETRY_COOLDOWN_MS)
                            }
                            continue
                        }
                    }
                    waitForWake(IDLE_WAIT_MS)
                    continue
                }
                if (PlaybackSeekPolicy.shouldWaitForClock(decodedPtsUs, lastTargetUs)) {
                    // Decoder is ahead of the playback clock; do not race further.
                    waitForWake(IDLE_WAIT_MS)
                    continue
                }
                val progressed = decodeNext(decoder, mediaExtractor, info, state, lastTargetUs)
                if (!progressed) waitForWake(IDLE_WAIT_MS)
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "decode loop failed for $path", throwable)
        } finally {
            ready = false
            readyLatch.countDown()
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            synchronized(releaseLock) {
                decodeLoopExited = true
                if (releaseRequested) {
                    releaseLeaseAndSurfaceLocked(deleteGlTexture = false)
                }
            }
        }
    }

    /**
     * TASK-008E P0-1: OEM HEVC 10-bit / HDR10+ resilient configure.
     * Attempt 1: hardware decoder + SDR transfer request (API 31+).
     * Attempt 2: hardware decoder without KEY_COLOR_TRANSFER_REQUEST (API 31+).
     * Attempt 3: software c2.android.* / OMX.google.* decoder.
     * Returns the started decoder plus whether the SDR transfer request was
     * applied, or null after reporting a human-readable error (the decode
     * thread never crashes).
     */
    private fun configureDecoderWithFallback(
        mime: String,
        format: MediaFormat,
        surface: Surface,
    ): Pair<MediaCodec, Boolean>? {
        var lastFailure: Throwable? = null
        for (attempt in DecoderFallbackPolicy.attemptSequence(Build.VERSION.SDK_INT, quirks.forceSdrToneMap)) {
            var decoder: MediaCodec? = null
            var requestedSdrTransfer = false
            try {
                decoder =
                    when (attempt) {
                        DecoderConfigureAttempt.HARDWARE_SDR_TRANSFER -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                applySdrTransferRequest(format)
                            }
                            requestedSdrTransfer = true
                            MediaCodec.createDecoderByType(mime)
                        }

                        DecoderConfigureAttempt.HARDWARE_PLAIN -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                removeSdrTransferRequest(format)
                            }
                            MediaCodec.createDecoderByType(mime)
                        }

                        DecoderConfigureAttempt.SOFTWARE -> {
                            val softwareName = findSoftwareDecoderName(mime)
                            if (softwareName == null) {
                                Log.w(TAG, "no software decoder available for $mime")
                                null
                            } else {
                                MediaCodec.createByCodecName(softwareName)
                            }
                        }
                    }
                if (decoder == null) continue
                decoder.configure(format, surface, null, 0)
                decoder.start()
                Log.d(TAG, "decoder configured attempt=$attempt mime=$mime codec=${decoder.name}")
                return decoder to requestedSdrTransfer
            } catch (t: Throwable) {
                lastFailure = t
                Log.w(TAG, "decoder configure attempt=$attempt failed for $mime", t)
                runCatching { decoder?.release() }
            }
        }
        Log.e(TAG, "all decoder configure attempts failed for $mime", lastFailure)
        onSourceError?.invoke(DecoderFallbackPolicy.errorMessage(mime))
        return null
    }

    /** Re-resolves [activeHdrMode] from the decoder's current output format (zero double tone-mapping). */
    private fun refreshActiveHdrMode(decoder: MediaCodec) {
        val outputColorTransfer =
            runCatching { decoder.outputFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER) }.getOrNull()
        activeHdrMode =
            HdrToneMapPolicy.resolveHdrMode(
                sdkInt = Build.VERSION.SDK_INT,
                requestedSdrTransfer = requestedSdrTransfer,
                outputColorTransfer = outputColorTransfer,
                inputColorTransfer = inputColorTransfer,
                forceSdrToneMapQuirk = quirks.forceSdrToneMap,
            )
    }

    private fun findSoftwareDecoderName(mime: String): String? =
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS)
                .codecInfos
                .firstOrNull { info ->
                    DecoderFallbackPolicy.isSoftwareCodecCandidate(
                        codecName = info.name,
                        isEncoder = info.isEncoder,
                        supportedTypes = info.supportedTypes.toList(),
                        mime = mime,
                    )
                }?.name
        }.onFailure { t ->
            Log.w(TAG, "software decoder search failed for $mime", t)
        }.getOrNull()

    /** On API 31+ (S) request SDR video transfer so 10-bit HDR10/HLG never produce neon/magenta/green P010 corruption. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun applySdrTransferRequest(format: MediaFormat) {
        format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    /** TASK-008E: drop the SDR transfer request for OEM decoders that reject it. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun removeSdrTransferRequest(format: MediaFormat) {
        format.removeKey(MediaFormat.KEY_COLOR_TRANSFER_REQUEST)
    }

    private fun decodeNext(
        decoder: MediaCodec,
        extractor: MediaExtractor,
        info: MediaCodec.BufferInfo,
        state: DecodeState,
        lastTargetUs: Long,
    ): Boolean {
        var progressed = feedInput(decoder, extractor, state)
        var outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
        var drainCount = 0
        while (outputIndex >= 0) {
            val hasData = info.size > 0
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val staleFrame =
                hasData && PlaybackSeekPolicy.shouldDropFrame(info.presentationTimeUs, lastTargetUs)
            val render = hasData && !staleFrame
            decoder.releaseOutputBuffer(outputIndex, render)
            if (hasData) {
                state.currentPtsUs = info.presentationTimeUs
                decodedPtsUs = info.presentationTimeUs
            }
            if (end) {
                state.outputDone = true
                eofReached = true
            }
            progressed = true
            if (!staleFrame || end || drainCount >= MAX_DROP_DRAIN) {
                return progressed
            }
            drainCount++
            feedInput(decoder, extractor, state)
            outputIndex = decoder.dequeueOutputBuffer(info, 0L)
        }
        when (outputIndex) {
            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                refreshActiveHdrMode(decoder)
                progressed = true
            }

            MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                progressed = true
            }
        }
        return progressed
    }

    private fun decodeToTarget(
        decoder: MediaCodec,
        extractor: MediaExtractor,
        targetUs: Long,
        info: MediaCodec.BufferInfo,
        state: DecodeState,
    ): Long {
        val deadline = System.nanoTime() + SEEK_TIMEOUT_NANOS
        var lastPts = -1L
        var renderedAny = false
        val eosState = MediaCodecSeekEosPolicy.SeekState()
        try {
            while (running && System.nanoTime() < deadline) {
                if (seekTargetUs.get() != NO_SEEK) return lastPts
                feedInput(decoder, extractor, state)
                val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    outputIndex >= 0 -> {
                        val pts = info.presentationTimeUs
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val hasData = info.size > 0
                        val remainingNanos = deadline - System.nanoTime()
                        if (hasData && (pts >= targetUs || end || remainingNanos < OPPORTUNISTIC_RENDER_WINDOW_NANOS)) {
                            // Render immediately; a held older frame is superseded.
                            if (eosState.pendingOutputIndex != MediaCodecSeekEosPolicy.NO_BUFFER) {
                                decoder.releaseOutputBuffer(eosState.pendingOutputIndex, false)
                                eosState.pendingOutputIndex = MediaCodecSeekEosPolicy.NO_BUFFER
                                eosState.pendingPtsUs = -1L
                            }
                            decoder.releaseOutputBuffer(outputIndex, true)
                            renderedAny = true
                            state.currentPtsUs = pts
                            state.outputDone = end
                            if (end) eofReached = true
                            return if (end && pts < targetUs) targetUs else pts
                        }
                        val action =
                            MediaCodecSeekEosPolicy.onPreTargetOutput(
                                outputIndex = outputIndex,
                                hasData = hasData,
                                ptsUs = pts,
                                end = end,
                                inputDone = state.inputDone,
                                targetUs = targetUs,
                                state = eosState,
                            )
                        when (action) {
                            is MediaCodecSeekEosPolicy.Action.Drop -> {
                                decoder.releaseOutputBuffer(outputIndex, false)
                                if (hasData) lastPts = pts
                            }

                            is MediaCodecSeekEosPolicy.Action.Hold -> {
                                if (action.supersededIndex != MediaCodecSeekEosPolicy.NO_BUFFER) {
                                    decoder.releaseOutputBuffer(action.supersededIndex, false)
                                }
                            }

                            is MediaCodecSeekEosPolicy.Action.Eos -> {
                                if (action.heldIndex != MediaCodecSeekEosPolicy.NO_BUFFER) {
                                    // EOS on an empty buffer: present the final real frame
                                    // instead of dropping it.
                                    decoder.releaseOutputBuffer(action.heldIndex, true)
                                    renderedAny = true
                                    state.currentPtsUs = action.heldPtsUs
                                }
                                decoder.releaseOutputBuffer(outputIndex, false)
                                state.outputDone = true
                                eofReached = true
                                return action.resultPtsUs
                            }

                            MediaCodecSeekEosPolicy.Action.NotPreTarget -> {
                                decoder.releaseOutputBuffer(outputIndex, false)
                            }
                        }
                    }

                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        refreshActiveHdrMode(decoder)
                    }

                    outputIndex == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                        // keep looping
                    }
                }
            }
            return lastPts
        } finally {
            // Never strand a held decoder output buffer on any exit path.
            val pending = eosState.pendingOutputIndex
            if (pending != MediaCodecSeekEosPolicy.NO_BUFFER) {
                eosState.pendingOutputIndex = MediaCodecSeekEosPolicy.NO_BUFFER
                runCatching { decoder.releaseOutputBuffer(pending, !renderedAny) }
            }
        }
    }

    private fun feedInput(
        decoder: MediaCodec,
        extractor: MediaExtractor,
        state: DecodeState,
    ): Boolean {
        if (state.inputDone) return false
        val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
        if (inputIndex < 0) return false
        val buffer = decoder.getInputBuffer(inputIndex)
        val sampleSize = if (buffer != null) extractor.readSampleData(buffer, 0) else 0
        if (buffer == null) state.consecutiveNullInputBuffers++ else state.consecutiveNullInputBuffers = 0
        val action =
            MediaCodecInputSlotPolicy.decideSlotAction(
                hasBuffer = buffer != null,
                sampleSize = sampleSize,
                consecutiveNullBuffers = state.consecutiveNullInputBuffers,
            )
        when (action) {
            MediaCodecInputSlotPolicy.InputSlotAction.RECLAIM_EMPTY -> {
                // The slot was dequeued but has no buffer: hand it back empty instead
                // of faking EOS, which would strand the remaining samples.
                decoder.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
            }

            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS -> {
                decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                state.inputDone = true
            }

            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_EOS_ABORT -> {
                // Too many consecutive null buffers: give up on input and let the
                // output drain to EOS; a failed queue must not wedge the loop.
                runCatching { decoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
                state.inputDone = true
            }

            MediaCodecInputSlotPolicy.InputSlotAction.QUEUE_SAMPLE -> {
                val ptsUs = MediaCodecInputSlotPolicy.sanitizePtsUs(extractor.sampleTime)
                val queued = runCatching { decoder.queueInputBuffer(inputIndex, 0, sampleSize, ptsUs, 0) }
                if (queued.isSuccess) extractor.advance()
            }
        }
        return true
    }

    private fun waitForWake(timeoutMs: Long) {
        synchronized(wakeLock) {
            runCatching { wakeLock.wait(timeoutMs) }
        }
    }

    private fun wake() {
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    private fun configureTexture(texture: Int) {
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE,
        )
    }

    private data class DecodeState(
        var inputDone: Boolean = false,
        var outputDone: Boolean = false,
        var currentPtsUs: Long = -1L,
        var consecutiveNullInputBuffers: Int = 0,
    ) {
        fun reset() {
            inputDone = false
            outputDone = false
            currentPtsUs = -1L
            consecutiveNullInputBuffers = 0
        }
    }

    companion object {
        private const val TAG = "KinetixMediaCodecSource"
        private const val NO_SEEK = Long.MIN_VALUE
        private const val IDLE_WAIT_MS = 10L
        private const val SEEK_TIMEOUT_NANOS = 1_500_000_000L
        private const val READY_TIMEOUT_NANOS = 1_000_000_000L
        private const val RELEASE_JOIN_MS = 1_500L
        private const val RELEASE_DRAIN_ATTEMPTS = 4
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val MAX_DROP_DRAIN = 8
        private const val OPPORTUNISTIC_RENDER_WINDOW_NANOS = 150_000_000L
        private const val MAX_CONSECUTIVE_SEEK_FAILURES = 3
        private const val MAX_LATCH_RETRIES = 3
        private const val LATCH_RETRY_COOLDOWN_MS = 16L
    }
}

/**
 * Pure-JVM EOS retention policy for [MediaCodecSource.decodeToTarget]: while a
 * seek decodes toward `targetUs`, the last real frame before the target must not
 * be dropped when the codec's next output is the empty EOS marker. At most one
 * output buffer is ever held (codec-safe), and only after input EOF.
 */
internal object MediaCodecSeekEosPolicy {
    const val NO_BUFFER: Int = -1

    /** Mutable per-seek state: at most ONE held pre-target output buffer. */
    class SeekState {
        var pendingOutputIndex: Int = NO_BUFFER
        var pendingPtsUs: Long = -1L
        var lastDataPtsUs: Long = -1L
        var renderedPtsUs: Long = -1L
    }

    /** What the decode loop must do with the current output buffer. */
    sealed interface Action {
        /** Not a pre-target data buffer: the caller keeps its existing handling. */
        data object NotPreTarget : Action

        /** Release now without rendering. */
        data class Drop(
            val outputIndex: Int,
        ) : Action

        /** Keep this buffer; release [supersededIndex] (when >= 0) unrendered first. */
        data class Hold(
            val outputIndex: Int,
            val supersededIndex: Int,
        ) : Action

        /** Empty EOS marker: render [heldIndex] (when >= 0), drop EOS, finish at [resultPtsUs]. */
        data class Eos(
            val heldIndex: Int,
            val heldPtsUs: Long,
            val resultPtsUs: Long,
        ) : Action
    }

    fun onPreTargetOutput(
        outputIndex: Int,
        hasData: Boolean,
        ptsUs: Long,
        end: Boolean,
        inputDone: Boolean,
        targetUs: Long,
        state: SeekState,
    ): Action {
        if (hasData) state.lastDataPtsUs = ptsUs
        if (!hasData) {
            if (!end) return Action.Drop(outputIndex)
            if (state.pendingOutputIndex == NO_BUFFER) {
                return Action.Eos(NO_BUFFER, -1L, if (state.lastDataPtsUs >= 0L) targetUs else -1L)
            }
            val heldIndex = state.pendingOutputIndex
            val heldPts = state.pendingPtsUs
            state.pendingOutputIndex = NO_BUFFER
            state.pendingPtsUs = -1L
            state.renderedPtsUs = heldPts
            return Action.Eos(heldIndex, heldPts, targetUs)
        }
        if (ptsUs >= targetUs || end) return Action.NotPreTarget
        if (!inputDone) return Action.Drop(outputIndex)
        val superseded = state.pendingOutputIndex
        state.pendingOutputIndex = outputIndex
        state.pendingPtsUs = ptsUs
        return Action.Hold(outputIndex, superseded)
    }
}

/** One decoder configure strategy, tried in order until one succeeds. */
internal enum class DecoderConfigureAttempt {
    /** Hardware decoder with an SDR transfer request (API 31+ only). */
    HARDWARE_SDR_TRANSFER,

    /** Hardware decoder without KEY_COLOR_TRANSFER_REQUEST. */
    HARDWARE_PLAIN,

    /** Software c2.android.* / OMX.google.* decoder. */
    SOFTWARE,
}

/**
 * Pure, JVM-testable decoder fallback policy for TASK-008E P0-1.
 * Keeps the OEM HEVC 10-bit / HDR10+ recovery order out of the Android-only
 * MediaCodec wiring so it is unit-testable without a device.
 */
internal object DecoderFallbackPolicy {
    const val SDR_TRANSFER_MIN_SDK: Int = 31

    fun attemptSequence(
        sdkInt: Int,
        forceSdrToneMapQuirk: Boolean = false,
    ): List<DecoderConfigureAttempt> =
        if (HdrToneMapPolicy.shouldRequestSdrTransfer(sdkInt, forceSdrToneMapQuirk)) {
            listOf(
                DecoderConfigureAttempt.HARDWARE_SDR_TRANSFER,
                DecoderConfigureAttempt.HARDWARE_PLAIN,
                DecoderConfigureAttempt.SOFTWARE,
            )
        } else {
            listOf(DecoderConfigureAttempt.HARDWARE_PLAIN, DecoderConfigureAttempt.SOFTWARE)
        }

    fun isSoftwareCodecName(codecName: String): Boolean =
        codecName.startsWith("c2.android.") || codecName.startsWith("OMX.google.")

    fun isSoftwareCodecCandidate(
        codecName: String,
        isEncoder: Boolean,
        supportedTypes: List<String>,
        mime: String,
    ): Boolean =
        !isEncoder &&
            supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
            isSoftwareCodecName(codecName)

    fun errorMessage(mime: String): String = "Unable to decode $mime video on this device"
}

/**
 * Pure-Kotlin policy for a dequeued codec input buffer slot (TASK-034 §2.1).
 * Kept free of android.* static initializers so it is testable on a plain JVM;
 * a null buffer is a reclaim, never a premature end-of-stream.
 */
object MediaCodecInputSlotPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    enum class InputSlotAction { QUEUE_SAMPLE, QUEUE_EOS, QUEUE_EOS_ABORT, RECLAIM_EMPTY }

    fun decideSlotAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): InputSlotAction =
        when {
            !hasBuffer && consecutiveNullBuffers >= MAX_NULL_INPUT_BUFFERS -> InputSlotAction.QUEUE_EOS_ABORT
            !hasBuffer -> InputSlotAction.RECLAIM_EMPTY
            sampleSize < 0 -> InputSlotAction.QUEUE_EOS
            else -> InputSlotAction.QUEUE_SAMPLE
        }

    fun sanitizePtsUs(rawPtsUs: Long): Long = rawPtsUs.coerceAtLeast(0L)
}
