package com.kinetix3d.render.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * TASK-036 §2.4: pure-JVM coverage for the fail-fast frame allocation bounds
 * validated before any EGL/GL resource is created.
 */
class Task036OffscreenDagFrameReaderBoundsTest {
    @Test
    fun `valid dimensions return exact byte and pixel counts`() {
        assertEquals(8_294_400, OffscreenFrameAllocationPolicy.validateByteCount(1920, 1080))
        assertEquals(2_073_600, OffscreenFrameAllocationPolicy.validatePixelCount(1920, 1080))
        assertEquals(4, OffscreenFrameAllocationPolicy.validateByteCount(1, 1))
        assertEquals(1, OffscreenFrameAllocationPolicy.validatePixelCount(1, 1))
    }

    @Test
    fun `zero or negative dimensions are rejected`() {
        for ((width, height) in listOf(0 to 1, 1 to 0, 0 to 0, -1 to 10, 10 to -1)) {
            assertFailsWith<IllegalArgumentException>("validateByteCount($width,$height)") {
                OffscreenFrameAllocationPolicy.validateByteCount(width, height)
            }
            assertFailsWith<IllegalArgumentException>("validatePixelCount($width,$height)") {
                OffscreenFrameAllocationPolicy.validatePixelCount(width, height)
            }
        }
    }

    @Test
    fun `int overflow dimensions are rejected`() {
        // 30_000 x 30_000 x 4 = 3_600_000_000 > Int.MAX_VALUE.
        assertFailsWith<IllegalArgumentException> {
            OffscreenFrameAllocationPolicy.validateByteCount(30_000, 30_000)
        }
        assertFailsWith<IllegalArgumentException> {
            OffscreenFrameAllocationPolicy.validatePixelCount(30_000, 30_000)
        }
    }
}
