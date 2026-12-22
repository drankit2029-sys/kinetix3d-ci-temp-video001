/*
 * Kinetix3D Studio — engine-ai
 * Offline AI model pack manifest validation, streaming SHA-256 verification
 * and an immutable-snapshot thread-safe registry (pure Kotlin/JVM).
 */

package com.kinetix3d.ai

import com.kinetix3d.platform.api.PreferredNpuBackend
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

const val SCHEMA_VERSION: Int = 1
const val MAX_MODEL_PACK_BYTES: Long = 512L * 1024L * 1024L
val ALLOWED_EXTENSIONS: Set<String> = setOf(".kmodel", ".tflite")
val PACK_ID_REGEX: Regex = Regex("^(?!.*\\.\\.)[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")
val SHA256_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")
private const val STREAM_BUFFER_BYTES: Int = 64 * 1024
private const val SHA256_DIGEST_BYTES: Int = 32
private const val HEX_DIGITS: String = "0123456789abcdef"
private val ALL_BACKENDS: List<PreferredNpuBackend> =
    listOf(
        PreferredNpuBackend.QNN_HTP,
        PreferredNpuBackend.NEUROPILOT,
        PreferredNpuBackend.TENSOR_TPU,
        PreferredNpuBackend.OPENCL_GPU,
        PreferredNpuBackend.XNNPACK_CPU,
    )

/** Offline AI model families supported by Phase 7. */
enum class AiModelKind(
    val displayName: String,
    val allowedExtensions: Set<String>,
    val minSizeBytes: Long,
    val maxSizeBytes: Long,
    val supportedBackends: List<PreferredNpuBackend>,
) {
    SAM2("SAM2 Segmentation", ALLOWED_EXTENSIONS, 1L, MAX_MODEL_PACK_BYTES, ALL_BACKENDS),
    DEPTH_ANYTHING_V2("DepthAnythingV2 Depth", ALLOWED_EXTENSIONS, 1L, MAX_MODEL_PACK_BYTES, ALL_BACKENDS),
    WHISPER("Whisper Captions", ALLOWED_EXTENSIONS, 1L, MAX_MODEL_PACK_BYTES, ALL_BACKENDS),
    RIFE("RIFE Slow-Mo", ALLOWED_EXTENSIONS, 1L, MAX_MODEL_PACK_BYTES, ALL_BACKENDS),
}

/** Installation lifecycle of one model family slot. */
enum class ModelPackStatus {
    NOT_INSTALLED,
    VALIDATING,
    INSTALLED,
    INVALID,
}

/** Machine-readable manifest or stream verification failures. */
enum class ModelPackValidationError {
    INVALID_PACK_ID,
    UNSAFE_FILE_NAME,
    UNSUPPORTED_EXTENSION,
    INVALID_SHA256_FORMAT,
    SIZE_OUT_OF_BOUNDS,
    UNSUPPORTED_SCHEMA_VERSION,
    SHA256_MISMATCH,
    ACTUAL_SIZE_MISMATCH,
}

/** Declared metadata for one user-supplied offline model pack. */
data class AiModelPackManifest(
    val packId: String,
    val kind: AiModelKind,
    val fileName: String,
    val sha256Hex: String,
    val sizeBytes: Long,
    val schemaVersion: Int = SCHEMA_VERSION,
    val preferredBackend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
)

/** A verified pack installed at [localPath] with its resolved [activeBackend]. */
data class InstalledModelPack(
    val manifest: AiModelPackManifest,
    val localPath: String,
    val verifiedAtEpochMs: Long,
    val activeBackend: PreferredNpuBackend,
) {
    init {
        require(verifiedAtEpochMs >= 0L) { "verifiedAtEpochMs must be >= 0: $verifiedAtEpochMs" }
    }
}

/** Outcome of manifest or stream verification. */
sealed interface ModelPackValidationResult {
    data class Valid(
        val manifest: AiModelPackManifest,
    ) : ModelPackValidationResult

    data class Invalid(
        val errors: List<ModelPackValidationError>,
    ) : ModelPackValidationResult
}

/** Pure offline manifest validator plus streaming SHA-256 verifier. */
object OfflineModelPackValidator {
    fun validateManifest(manifest: AiModelPackManifest): ModelPackValidationResult {
        val errors = mutableListOf<ModelPackValidationError>()
        if (!PACK_ID_REGEX.matches(manifest.packId)) {
            errors += ModelPackValidationError.INVALID_PACK_ID
        }
        if (!isSafeFileName(manifest.fileName)) {
            errors += ModelPackValidationError.UNSAFE_FILE_NAME
        }
        val extension = ".${manifest.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)}"
        if (extension !in manifest.kind.allowedExtensions) {
            errors += ModelPackValidationError.UNSUPPORTED_EXTENSION
        }
        if (!SHA256_HEX_REGEX.matches(manifest.sha256Hex)) {
            errors += ModelPackValidationError.INVALID_SHA256_FORMAT
        }
        if (manifest.sizeBytes !in manifest.kind.minSizeBytes..manifest.kind.maxSizeBytes) {
            errors += ModelPackValidationError.SIZE_OUT_OF_BOUNDS
        }
        if (manifest.schemaVersion != SCHEMA_VERSION) {
            errors += ModelPackValidationError.UNSUPPORTED_SCHEMA_VERSION
        }
        return if (errors.isEmpty()) {
            ModelPackValidationResult.Valid(manifest)
        } else {
            ModelPackValidationResult.Invalid(errors)
        }
    }

    fun computeSha256Hex(bytes: ByteArray): String = toHexLowercase(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun verifyStream(
        manifest: AiModelPackManifest,
        input: InputStream,
    ): ModelPackValidationResult {
        val manifestResult = validateManifest(manifest)
        if (manifestResult is ModelPackValidationResult.Invalid) return manifestResult
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var totalBytes = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            totalBytes += read
            if (totalBytes > manifest.sizeBytes || totalBytes > MAX_MODEL_PACK_BYTES) {
                return ModelPackValidationResult.Invalid(listOf(ModelPackValidationError.ACTUAL_SIZE_MISMATCH))
            }
            digest.update(buffer, 0, read)
        }
        if (totalBytes != manifest.sizeBytes) {
            return ModelPackValidationResult.Invalid(listOf(ModelPackValidationError.ACTUAL_SIZE_MISMATCH))
        }
        if (!MessageDigest.isEqual(digest.digest(), decodeSha256Hex(manifest.sha256Hex))) {
            return ModelPackValidationResult.Invalid(listOf(ModelPackValidationError.SHA256_MISMATCH))
        }
        return ModelPackValidationResult.Valid(manifest)
    }

    fun verifyBytes(
        manifest: AiModelPackManifest,
        actualBytes: ByteArray,
    ): ModelPackValidationResult = verifyStream(manifest, actualBytes.inputStream())

    private fun isSafeFileName(fileName: String): Boolean {
        if (fileName.isBlank()) return false
        if (fileName.substringBeforeLast('.', "").isEmpty()) return false
        if (fileName.contains("..") || fileName.contains('/') || fileName.contains('\\')) return false
        return fileName.none { it == '\u0000' || it.isISOControl() }
    }

    private fun toHexLowercase(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val value = b.toInt() and 0xFF
            out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
        }
        return out.toString()
    }

    private fun decodeSha256Hex(hex: String): ByteArray {
        val out = ByteArray(SHA256_DIGEST_BYTES)
        for (i in out.indices) {
            val hi = hexDigitValue(hex[i * 2])
            val lo = hexDigitValue(hex[i * 2 + 1])
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigitValue(c: Char): Int =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            else -> 0
        }
}

/** Thread-safe pack registry exposing only immutable map snapshots. */
class OfflineModelPackRegistry {
    private val lock = Any()
    private var packs: Map<AiModelKind, InstalledModelPack> = emptyMap()

    fun snapshot(): Map<AiModelKind, InstalledModelPack> = synchronized(lock) { packs }

    fun get(kind: AiModelKind): InstalledModelPack? = synchronized(lock) { packs[kind] }

    fun statusOf(kind: AiModelKind): ModelPackStatus =
        if (get(kind) != null) {
            ModelPackStatus.INSTALLED
        } else {
            ModelPackStatus.NOT_INSTALLED
        }

    fun installOrReplace(
        manifest: AiModelPackManifest,
        localPath: String,
        verifiedAtEpochMs: Long,
        actualBytes: ByteArray,
    ): ModelPackValidationResult {
        require(verifiedAtEpochMs >= 0L) { "verifiedAtEpochMs must be >= 0: $verifiedAtEpochMs" }
        return installOrReplaceStream(manifest, localPath, verifiedAtEpochMs, actualBytes.inputStream())
    }

    fun installOrReplaceStream(
        manifest: AiModelPackManifest,
        localPath: String,
        verifiedAtEpochMs: Long,
        input: InputStream,
    ): ModelPackValidationResult {
        require(verifiedAtEpochMs >= 0L) { "verifiedAtEpochMs must be >= 0: $verifiedAtEpochMs" }
        if (!isSafeLocalPath(localPath)) {
            return ModelPackValidationResult.Invalid(listOf(ModelPackValidationError.UNSAFE_FILE_NAME))
        }
        val manifestResult = OfflineModelPackValidator.validateManifest(manifest)
        if (manifestResult is ModelPackValidationResult.Invalid) return manifestResult
        val verified = OfflineModelPackValidator.verifyStream(manifest, input)
        if (verified is ModelPackValidationResult.Invalid) return verified
        val activeBackend =
            if (manifest.preferredBackend in manifest.kind.supportedBackends) {
                manifest.preferredBackend
            } else {
                PreferredNpuBackend.XNNPACK_CPU
            }
        val installed = InstalledModelPack(manifest, localPath, verifiedAtEpochMs, activeBackend)
        synchronized(lock) {
            val next = LinkedHashMap<AiModelKind, InstalledModelPack>(packs)
            next[manifest.kind] = installed
            packs = next
        }
        return ModelPackValidationResult.Valid(manifest)
    }

    fun remove(kind: AiModelKind): Boolean =
        synchronized(lock) {
            if (packs[kind] == null) {
                false
            } else {
                packs = packs - kind
                true
            }
        }

    private fun isSafeLocalPath(localPath: String): Boolean {
        if (localPath.isBlank()) return false
        if (localPath.any { it == '\u0000' || it.isISOControl() }) return false
        return localPath.split('/', '\\').none { it == ".." }
    }
}
