/*
 * Kinetix3D Studio — :engine-media
 * Self-contained EGL 1.4 / GLES 2.0 transcoder for All-Intra CFR proxy builds.
 * Keeps the full lifecycle on a dedicated HandlerThread.
 */

package com.kinetix3d.media

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class ProxyEglTranscoder(
    private val sourcePath: String,
    private val targetWidth: Int,
    private val targetHeight: Int,
    private val cfrFps: Int,
    private val bitRate: Int,
    private val outputPath: String,
    /** Idempotent lease release shared with AllIntraProxyWorker; called in finally after decoder?.release(). */
    private val releaseLeaseOnce: () -> Unit = {},
) {
    private val cancelled = AtomicBoolean(false)
    private val frameSyncObject = Object()

    @Volatile private var frameAvailable = false
    val teardownDone = CountDownLatch(1)

    fun cancel() {
        cancelled.set(true)
        synchronized(frameSyncObject) {
            frameSyncObject.notifyAll()
        }
    }

    fun transcode() {
        val transcodeThread = HandlerThread("KinetixProxyTranscode")
        val callbackThread = HandlerThread("KinetixProxyFrameCallback")
        transcodeThread.start()
        callbackThread.start()
        val done = CountDownLatch(1)
        var error: Throwable? = null
        Handler(transcodeThread.looper).post {
            try {
                transcodeInternal(callbackThread)
            } catch (t: Throwable) {
                error = t
            } finally {
                done.countDown()
                teardownDone.countDown()
                callbackThread.quitSafely()
                transcodeThread.quitSafely()
            }
        }
        done.await()
        callbackThread.quitSafely()
        transcodeThread.quitSafely()
        callbackThread.join(1500)
        transcodeThread.join(1500)
        error?.let { throw it }
    }

    private fun transcodeInternal(callbackThread: HandlerThread) {
        val tmp = TranscoderInputSlotPolicy.createUniqueTempFile(File(outputPath))

        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var decoderSurface: Surface? = null
        var encoderInputSurface: Surface? = null
        var surfaceTexture: SurfaceTexture? = null
        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var texId = 0
        var muxStarted = false
        var encodedFrames = 0
        var hasPresentationTimeExt = false
        var glProgram: GlOesProgram? = null
        try {
            val ex = MediaExtractor()
            extractor = ex
            ex.setDataSource(sourcePath)
            val track =
                (0 until ex.trackCount).firstOrNull { i ->
                    ex
                        .getTrackFormat(i)
                        .getString(MediaFormat.KEY_MIME)
                        .orEmpty()
                        .startsWith("video/")
                } ?: error("no video track in $sourcePath")
            val inputFormat = ex.getTrackFormat(track)
            ex.selectTrack(track)

            val sourceRotation =
                (
                    if (inputFormat.containsKey(
                            MediaFormat.KEY_ROTATION,
                        )
                    ) {
                        inputFormat.getInteger(MediaFormat.KEY_ROTATION)
                    } else {
                        0
                    }
                ).let { ((it % 360) + 360) % 360 }
                    .let {
                        when (it) {
                            90, 180, 270 -> it
                            else -> 0
                        }
                    }
            val codedWidth = inputFormat.getInteger(MediaFormat.KEY_WIDTH)
            val codedHeight = inputFormat.getInteger(MediaFormat.KEY_HEIGHT)
            var encW = targetWidth
            var encH = targetHeight
            if ((codedWidth >= codedHeight) != (encW >= encH)) {
                val t = encW
                encW = encH
                encH = t
            }
            encW = ProxyDecisionPolicy.align(encW)
            encH = ProxyDecisionPolicy.align(encH)

            // EGL init
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
            val baseAttribs =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,
                    EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_ALPHA_SIZE,
                    8,
                    EGL14.EGL_NONE,
                )
            val recordableAttribs =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE,
                    EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE,
                    EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE,
                    8,
                    EGL14.EGL_GREEN_SIZE,
                    8,
                    EGL14.EGL_BLUE_SIZE,
                    8,
                    EGL14.EGL_ALPHA_SIZE,
                    8,
                    0x3142,
                    1, // EGL_RECORDABLE_ANDROID
                    EGL14.EGL_NONE,
                )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            var ok = EGL14.eglChooseConfig(eglDisplay, recordableAttribs, 0, configs, 0, 1, num, 0) && num[0] > 0
            if (!ok) {
                ok = EGL14.eglChooseConfig(eglDisplay, baseAttribs, 0, configs, 0, 1, num, 0) && num[0] > 0
            }
            check(ok && configs[0] != null) { "eglChooseConfig failed" }
            val config = configs[0]!!
            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

            val extensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS).orEmpty()
            hasPresentationTimeExt = extensions.contains("EGL_ANDROID_presentation_time")

            // Encoder
            val encFormat =
                MediaFormat.createVideoFormat("video/avc", encW, encH).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, cfrFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
            val enc = MediaCodec.createEncoderByType("video/avc")
            encoder = enc
            try {
                enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Throwable) {
                runCatching { enc.release() }
                val enc2 = MediaCodec.createEncoderByType("video/avc")
                encoder = enc2
                encFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                enc2.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val encSurface = encoder!!.createInputSurface()
            encoderInputSurface = encSurface
            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, encSurface, surfaceAttribs, 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }
            encoder!!.start()

            // GL program (simple OES blit; HDR tone-map path handled by hw decoder request on API 31+)
            texId = createOesTexture()
            surfaceTexture = SurfaceTexture(texId)
            surfaceTexture!!.setDefaultBufferSize(codedWidth, codedHeight)
            val cbHandler = Handler(callbackThread.looper)
            surfaceTexture!!.setOnFrameAvailableListener({
                synchronized(frameSyncObject) {
                    frameAvailable = true
                    frameSyncObject.notifyAll()
                }
            }, cbHandler)
            decoderSurface = Surface(surfaceTexture)
            glProgram = GlOesProgram(encW, encH)

            // P0-1: mutate inputFormat directly so csd-0/csd-1, crop, and color keys are preserved.
            inputFormat.setInteger(MediaFormat.KEY_ROTATION, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                inputFormat.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: "video/avc"
            val dec = MediaCodec.createDecoderByType(mime)
            decoder = dec
            dec.configure(inputFormat, decoderSurface, null, 0)
            dec.start()

            val mux = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            mux.setOrientationHint(sourceRotation)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var consecutiveNullInputBuffers = 0
            var inputAborted = false
            var muxTrack = -1
            var lastMuxedPtsUs = Long.MIN_VALUE
            val resampler = CfrResampler()
            var hdrMode = 0
            var hdrModeResolved = false

            fun resolveHdrMode(format: MediaFormat) {
                val transfer =
                    if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                        format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                    } else {
                        MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                    }
                hdrMode =
                    when (transfer) {
                        MediaFormat.COLOR_TRANSFER_HLG -> 1
                        MediaFormat.COLOR_TRANSFER_ST2084 -> 2
                        else -> 0
                    }
                hdrModeResolved = true
            }

            // P1-4: on API < 31 we can't request SDR transfer, so fall back to input format before first draw.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                resolveHdrMode(inputFormat)
            }

            while (!outputDone && !Thread.currentThread().isInterrupted) {
                if (cancelled.get()) throw java.util.concurrent.CancellationException("Proxy transcode cancelled")
                if (!inputDone) {
                    val inIndex = dec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = dec.getInputBuffer(inIndex)
                        val size = if (buf != null) ex.readSampleData(buf, 0) else 0
                        if (buf == null) consecutiveNullInputBuffers++ else consecutiveNullInputBuffers = 0
                        val action =
                            TranscoderInputSlotPolicy.decideSlotAction(buf != null, size, consecutiveNullInputBuffers)
                        when (action) {
                            TranscoderInputSlotPolicy.SlotAction.RECLAIM_EMPTY -> {
                                // No buffer: return the slot empty instead of faking EOS.
                                dec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS -> {
                                dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_EOS_ABORT -> {
                                // Null-buffer cap hit: stop feeding and let the output drain.
                                inputAborted = true
                                runCatching {
                                    dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                }
                                inputDone = true
                            }

                            TranscoderInputSlotPolicy.SlotAction.QUEUE_SAMPLE -> {
                                val queued =
                                    runCatching {
                                        dec.queueInputBuffer(
                                            inIndex,
                                            0,
                                            size,
                                            TranscoderInputSlotPolicy.sanitizePtsUs(ex.sampleTime),
                                            0,
                                        )
                                    }
                                if (queued.isSuccess) ex.advance() else inputAborted = true
                            }
                        }
                    }
                }

                val outIndex = dec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outIndex >= 0) {
                    val hasData = bufferInfo.size > 0
                    val end = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val ptsUs = bufferInfo.presentationTimeUs
                    // P1-4: evaluate resampler before release so dropped frames skip SurfaceTexture upload + awaitFrame().
                    val decision = if (hasData) resampler.evaluate(ptsUs, cfrFps) else null
                    val shouldRender = decision is CfrResampler.Decision.Emit
                    dec.releaseOutputBuffer(outIndex, shouldRender)
                    if (shouldRender) {
                        if (!hdrModeResolved) {
                            // Fallback: try decoder output format, then input format.
                            val outFmt = runCatching { dec.outputFormat }.getOrNull()
                            if (outFmt != null && outFmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                resolveHdrMode(outFmt)
                            } else {
                                resolveHdrMode(inputFormat)
                            }
                        }
                        awaitFrame()
                        surfaceTexture!!.updateTexImage()
                        val stMatrix = FloatArray(16)
                        surfaceTexture!!.getTransformMatrix(stMatrix)
                        val emit = decision as CfrResampler.Decision.Emit
                        for (emitPts in emit.ptsUsList) {
                            glProgram?.draw(texId, stMatrix, hdrMode)
                            if (hasPresentationTimeExt) {
                                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, emitPts * 1000L)
                            }
                            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                            drainEncoder(
                                encoder!!,
                                mux,
                                muxTrackHolder = intArrayOf(muxTrack),
                                muxStartedHolder = booleanArrayOf(muxStarted),
                                lastMuxedPtsUsRef = longArrayOf(lastMuxedPtsUs),
                                encodedFramesRef = intArrayOf(encodedFrames),
                                cfrFps = cfrFps,
                                hasPresentationTimeExt = hasPresentationTimeExt,
                            ).let { r ->
                                muxTrack = r[0].toInt()
                                muxStarted = r[1] == 1L
                                lastMuxedPtsUs = r[2]
                                encodedFrames =
                                    r[3].toInt()
                            }
                        }
                    }
                    if (end) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    resolveHdrMode(dec.outputFormat)
                }

                // drain encoder opportunistically
                val d =
                    drainEncoder(
                        encoder!!,
                        mux,
                        intArrayOf(muxTrack),
                        booleanArrayOf(muxStarted),
                        longArrayOf(lastMuxedPtsUs),
                        intArrayOf(encodedFrames),
                        cfrFps,
                        hasPresentationTimeExt,
                    )
                muxTrack = d[0].toInt()
                muxStarted = d[1] == 1L
                lastMuxedPtsUs = d[2]
                encodedFrames = d[3].toInt()
            }

            if (cancelled.get() || Thread.currentThread().isInterrupted) {
                throw java.util.concurrent.CancellationException("Proxy transcode cancelled")
            }
            if (inputAborted || !outputDone) {
                throw IllegalStateException("Proxy transcode input aborted before output EOS")
            }
            encoder!!.signalEndOfInputStream()
            val eosDeadline = System.nanoTime() + 5_000_000_000L
            var eos = false
            while (!eos) {
                if (cancelled.get()) throw java.util.concurrent.CancellationException("Proxy transcode cancelled")
                if (System.nanoTime() > eosDeadline) throw IllegalStateException("Encoder EOS drain timed out")
                val d =
                    drainEncoder(
                        encoder!!,
                        mux,
                        intArrayOf(muxTrack),
                        booleanArrayOf(muxStarted),
                        longArrayOf(lastMuxedPtsUs),
                        intArrayOf(encodedFrames),
                        cfrFps,
                        hasPresentationTimeExt,
                        awaitEos = true,
                    )
                muxTrack = d[0].toInt()
                muxStarted = d[1] == 1L
                lastMuxedPtsUs = d[2]
                encodedFrames = d[3].toInt()
                eos = d[4] == 1L
            }

            if (!muxStarted || encodedFrames == 0) {
                runCatching { tmp.delete() }
                throw IllegalStateException("Proxy encode produced 0 frames")
            }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
            val finalFile = File(outputPath)
            TranscoderInputSlotPolicy.atomicReplaceFile(tmp, finalFile)
            Log.d(TAG, "proxy built ${encodedFrames}f -> $outputPath")
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            // Release the shared decoder lease strictly after decoder?.release(); idempotent.
            runCatching { releaseLeaseOnce() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            // P1-5: delete GL resources while context is still current.
            runCatching { glProgram?.release() }
            if (texId != 0 && eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(texId), 0) }
            }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT,
                    )
                }
                if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                // do NOT eglTerminate(display)
            }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            runCatching { encoderInputSurface?.release() }
            if (muxer != null) {
                if (muxStarted) runCatching { muxer?.stop() }
                runCatching { muxer?.release() }
            }
            runCatching { extractor?.release() }
        }
    }

    private fun awaitFrame() {
        val deadline = System.nanoTime() + FRAME_AWAIT_TIMEOUT_MS * 1_000_000L
        synchronized(frameSyncObject) {
            while (!frameAvailable && !cancelled.get()) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                frameSyncObject.wait(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1))
            }
            if (cancelled.get()) throw java.util.concurrent.CancellationException("Proxy transcode cancelled")
            if (!frameAvailable) throw IllegalStateException("Timed out awaiting SurfaceTexture frame")
            frameAvailable = false
        }
    }

    private fun drainEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        muxTrackHolder: IntArray,
        muxStartedHolder: BooleanArray,
        lastMuxedPtsUsRef: LongArray,
        encodedFramesRef: IntArray,
        cfrFps: Int,
        hasPresentationTimeExt: Boolean,
        awaitEos: Boolean = false,
    ): LongArray {
        val info = MediaCodec.BufferInfo()
        var eos = false
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, if (awaitEos) 10_000L else 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    break
                }

                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (muxTrackHolder[0] < 0) muxTrackHolder[0] = muxer.addTrack(encoder.outputFormat)
                    if (!muxStartedHolder[0]) {
                        muxer.start()
                        muxStartedHolder[0] = true
                    }
                }

                index >= 0 -> {
                    val buf = encoder.getOutputBuffer(index)
                    val isCodecConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isCodecConfig && buf != null && info.size > 0 && muxStartedHolder[0]) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val candidate =
                            if (hasPresentationTimeExt &&
                                info.presentationTimeUs >= 0L
                            ) {
                                info.presentationTimeUs
                            } else {
                                ProxyDecisionPolicy.cfrTimestamp(encodedFramesRef[0], cfrFps)
                            }
                        val monoPtsUs =
                            if (lastMuxedPtsUsRef[0] ==
                                Long.MIN_VALUE
                            ) {
                                candidate.coerceAtLeast(0L)
                            } else {
                                max(candidate, lastMuxedPtsUsRef[0] + 1L)
                            }
                        val outInfo = MediaCodec.BufferInfo()
                        outInfo.set(info.offset, info.size, monoPtsUs, info.flags)
                        muxer.writeSampleData(muxTrackHolder[0], buf, outInfo)
                        lastMuxedPtsUsRef[0] = monoPtsUs
                        encodedFramesRef[0] = encodedFramesRef[0] + 1
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        eos = true
                        break
                    }
                }
            }
        }
        return longArrayOf(
            muxTrackHolder[0].toLong(),
            if (muxStartedHolder[0]) 1L else 0L,
            lastMuxedPtsUsRef[0],
            encodedFramesRef[0].toLong(),
            if (eos) 1L else 0L,
        )
    }

    private fun copyFormatKey(
        src: MediaFormat,
        dst: MediaFormat,
        key: String,
    ) {
        if (!src.containsKey(key)) return
        runCatching { dst.setInteger(key, src.getInteger(key)) }
            .recoverCatching { dst.setLong(key, src.getLong(key)) }
            .recoverCatching { dst.setString(key, src.getString(key)) }
    }

    private fun createOesTexture(): Int {
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    private class GlOesProgram(
        private val width: Int,
        private val height: Int,
    ) {
        private var program: Int = 0
        private val aPos: Int
        private val aTex: Int
        private val uMvp: Int
        private val uTex: Int
        private val uTexMatrix: Int
        private val uHdrMode: Int
        private var vbo: Int = 0

        init {
            val vss =
                """
                attribute vec4 aPosition;
                attribute vec4 aTexCoord;
                uniform mat4 uMvp;
                uniform mat4 uTexMatrix;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = uMvp * aPosition;
                    vTexCoord = (uTexMatrix * aTexCoord).xy;
                }
                """.trimIndent()
            val fss =
                """
                #extension GL_OES_EGL_image_external : require
                precision highp float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES uTexture;
                uniform int uHdrMode; // 0 = SDR, 1 = HLG, 2 = PQ (ST.2084)
                vec3 hlgToLinear(vec3 e) {
                    const float a = 0.17883277;
                    const float b = 0.28466892;
                    const float c = 0.55991073;
                    vec3 lo = (e * e) / 3.0;
                    vec3 hi = (exp((e - c) / a) + b) / 12.0;
                    return mix(lo, hi, step(vec3(0.5), e));
                }
                vec3 pqToLinear(vec3 e) {
                    const float m1 = 0.1593017578125;
                    const float m2 = 78.84375;
                    const float c1 = 0.8359375;
                    const float c2 = 18.8515625;
                    const float c3 = 18.6875;
                    vec3 p = pow(max(e, vec3(0.0)), vec3(1.0 / m2));
                    vec3 num = max(p - vec3(c1), vec3(0.0));
                    vec3 den = max(vec3(c2) - vec3(c3) * p, vec3(1e-6));
                    return pow(num / den, vec3(1.0 / m1)) * 49.2610837;
                }
                vec3 bt2020ToBt709(vec3 rgb) {
                    mat3 m = mat3(
                         1.6605, -0.1246, -0.0182,
                        -0.5876,  1.1329, -0.1006,
                        -0.0728, -0.0083,  1.1187
                    );
                    return max(m * rgb, vec3(0.0));
                }
                vec3 reinhardToneMap(vec3 rgb) {
                    float luma = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                    return rgb / (1.0 + max(luma, 0.0));
                }
                vec3 linearToRec709(vec3 v) {
                    vec3 c = clamp(v, vec3(0.0), vec3(1.0));
                    vec3 lo = 4.5 * c;
                    vec3 hi = 1.099 * pow(c, vec3(0.45)) - 0.099;
                    return mix(lo, hi, step(vec3(0.018), c));
                }
                void main() {
                    vec4 color = texture2D(uTexture, vTexCoord);
                    if (uHdrMode == 0) {
                        gl_FragColor = color;
                        return;
                    }
                    vec3 lin2020 = (uHdrMode == 1) ? (hlgToLinear(color.rgb) * 4.0) : pqToLinear(color.rgb);
                    vec3 lin709 = bt2020ToBt709(lin2020);
                    vec3 sdrLin = reinhardToneMap(lin709);
                    gl_FragColor = vec4(linearToRec709(sdrLin), color.a);
                }
                """.trimIndent()
            val vs = compile(GLES20.GL_VERTEX_SHADER, vss)
            val fs =
                runCatching { compile(GLES20.GL_FRAGMENT_SHADER, fss) }
                    .onFailure { GLES20.glDeleteShader(vs) }
                    .getOrThrow()
            program = GLES20.glCreateProgram()
            if (program == 0) {
                GLES20.glDeleteShader(vs)
                GLES20.glDeleteShader(fs)
                throw IllegalStateException("glCreateProgram failed")
            }
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val linkStatus = IntArray(1).apply { GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, this, 0) }
            if (linkStatus[0] == 0) {
                GLES20.glDeleteProgram(program)
                throw IllegalStateException("Program link failed")
            }
            aPos = GLES20.glGetAttribLocation(program, "aPosition")
            aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
            uMvp = GLES20.glGetUniformLocation(program, "uMvp")
            uTex = GLES20.glGetUniformLocation(program, "uTexture")
            uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
            uHdrMode = GLES20.glGetUniformLocation(program, "uHdrMode")
            val verts =
                floatArrayOf(
                    -1f,
                    -1f,
                    0f,
                    0f,
                    1f,
                    -1f,
                    1f,
                    0f,
                    -1f,
                    1f,
                    0f,
                    1f,
                    1f,
                    1f,
                    1f,
                    1f,
                )
            val bb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            bb.put(verts).position(0)
            val bufs = IntArray(1)
            GLES20.glGenBuffers(1, bufs, 0)
            vbo = bufs[0]
            if (vbo == 0) {
                GLES20.glDeleteProgram(program)
                program = 0
                throw IllegalStateException("glGenBuffers failed")
            }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, bb, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }

        fun release() {
            if (program != 0) GLES20.glDeleteProgram(program)
            if (vbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(vbo), 0)
            program = 0
            vbo = 0
        }

        fun draw(
            texId: Int,
            texMatrix: FloatArray,
            hdrMode: Int,
        ) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniform1i(uTex, 0)
            GLES20.glUniform1i(uHdrMode, hdrMode)
            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
            val mvp = FloatArray(16)
            android.opengl.Matrix.setIdentityM(mvp, 0)
            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)

            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, 0)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, 8)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aTex)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }

        private fun compile(
            type: Int,
            src: String,
        ): Int {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) throw IllegalStateException("glCreateShader failed for type $type")
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compile failed: $log")
            }
            return shader
        }
    }

    companion object {
        private const val TAG = "KinetixProxyEglTranscoder"
        private const val FRAME_AWAIT_TIMEOUT_MS = 2_000L
    }
}

/**
 * Pure-Kotlin policy for a dequeued codec input buffer slot plus the atomic
 * output replace used by proxy builds (TASK-034 §2.3). Kept free of android.*
 * static initializers so it is testable on a plain JVM.
 */
object TranscoderInputSlotPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    enum class SlotAction { QUEUE_SAMPLE, QUEUE_EOS, QUEUE_EOS_ABORT, RECLAIM_EMPTY }

    fun decideSlotAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): SlotAction =
        when {
            !hasBuffer && consecutiveNullBuffers >= MAX_NULL_INPUT_BUFFERS -> SlotAction.QUEUE_EOS_ABORT
            !hasBuffer -> SlotAction.RECLAIM_EMPTY
            sampleSize < 0 -> SlotAction.QUEUE_EOS
            else -> SlotAction.QUEUE_SAMPLE
        }

    fun sanitizePtsUs(rawPtsUs: Long): Long = rawPtsUs.coerceAtLeast(0L)

    /**
     * Unique temp file beside [targetFile]: concurrent proxy builds can never
     * clobber each other's in-flight output, and the parent directory is created.
     */
    fun createUniqueTempFile(targetFile: File): File {
        val parentDir = targetFile.absoluteFile.parentFile ?: File(".")
        parentDir.mkdirs()
        return Files.createTempFile(parentDir.toPath(), "kinetix-${targetFile.name}.", ".tmp").toFile()
    }

    /** Atomic replace with a non-atomic fallback; a failed move cleans up [tempFile] and keeps the target. */
    fun atomicReplaceFile(
        tempFile: File,
        targetFile: File,
    ) {
        val src = tempFile.toPath()
        val dst = targetFile.toPath()
        try {
            try {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }
}
