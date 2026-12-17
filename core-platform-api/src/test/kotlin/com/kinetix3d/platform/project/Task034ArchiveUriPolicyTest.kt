package com.kinetix3d.platform.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TASK-034 §2.5: pure-JVM coverage for the SAF archive URI readability
 * policy. Stream-only providers expose no AssetFileDescriptor, so both the
 * declared size and the readability probe must accept the stream fallback.
 */
class Task034ArchiveUriPolicyTest {
    @Test
    fun `declared size prefers a valid afd length and falls back to openable columns`() {
        assertEquals(
            4096L,
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = 4096L, openableColumnSize = 8192L),
        )
        assertEquals(
            8192L,
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = null, openableColumnSize = 8192L),
        )
        assertEquals(
            8192L,
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = -1L, openableColumnSize = 8192L),
        )
        assertEquals(
            0L,
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = 0L, openableColumnSize = null),
        )
        assertNull(
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = null, openableColumnSize = null),
        )
        assertNull(
            ArchiveUriReadabilityPolicy.resolveDeclaredSizeBytes(afdLength = -1L, openableColumnSize = -1L),
        )
    }

    @Test
    fun `saf uri is readable through either afd or a stream-only provider`() {
        assertTrue(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = true, streamAvailable = false))
        assertTrue(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = false, streamAvailable = true))
        assertTrue(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = true, streamAvailable = true))
        assertFalse(ArchiveUriReadabilityPolicy.isSafUriReadable(afdAvailable = false, streamAvailable = false))
    }
}
