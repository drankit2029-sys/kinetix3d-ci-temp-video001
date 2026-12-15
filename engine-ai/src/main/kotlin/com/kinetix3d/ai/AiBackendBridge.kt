/*
 * Kinetix3D Studio — engine-ai
 * Reflection-free pluggable AI bridge + KMAT alpha-matte sidecar codec.
 * Pure Kotlin/JVM with no platform framework imports.
 */

package com.kinetix3d.ai

import com.kinetix3d.platform.api.NpuAiInferenceApiManager
import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.CancellationException

/** Normalized RGB frame buffer (3 bytes/pixel: R, G, B) capped to <= 256x144. */
class RgbFrameBuffer(
    val width: Int,
    val height: Int,
    val rgbBytes: ByteArray,
) {
    init {
        require(width in 1..256 && height in 1..144) {
            "RgbFrameBuffer dimensions out of bounds: ${width}x$height (max 256x144)"
        }
        require(rgbBytes.size >= width * height * 3) {
            "rgbBytes size ${rgbBytes.size} < ${width * height * 3}"
        }
    }
}

/** Normalized luma frame buffer (1 byte/pixel) capped to <= 320x180. */
class LumaFrameBuffer(
    val width: Int,
    val height: Int,
    val lumaBytes: ByteArray,
) {
    init {
        require(width in 1..320 && height in 1..180) {
            "LumaFrameBuffer dimensions out of bounds: ${width}x$height (max 320x180)"
        }
        require(lumaBytes.size >= width * height) {
            "lumaBytes size ${lumaBytes.size} < ${width * height}"
        }
    }
}

/** Alpha matte produced by an [AiMatteEngine] (1 byte/pixel in [0, 255]). */
data class SubjectMatteResult(
    val width: Int,
    val height: Int,
    val alphaBytes: ByteArray,
    val backendUsed: PreferredNpuBackend,
    val foregroundCoverage: Float,
) {
    init {
        require(width > 0 && height > 0) { "Invalid matte size: ${width}x$height" }
        require(alphaBytes.size == width * height) {
            "alphaBytes size ${alphaBytes.size} != ${width * height}"
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is SubjectMatteResult &&
                width == other.width &&
                height == other.height &&
                backendUsed == other.backendUsed &&
                foregroundCoverage == other.foregroundCoverage &&
                alphaBytes.contentEquals(other.alphaBytes)
        )

    override fun hashCode(): Int {
        var r = width
        r = 31 * r + height
        r = 31 * r + alphaBytes.contentHashCode()
        r = 31 * r + backendUsed.hashCode()
        r = 31 * r + foregroundCoverage.hashCode()
        return r
    }
}

/** Reflection-free matte engine interface implemented by offline CV and future neural delegates. */
interface AiMatteEngine {
    suspend fun estimateMatte(
        frame: RgbFrameBuffer,
        backend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
    ): SubjectMatteResult
}

/** Optional pluggable neural delegate hook for future neural segmentation models. */
interface AiModelDelegate {
    val modelId: String

    fun isAvailable(): Boolean

    suspend fun runMatte(
        frame: RgbFrameBuffer,
        backend: PreferredNpuBackend,
    ): SubjectMatteResult?
}

/**
 * Bridges the platform NPU probe to a matte engine. Backend resolution never
 * fails: any probe exception falls back to [PreferredNpuBackend.XNNPACK_CPU].
 * A neural delegate is used only when available and producing a result;
 * otherwise the offline engine runs with the resolved backend.
 */
class AiBackendBridge(
    private val npuManager: NpuAiInferenceApiManager? = null,
    private val offlineFallback: AiMatteEngine = OfflineSubjectMatteEngine(),
    private val neuralDelegate: AiModelDelegate? = null,
) {
    suspend fun resolveBackend(): PreferredNpuBackend =
        try {
            npuManager?.selectPreferredBackend() ?: PreferredNpuBackend.XNNPACK_CPU
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            PreferredNpuBackend.XNNPACK_CPU
        }

    suspend fun estimateSubjectMatte(frame: RgbFrameBuffer): SubjectMatteResult {
        val backend = resolveBackend()
        val delegate = neuralDelegate
        if (delegate != null) {
            val available =
                try {
                    delegate.isAvailable()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    false
                }
            if (available) {
                val delegated =
                    try {
                        delegate.runMatte(frame, backend)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                if (delegated != null) return delegated
            }
        }
        return offlineFallback.estimateMatte(frame, backend)
    }
}

/**
 * Compact alpha-matte sidecar ("KMAT"): a big-endian 16-byte header
 * (magic 'K','M','A','T', version, width, height) followed by
 * width * height unsigned alpha bytes.
 */
object KmatMatteCodec {
    const val MAGIC: Int = 0x4B4D4154
    const val VERSION: Int = 1
    const val HEADER_SIZE: Int = 16
    const val MAX_DIMENSION: Int = 1024

    fun encode(
        width: Int,
        height: Int,
        alphaBytes: ByteArray,
    ): ByteArray {
        require(width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION) {
            "KMAT dimensions out of bounds: ${width}x$height (max 1024x1024)"
        }
        require(alphaBytes.size == width * height) {
            "alphaBytes size ${alphaBytes.size} != ${width * height}"
        }
        val out = ByteArray(HEADER_SIZE + alphaBytes.size)
        writeIntBe(out, 0, MAGIC)
        writeIntBe(out, 4, VERSION)
        writeIntBe(out, 8, width)
        writeIntBe(out, 12, height)
        alphaBytes.copyInto(out, HEADER_SIZE)
        return out
    }

    fun decode(bytes: ByteArray): Triple<Int, Int, ByteArray>? {
        if (bytes.size < HEADER_SIZE) return null
        if (readIntBe(bytes, 0) != MAGIC) return null
        if (readIntBe(bytes, 4) != VERSION) return null
        val width = readIntBe(bytes, 8)
        val height = readIntBe(bytes, 12)
        if (width !in 1..MAX_DIMENSION || height !in 1..MAX_DIMENSION) return null
        if (bytes.size != HEADER_SIZE + width * height) return null
        return Triple(width, height, bytes.copyOfRange(HEADER_SIZE, bytes.size))
    }

    private fun writeIntBe(
        dst: ByteArray,
        offset: Int,
        value: Int,
    ) {
        dst[offset] = (value ushr 24).toByte()
        dst[offset + 1] = (value ushr 16).toByte()
        dst[offset + 2] = (value ushr 8).toByte()
        dst[offset + 3] = value.toByte()
    }

    private fun readIntBe(
        src: ByteArray,
        offset: Int,
    ): Int =
        ((src[offset].toInt() and 0xFF) shl 24) or
            ((src[offset + 1].toInt() and 0xFF) shl 16) or
            ((src[offset + 2].toInt() and 0xFF) shl 8) or
            (src[offset + 3].toInt() and 0xFF)
}
