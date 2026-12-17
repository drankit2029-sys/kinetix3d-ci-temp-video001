package com.kinetix3d.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-031 WS-1: pure-JVM SAF source classification and AFD range guards. */
class Task031VideoFrameSamplerSafTest {
    // 2.4.1
    @Test
    fun `validate rejects blank source paths`() {
        for (blank in listOf("", "   ", "\t\n ")) {
            assertFailsWith<IllegalArgumentException>("blank=$blank") {
                validateVideoSourcePath(blank)
            }
        }
    }

    // 2.4.2
    @Test
    fun `validate accepts allowed uri schemes case-insensitively`() {
        val uris =
            listOf(
                "content://media/external/video/42",
                "file:///sdcard/Movies/clip.mp4",
                "android.resource://com.kinetix3d.app/raw/clip",
                "CONTENT://media/external/video/42",
                "Android.Resource://com.kinetix3d.app/raw/clip",
            )
        for (uri in uris) {
            assertEquals(VideoRetrieverSourceKind.URI, validateVideoSourcePath(uri), uri)
        }
    }

    // 2.4.2
    @Test
    fun `validate treats plain paths as local files`() {
        val locals =
            listOf(
                "/sdcard/Movies/clip.mp4",
                "clip.mp4",
                "relative/dir/clip.mp4",
                "./clip.mp4",
                "../clips/clip.mp4",
                "/storage/emulated/0/DCIM/clip 1.mkv",
            )
        for (local in locals) {
            assertEquals(VideoRetrieverSourceKind.LOCAL_FILE, validateVideoSourcePath(local), local)
        }
    }

    // 2.4.3
    @Test
    fun `validate rejects disallowed malformed and opaque schemes`() {
        val bad =
            listOf(
                "http://example.com/clip.mp4",
                "https://example.com/clip.mp4",
                "ftp://host/clip.mp4",
                "javascript:alert(1)",
                "data:text/plain;base64,AA==",
                "content:/bad",
                "file:/bad",
                "android.resource:/pkg/raw/clip",
            )
        for (source in bad) {
            assertFailsWith<IllegalArgumentException>(source) {
                validateVideoSourcePath(source)
            }
        }
    }

    // 2.4.4
    @Test
    fun `bounded afd range uses known length and plain fd only at offset zero`() {
        assertTrue(shouldUseBoundedAfdRange(0L, 0L))
        assertTrue(shouldUseBoundedAfdRange(0L, 4_096L))
        assertTrue(shouldUseBoundedAfdRange(128L, 4_096L))
        assertFalse(
            shouldUseBoundedAfdRange(0L, -1L),
            "UNKNOWN_LENGTH at offset 0 must fall back to setDataSource(fd)",
        )
        assertFailsWith<IllegalArgumentException> { shouldUseBoundedAfdRange(128L, -1L) }
        assertFailsWith<IllegalArgumentException> { shouldUseBoundedAfdRange(-1L, 4_096L) }
    }
}
