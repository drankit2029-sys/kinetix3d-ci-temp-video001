package com.kinetix3d.platform.api

import java.io.FileNotFoundException
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * TASK-030 WS-2 guards for [resolveAssetSize]: stream-only SAF providers throw from
 * openAssetFileDescriptor and must fall back to OpenableColumns.SIZE instead of
 * aborting the import, while coroutine cancellation still propagates. Pure JVM.
 */
class Task030MediaImportSafTest {
    @Test
    fun afdLengthWinsWhenNonNegative() {
        assertEquals(
            4_096L,
            resolveAssetSize(
                openAfdLength = { 4_096L },
                queryOpenableSize = { 1L },
            ),
        )
    }

    @Test
    fun negativeAfdLengthFallsBackToQueriedSize() {
        assertEquals(
            512L,
            resolveAssetSize(
                openAfdLength = { -1L },
                queryOpenableSize = { 512L },
            ),
        )
    }

    @Test
    fun streamOnlyProviderFallsBackToQueriedSize() {
        // ContentResolver.openAssetFileDescriptor throws on stream-only SAF providers.
        assertEquals(
            7_777L,
            resolveAssetSize(
                openAfdLength = { throw FileNotFoundException("stream-only provider") },
                queryOpenableSize = { 7_777L },
            ),
        )
        assertEquals(
            12L,
            resolveAssetSize(
                openAfdLength = { throw UnsupportedOperationException("no seekable fd") },
                queryOpenableSize = { 12L },
            ),
        )
    }

    @Test
    fun unknownSizeWhenBothProvidersFail() {
        assertEquals(
            -1L,
            resolveAssetSize(
                openAfdLength = { throw FileNotFoundException("gone") },
                queryOpenableSize = { throw UnsupportedOperationException("no cursor") },
            ),
        )
        assertEquals(
            -1L,
            resolveAssetSize(
                openAfdLength = { -1L },
                queryOpenableSize = { null },
            ),
        )
        assertEquals(
            -1L,
            resolveAssetSize(
                openAfdLength = { null },
                queryOpenableSize = { -5L },
            ),
        )
    }

    @Test
    fun cancellationIsRethrownFromEitherProvider() {
        assertFailsWith<CancellationException> {
            resolveAssetSize(
                openAfdLength = { throw CancellationException("cancelled") },
                queryOpenableSize = { 1L },
            )
        }
        assertFailsWith<CancellationException> {
            resolveAssetSize(
                openAfdLength = { -1L },
                queryOpenableSize = { throw CancellationException("cancelled") },
            )
        }
    }
}
