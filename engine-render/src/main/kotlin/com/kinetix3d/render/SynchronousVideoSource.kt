/*
 * Kinetix3D Studio — engine-render
 * Frame-accurate synchronous video source for export. Unlike MediaCodecSource
 * (async preview decode), update(ptsUs) blocks until the exact target frame is
 * latched, so every exported frame is deterministic.
 */

package com.kinetix3d.render

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.PtsIndexRepository
import com.kinetix3d.model.GpuCodecQuirks
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SynchronousVideoSource(
    private val path: String,
    private val decoderPool: DecoderPool? = null,
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
    private val ptsIndexRepository: PtsIndexRepository? = null,
) : SourceTexture {
    override var textureId = 0
        private set

    // TASK-008A §1: display-oriented (post-rotation) source dimensions.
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

    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var lease: DecoderPool.Lease? = null
    private var inputDone = false
    private var outputDone = false
    private var currentPtsUs = -1L
    private var lastTargetUs = -1L
    private val transform = FloatArray(16)

    // Latch signalled by OnFrameAvailable when the codec posts a frame into
    // this source's SurfaceTexture. update() must wait for it before calling
    // updateTexImage(): releaseOutputBuffer(render=true) only queues the
    // buffer asynchronously, so an immediate updateTexImage() can acquire
    // nothing (texture stays black, transform stays zero) on larger frames.
    @Volatile
    private var frameAvailableLatch: CountDownLatch? = null

    override fun initialize(): Boolean =
        try {
            val file = File(path)
            if (!file.isFile) return false
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            textureId = textures[0]
            if (textureId == 0) return failInit()
            configureTexture(textureId)
            val st = SurfaceTexture(textureId)
            st.setOnFrameAvailableListener(
                { frameAvailableLatch?.countDown() },
                frameAvailableHandler,
            )
            surfaceTexture = st
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            mediaExtractor.setDataSource(file.absolutePath)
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
            if (trackIndex < 0 || format == null) return failInit()
            mediaExtractor.selectTrack(trackIndex)
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            // Codec buffer size stays RAW (unswapped); only the exposed
            // display-oriented sourceWidth/sourceHeight swap when the
            // coded buffer is rotated 90/270 (KEY_ROTATION % 180 != 0).
            st.setDefaultBufferSize(width, height)
            val rotation =
                if (format.containsKey(MediaFormat.KEY_ROTATION)) {
                    format.getInteger(MediaFormat.KEY_ROTATION)
                } else {
                    0
                }
            if (rotation % 180 != 0) {
                latchedSourceWidth = height
                latchedSourceHeight = width
            } else {
                latchedSourceWidth = width
                latchedSourceHeight = height
            }
            val outputSurface = Surface(st)
            surface = outputSurface
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return failInit()
            val inputColorTransfer =
                if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                    format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                } else {
                    null
                }
            if (decoderPool != null) {
                lease = decoderPool.acquire(path)
                if (lease == null) {
                    Log.w(TAG, "decoder pool exhausted for $path")
                    return failInit()
                }
            }
            ptsIndexRepository?.lookupOrScheduleBuild(path)
            val configured = createConfiguredDecoder(mime, format, outputSurface)
            if (configured == null) return failInit()
            val (decoder, requestedSdrTransfer) = configured
            this.requestedSdrTransfer = requestedSdrTransfer
            this.inputColorTransfer = inputColorTransfer
            refreshActiveHdrMode(decoder)
            extractor = mediaExtractor
            codec = decoder
            true
        } catch (throwable: Throwable) {
            Log.w(TAG, "Synchronous source init failed for $path", throwable)
            release()
            false
        }

    override fun update(ptsUs: Long) {
        val st = surfaceTexture ?: return
        val decoder = codec ?: return
        val mediaExtractor = extractor ?: return
        val targetUs = ptsUs.coerceAtLeast(0L)
        if (targetUs == lastTargetUs && currentPtsUs >= 0L) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(transform)
            }
            return
        }
        // Reuse the already-latched frame when the target is at most one frame
        // behind it: seeking back to a sync frame for sub-frame drift made the
        // export decode an entire GOP per frame.
        if (currentPtsUs >= 0L && targetUs <= currentPtsUs && currentPtsUs - targetUs <= REUSE_TOLERANCE_US) {
            lastTargetUs = targetUs
            return
        }
        try {
            if (currentPtsUs < 0L || targetUs < currentPtsUs || targetUs - currentPtsUs > SEEK_THRESHOLD_US) {
                val seekAnchorUs = ptsIndexRepository?.resolveSeekSyncPtsUs(path, targetUs) ?: targetUs
                mediaExtractor.seekTo(seekAnchorUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                decoder.flush()
                inputDone = false
                outputDone = false
                currentPtsUs = -1L
            }
            var frameArrived = false
            val info = MediaCodec.BufferInfo()
            val deadline = System.nanoTime() + SEEK_TIMEOUT_NANOS
            var outputPts = currentPtsUs
            var consecutiveNullInputBuffers = 0
            val policy = SynchronousVideoInputPolicy
            while (!outputDone && !Thread.currentThread().isInterrupted && outputPts < targetUs &&
                System.nanoTime() < deadline
            ) {
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex)
                        val sampleSize = if (buffer != null) mediaExtractor.readSampleData(buffer, 0) else -1
                        if (buffer == null) consecutiveNullInputBuffers++ else consecutiveNullInputBuffers = 0
                        when (policy.decideInputBufferAction(buffer != null, sampleSize, consecutiveNullInputBuffers)) {
                            SynchronousVideoInputAction.QUEUE_EOS_ABORT -> {
                                val queued = runCatching { decoder.queueInputBuffer(inputIndex, 0, 0, 0L, EOS_FLAG) }
                                inputDone = true
                                Log.w(TAG, "no input buffer after $consecutiveNullInputBuffers tries; aborting to EOS")
                                if (queued.isFailure) break
                            }

                            SynchronousVideoInputAction.END_OF_STREAM -> {
                                decoder.queueInputBuffer(inputIndex, 0, 0, 0L, EOS_FLAG)
                                inputDone = true
                            }

                            SynchronousVideoInputAction.QUEUE_SAMPLE -> {
                                decoder.queueInputBuffer(inputIndex, 0, sampleSize, mediaExtractor.sampleTime, 0)
                                mediaExtractor.advance()
                            }

                            else -> {
                                // Transient null buffer: never EOF. Queue an empty non-EOS
                                // buffer at the current PTS (clamped >= 0 so a -1 sampleTime
                                // cannot rewind the clock), then back off briefly.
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
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                when {
                    outputIndex >= 0 -> {
                        val hasData = info.size > 0
                        val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val render =
                            SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(
                                hasData = hasData,
                                presentationTimeUs = info.presentationTimeUs,
                                targetUs = targetUs,
                                isEndOfStream = isEos,
                                inputDone = inputDone,
                            )
                        if (render) {
                            // Arm a fresh latch per rendered frame: a single reused
                            // latch was exhausted by the first intermediate GOP frame.
                            val latch = CountDownLatch(1)
                            frameAvailableLatch = latch
                            decoder.releaseOutputBuffer(outputIndex, true)
                            frameArrived =
                                runCatching { latch.await(FRAME_AVAILABLE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                                    .getOrDefault(false)
                        } else {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                        if (hasData) outputPts = info.presentationTimeUs
                        if (isEos) outputDone = true
                    }

                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        refreshActiveHdrMode(decoder)
                    }

                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        Unit
                    }
                }
                if (outputDone && outputPts < targetUs) break
            }
            if (frameArrived) {
                // Commit only frames actually posted into this SurfaceTexture;
                // a timed-out latch or failed updateTexImage must not poison the
                // targetUs == lastTargetUs / REUSE_TOLERANCE_US fast paths.
                runCatching {
                    st.updateTexImage()
                    st.getTransformMatrix(transform)
                }.onSuccess {
                    currentPtsUs = outputPts
                    if (outputPts >= 0L) lastTargetUs = targetUs
                }.onFailure { throwable ->
                    Log.w(TAG, "updateTexImage failed for $path", throwable)
                }
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "Synchronous update failed at $targetUs us", throwable)
        } finally {
            frameAvailableLatch = null
        }
    }

    override fun textureMatrix(): FloatArray? = transform

    /** Cleans up every partially acquired resource, then reports init failure. */
    private fun failInit(): Boolean {
        release()
        return false
    }

    override fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        lease?.let { decoderPool?.release(it) }
        lease = null
        runCatching { surface?.release() }
        surface = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        runCatching { extractor?.release() }
        extractor = null
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    /**
     * TASK-011B §4.2: OEM/HDR-resilient configure loop mirroring
     * [MediaCodecSource]. Attempt order comes from [DecoderFallbackPolicy]
     * (SDR transfer on API 31+ unless a quirk forces GLSL tone-mapping).
     * Returns the started decoder plus whether the SDR transfer request was
     * applied, or null when every strategy failed.
     */
    private fun createConfiguredDecoder(
        mime: String,
        format: MediaFormat,
        outputSurface: Surface,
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
                                format.setInteger(
                                    MediaFormat.KEY_COLOR_TRANSFER_REQUEST,
                                    MediaFormat.COLOR_TRANSFER_SDR_VIDEO,
                                )
                            }
                            requestedSdrTransfer = true
                            MediaCodec.createDecoderByType(mime)
                        }

                        DecoderConfigureAttempt.HARDWARE_PLAIN -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                format.removeKey(MediaFormat.KEY_COLOR_TRANSFER_REQUEST)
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
                decoder.configure(format, outputSurface, null, 0)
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
        return null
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
        }.getOrNull()

    /** Re-resolves [activeHdrMode] from the decoder's current output format (zero double tone-mapping). */
    private fun refreshActiveHdrMode(decoder: MediaCodec) {
        val outputColorTransfer =
            runCatching { decoder.outputFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER) }.getOrNull()
        activeHdrMode =
            HdrToneMapPolicy.resolveHdrMode(
                sdkInt = Build.VERSION.SDK_INT,
                requestedSdrTransfer = this.requestedSdrTransfer,
                outputColorTransfer = outputColorTransfer,
                inputColorTransfer = inputColorTransfer,
                forceSdrToneMapQuirk = quirks.forceSdrToneMap,
            )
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
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    companion object {
        private const val TAG = "KinetixSyncVideoSource"
        private const val SEEK_THRESHOLD_US = 1_000_000L
        private const val REUSE_TOLERANCE_US = 34_000L
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val SEEK_TIMEOUT_NANOS = 2_000_000_000L
        private const val FRAME_AVAILABLE_TIMEOUT_MS = 250L
        private const val EOS_FLAG = MediaCodec.BUFFER_FLAG_END_OF_STREAM

        // Dedicated callback thread for OnFrameAvailable (SurfaceTexture
        // listeners require a Looper-backed Handler).
        private val frameAvailableThread =
            HandlerThread("kinetix-sync-frames").apply { start() }
        private val frameAvailableHandler = Handler(frameAvailableThread.looper)
    }
}

/**
 * Pure-JVM target-frame gating for [SynchronousVideoSource]. Kept top-level so
 * unit tests never touch the source's companion, whose static initializer
 * eagerly starts the OnFrameAvailable HandlerThread.
 *
 * A decoded output buffer is rendered (posted to the SurfaceTexture) only when
 * it carries image data and can satisfy the target timestamp, the stream is
 * ending, or every input sample is already queued. The last condition covers
 * the final decoded frame that MediaCodec emits before a separate 0-byte EOS
 * buffer when targetUs is beyond the last frame pts.
 */
object SynchronousVideoFramePolicy {
    fun shouldRenderDecodedOutputFrame(
        hasData: Boolean,
        presentationTimeUs: Long,
        targetUs: Long,
        isEndOfStream: Boolean,
        inputDone: Boolean = false,
    ): Boolean = hasData && (presentationTimeUs >= targetUs || isEndOfStream || inputDone)
}

/** Input-buffer decision for [SynchronousVideoSource]'s decode loop. */
enum class SynchronousVideoInputAction { RETRY_EMPTY_BUFFER, END_OF_STREAM, QUEUE_SAMPLE, QUEUE_EOS_ABORT }

/** Null input buffers are transient: retry up to [MAX_NULL_INPUT_BUFFERS], then abort to EOS. */
object SynchronousVideoInputPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): SynchronousVideoInputAction {
        val retry = !hasBuffer && consecutiveNullBuffers < MAX_NULL_INPUT_BUFFERS
        return when {
            retry -> SynchronousVideoInputAction.RETRY_EMPTY_BUFFER
            !hasBuffer -> SynchronousVideoInputAction.QUEUE_EOS_ABORT
            sampleSize < 0 -> SynchronousVideoInputAction.END_OF_STREAM
            else -> SynchronousVideoInputAction.QUEUE_SAMPLE
        }
    }
}
