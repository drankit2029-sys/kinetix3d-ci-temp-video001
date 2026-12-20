/*
 * Kinetix3D Studio — engine-render
 * TASK-050 WS-1: pure-JVM tests for SceneCutDetector (junit4 + kotlin.test only).
 */

package com.kinetix3d.render.analysis

import kotlinx.coroutines.CancellationException
import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SceneCutDetectorTest {
    private val frameInterval = 100_000L

    private fun lumaFrame(
        width: Int,
        height: Int,
        value: Int,
    ): ByteArray = ByteArray(width * height) { value.toByte() }

    private fun gradientFrame(
        width: Int,
        height: Int,
        offset: Int,
    ): ByteArray = ByteArray(width * height) { (it + offset).coerceIn(0, 255).toByte() }

    private fun detect(
        frames: List<ByteArray>,
        width: Int = 16,
        height: Int = 16,
        config: SceneCutConfig = SceneCutConfig(),
    ) = SceneCutDetector(config).detectLuma8(frames, width, height, frameIntervalUs = frameInterval)

    @Test
    fun `empty frame list yields an empty result`() {
        val result = detect(emptyList())
        assertEquals(0, result.frameCount)
        assertTrue(result.cuts.isEmpty())
        assertTrue(result.shots.isEmpty())
        assertTrue(result.frameScores.isEmpty())
    }

    @Test
    fun `single frame yields one shot and a zero score`() {
        val result = detect(listOf(lumaFrame(16, 16, 0)))
        assertEquals(1, result.frameCount)
        assertTrue(result.cuts.isEmpty())
        assertEquals(1, result.shots.size)
        assertEquals(0, result.shots[0].startFrame)
        assertEquals(0, result.shots[0].endFrame)
        assertEquals(listOf(0f), result.frameScores)
    }

    @Test
    fun `static identical frames produce zero cuts and one shot`() {
        val result = detect(List(8) { lumaFrame(16, 16, 128) })
        assertTrue(result.cuts.isEmpty())
        assertEquals(1, result.shots.size)
        assertEquals(0, result.shots[0].startFrame)
        assertEquals(7, result.shots[0].endFrame)
        assertTrue(result.frameScores.all { it == 0f })
    }

    @Test
    fun `single hard cut black to white is detected at the exact frame`() {
        val frames = List(6) { lumaFrame(16, 16, 0) } + List(6) { lumaFrame(16, 16, 255) }
        val result = detect(frames)
        assertEquals(1, result.cuts.size)
        val cut = result.cuts[0]
        assertEquals(CutType.HARD_CUT, cut.cutType)
        assertEquals(6, cut.frameIndex)
        assertEquals(6 * frameInterval, cut.timestampUs)
        assertEquals(2, result.shots.size)
        assertEquals(0 to 5, result.shots[0].startFrame to result.shots[0].endFrame)
        assertEquals(6 to 11, result.shots[1].startFrame to result.shots[1].endFrame)
        assertEquals(0L, result.shots[0].startTimestampUs)
        assertEquals(6 * frameInterval, result.shots[1].startTimestampUs)
    }

    @Test
    fun `multiple hard cuts separated by the cooldown are all detected`() {
        val frames =
            List(8) { lumaFrame(16, 16, 0) } +
                List(8) { lumaFrame(16, 16, 128) } +
                List(8) { lumaFrame(16, 16, 255) }
        val result = detect(frames)
        assertEquals(2, result.cuts.size)
        assertEquals(listOf(8, 16), result.cuts.map { it.frameIndex })
        assertTrue(result.cuts.all { it.cutType == CutType.HARD_CUT })
        assertEquals(3, result.shots.size)
    }

    @Test
    fun `spatial-only cut is detected by block means with zero histogram distance`() {
        fun splitFrame(flipped: Boolean): ByteArray {
            val width = 16
            val height = 16
            return ByteArray(width * height) { idx ->
                val x = idx % width
                val left = x < width / 2
                val dark = if (flipped) left else !left
                if (dark) 0 else 255.toByte()
            }
        }
        val frames =
            List(6) { splitFrame(flipped = false) } +
                List(6) { splitFrame(flipped = true) }
        val result = detect(frames)
        assertEquals(1, result.cuts.size)
        val cut = result.cuts[0]
        assertEquals(6, cut.frameIndex)
        assertEquals(0f, cut.histogramDistance)
        assertTrue(
            cut.blockLumaDistance > 0f,
            "block distance ${cut.blockLumaDistance}",
        )
    }

    @Test
    fun `smooth gradual drift stays below the adaptive threshold`() {
        val frames = (0 until 16).map { i -> gradientFrame(16, 16, offset = i * 4) }
        val result = detect(frames)
        assertTrue(
            result.cuts.isEmpty(),
            "cuts ${result.cuts}",
        )
        assertEquals(1, result.shots.size)
    }

    @Test
    fun `single frame flash is suppressed by lookahead`() {
        val frames =
            List(5) { lumaFrame(16, 16, 0) } +
                listOf(lumaFrame(16, 16, 255)) +
                List(5) { lumaFrame(16, 16, 0) }
        val result = detect(frames, config = SceneCutConfig(suppressFlashFrames = true, flashLookaheadFrames = 2))
        assertTrue(
            result.cuts.isEmpty(),
            "cuts ${result.cuts}",
        )
    }

    @Test
    fun `two frame flash burst is suppressed by lookahead`() {
        val frames =
            List(5) { lumaFrame(16, 16, 0) } +
                List(2) { lumaFrame(16, 16, 255) } +
                List(5) { lumaFrame(16, 16, 0) }
        val result = detect(frames, config = SceneCutConfig(suppressFlashFrames = true, flashLookaheadFrames = 2))
        assertTrue(
            result.cuts.isEmpty(),
            "cuts ${result.cuts}",
        )
    }

    @Test
    fun `flash is kept as a hard cut when suppression is disabled`() {
        val frames =
            List(5) { lumaFrame(16, 16, 0) } +
                listOf(lumaFrame(16, 16, 255)) +
                List(5) { lumaFrame(16, 16, 0) }
        val result = detect(frames, config = SceneCutConfig(suppressFlashFrames = false))
        assertEquals(1, result.cuts.size)
        assertEquals(CutType.HARD_CUT, result.cuts[0].cutType)
    }

    @Test
    fun `minimum shot duration suppresses a quick second cut`() {
        val shortShot =
            List(8) { lumaFrame(16, 16, 0) } +
                List(3) { lumaFrame(16, 16, 255) } +
                List(8) { lumaFrame(16, 16, 0) }
        val shortResult = detect(shortShot)
        assertEquals(listOf(8), shortResult.cuts.map { it.frameIndex })

        val longShot =
            List(8) { lumaFrame(16, 16, 0) } +
                List(8) { lumaFrame(16, 16, 255) } +
                List(8) { lumaFrame(16, 16, 0) }
        val longResult = detect(longShot)
        assertEquals(listOf(8, 16), longResult.cuts.map { it.frameIndex })
    }

    @Test
    fun `gradual cross dissolve emits a dissolve transition`() {
        val dark = ByteArray(16 * 16) { 0 }
        val bright = ByteArray(16 * 16) { ((it * 7) % 256).toByte() }
        // 12-step blend: a sustained run of sub-cut scores with large net change.
        val frames =
            listOf(dark) +
                (1..11).map { step ->
                    val t = step / 12f
                    ByteArray(16 * 16) { k -> ((bright[k].toInt() and 0xFF) * t).toInt().coerceIn(0, 255).toByte() }
                } + listOf(bright, bright)
        val result = detect(frames, config = SceneCutConfig(minShotDurationUs = 0L))
        val dissolve =
            requireNotNull(result.cuts.firstOrNull { it.cutType == CutType.DISSOLVE_TRANSITION }) {
                "no dissolve in ${result.cuts}"
            }
        assertTrue(
            dissolve.transitionStartFrame < dissolve.transitionEndFrame,
            "start ${dissolve.transitionStartFrame} < end ${dissolve.transitionEndFrame}",
        )
    }

    @Test
    fun `rgba and luma entrypoints agree on rec709 gray frames`() {
        val values = listOf(0, 64, 128, 192, 255, 128, 64, 32)
        val rgbaFrames =
            values.map { v ->
                ByteArray(16 * 16 * 4) { k ->
                    if (k % 4 == 3) 255.toByte() else v.toByte()
                }
            }
        val lumaFrames = values.map { v -> lumaFrame(16, 16, v) }
        val rgba = SceneCutDetector().detectRgba8888(rgbaFrames, 16, 16, frameIntervalUs = frameInterval)
        val luma = SceneCutDetector().detectLuma8(lumaFrames, 16, 16, frameIntervalUs = frameInterval)
        assertEquals(luma.frameCount, rgba.frameCount)
        assertEquals(luma.cuts.map { it.frameIndex }, rgba.cuts.map { it.frameIndex })
        luma.frameScores.zip(rgba.frameScores).forEach { (a, b) -> assertEquals(a, b, 1e-5f) }
    }

    @Test
    fun `padded row strides ignore padding bytes`() {
        val width = 8
        val height = 4
        val tight = gradientFrame(width, height, offset = 10)
        val padded = ByteArray((width + 5) * height) { 0x7F }
        for (y in 0 until height) {
            for (x in 0 until width) padded[y * (width + 5) + x] = tight[y * width + x]
        }
        val a = SceneCutDetector().detectLuma8(listOf(tight, tight), width, height, frameIntervalUs = frameInterval)
        val b =
            SceneCutDetector().detectLuma8(
                listOf(padded, padded),
                width,
                height,
                frameIntervalUs = frameInterval,
                rowStrideBytes =
                    width + 5,
            )
        assertEquals(a.frameScores, b.frameScores)

        val rgbaTight = ByteArray(width * height * 4) { (it * 3 % 256).toByte() }
        val rgbaPadded = ByteArray((width * 4 + 8) * height) { 0x11 }
        for (y in 0 until height) {
            for (x in 0 until width * 4) rgbaPadded[y * (width * 4 + 8) + x] = rgbaTight[y * width * 4 + x]
        }
        val c =
            SceneCutDetector().detectRgba8888(
                listOf(rgbaTight, rgbaTight),
                width,
                height,
                frameIntervalUs = frameInterval,
            )
        val d =
            SceneCutDetector().detectRgba8888(
                listOf(rgbaPadded, rgbaPadded),
                width,
                height,
                frameIntervalUs = frameInterval,
                rowStrideBytes = width * 4 + 8,
            )
        assertEquals(c.frameScores, d.frameScores)
    }

    @Test
    fun `streaming and batch entrypoints are identical`() {
        val frames = List(6) { lumaFrame(16, 16, it * 40) }
        val batch = SceneCutDetector().detectLuma8(frames, 16, 16, frameIntervalUs = frameInterval)
        val streaming = SceneCutDetector()
        frames.forEach { streaming.pushLuma8(it, 16, 16) }
        val pushed = streaming.finish(frameIntervalUs = frameInterval)
        assertEquals(batch, pushed)
    }

    @Test
    fun `reset clears accumulated frames`() {
        val detector = SceneCutDetector()
        detector.pushLuma8(lumaFrame(16, 16, 0), 16, 16)
        detector.pushLuma8(lumaFrame(16, 16, 255), 16, 16)
        detector.reset()
        detector.pushLuma8(lumaFrame(16, 16, 128), 16, 16)
        val result = detector.finish(frameIntervalUs = frameInterval)
        assertEquals(1, result.frameCount)
    }

    @Test
    fun `zero and negative dimensions are safe`() {
        val detector = SceneCutDetector()
        detector.pushRgba8888(ByteArray(0), 0, -2)
        detector.pushLuma8(ByteArray(0), -4, 0)
        val result = detector.finish(frameIntervalUs = frameInterval)
        assertEquals(2, result.frameCount)
        assertTrue(result.frameScores.all { it.isFinite() })
    }

    @Test
    fun `invalid strides yield zeroed descriptors`() {
        val detector = SceneCutDetector()
        detector.pushRgba8888(ByteArray(64), 8, 8, rowStrideBytes = 4)
        detector.pushLuma8(ByteArray(64), 8, 8, rowStrideBytes = 2)
        val result = detector.finish(frameIntervalUs = frameInterval)
        assertEquals(2, result.frameCount)
        assertEquals(0f, result.frameScores[1])
    }

    @Test
    fun `huge truncated buffers terminate in constant time`() {
        val detector = SceneCutDetector()
        detector.pushRgba8888(ByteArray(12), 10_000, 10_000)
        detector.pushLuma8(ByteArray(12), 10_000, 10_000)
        val result = detector.finish(frameIntervalUs = frameInterval)
        assertEquals(2, result.frameCount)
        assertTrue(result.frameScores.all { it.isFinite() })
    }

    @Test
    fun `adversarial config is sanitized`() {
        val config =
            SceneCutConfig(
                gridCols = 0,
                gridRows = -3,
                histogramBins = 0,
                sampleStride = 0,
                thresholdMultiplier = Float.NaN,
                minHardCutScore = Float.NEGATIVE_INFINITY,
                minShotDurationUs = -5L,
                dissolveThreshold = Float.NaN,
                dissolveMinFrames = 0,
            )
        val frames = List(6) { lumaFrame(16, 16, it * 30) }
        val result = detect(frames, config = config)
        assertEquals(6, result.frameCount)
        assertTrue(result.frameScores.all { it.isFinite() })
        result.cuts.forEach { cut ->
            assertTrue(cut.score.isFinite() && cut.histogramDistance.isFinite() && cut.blockLumaDistance.isFinite())
        }
    }

    @Test
    fun `cooperative cancellation throws`() {
        val detector = SceneCutDetector()
        detector.pushLuma8(lumaFrame(16, 16, 0), 16, 16)
        detector.pushLuma8(lumaFrame(16, 16, 255), 16, 16)
        assertFailsWith<CancellationException> { detector.finish(shouldCancel = { true }) }
        assertFailsWith<CancellationException> {
            SceneCutDetector().detectLuma8(listOf(lumaFrame(16, 16, 1)), 16, 16, shouldCancel = { true })
        }
    }

    @Test
    fun `repeated runs are deterministic`() {
        val frames = List(10) { i -> gradientFrame(16, 16, offset = (i / 3) * 50) }
        val first = detect(frames)
        val second = detect(frames)
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
    }

    @Test
    fun `short and non-monotonic timestamp lists are safe`() {
        val frames = List(4) { lumaFrame(16, 16, it * 60) }
        val shortList =
            SceneCutDetector().detectLuma8(
                frames,
                16,
                16,
                timestampsUs = listOf(1_000L),
                frameIntervalUs = frameInterval,
            )
        assertEquals(4, shortList.frameCount)
        val nonMonotonic =
            SceneCutDetector().detectLuma8(
                frames,
                16,
                16,
                timestampsUs = listOf(0L, 500L, 100L, 900L),
                frameIntervalUs = frameInterval,
            )
        val starts = nonMonotonic.shots.map { it.startTimestampUs }
        assertEquals(starts.sorted(), starts)
        nonMonotonic.shots.forEach { shot ->
            assertTrue(
                shot.endTimestampUs >= shot.startTimestampUs,
                "end ${shot.endTimestampUs} >= start ${shot.startTimestampUs}",
            )
        }
        assertTrue(abs(shortList.frameScores[2]) >= 0f)
    }
}
