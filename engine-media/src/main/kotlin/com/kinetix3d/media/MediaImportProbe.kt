/*
 * Kinetix3D Studio — :engine-media
 * Probes imported media for metadata and fast fingerprinting.
 */

package com.kinetix3d.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.kinetix3d.model.ColorRange
import com.kinetix3d.model.ColorStandard
import com.kinetix3d.model.ColorTransfer
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.abs

data class MediaProbeResult(
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val durationUs: Long,
    val fps: Double,
    val isVfr: Boolean,
    val videoMime: String?,
    val colorStandard: ColorStandard,
    val colorTransfer: ColorTransfer,
    val colorRange: ColorRange,
    val fastFingerprint: String,
)

object MediaImportProbe {
    @JvmOverloads
    fun probe(
        path: String,
        context: Context? = null,
    ): MediaProbeResult {
        val trimmed = path.trim()
        val route = AudioSourceRoutingPolicy.classifySource(trimmed)
        // Pure-Kotlin checks BEFORE MediaExtractor() / Uri.parse (JVM-testable).
        if (route == AudioSourceRoutingPolicy.SourceRoute.UNSUPPORTED_SCHEME) {
            throw IllegalArgumentException("Unsupported media URI scheme: $trimmed")
        }
        val androidUri = AudioSourceRoutingPolicy.SourceRoute.ANDROID_URI
        val isFileScheme = trimmed.startsWith("file:", ignoreCase = true)
        if (route == androidUri && !isFileScheme) {
            requireNotNull(context) { "Context required to probe URI: $trimmed" }
        }
        val uri = if (route == androidUri) Uri.parse(trimmed).normalizeScheme() else null
        val localPath =
            if (route == AudioSourceRoutingPolicy.SourceRoute.LOCAL_FILE) {
                trimmed
            } else if (uri != null && isFileScheme && context == null) {
                uri.path ?: throw IllegalArgumentException("Malformed file URI: $trimmed")
            } else {
                null
            }
        val extractor = MediaExtractor()
        try {
            if (localPath != null) {
                extractor.setDataSource(localPath)
            } else {
                val sourceContext = context!!
                val sourceUri = uri!!
                try {
                    extractor.setDataSource(sourceContext, sourceUri, null)
                } catch (_: Throwable) {
                    // SAF providers often report UNKNOWN_LENGTH (-1); the 1-arg AFD overload handles it.
                    val afd =
                        sourceContext.contentResolver.openAssetFileDescriptor(sourceUri, "r")
                            ?: throw IllegalArgumentException("Unable to open media URI: $sourceUri")
                    afd.use { descriptor -> extractor.setDataSource(descriptor) }
                }
            }
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            val f = format ?: error("No video track in $path")
            extractor.selectTrack(trackIndex)
            val width = if (f.containsKey(MediaFormat.KEY_WIDTH)) f.getInteger(MediaFormat.KEY_WIDTH) else 0
            val height = if (f.containsKey(MediaFormat.KEY_HEIGHT)) f.getInteger(MediaFormat.KEY_HEIGHT) else 0
            val rotation = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            val rotationDegrees =
                when (rotation) {
                    90, 180, 270 -> rotation
                    else -> 0
                }
            val durationUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            val mime = f.getString(MediaFormat.KEY_MIME)

            val declaredFps =
                runCatching {
                    if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        // may be int or float depending on muxer
                        runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }
                            .getOrElse { f.getFloat(MediaFormat.KEY_FRAME_RATE).toDouble() }
                    } else {
                        0.0
                    }
                }.getOrDefault(0.0)

            val timestamps = ArrayList<Long>(60)
            var samples = 0
            while (samples < 60) {
                val ts = extractor.sampleTime
                if (ts < 0) break
                timestamps.add(ts)
                if (!extractor.advance()) break
                samples++
            }
            val (measuredFps, isVfr) = classifyVfr(timestamps.sorted(), declaredFps)
            val fps =
                when {
                    measuredFps > 0.0 -> measuredFps
                    declaredFps > 0.0 -> declaredFps
                    else -> 30.0
                }

            val colorStandard = mapColorStandard(f)
            val colorTransfer = mapColorTransfer(f)
            val colorRange = mapColorRange(f)
            val fingerprint =
                localPath?.let { computeFastFingerprint(File(it)) } ?: computeFastFingerprint(context!!, uri!!)

            return MediaProbeResult(
                width = width,
                height = height,
                rotationDegrees = rotationDegrees,
                durationUs = durationUs,
                fps = fps,
                isVfr = isVfr,
                videoMime = mime,
                colorStandard = colorStandard,
                colorTransfer = colorTransfer,
                colorRange = colorRange,
                fastFingerprint = fingerprint,
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun classifyVfr(sortedTimestampsUs: List<Long>): Pair<Double, Boolean> = classifyVfr(sortedTimestampsUs, 0.0)

    fun classifyVfr(
        sortedTimestampsUs: List<Long>,
        declaredFps: Double,
    ): Pair<Double, Boolean> {
        if (sortedTimestampsUs.size < 3) return (if (declaredFps > 0.0) declaredFps else 0.0) to false
        val deltas = ArrayList<Long>(sortedTimestampsUs.size - 1)
        for (i in 1 until sortedTimestampsUs.size) {
            val dt = sortedTimestampsUs[i] - sortedTimestampsUs[i - 1]
            if (dt > 0L) deltas.add(dt)
        }
        if (deltas.isEmpty()) return (if (declaredFps > 0.0) declaredFps else 0.0) to false
        val sortedDeltas = deltas.sorted()
        val median = sortedDeltas[sortedDeltas.size / 2]
        if (median <= 0L) return (if (declaredFps > 0.0) declaredFps else 0.0) to false
        val measuredFps = 1_000_000.0 / median.toDouble()
        var deviating = 0
        for (dt in deltas) {
            if (abs(dt - median) > median * 0.15) deviating++
        }
        val isVfr = deviating >= 2
        return measuredFps to isVfr
    }

    fun computeFastFingerprint(file: File): String =
        RandomAccessFile(file, "r").use { raf -> fingerprintSeekable(raf.channel, file.length()) }

    /** URI variant: seekable provider FDs hash like the File version; pipes stream in bounded chunks. */
    fun computeFastFingerprint(
        context: Context,
        uri: Uri,
    ): String {
        val seekable =
            try {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { stream ->
                        val channel = stream.channel
                        val size = if (pfd.statSize >= 0) pfd.statSize else channel.size()
                        if (size < 0 || runCatching { channel.position(0L) }.isFailure) {
                            null
                        } else {
                            fingerprintSeekable(channel, size)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Error) {
                throw e
            } catch (e: Exception) {
                null
            }
        if (seekable != null) return seekable
        context.contentResolver.openInputStream(uri)?.use { input -> return fingerprintStream(input) }
            ?: throw IllegalArgumentException("Unable to open media URI: $uri")
    }

    private fun fingerprintSeekable(
        channel: FileChannel,
        len: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteArray(8) { i -> (len ushr (56 - 8 * i)).toByte() })
        val size = minOf(64 * 1024L, len).toInt()
        val head = ByteBuffer.allocate(size)
        while (head.hasRemaining() && channel.read(head) > 0) { /* fill head */ }
        digest.update(head.array(), 0, head.position())
        if (len > size) {
            head.clear()
            channel.position(len - size)
            while (head.hasRemaining() && channel.read(head) > 0) { /* fill tail */ }
            digest.update(head.array(), 0, head.position())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun fingerprintStream(input: InputStream): String {
        val head = ByteArray(64 * 1024)
        var headLen = 0
        val tailBuf = ByteArray(64 * 1024)
        var tailPos = 0
        var total = 0L
        val chunk = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(chunk)
            if (read <= 0) break
            val take = minOf(read, head.size - headLen)
            System.arraycopy(chunk, 0, head, headLen, take)
            headLen += take
            for (i in 0 until read) {
                tailBuf[tailPos] = chunk[i]
                tailPos = (tailPos + 1) % tailBuf.size
            }
            total += read
        }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteArray(8) { i -> (total ushr (56 - 8 * i)).toByte() })
        digest.update(head, 0, headLen)
        if (total > headLen) {
            // Circular tail: tailPos is the write cursor, hence the oldest byte once the buffer wrapped.
            if (tailPos == 0) {
                digest.update(tailBuf)
            } else {
                digest.update(tailBuf, tailPos, tailBuf.size - tailPos)
                digest.update(tailBuf, 0, tailPos)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun mapColorStandard(f: MediaFormat): ColorStandard {
        if (!f.containsKey(MediaFormat.KEY_COLOR_STANDARD)) return ColorStandard.UNKNOWN
        return when (f.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
            MediaFormat.COLOR_STANDARD_BT709 -> ColorStandard.BT709
            MediaFormat.COLOR_STANDARD_BT601_PAL, MediaFormat.COLOR_STANDARD_BT601_NTSC -> ColorStandard.BT601
            MediaFormat.COLOR_STANDARD_BT2020 -> ColorStandard.BT2020
            else -> ColorStandard.UNKNOWN
        }
    }

    private fun mapColorTransfer(f: MediaFormat): ColorTransfer {
        if (!f.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) return ColorTransfer.UNKNOWN
        return when (f.getInteger(MediaFormat.KEY_COLOR_TRANSFER)) {
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> ColorTransfer.SDR
            MediaFormat.COLOR_TRANSFER_HLG -> ColorTransfer.HLG
            MediaFormat.COLOR_TRANSFER_ST2084 -> ColorTransfer.PQ
            MediaFormat.COLOR_TRANSFER_LINEAR -> ColorTransfer.LINEAR
            else -> ColorTransfer.UNKNOWN
        }
    }

    private fun mapColorRange(f: MediaFormat): ColorRange {
        if (!f.containsKey(MediaFormat.KEY_COLOR_RANGE)) return ColorRange.UNKNOWN
        return when (f.getInteger(MediaFormat.KEY_COLOR_RANGE)) {
            MediaFormat.COLOR_RANGE_LIMITED -> ColorRange.LIMITED
            MediaFormat.COLOR_RANGE_FULL -> ColorRange.FULL
            else -> ColorRange.UNKNOWN
        }
    }
}
