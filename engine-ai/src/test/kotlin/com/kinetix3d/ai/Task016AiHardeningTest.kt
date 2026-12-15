package com.kinetix3d.ai

import com.kinetix3d.platform.api.NpuAiInferenceApiManager
import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** TASK-016 WS-B: numerical, memory and cancellation hardening for :engine-ai (16 pure-JVM tests). */
class Task016AiHardeningTest {
    private val sampler = VideoFrameSampler()
    private val lkTracker = PyramidalLkOpticalFlowTracker()
    private val planarTracker = PlanarHomographyTracker()

    private fun texture(
        x: Float,
        y: Float,
    ): Float {
        val v =
            127.5f +
                55f * sin(x * 0.13f + 1.7f) * cos(y * 0.11f - 0.4f) +
                35f * sin((x + y) * 0.045f + 0.3f) +
                25f * cos((x - y) * 0.07f + 2f) +
                18f * sin(x * 0.021f - y * 0.033f)
        return v.coerceIn(0f, 255f)
    }

    private fun lumaFrame(
        shiftX: Float = 0f,
        shiftY: Float = 0f,
    ): LumaFrameBuffer {
        val width = 160
        val height = 90
        val bytes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val sx = (x - shiftX).coerceIn(0f, (width - 1).toFloat())
                val sy = (y - shiftY).coerceIn(0f, (height - 1).toFloat())
                bytes[y * width + x] = texture(sx, sy).toInt().coerceIn(0, 255).toByte()
            }
        }
        return LumaFrameBuffer(width, height, bytes)
    }

    private fun blackFrame(): LumaFrameBuffer = LumaFrameBuffer(160, 90, ByteArray(160 * 90))

    private fun pointAt(
        px: Float,
        py: Float,
    ): TrackPoint = TrackPoint(px / 159f, py / 89f)

    private fun rgbFrame(
        width: Int,
        height: Int,
    ): RgbFrameBuffer {
        val bytes = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = (y * width + x) * 3
                val subject = x >= width / 4 && x < width * 3 / 4 && y >= height / 4 && y < height * 3 / 4
                bytes[offset] = (if (subject) 230 else 30 + x % 40).toByte()
                bytes[offset + 1] = (if (subject) 180 else 40 + y % 50).toByte()
                bytes[offset + 2] = (if (subject) 90 else 60 + (x + y) % 30).toByte()
            }
        }
        return RgbFrameBuffer(width, height, bytes)
    }

    private fun seedSources(): List<Pair<Float, Float>> {
        val points =
            mutableListOf(
                0.25f to 0.25f,
                0.75f to 0.25f,
                0.75f to 0.75f,
                0.25f to 0.75f,
            )
        for (v in floatArrayOf(0.25f, 0.5f, 0.75f)) {
            for (u in floatArrayOf(0.25f, 0.5f, 0.75f)) {
                points += (0.25f + 0.5f * u) to (0.25f + 0.5f * v)
            }
        }
        return points
    }

    private fun corruptedCorrespondences(corrupt: Set<Int>): List<PlanarHomographyTracker.Correspondence> {
        val truth = floatArrayOf(1.10f, 0.05f, 0.03f, -0.04f, 1.05f, 0.02f, 0.08f, -0.06f, 1f)
        return seedSources().mapIndexed { index, (x, y) ->
            val mapped = PlanarHomographyTracker.applyHomography(truth, x, y) ?: error("seed at infinity")
            val corrupted = index in corrupt
            PlanarHomographyTracker.Correspondence(
                srcX = x,
                srcY = y,
                dstX = if (corrupted) mapped.first + 0.12f else mapped.first,
                dstY = if (corrupted) mapped.second - 0.10f else mapped.second,
                confidence = 1f,
            )
        }
    }

    private fun assertRansacRecovers(corrupt: Set<Int>) {
        val fit =
            planarTracker.solveHomographyRansac(corruptedCorrespondences(corrupt))
                ?: error("RANSAC produced no fit for corrupt=$corrupt")
        val consensus = fit.second
        assertTrue(consensus.size >= 13 - corrupt.size, "consensus=${consensus.size}")
        for (pair in consensus) {
            val mapped = PlanarHomographyTracker.applyHomography(fit.first, pair.srcX, pair.srcY)
            assertTrue(mapped != null, "consensus point mapped to infinity")
            assertEquals(pair.dstX, mapped.first, 0.01f)
            assertEquals(pair.dstY, mapped.second, 0.01f)
        }
    }

    @Test
    fun ai01ArgbToLumaRespectsPackedWidthStrideWithoutRowSkew() {
        val width = 3
        val height = 2
        val argb =
            intArrayOf(
                0xFF000000.toInt(),
                0xFFFF0000.toInt(),
                0xFF00FF00.toInt(),
                0xFF0000FF.toInt(),
                0xFFFFFFFF.toInt(),
                0xFF808080.toInt(),
            )
        val luma = sampler.argbToLuma(argb, width, height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = argb[y * width + x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val expected = (0.299 * r + 0.587 * g + 0.114 * b).toInt().coerceIn(0, 255)
                assertEquals(expected, luma.lumaBytes[y * width + x].toInt() and 0xFF, "pixel ($x,$y)")
            }
        }
    }

    @Test
    fun ai01ArgbToRgbRespectsPackedWidthStrideAndWiderSourceStride() {
        val width = 2
        val height = 2
        val packed =
            intArrayOf(
                0xFF102030.toInt(),
                0xFF405060.toInt(),
                0xFF708090.toInt(),
                0xFFA0B0C0.toInt(),
            )
        val rgb = sampler.argbToRgb(packed, width, height)
        val expected =
            byteArrayOf(
                0x10,
                0x20,
                0x30,
                0x40,
                0x50,
                0x60,
                0x70,
                0x80.toByte(),
                0x90.toByte(),
                0xA0.toByte(),
                0xB0.toByte(),
                0xC0.toByte(),
            )
        assertContentEquals(expected, rgb.rgbBytes)
        val strided =
            intArrayOf(
                packed[0],
                packed[1],
                0x7F7F7F,
                0x7F7F7F,
                packed[2],
                packed[3],
                0x7F7F7F,
                0x7F7F7F,
            )
        val cropped = sampler.argbToRgb(strided, width, height, stride = 4)
        assertContentEquals(expected, cropped.rgbBytes)
    }

    @Test
    fun ai02BackendBridgeResolveBackendRethrowsCancellation() =
        runBlocking {
            val manager =
                object : NpuAiInferenceApiManager {
                    override suspend fun selectPreferredBackend(): PreferredNpuBackend =
                        throw CancellationException("probe cancelled")
                }
            val bridge = AiBackendBridge(npuManager = manager)
            val failure = assertFailsWith<CancellationException> { bridge.resolveBackend() }
            assertEquals("probe cancelled", failure.message)
        }

    @Test
    fun ai02BackendBridgeEstimateMatteRethrowsDelegateCancellation() =
        runBlocking {
            val delegate =
                object : AiModelDelegate {
                    override val modelId: String = "cancel-delegate"

                    override fun isAvailable(): Boolean = true

                    override suspend fun runMatte(
                        frame: RgbFrameBuffer,
                        backend: PreferredNpuBackend,
                    ): SubjectMatteResult? = throw CancellationException("matte cancelled")
                }
            val bridge = AiBackendBridge(neuralDelegate = delegate)
            val failure =
                assertFailsWith<CancellationException> {
                    bridge.estimateSubjectMatte(RgbFrameBuffer(8, 6, ByteArray(8 * 6 * 3)))
                }
            assertEquals("matte cancelled", failure.message)
        }

    @Test
    fun ai02OfflineSubjectMatteEngineHonoursCoroutineCancellationPromptly() =
        runBlocking {
            val engine = OfflineSubjectMatteEngine()
            val frame = rgbFrame(256, 144)
            var completed = 0
            val job =
                launch(Dispatchers.Default) {
                    repeat(1_000) {
                        engine.estimateMatte(frame, PreferredNpuBackend.XNNPACK_CPU)
                        completed++
                    }
                }
            delay(20)
            job.cancelAndJoin()
            assertTrue(job.isCancelled, "matte loop was not cancelled")
            assertTrue(completed < 1_000, "cancellation was ignored for all iterations: completed=$completed")
        }

    @Test
    fun ai02OfflineSubjectMatteEngineReusesGuidedScratchWithoutReallocation() =
        runBlocking {
            val engine = OfflineSubjectMatteEngine()
            val frame = rgbFrame(128, 72)
            engine.estimateMatte(frame, PreferredNpuBackend.XNNPACK_CPU)
            val allocationsAfterFirst = engine.guidedAllocCountForTest
            assertTrue(allocationsAfterFirst > 0, "first frame must grow the scratch: $allocationsAfterFirst")
            repeat(3) { engine.estimateMatte(frame, PreferredNpuBackend.XNNPACK_CPU) }
            assertEquals(allocationsAfterFirst, engine.guidedAllocCountForTest)
        }

    @Test
    fun ai02OfflineSubjectMatteMatchesFreshScratchAcrossReuseAndShrink() =
        runBlocking {
            val big = rgbFrame(256, 144)
            val small = rgbFrame(128, 72)
            val freshBig = OfflineSubjectMatteEngine().estimateMatte(big, PreferredNpuBackend.XNNPACK_CPU)
            val freshSmall = OfflineSubjectMatteEngine().estimateMatte(small, PreferredNpuBackend.XNNPACK_CPU)
            val reused = OfflineSubjectMatteEngine()
            val reusedBig = reused.estimateMatte(big, PreferredNpuBackend.XNNPACK_CPU)
            val reusedSmall = reused.estimateMatte(small, PreferredNpuBackend.XNNPACK_CPU)
            assertContentEquals(freshBig.alphaBytes, reusedBig.alphaBytes)
            assertContentEquals(freshSmall.alphaBytes, reusedSmall.alphaBytes)
            assertEquals(freshSmall.foregroundCoverage, reusedSmall.foregroundCoverage)
        }

    @Test
    fun ai03TrackerCarriesCurrPyramidForwardBuildingOnePyramidPerFrame() {
        val frames = listOf(lumaFrame(), lumaFrame(shiftX = 3f), lumaFrame(shiftX = 6f), lumaFrame(shiftX = 9f))
        lkTracker.trackSequence(frames, pointAt(60f, 40f))
        assertEquals(frames.size, lkTracker.pyramidsBuiltForTest)
        lkTracker.trackStep(frames[0], frames[1], listOf(pointAt(60f, 40f)))
        assertEquals(frames.size + 2, lkTracker.pyramidsBuiltForTest)
    }

    @Test
    fun ai03TrackerRecoversTargetPositionAfterFullFrameOcclusion() {
        val frames = listOf(lumaFrame(), blackFrame(), lumaFrame(shiftX = 6f, shiftY = 4f))
        val track = lkTracker.trackSequence(frames, pointAt(60f, 40f))
        assertEquals(3, track.samples.size)
        assertEquals(1, track.lostFrameCount)
        val recovered = track.samples[2]
        assertEquals(66f / 159f, recovered.x, 0.02f, "x=${recovered.x}")
        assertEquals(44f / 89f, recovered.y, 0.02f, "y=${recovered.y}")
        assertTrue(recovered.confidence >= PyramidalLkOpticalFlowTracker.LOW_CONFIDENCE)
    }

    @Test
    fun ai03TrackerRecoversAcrossMultiFrameBlackoutOcclusion() {
        val frames = listOf(lumaFrame(), blackFrame(), blackFrame(), lumaFrame(shiftX = 6f, shiftY = 4f))
        val track = lkTracker.trackSequence(frames, pointAt(60f, 40f))
        assertEquals(4, track.samples.size)
        assertEquals(2, track.lostFrameCount)
        val recovered = track.samples[3]
        assertEquals(66f / 159f, recovered.x, 0.02f, "x=${recovered.x}")
        assertEquals(44f / 89f, recovered.y, 0.02f, "y=${recovered.y}")
    }

    @Test
    fun ai05RansacResistsThreeCorruptedOutlierCorrespondences() {
        assertRansacRecovers(setOf(2, 7, 11))
    }

    @Test
    fun ai05RansacResistsFourCorruptedOutlierCorrespondences() {
        assertRansacRecovers(setOf(2, 7, 11, 12))
    }

    @Test
    fun ai05ProjectiveJacobianAcceptsPerspectiveForeshorteningWhereDet2x2IsSmall() {
        val h = floatArrayOf(0.22f, 0f, 0.35f, 0f, 0.22f, 0.35f, 0.25f, 0.25f, 1f)
        val det2x2 = h[0] * h[4] - h[1] * h[3]
        assertTrue(det2x2 < 0.05f, "det2x2=$det2x2")
        val jacDet = PlanarHomographyTracker.projectiveJacobianDet(h, 0.5f, 0.5f)
        assertTrue(jacDet.isFinite(), "jacDet=$jacDet")
        assertTrue(jacDet > 1e-4f, "jacDet=$jacDet")
    }

    @Test
    fun ai05ProjectiveJacobianRejectsReflectionAndSingularHomographies() {
        val reflection = floatArrayOf(-1f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 1f)
        val reflectionDet = PlanarHomographyTracker.projectiveJacobianDet(reflection, 0.5f, 0.5f)
        assertTrue(reflectionDet < 0f, "reflectionDet=$reflectionDet")
        val singular = floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f)
        val singularDet = PlanarHomographyTracker.projectiveJacobianDet(singular, 0.5f, 0.5f)
        assertTrue(!singularDet.isFinite() || singularDet <= 1e-4f, "singularDet=$singularDet")
        val atInfinity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 2f, 0f, -1f)
        assertTrue(
            PlanarHomographyTracker.projectiveJacobianDet(atInfinity, 0.5f, 0.5f).isNaN(),
            "point mapping to infinity must return NaN",
        )
    }

    @Test
    fun ai05TranslationFallbackHoldsPreviousConvexQuadWhenEdgeClampCollapsesQuad() {
        val edgeQuad = PlanarQuad(0.90f, 0.30f, 0.98f, 0.30f, 0.98f, 0.70f, 0.90f, 0.70f)
        assertTrue(PlanarHomographyTracker.isConvexPositive(edgeQuad))
        val active =
            listOf(
                PlanarHomographyTracker.Correspondence(0.90f, 0.30f, 1.05f, 0.32f, 1f),
                PlanarHomographyTracker.Correspondence(0.98f, 0.30f, 1.12f, 0.31f, 1f),
                PlanarHomographyTracker.Correspondence(0.98f, 0.70f, 1.10f, 0.68f, 1f),
                PlanarHomographyTracker.Correspondence(0.90f, 0.70f, 1.06f, 0.69f, 1f),
            )
        val sample = planarTracker.translationFallback(1_000L, edgeQuad, active, 0.9f)
        assertEquals(edgeQuad, sample.quad)
        assertEquals(0f, sample.confidence)
        assertContentEquals(PlanarHomographyTracker.identityHomography(), sample.homography3x3)
    }

    @Test
    fun ai05TrackSequenceStaysDeterministicAcrossRepeatedRuns() {
        val frames = listOf(lumaFrame(), lumaFrame(shiftX = 3f), lumaFrame(shiftX = 6f, shiftY = 2f))
        val times = listOf(0L, 33_333L, 66_666L)
        val quad = PlanarQuad(0.30f, 0.30f, 0.70f, 0.30f, 0.70f, 0.70f, 0.30f, 0.70f)
        val first = planarTracker.trackSequence(frames, quad, times)
        val second = planarTracker.trackSequence(frames, quad, times)
        assertEquals(first, second)
        assertTrue(first.all { it.confidence >= 0f && it.homography3x3.size == 9 })
    }
}
