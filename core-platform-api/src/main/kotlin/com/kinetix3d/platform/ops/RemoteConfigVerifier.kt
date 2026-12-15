/*
 * Kinetix3D Studio — core-platform-api
 * Signed remote kill-switch verification (Phase 7A ops).
 *
 * Envelope (remote_config.json):
 *   {"keyId":"k1","signatureB64":"...","payloadB64":"..."}
 *
 * `signatureB64` is a SHA256withECDSA (P-256) signature over the raw UTF-8
 * bytes of `payloadB64` itself, so verification never depends on JSON
 * canonicalization. `Base64.decode(payloadB64)` yields the flat JSON
 * RemoteKillSwitchConfig fields.
 *
 * The JSON parser is a tiny strict pure-Kotlin recursive-descent parser:
 * gradle/libs.versions.toml has no kotlinx-serialization-json and org.json is
 * unmocked on local JVM tests.
 */

package com.kinetix3d.platform.ops

import com.kinetix3d.model.RemoteKillSwitchConfig
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Hard cap for a remote_config.json envelope (inclusive). */
const val MAX_CONFIG_BYTES = 8192

const val PRIMARY_KEY_ID = "k1"
const val BACKUP_KEY_ID = "k2"

/**
 * Valid P-256 secp256r1 SubjectPublicKeyInfo DER constants (Base64). The
 * matching private keys live only in the ops signing service; unit tests
 * inject freshly generated keypairs instead of using these.
 */
const val PRIMARY_PUBKEY_SPKI_B64 =
    "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE9t/6ZCPxtNpuYCJMZqra/pstjA1iB11nRgGhN0MZAtCUFcDDzrwXceewFVL3x2YhBJauds5YEanH1KffPeR5gw=="

const val BACKUP_PUBKEY_SPKI_B64 =
    "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEI7ARgIkNu/J6Ov9YPdIPE6B0PXHrlTjov877mFatpm388v+CrUh1oQP9uGugM2jA6kJ0benKPa3iAbqN5sVVYA=="

/** Outcome of verifying one signed remote_config.json payload. */
sealed interface VerifyResult {
    data class Valid(
        val config: RemoteKillSwitchConfig,
        val keyId: String,
    ) : VerifyResult

    data class Rejected(
        val reason: String,
    ) : VerifyResult

    data class Expired(
        val configVersion: Int,
        val expiresAtEpochSec: Long,
    ) : VerifyResult
}

/**
 * Strict verifier for the signed kill-switch envelope.
 *
 * Checks run in a fixed order: size cap → envelope shape → known keyId →
 * ECDSA signature → anti-rollback → TTL.
 */
class RemoteConfigVerifier(
    private val publicKeys: Map<String, String> =
        mapOf(
            PRIMARY_KEY_ID to PRIMARY_PUBKEY_SPKI_B64,
            BACKUP_KEY_ID to BACKUP_PUBKEY_SPKI_B64,
        ),
) {
    fun verify(
        rawBytes: ByteArray,
        nowEpochSec: Long,
        currentAppliedVersion: Int = 0,
    ): VerifyResult {
        if (rawBytes.size > MAX_CONFIG_BYTES) {
            return VerifyResult.Rejected("config exceeds $MAX_CONFIG_BYTES bytes")
        }
        val text =
            decodeStrictUtf8(rawBytes)
                ?: return VerifyResult.Rejected("config is not valid UTF-8")
        val envelope =
            runCatching { StrictJson.parseObject(text) }.getOrNull()
                ?: return VerifyResult.Rejected("invalid envelope JSON")
        if (envelope.keys != ENVELOPE_KEYS) {
            return VerifyResult.Rejected("invalid envelope fields")
        }
        val keyId =
            envelope["keyId"] as? String
                ?: return VerifyResult.Rejected("invalid keyId")
        val signatureB64 =
            envelope["signatureB64"] as? String
                ?: return VerifyResult.Rejected("invalid signatureB64")
        val payloadB64 =
            envelope["payloadB64"] as? String
                ?: return VerifyResult.Rejected("invalid payloadB64")

        val spkiB64 = publicKeys[keyId] ?: return VerifyResult.Rejected("unknown keyId")

        val signatureOk =
            runCatching {
                val publicKey =
                    KeyFactory
                        .getInstance("EC")
                        .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(spkiB64)))
                val signature = Signature.getInstance("SHA256withECDSA")
                signature.initVerify(publicKey)
                signature.update(payloadB64.toByteArray(Charsets.UTF_8))
                signature.verify(Base64.getDecoder().decode(signatureB64))
            }.getOrDefault(false)
        if (!signatureOk) return VerifyResult.Rejected("signature mismatch")

        val payloadBytes =
            runCatching { Base64.getDecoder().decode(payloadB64) }.getOrNull()
                ?: return VerifyResult.Rejected("payloadB64 is not valid Base64")
        val payloadText =
            decodeStrictUtf8(payloadBytes)
                ?: return VerifyResult.Rejected("payload is not valid UTF-8")
        val payload =
            runCatching { StrictJson.parseObject(payloadText) }.getOrNull()
                ?: return VerifyResult.Rejected("invalid payload JSON")
        val config =
            runCatching { decodeConfig(payload) }.getOrElse {
                return VerifyResult.Rejected(it.message ?: "invalid payload fields")
            }

        if (config.configVersion < currentAppliedVersion) {
            return VerifyResult.Rejected(
                "rollback rejected: ${config.configVersion} < $currentAppliedVersion",
            )
        }
        if (nowEpochSec > config.expiresAtEpochSec) {
            return VerifyResult.Expired(config.configVersion, config.expiresAtEpochSec)
        }
        return VerifyResult.Valid(config, keyId)
    }

    private fun decodeConfig(payload: Map<String, Any?>): RemoteKillSwitchConfig {
        fun bool(
            key: String,
            default: Boolean,
        ): Boolean =
            when (val value = payload[key]) {
                null -> default
                is Boolean -> value
                else -> throw IllegalArgumentException("field $key must be a boolean")
            }

        fun int(
            key: String,
            default: Int,
        ): Int =
            when (val value = payload[key]) {
                null -> {
                    default
                }

                is StrictJson.JsonNumber -> {
                    value.asInt()
                        ?: throw IllegalArgumentException("field $key must be an integer")
                }

                else -> {
                    throw IllegalArgumentException("field $key must be an integer")
                }
            }

        fun nullableInt(key: String): Int? =
            when (val value = payload[key]) {
                null -> {
                    null
                }

                is StrictJson.JsonNumber -> {
                    value.asInt()
                        ?: throw IllegalArgumentException("field $key must be an integer")
                }

                else -> {
                    throw IllegalArgumentException("field $key must be an integer")
                }
            }

        fun long(key: String): Long =
            when (val value = payload[key]) {
                null -> {
                    throw IllegalArgumentException("field $key is required")
                }

                is StrictJson.JsonNumber -> {
                    value.asLong()
                        ?: throw IllegalArgumentException("field $key must be an integer")
                }

                else -> {
                    throw IllegalArgumentException("field $key must be an integer")
                }
            }

        val expiresAtEpochSec = long("expiresAtEpochSec")
        if (expiresAtEpochSec <= 0L) {
            throw IllegalArgumentException("field expiresAtEpochSec must be positive")
        }
        val maxHwDecodersOverride = nullableInt("maxHwDecodersOverride")
        if (maxHwDecodersOverride != null && maxHwDecodersOverride < 1) {
            throw IllegalArgumentException("field maxHwDecodersOverride must be >= 1")
        }
        val configVersion = int("configVersion", 0)
        if (configVersion < 0) {
            throw IllegalArgumentException("field configVersion must be >= 0")
        }
        val minSupportedVersionCode = int("minSupportedVersionCode", 1)
        if (minSupportedVersionCode < 1) {
            throw IllegalArgumentException("field minSupportedVersionCode must be >= 1")
        }

        return RemoteKillSwitchConfig(
            configVersion = configVersion,
            expiresAtEpochSec = expiresAtEpochSec,
            disableFilament3d = bool("disableFilament3d", false),
            disableGlslSandbox = bool("disableGlslSandbox", false),
            disableProxyWorker = bool("disableProxyWorker", false),
            disableHdrToneMap = bool("disableHdrToneMap", false),
            disableEgl15Sync = bool("disableEgl15Sync", false),
            maxHwDecodersOverride = maxHwDecodersOverride,
            minSupportedVersionCode = minSupportedVersionCode,
        )
    }

    /**
     * Strict UTF-8 decode: malformed/unmappable byte sequences are rejected
     * instead of being silently replaced with U+FFFD.
     */
    private fun decodeStrictUtf8(bytes: ByteArray): String? =
        runCatching {
            Charsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()

    private companion object {
        val ENVELOPE_KEYS = setOf("keyId", "signatureB64", "payloadB64")
    }
}

/**
 * Minimal strict JSON parser: RFC 8259 grammar, duplicate keys rejected,
 * raw control characters rejected, bounded nesting depth. Numbers keep their
 * raw token so integer fields can be validated without precision loss.
 */
internal object StrictJson {
    data class JsonNumber(
        val raw: String,
    ) {
        fun asInt(): Int? = raw.toIntOrNull()

        fun asLong(): Long? = raw.toLongOrNull()
    }

    fun parseObject(text: String): Map<String, Any?>? {
        val value = runCatching { Parser(text).parseDocument() }.getOrNull()
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?>
    }

    private class Parser(
        private val text: String,
    ) {
        private var index = 0
        private var depth = 0

        fun parseDocument(): Any? {
            val value = parseValue()
            skipWhitespace()
            require(index == text.length) { "trailing characters" }
            return value
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            require(index < text.length) { "unexpected end of input" }
            return when (text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("unexpected character")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            enter()
            expect('{')
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek('}')) {
                index++
                depth--
                return result
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                require(!result.containsKey(key)) { "duplicate key" }
                skipWhitespace()
                expect(':')
                result[key] = parseValue()
                skipWhitespace()
                if (peek('}')) {
                    index++
                    depth--
                    return result
                }
                expect(',')
            }
        }

        private fun parseArray(): List<Any?> {
            enter()
            expect('[')
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (peek(']')) {
                index++
                depth--
                return result
            }
            while (true) {
                result += parseValue()
                skipWhitespace()
                if (peek(']')) {
                    index++
                    depth--
                    return result
                }
                expect(',')
            }
        }

        private fun parseString(): String {
            expect('"')
            val builder = StringBuilder()
            while (true) {
                require(index < text.length) { "unterminated string" }
                val c = text[index++]
                when {
                    c == '"' -> {
                        return builder.toString()
                    }

                    c == '\\' -> {
                        require(index < text.length) { "unterminated escape" }
                        when (val escaped = text[index++]) {
                            '"' -> {
                                builder.append('"')
                            }

                            '\\' -> {
                                builder.append('\\')
                            }

                            '/' -> {
                                builder.append('/')
                            }

                            'b' -> {
                                builder.append('\b')
                            }

                            'f' -> {
                                builder.append('\u000C')
                            }

                            'n' -> {
                                builder.append('\n')
                            }

                            'r' -> {
                                builder.append('\r')
                            }

                            't' -> {
                                builder.append('\t')
                            }

                            'u' -> {
                                require(index + 4 <= text.length) { "truncated unicode escape" }
                                val hex = text.substring(index, index + 4)
                                index += 4
                                builder.append(hex.toInt(16).toChar())
                            }

                            else -> {
                                throw IllegalArgumentException("invalid escape")
                            }
                        }
                    }

                    c < ' ' -> {
                        throw IllegalArgumentException("raw control character in string")
                    }

                    else -> {
                        builder.append(c)
                    }
                }
            }
        }

        private fun parseNumber(): JsonNumber {
            val start = index
            if (peek('-')) index++
            if (peek('0')) {
                index++
            } else {
                requireDigits()
            }
            if (peek('.')) {
                index++
                requireDigits()
            }
            if (peek('e') || peek('E')) {
                index++
                if (peek('+') || peek('-')) index++
                requireDigits()
            }
            return JsonNumber(text.substring(start, index))
        }

        private fun requireDigits() {
            val start = index
            while (index < text.length && text[index] in '0'..'9') index++
            require(index > start) { "expected digit" }
        }

        private fun parseLiteral(
            literal: String,
            value: Any?,
        ): Any? {
            require(text.startsWith(literal, index)) { "invalid literal" }
            index += literal.length
            return value
        }

        private fun enter() {
            depth++
            require(depth <= MAX_DEPTH) { "nesting too deep" }
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index] in " \t\n\r") index++
        }

        private fun peek(c: Char): Boolean = index < text.length && text[index] == c

        private fun expect(c: Char) {
            require(index < text.length && text[index] == c) { "expected '$c'" }
            index++
        }
    }

    private const val MAX_DEPTH = 32
}
