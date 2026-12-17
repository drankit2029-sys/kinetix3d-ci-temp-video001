/*
 * Kinetix3D Studio — engine-media
 * Offline audio peak extraction for timeline waveforms. Decodes the first audio
 * track to PCM and aggregates absolute peaks into a fixed bucket count.
 */

package com.kinetix3d.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

object PeaksCacheCodec {
    private const val MAGIC = 0x4B504B31 // "KPK1"
    private const val VERSION = 1

    fun encode(peaks: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(12 + peaks.size * 4).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(MAGIC)
        buf.putInt(VERSION)
        buf.putInt(peaks.size)
        for (p in peaks) buf.putFloat(p)
        return buf.array()
    }

    fun decode(
        bytes: ByteArray,
        expectedBuckets: Int,
    ): FloatArray? {
        if (bytes.size < 12) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = buf.int
        val version = buf.int
        val count = buf.int
        if (magic != MAGIC || version != VERSION || count != expectedBuckets) return null
        if (bytes.size < 12 + count * 4) return null
        val out = FloatArray(count)
        for (i in 0 until count) out[i] = buf.float
        return out
    }
}

object WaveformGenerator {
    /** Fast fingerprint when meaningful, else the full SHA-256 of the path (never [String.hashCode]). */
    internal fun waveformCacheKey(
        path: String,
        fastFingerprint: String?,
    ): String = fastFingerprint?.takeIf { it.isNotBlank() } ?: sha256Hex(path)

    private fun sha256Hex(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    /** Atomic ATOMIC_MOVE commit with a replace fallback; always removes [tmp] afterwards. */
    internal fun moveFileAtomically(
        tmp: File,
        target: File,
    ) {
        try {
            target.parentFile?.mkdirs()
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * SAF-safe data source: `content://`/`file://` go through [Context]
     * (falling back to an asset file descriptor); local paths are checked
     * with [File.isFile] first. Throws when a URI source has no context;
     * callers catch and degrade to silent peaks.
     */
    internal fun configureExtractorSource(
        extractor: MediaExtractor,
        path: String,
        context: Context?,
    ) {
        if (path.startsWith("content://") || path.startsWith("file://")) {
            val ctx = requireNotNull(context) { "context required for URI source: $path" }
            val uri = Uri.parse(path)
            try {
                extractor.setDataSource(ctx, uri, null)
            } catch (failure: Exception) {
                val afd =
                    ctx.contentResolver.openAssetFileDescriptor(uri, "r")
                        ?: throw failure
                afd.use { extractor.setDataSource(it.fileDescriptor) }
            }
        } else {
            val file = File(path)
            require(file.isFile) { "audio file not found: $path" }
            extractor.setDataSource(path)
        }
    }

    fun generate(
        path: String,
        buckets: Int = 256,
        context: Context? = null,
    ): FloatArray = generatePyramid(path, context).toPeakArray(buckets.coerceAtLeast(1))

    fun generatePyramid(
        path: String,
        context: Context? = null,
        fineBuckets: Int = WaveformPyramidCodec.FINE_BUCKETS,
    ): WaveformPyramid {
        val fineCount = fineBuckets.coerceAtLeast(1)
        return decodePyramid(fineCount, label = path) { extractor ->
            configureExtractorSource(extractor, path, context)
        }
    }

    fun generatePyramid(
        fileDescriptor: FileDescriptor,
        offset: Long = 0L,
        length: Long = Long.MAX_VALUE,
        fineBuckets: Int = WaveformPyramidCodec.FINE_BUCKETS,
    ): WaveformPyramid {
        val fineCount = fineBuckets.coerceAtLeast(1)
        return decodePyramid(fineCount, label = "fd:$fileDescriptor") { extractor ->
            if (offset == 0L && length == Long.MAX_VALUE) {
                extractor.setDataSource(fileDescriptor)
            } else {
                extractor.setDataSource(fileDescriptor, offset, length)
            }
        }
    }

    fun generateOrLoadCached(
        path: String,
        fastFingerprint: String?,
        cacheDir: File,
        buckets: Int = 256,
        context: Context? = null,
        cacheManager: ProxyCacheManager? = null,
    ): FloatArray =
        generateOrLoadPyramidCached(
            path = path,
            fastFingerprint = fastFingerprint,
            cacheDir = cacheDir,
            context = context,
            cacheManager = cacheManager,
        ).toPeakArray(buckets.coerceAtLeast(1))

    fun generateOrLoadPyramidCached(
        path: String,
        fastFingerprint: String?,
        cacheDir: File,
        context: Context? = null,
        cacheManager: ProxyCacheManager? = null,
    ): WaveformPyramid {
        runCatching { cacheDir.mkdirs() }
        val key = waveformCacheKey(path, fastFingerprint)
        val file = File(cacheDir, "$key.wf")
        if (file.isFile) {
            val decoded = runCatching { WaveformPyramidCodec.decode(file.readBytes()) }.getOrNull()
            if (decoded != null) {
                cacheManager?.touch(key)
                return decoded
            }
        }
        val pyramid = generatePyramid(path, context)
        runCatching {
            val tmp = Files.createTempFile(cacheDir.toPath(), "wf-$key.", ".wf.tmp").toFile()
            try {
                tmp.writeBytes(WaveformPyramidCodec.encode(pyramid))
                moveFileAtomically(tmp, file)
            } catch (failure: Throwable) {
                tmp.delete()
                throw failure
            }
            cacheManager?.touch(key)
            cacheManager?.evictIfNeeded()
        }
        return pyramid
    }

    private fun decodePyramid(
        fineCount: Int,
        label: String,
        configure: (MediaExtractor) -> Unit,
    ): WaveformPyramid {
        val fineMin = FloatArray(fineCount)
        val fineMax = FloatArray(fineCount)
        val hasSample = BooleanArray(fineCount)
        var durationUs = 1L
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            configure(mediaExtractor)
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
                return WaveformPyramidCodec.buildFromFineMinMax(durationUs, fineMin, fineMax)
            }
            mediaExtractor.selectTrack(trackIndex)
            durationUs =
                if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
                } else {
                    1L
                }
            var sampleRate =
                if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    0
                }
            var channelCount =
                if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else {
                    1
                }
            val mime =
                format.getString(MediaFormat.KEY_MIME)
                    ?: return WaveformPyramidCodec.buildFromFineMinMax(durationUs, fineMin, fineMax)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var consecutiveNullInputBuffers = 0
            val inputPolicy = WaveformInputPolicy
            var globalShortIndex = 0L
            val scratch = ShortArray(4096)
            val deadline = System.nanoTime() + DECODE_TIMEOUT_NANOS
            while (!Thread.currentThread().isInterrupted && System.nanoTime() < deadline) {
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex)
                        if (buffer == null) {
                            consecutiveNullInputBuffers++
                            when (inputPolicy.decideInputBufferAction(false, -1, consecutiveNullInputBuffers)) {
                                WaveformInputAction.QUEUE_EOS_ABORT -> {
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
                                        break
                                    }
                                }
                            }
                        } else {
                            consecutiveNullInputBuffers = 0
                            val size = mediaExtractor.readSampleData(buffer, 0)
                            when (inputPolicy.decideInputBufferAction(true, size)) {
                                WaveformInputAction.END_OF_STREAM -> {
                                    decoder.queueInputBuffer(inputIndex, 0, 0, 0L, EOS_FLAG)
                                    inputDone = true
                                }

                                else -> {
                                    decoder.queueInputBuffer(inputIndex, 0, size, mediaExtractor.sampleTime, 0)
                                    mediaExtractor.advance()
                                }
                            }
                        }
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outputFormat = runCatching { decoder.outputFormat }.getOrNull()
                    if (outputFormat != null) {
                        if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                            durationUs = outputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
                        }
                    }
                } else if (outputIndex >= 0) {
                    val buffer = decoder.getOutputBuffer(outputIndex)
                    val byteCount = (info.size / 2) * 2
                    if (buffer != null && byteCount > 0) {
                        val slice =
                            buffer
                                .duplicate()
                                .apply {
                                    position(info.offset)
                                    limit(info.offset + byteCount)
                                }.slice()
                                .order(ByteOrder.nativeOrder())
                        val shortBuffer = slice.asShortBuffer()
                        while (shortBuffer.hasRemaining()) {
                            val chunkCount = minOf(shortBuffer.remaining(), scratch.size)
                            shortBuffer.get(scratch, 0, chunkCount)
                            for (i in 0 until chunkCount) {
                                val value = (scratch[i].toInt() / 32768f).coerceIn(-1f, 1f)
                                val frameIndex = globalShortIndex / channelCount
                                val ptsUs =
                                    when {
                                        sampleRate > 0 -> {
                                            frameIndex * 1_000_000L / sampleRate
                                        }

                                        else -> {
                                            info.presentationTimeUs.coerceAtLeast(0L)
                                        }
                                    }
                                val bucket =
                                    if (durationUs > 1L) {
                                        ((ptsUs.toDouble() / durationUs.toDouble()) * fineCount)
                                            .toInt()
                                            .coerceIn(0, fineCount - 1)
                                    } else {
                                        (frameIndex % fineCount).toInt()
                                    }
                                if (!hasSample[bucket]) {
                                    hasSample[bucket] = true
                                    fineMin[bucket] = value
                                    fineMax[bucket] = value
                                } else {
                                    if (value < fineMin[bucket]) fineMin[bucket] = value
                                    if (value > fineMax[bucket]) fineMax[bucket] = value
                                }
                                globalShortIndex++
                            }
                        }
                    }
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "waveform generation failed for $label", throwable)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
        return WaveformPyramidCodec.buildFromFineMinMax(durationUs, fineMin, fineMax)
    }

    private const val TAG = "KinetixWaveform"
    private const val DEQUEUE_TIMEOUT_US = 10_000L
    private const val DECODE_TIMEOUT_NANOS = 30_000_000_000L
    private const val EOS_FLAG = MediaCodec.BUFFER_FLAG_END_OF_STREAM
}

/** Input-buffer decision for [WaveformGenerator]'s decode loop. */
enum class WaveformInputAction { RETRY_EMPTY_BUFFER, END_OF_STREAM, QUEUE_SAMPLE, QUEUE_EOS_ABORT }

/** Null input buffers are transient: retry up to [MAX_NULL_INPUT_BUFFERS], then abort to EOS. */
object WaveformInputPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): WaveformInputAction {
        val retry = !hasBuffer && consecutiveNullBuffers < MAX_NULL_INPUT_BUFFERS
        return when {
            retry -> WaveformInputAction.RETRY_EMPTY_BUFFER
            !hasBuffer -> WaveformInputAction.QUEUE_EOS_ABORT
            sampleSize < 0 -> WaveformInputAction.END_OF_STREAM
            else -> WaveformInputAction.QUEUE_SAMPLE
        }
    }
}
