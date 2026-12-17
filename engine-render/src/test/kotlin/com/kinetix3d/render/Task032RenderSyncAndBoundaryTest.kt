/*
 * Kinetix3D Studio — engine-render
 * TASK-032 WS-1 pure-JVM tests: target-frame render gating for the synchronous
 * video source, Text2D parameter sanitization and streaming-GIF buffer guards.
 * Every policy under test is a pure-Kotlin top-level object or companion
 * helper, so no Android framework class is touched on the JVM.
 */

package com.kinetix3d.render

import com.kinetix3d.render.export.GifExporter
import com.kinetix3d.render.text.Text2DKernel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class Task032RenderSyncAndBoundaryTest {
    @Test
    fun `intermediate gop frames are not rendered`() {
        // Mid-stream frame before the target: decoding only, no SurfaceTexture post.
        assertFalse(
            SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(
                hasData = true,
                presentationTimeUs = 33_000L,
                targetUs = 100_000L,
                isEndOfStream = false,
            ),
        )
        assertFalse(
            SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(
                hasData = true,
                presentationTimeUs = 99_999L,
                targetUs = 100_000L,
                isEndOfStream = false,
                inputDone = false,
            ),
        )
    }

    @Test
    fun `target eos input-done and empty buffers gate rendering`() {
        // Target reached exactly.
        assertTrue(policy(pts = 100_000L, target = 100_000L))
        assertTrue(policy(pts = 140_000L, target = 100_000L))
        // Stream EOS flagged on a data-bearing buffer.
        assertTrue(policy(pts = 40_000L, target = 100_000L, eos = true))
        // targetUs > lastFramePts: final decoded frame once all input is queued.
        assertTrue(policy(pts = 40_000L, target = 100_000L, inputDone = true))
        // The separate 0-byte EOS buffer never renders (no image data).
        assertFalse(policy(hasData = false, pts = 40_000L, target = 100_000L, eos = true))
        assertFalse(policy(hasData = false, pts = 40_000L, target = 100_000L, inputDone = true))
    }

    @Test
    fun `font size sanitizer clamps finite values and falls back for non finite`() {
        assertEquals(48f, Text2DKernel.sanitizeFontSizePx(Float.NaN), 0f)
        assertEquals(48f, Text2DKernel.sanitizeFontSizePx(Float.POSITIVE_INFINITY), 0f)
        assertEquals(48f, Text2DKernel.sanitizeFontSizePx(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(1f, Text2DKernel.sanitizeFontSizePx(-12f), 0f)
        assertEquals(1f, Text2DKernel.sanitizeFontSizePx(0f), 0f)
        assertEquals(64f, Text2DKernel.sanitizeFontSizePx(64f), 0f)
        assertEquals(512f, Text2DKernel.sanitizeFontSizePx(9_999f), 0f)
    }

    @Test
    fun `stroke and shadow sanitizers clamp to their ranges`() {
        assertEquals(0f, Text2DKernel.sanitizeStrokeWidthPx(Float.NaN), 0f)
        assertEquals(0f, Text2DKernel.sanitizeStrokeWidthPx(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, Text2DKernel.sanitizeStrokeWidthPx(-3f), 0f)
        assertEquals(8f, Text2DKernel.sanitizeStrokeWidthPx(8f), 0f)
        assertEquals(128f, Text2DKernel.sanitizeStrokeWidthPx(300f), 0f)

        assertEquals(0f, Text2DKernel.sanitizeShadowBlurPx(Float.NaN), 0f)
        assertEquals(0f, Text2DKernel.sanitizeShadowBlurPx(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, Text2DKernel.sanitizeShadowBlurPx(-1f), 0f)
        assertEquals(12f, Text2DKernel.sanitizeShadowBlurPx(12f), 0f)
        assertEquals(64f, Text2DKernel.sanitizeShadowBlurPx(500f), 0f)
    }

    @Test
    fun `streaming gif rejects undersized frame in pass 1`() {
        assertGifBufferGuard(width = 2, height = 2) { IntArray(3) }
    }

    @Test
    fun `streaming gif rejects undersized frame in pass 2 same-size path`() {
        // 32 frames: pass 1 samples only even indices, so index 1 is first read
        // in pass 2 where the same-size branch would consume it directly.
        assertGifBufferGuard(width = 2, height = 2) { index ->
            if (index == 1) IntArray(3) else IntArray(4)
        }
    }

    @Test
    fun `streaming gif rejects undersized frame before downscale path`() {
        // 1281x1 clamps to 1280x1, so a full-size buffer takes the downscale
        // branch in pass 2; an undersized one must be rejected up front.
        assertGifBufferGuard(width = 1281, height = 1) { index ->
            if (index == 1) IntArray(1280) else IntArray(1281)
        }
    }

    @Test
    fun `streaming gif accepts exact and oversized frame buffers`() {
        val out = ByteArrayOutputStream()
        val written =
            GifExporter().encodeStreaming(
                width = 2,
                height = 2,
                frameCount = 2,
                fps = 12,
                outputStream = out,
                frameProvider = { index -> if (index == 0) IntArray(4) else IntArray(9) },
            )
        assertEquals(2, written)
        val bytes = out.toByteArray()
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals(0x3B.toByte(), bytes.last())
    }

    private fun policy(
        hasData: Boolean = true,
        pts: Long,
        target: Long,
        eos: Boolean = false,
        inputDone: Boolean = false,
    ): Boolean =
        SynchronousVideoFramePolicy.shouldRenderDecodedOutputFrame(
            hasData = hasData,
            presentationTimeUs = pts,
            targetUs = target,
            isEndOfStream = eos,
            inputDone = inputDone,
        )

    private fun assertGifBufferGuard(
        width: Int,
        height: Int,
        provider: (Int) -> IntArray,
    ) {
        val error =
            try {
                GifExporter().encodeStreaming(
                    width = width,
                    height = height,
                    frameCount = 32,
                    fps = 12,
                    outputStream = ByteArrayOutputStream(),
                    frameProvider = provider,
                )
                null
            } catch (thrown: IllegalArgumentException) {
                thrown
            }
        assertEquals("frame shorter than width*height", error?.message)
    }
}
