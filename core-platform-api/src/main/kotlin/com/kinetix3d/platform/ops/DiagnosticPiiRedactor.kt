/*
 * Kinetix3D Studio — core-platform-api
 * Pure-Kotlin PII scrubber for the diagnostic report zip (Phase 7A).
 *
 * Scrubs file paths / media filenames, e-mails, IPv4/IPv6 addresses and
 * bearer/basic/JWT/hex/base64 secrets before any entry is written to the zip.
 */

package com.kinetix3d.platform.ops

object DiagnosticPiiRedactor {
    private const val REDACTED_PATH = "<REDACTED_PATH>"
    private const val REDACTED_EMAIL = "<REDACTED_EMAIL>"
    private const val REDACTED_IP = "<REDACTED_IP>"
    private const val REDACTED_TOKEN = "<REDACTED_TOKEN>"

    private val SCHEME_PATH =
        Regex("""(?:content|file)://[^\s"'<>|]+""", RegexOption.IGNORE_CASE)

    // Paths may contain spaces and non-ASCII characters: a whitespace run is
    // only kept when the following chunk still looks like a path segment
    // (contains a separator or a file extension), so trailing prose survives.
    private val ABSOLUTE_PATH =
        Regex(
            """/(?:storage|sdcard|data|mnt|emulated|system|vendor|product|apex|proc|sys|cache|odm)/""" +
                """[^\s"'<>|]*(?:\s+(?=[^\s"'<>|]*[/.])[^\s"'<>|]*)*""",
            RegexOption.IGNORE_CASE,
        )

    private val MEDIA_FILENAME =
        Regex(
            """(?<![\w.\-])[\w.\-]+\.(?:mp4|mov|mkv|kproj|glb|png|jpg|jpeg|heic|webp|webm|m4a|mp3|aac|zip|wav|cube)(?![\w])""",
            RegexOption.IGNORE_CASE,
        )

    private val EMAIL =
        Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")

    private val IPV4 =
        Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.])""")

    private val IPV6 =
        Regex("""(?<![\w:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\w:])""")

    private val AUTH_SCHEME =
        Regex("""(?:bearer|basic)\s+([A-Za-z0-9._~+/=\-]+)""", RegexOption.IGNORE_CASE)

    private val JWT =
        Regex("""eyJ[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]*""")

    private val BASE64_SECRET =
        Regex("""(?<![A-Za-z0-9+/=_\-])[A-Za-z0-9+/_\-]{32,}={0,2}(?![A-Za-z0-9+/=_\-])""")

    private val HEX_SECRET =
        Regex("""(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}(?![0-9A-Fa-f])""")

    private val QUERY_SECRET =
        Regex(
            """(?<![A-Za-z0-9_])((?:token|access_token|api_key|apikey|key|secret|password|passwd|pwd|""" +
                """sig|signature|auth|session|code)=)[^&#\s]+""",
            RegexOption.IGNORE_CASE,
        )

    fun redact(input: String): String {
        var text = input
        text = SCHEME_PATH.replace(text, REDACTED_PATH)
        text = ABSOLUTE_PATH.replace(text, REDACTED_PATH)
        text = MEDIA_FILENAME.replace(text, REDACTED_PATH)
        text = EMAIL.replace(text, REDACTED_EMAIL)
        text = IPV4.replace(text, REDACTED_IP)
        text = IPV6.replace(text) { match -> if (looksLikeIpv6(match.value)) REDACTED_IP else match.value }
        text =
            AUTH_SCHEME.replace(text) { match ->
                val token = match.groupValues[1]
                if (token.any { it.isDigit() } || token.any { it.isUpperCase() }) {
                    match.value.dropLast(token.length) + REDACTED_TOKEN
                } else {
                    match.value
                }
            }
        text = JWT.replace(text, REDACTED_TOKEN)
        text =
            BASE64_SECRET.replace(text) { match ->
                if (looksLikeSecret(match.value)) REDACTED_TOKEN else match.value
            }
        text = HEX_SECRET.replace(text, REDACTED_TOKEN)
        text = QUERY_SECRET.replace(text) { match -> match.groupValues[1] + REDACTED_TOKEN }
        return text
    }

    /** Rejects clock-like `12:34:56` runs while still matching real IPv6 literals. */
    private fun looksLikeIpv6(candidate: String): Boolean =
        candidate.contains("::") ||
            candidate.count { it == ':' } >= 6 ||
            candidate.split(':').any { it.length >= 3 }

    /** Base64-looking strings are only treated as secrets when they mix cases and digits. */
    private fun looksLikeSecret(candidate: String): Boolean =
        candidate.any { it.isDigit() } &&
            candidate.any { it.isUpperCase() } &&
            candidate.any { it.isLowerCase() }
}
