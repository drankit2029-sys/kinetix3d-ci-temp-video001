package com.kinetix3d.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * TASK-040: SAF AssetFileDescriptor binding must never leak the descriptor
 * when MediaExtractor.setDataSource fails, and must never mask the primary
 * failure with a close failure.
 */
class Task040SafExtractorAfdPolicyTest {
    private class FakeAfd {
        var closeCount = 0
            private set

        fun close() {
            closeCount++
        }
    }

    @Test
    fun `bind failure closes afd and keeps the primary exception even if close throws`() {
        val afd = FakeAfd()
        val primary = IllegalStateException("corrupt SAF media")
        val thrown =
            assertFailsWith<IllegalStateException> {
                SafExtractorDataSourcePolicy.bindAfdOrClose(
                    afd = afd,
                    close = {
                        it.close()
                        throw IllegalArgumentException("close failed")
                    },
                ) {
                    throw primary
                }
            }
        assertSame(primary, thrown)
        assertEquals(1, afd.closeCount)
    }

    @Test
    fun `bind failure closes afd through the supplied closer`() {
        val afd = FakeAfd()
        assertFailsWith<IllegalArgumentException> {
            SafExtractorDataSourcePolicy.bindAfdOrClose(
                afd = afd,
                close = { it.close() },
            ) {
                throw IllegalArgumentException("unsupported media")
            }
        }
        assertEquals(1, afd.closeCount)
    }

    @Test
    fun `successful bind returns afd unclosed`() {
        val afd = FakeAfd()
        var bound: FakeAfd? = null
        val returned =
            SafExtractorDataSourcePolicy.bindAfdOrClose(
                afd = afd,
                close = { it.close() },
            ) { bound = it }
        assertSame(afd, returned)
        assertSame(afd, bound)
        assertEquals(0, afd.closeCount)
    }
}
