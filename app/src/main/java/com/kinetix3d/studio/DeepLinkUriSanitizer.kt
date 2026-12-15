package com.kinetix3d.studio

/**
 * Pure-JVM validator for incoming `ACTION_VIEW` preset deep links.
 * Rejects Recents-history relaunches, oversized payloads (> 8192 chars),
 * any URI outside the exact `kinetix3d://p/v1/` or `https://kx3d.app/p/` prefixes,
 * and payloads that could smuggle path traversal, query/fragment separators,
 * backslashes, whitespace or control characters into the preset loader.
 */
object DeepLinkUriSanitizer {
    const val MAX_DEEP_LINK_URI_CHARS: Int = 8192
    const val SCHEME_PREFIX: String = "kinetix3d://p/v1/"
    const val HTTPS_PREFIX: String = "https://kx3d.app/p/"

    fun sanitize(
        rawUri: String?,
        isLaunchedFromHistory: Boolean,
    ): String? {
        if (isLaunchedFromHistory) return null
        val uri = rawUri ?: return null
        if (uri.length > MAX_DEEP_LINK_URI_CHARS) return null
        val payload =
            when {
                uri.startsWith(SCHEME_PREFIX) -> uri.removePrefix(SCHEME_PREFIX)
                uri.startsWith(HTTPS_PREFIX) -> uri.removePrefix(HTTPS_PREFIX)
                else -> return null
            }
        return if (isSafePayload(payload)) uri else null
    }

    private fun isSafePayload(payload: String): Boolean {
        if (payload.isBlank()) return false
        if (payload.contains("..") || payload.contains("/./") || payload.endsWith("/.")) return false
        if (payload.contains('\\') || payload.contains('?') || payload.contains('#')) return false
        return payload.none { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }
    }
}
