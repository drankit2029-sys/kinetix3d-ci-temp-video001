/*
 * Kinetix3D Studio — :engine-media
 *
 * TASK-009A §1.2: real audio extraction from a media URI/path into a WAV stem.
 * Decodes the first audio track with MediaExtractor + MediaCodec, trims
 * sample-accurately to the requested source window, and streams 16-bit PCM
 * through WavStemWriter. API 26-safe: no MediaFormat.getInteger NPEs, no
 * 3-arg setDataSource(fd, offset, length) with AssetFileDescriptor.UNKNOWN_LENGTH.
 */

package com.kinetix3d.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin media source routing + WAV output naming (TASK-033 §2.2).
 * Kept free of android.* static initializers so it is testable on a plain JVM.
 */
object AudioSourceRoutingPolicy {
    enum class SourceRoute { ANDROID_URI, LOCAL_FILE, UNSUPPORTED_SCHEME }

    private val schemeRegex = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
    private val unsafeClipIdChars = Regex("[^A-Za-z0-9_-]")
    private val extractSeq = AtomicLong(0L)

    fun classifySource(rawSource: String): SourceRoute {
        val match = schemeRegex.find(rawSource.trim()) ?: return SourceRoute.LOCAL_FILE
        val scheme = match.groupValues[1].lowercase()
        return when (scheme) {
            "content", "file", "android.resource" -> SourceRoute.ANDROID_URI
            else -> SourceRoute.UNSUPPORTED_SCHEME
        }
    }

    fun nextOutputFileName(
        clipId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val safeClipId = clipId.replace(unsafeClipIdChars, "_").take(32).ifBlank { "clip" }
        val seq = extractSeq.incrementAndGet()
        val salt = UUID.randomUUID().toString().take(8)
        return "$safeClipId-$nowMs-$seq-$salt.wav"
    }
}

/** Bounded input-slot policy for the audio extractor (TASK-039 §3.1); pure Kotlin, no android.* init. */
object AudioTrackExtractorInputPolicy {
    const val MAX_NULL_INPUT_BUFFERS: Int = 64

    enum class InputBufferAction { QUEUE_SAMPLE, QUEUE_EOS, RECLAIM_EMPTY, QUEUE_EOS_ABORT }

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
        consecutiveNullBuffers: Int = 0,
    ): InputBufferAction =
        when {
            !hasBuffer && consecutiveNullBuffers >= MAX_NULL_INPUT_BUFFERS -> InputBufferAction.QUEUE_EOS_ABORT
            !hasBuffer -> InputBufferAction.RECLAIM_EMPTY
            sampleSize < 0 -> InputBufferAction.QUEUE_EOS
            else -> InputBufferAction.QUEUE_SAMPLE
        }

    fun sanitizePtsUs(rawPtsUs: Long): Long = rawPtsUs.coerceAtLeast(0L)
}

sealed interface ExtractAudioResult {
    data class Success(
        val outputFile: File,
        val durationUs: Long,
        val sampleRate: Int,
        val channels: Int,
    ) : ExtractAudioResult

    data object NoAudioTrack : ExtractAudioResult

    data class Failure(
        val reason: String,
    ) : ExtractAudioResult
}

object AudioTrackExtractor {
    private const val DEQUEUE_TIMEOUT_US = 10_000L
    private const val MAX_CONSECUTIVE_TRY_AGAIN = 250
    private const val MAX_EXTRACT_WALL_MS = 30_000L

    private fun MediaFormat.intOrDefault(
        key: String,
        default: Int,
    ): Int = if (containsKey(key)) getInteger(key) else default

    @Suppress("LongMethod")
    suspend fun extractToWav(
        context: Context,
        sourceUriOrPath: String,
        clipId: String,
        sourceInUs: Long = 0L,
        durationUs: Long = -1L,
    ): ExtractAudioResult =
        withContext(Dispatchers.IO) {
            if (sourceUriOrPath.isBlank()) {
                return@withContext ExtractAudioResult.Failure("Missing media source")
            }
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var writer: WavStemWriter? = null
            try {
                // ---- 1. SAF-safe URI routing / local path validation ----
                val trimmed = sourceUriOrPath.trim()
                val route = AudioSourceRoutingPolicy.classifySource(trimmed)
                if (route == AudioSourceRoutingPolicy.SourceRoute.ANDROID_URI) {
                    val uri = Uri.parse(trimmed).normalizeScheme()
                    try {
                        extractor.setDataSource(context, uri, null)
                    } catch (_: Throwable) {
                        // SAF providers frequently report UNKNOWN_LENGTH (-1) via
                        // openFileDescriptor; the 1-arg AssetFileDescriptor overload
                        // (API 24+) handles that. Never the 3-arg fd/offset/length one.
                        val afd =
                            context.contentResolver.openAssetFileDescriptor(uri, "r")
                                ?: return@withContext ExtractAudioResult.Failure("Unable to open media URI")
                        afd.use { descriptor -> extractor.setDataSource(descriptor) }
                    }
                } else if (route == AudioSourceRoutingPolicy.SourceRoute.UNSUPPORTED_SCHEME) {
                    return@withContext ExtractAudioResult.Failure("Unsupported media URI scheme")
                } else {
                    if (!File(trimmed).isFile) {
                        return@withContext ExtractAudioResult.Failure("Media file not found")
                    }
                    extractor.setDataSource(trimmed)
                }

                // ---- 2. audio track discovery ----
                var audioTrackIndex = -1
                var inputFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME)
                    if (mime != null && mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        inputFormat = format
                        break
                    }
                }
                if (audioTrackIndex < 0 || inputFormat == null) {
                    return@withContext ExtractAudioResult.NoAudioTrack
                }

                // ---- 3. safe MediaFormat reads (no API 26-28 NPEs) ----
                var outSampleRate = inputFormat.intOrDefault(MediaFormat.KEY_SAMPLE_RATE, 48_000).coerceAtLeast(8_000)
                var outChannels = inputFormat.intOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2).coerceIn(1, 8)
                var pcmEncoding = inputFormat.intOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)

                // ---- 4. trim window & preroll seek (overflow-safe) ----
                val startUs = sourceInUs.coerceAtLeast(0L)
                val endUs =
                    if (durationUs > 0L) {
                        if (startUs <= Long.MAX_VALUE - durationUs) startUs + durationUs else Long.MAX_VALUE
                    } else {
                        Long.MAX_VALUE
                    }
                val feedCutoffUs =
                    if (endUs != Long.MAX_VALUE && endUs <= Long.MAX_VALUE - 250_000L) {
                        endUs + 250_000L
                    } else {
                        Long.MAX_VALUE
                    }
                extractor.selectTrack(audioTrackIndex)
                if (startUs > 0L) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

                val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                if (mime == null) {
                    return@withContext ExtractAudioResult.Failure("Unsupported audio format")
                }
                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(inputFormat, null, null, 0)
                decoder.start()

                val targetFile =
                    File(context.filesDir, "extracted_audio/${AudioSourceRoutingPolicy.nextOutputFileName(clipId)}")

                // ---- 5. decoder loop ----
                var writtenFrames = 0L
                var inputDone = false
                var inputAborted = false
                var consecutiveNullInputBuffers = 0
                var consecutiveTryAgain = 0
                val startedWallMs = System.currentTimeMillis()
                var pcmChunk = ByteArray(0)
                val info = MediaCodec.BufferInfo()
                val eosFlags = MediaCodec.BUFFER_FLAG_END_OF_STREAM
                loop@ while (!Thread.currentThread().isInterrupted) {
                    currentCoroutineContext().ensureActive()
                    if (System.currentTimeMillis() - startedWallMs > MAX_EXTRACT_WALL_MS) {
                        writer?.cancel()
                        return@withContext ExtractAudioResult.Failure("Audio extraction timed out")
                    }
                    // Feed at most one input buffer per drain iteration so output
                    // draining is never starved by input feeding.
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(0L)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else 0
                            val nextNullCount = if (inBuf == null) consecutiveNullInputBuffers + 1 else 0
                            val action =
                                AudioTrackExtractorInputPolicy.decideInputBufferAction(
                                    inBuf != null,
                                    sampleSize,
                                    nextNullCount,
                                )
                            consecutiveNullInputBuffers = nextNullCount
                            val ptsUs = AudioTrackExtractorInputPolicy.sanitizePtsUs(extractor.sampleTime)
                            if (action == AudioTrackExtractorInputPolicy.InputBufferAction.RECLAIM_EMPTY) {
                                if (runCatching { decoder.queueInputBuffer(inIdx, 0, 0, ptsUs, 0) }.isFailure) {
                                    inputDone = true
                                    inputAborted = true
                                    break@loop
                                }
                                delay(1L)
                            } else if (action == AudioTrackExtractorInputPolicy.InputBufferAction.QUEUE_EOS_ABORT) {
                                inputAborted = true
                                runCatching { decoder.queueInputBuffer(inIdx, 0, 0, 0L, eosFlags) }
                                inputDone = true
                                break@loop
                            } else if (action == AudioTrackExtractorInputPolicy.InputBufferAction.QUEUE_EOS) {
                                if (runCatching { decoder.queueInputBuffer(inIdx, 0, 0, 0L, eosFlags) }.isFailure) {
                                    inputAborted = true
                                    inputDone = true
                                    break@loop
                                }
                                inputDone = true
                            } else if (endUs != Long.MAX_VALUE && ptsUs > feedCutoffUs) {
                                runCatching { decoder.queueInputBuffer(inIdx, 0, 0, 0L, eosFlags) }
                                inputDone = true
                            } else {
                                val queued = runCatching { decoder.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0) }
                                if (queued.isFailure) {
                                    inputDone = true
                                    inputAborted = true
                                    break@loop
                                }
                                extractor.advance()
                            }
                        }
                    }

                    when (val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            consecutiveTryAgain = 0
                            val newSampleRate =
                                decoder.outputFormat
                                    .intOrDefault(
                                        MediaFormat.KEY_SAMPLE_RATE,
                                        outSampleRate,
                                    ).coerceAtLeast(8_000)
                            val newChannels =
                                decoder.outputFormat
                                    .intOrDefault(
                                        MediaFormat.KEY_CHANNEL_COUNT,
                                        outChannels,
                                    ).coerceIn(1, 8)
                            val newPcmEncoding =
                                decoder.outputFormat.intOrDefault(
                                    MediaFormat.KEY_PCM_ENCODING,
                                    pcmEncoding,
                                )
                            if (newPcmEncoding != AudioFormat.ENCODING_PCM_16BIT &&
                                newPcmEncoding != AudioFormat.ENCODING_PCM_FLOAT
                            ) {
                                writer?.cancel()
                                return@withContext ExtractAudioResult.Failure(
                                    "Unsupported PCM encoding: $newPcmEncoding",
                                )
                            }
                            if (writer == null) {
                                outSampleRate = newSampleRate
                                outChannels = newChannels
                                pcmEncoding = newPcmEncoding
                            } else if (newSampleRate != outSampleRate || newChannels != outChannels) {
                                // Never write mismatched PCM into an already-opened WAV header.
                                writer?.cancel()
                                return@withContext ExtractAudioResult.Failure(
                                    "Unsupported mid-stream audio format change",
                                )
                            } else {
                                pcmEncoding = newPcmEncoding
                            }
                        }

                        MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            consecutiveTryAgain += 1
                            if (inputDone && consecutiveTryAgain >= MAX_CONSECUTIVE_TRY_AGAIN) break@loop
                        }

                        MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                            // Deprecated pre-21 signal; nothing to do.
                        }

                        else -> {
                            if (outputIndex < 0) continue@loop
                            consecutiveTryAgain = 0
                            try {
                                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                    // Codec config bytes must never reach the WAV payload.
                                } else if (info.size > 0) {
                                    if (pcmEncoding != AudioFormat.ENCODING_PCM_16BIT &&
                                        pcmEncoding != AudioFormat.ENCODING_PCM_FLOAT
                                    ) {
                                        writer?.cancel()
                                        return@withContext ExtractAudioResult.Failure(
                                            "Unsupported PCM encoding: $pcmEncoding",
                                        )
                                    }
                                    val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                                    val frameBytes = bytesPerSample * outChannels
                                    val totalFramesInBuf = info.size / frameBytes
                                    val bufStartUs = info.presentationTimeUs
                                    val bufEndUs = bufStartUs + totalFramesInBuf * 1_000_000L / outSampleRate
                                    if (totalFramesInBuf > 0 && bufEndUs > startUs && bufStartUs < endUs) {
                                        val skipFrames =
                                            if (bufStartUs < startUs) {
                                                (((startUs - bufStartUs) * outSampleRate) / 1_000_000L)
                                                    .toInt()
                                                    .coerceIn(0, totalFramesInBuf)
                                            } else {
                                                0
                                            }
                                        val keepEndFrames =
                                            if (endUs != Long.MAX_VALUE && bufEndUs > endUs) {
                                                (((endUs - bufStartUs) * outSampleRate) / 1_000_000L)
                                                    .toInt()
                                                    .coerceIn(skipFrames, totalFramesInBuf)
                                            } else {
                                                totalFramesInBuf
                                            }
                                        val keepFrames = keepEndFrames - skipFrames
                                        if (keepFrames > 0) {
                                            val activeWriter =
                                                writer
                                                    ?: WavStemWriter(
                                                        targetFile,
                                                        sampleRate = outSampleRate,
                                                        channels = outChannels,
                                                        bitsPerSample = 16,
                                                    ).also { writer = it }
                                            val outBuf = decoder.getOutputBuffer(outputIndex)
                                            if (outBuf != null) {
                                                val slice = outBuf.duplicate()
                                                // clear() + limit(...) BEFORE position(...) avoids
                                                // IllegalArgumentException on idiosyncratic OEM decoders.
                                                slice.clear()
                                                slice.limit(info.offset + keepEndFrames * frameBytes)
                                                slice.position(info.offset + skipFrames * frameBytes)
                                                slice.order(ByteOrder.LITTLE_ENDIAN)
                                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                                    val floats = FloatArray(keepFrames * outChannels)
                                                    slice.asFloatBuffer().get(floats)
                                                    activeWriter.writeSamples(floats)
                                                } else {
                                                    val byteLen = keepFrames * frameBytes
                                                    if (pcmChunk.size < byteLen) pcmChunk = ByteArray(byteLen)
                                                    slice.get(pcmChunk, 0, byteLen)
                                                    activeWriter.writePcm16Bytes(pcmChunk, 0, byteLen)
                                                }
                                                writtenFrames += keepFrames
                                            }
                                        }
                                    }
                                }
                            } finally {
                                decoder.releaseOutputBuffer(outputIndex, false)
                            }
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                                info.presentationTimeUs >= endUs
                            ) {
                                break@loop
                            }
                        }
                    }
                }

                if (Thread.currentThread().isInterrupted) {
                    writer?.cancel()
                    throw CancellationException("Audio extraction interrupted")
                }
                if (inputAborted) {
                    writer?.cancel()
                    return@withContext ExtractAudioResult.Failure("Audio decoder input aborted before EOS")
                }

                // ---- 6. target path & output result ----
                val finalWriter = writer
                if (finalWriter == null || writtenFrames <= 0L) {
                    writer?.cancel()
                    return@withContext ExtractAudioResult.Failure("No decodable audio frames")
                }
                val outFile = finalWriter.finish()
                val actualDurationUs = (writtenFrames * 1_000_000L) / outSampleRate
                ExtractAudioResult.Success(outFile, actualDurationUs, outSampleRate, outChannels)
            } catch (ce: CancellationException) {
                writer?.cancel()
                throw ce
            } catch (t: Throwable) {
                writer?.cancel()
                ExtractAudioResult.Failure(t.message ?: "Audio extraction failed")
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }
}
