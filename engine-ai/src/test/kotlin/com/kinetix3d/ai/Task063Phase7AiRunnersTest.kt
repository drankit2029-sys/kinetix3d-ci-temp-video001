package com.kinetix3d.ai

import com.kinetix3d.ai.ModelPackValidationError.ACTUAL_SIZE_MISMATCH
import com.kinetix3d.ai.ModelPackValidationError.INVALID_PACK_ID
import com.kinetix3d.ai.ModelPackValidationError.INVALID_SHA256_FORMAT
import com.kinetix3d.ai.ModelPackValidationError.SHA256_MISMATCH
import com.kinetix3d.ai.ModelPackValidationError.SIZE_OUT_OF_BOUNDS
import com.kinetix3d.ai.ModelPackValidationError.UNSAFE_FILE_NAME
import com.kinetix3d.ai.ModelPackValidationError.UNSUPPORTED_EXTENSION
import com.kinetix3d.ai.ModelPackValidationError.UNSUPPORTED_SCHEMA_VERSION
import com.kinetix3d.ai.ModelPackValidationResult.Invalid
import com.kinetix3d.ai.ModelPackValidationResult.Valid
import com.kinetix3d.model.SubtitleCue
import com.kinetix3d.model.SubtitleFormat
import com.kinetix3d.platform.api.NpuAiInferenceApiManager
import com.kinetix3d.platform.api.PreferredNpuBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val PAYLOAD: ByteArray = "offline model pack payload".toByteArray()

private typealias Sam2Block = (RgbFrameBuffer, List<Sam2PromptPoint>, PreferredNpuBackend) -> SubjectMatteResult?

private typealias DepthBlock = (RgbFrameBuffer, PreferredNpuBackend) -> DepthMapResult?

private typealias WhisperBlock = (MonoPcmBuffer, PreferredNpuBackend) -> WhisperCaptionResult?

private typealias RifeBlock = (RgbFrameBuffer, RgbFrameBuffer, Float, PreferredNpuBackend) -> RgbFrameBuffer?

class Task063Phase7AiRunnersTest {
    private fun packManifest(
        kind: AiModelKind = AiModelKind.SAM2,
        packId: String = "sam2-pack",
        fileName: String = "sam2.kmodel",
        sha256Hex: String = OfflineModelPackValidator.computeSha256Hex(PAYLOAD),
        sizeBytes: Long = PAYLOAD.size.toLong(),
        schemaVersion: Int = SCHEMA_VERSION,
        preferredBackend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
    ): AiModelPackManifest =
        AiModelPackManifest(packId, kind, fileName, sha256Hex, sizeBytes, schemaVersion, preferredBackend)

    private fun errorsOf(manifest: AiModelPackManifest): List<ModelPackValidationError> =
        (OfflineModelPackValidator.validateManifest(manifest) as Invalid).errors

    private fun boom(): Nothing = throw IllegalStateException("boom")

    private fun cancelNow(): Nothing = throw CancellationException("cancel")

    private fun frame(
        width: Int = 8,
        height: Int = 6,
        value: (Int, Int) -> Int = { x, y -> (x * 37 + y * 11) % 256 },
    ): RgbFrameBuffer {
        val bytes = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = (y * width + x) * 3
                bytes[offset] = value(x, y).toByte()
                bytes[offset + 1] = value(x, y).toByte()
                bytes[offset + 2] = value(x, y).toByte()
            }
        }
        return RgbFrameBuffer(width, height, bytes)
    }

    private fun matte(
        width: Int = 8,
        height: Int = 6,
        backend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
        coverage: Float = 0.5f,
    ): SubjectMatteResult =
        SubjectMatteResult(width, height, ByteArray(width * height) { 200.toByte() }, backend, coverage)

    private fun depthMap(
        width: Int = 8,
        height: Int = 6,
        backend: PreferredNpuBackend = PreferredNpuBackend.XNNPACK_CPU,
        value: Float = 0.5f,
    ): DepthMapResult = DepthMapResult(width, height, FloatArray(width * height) { value }, backend, null)

    private class FakeNpu(
        private val backend: PreferredNpuBackend = PreferredNpuBackend.QNN_HTP,
        private val failure: Exception? = null,
    ) : NpuAiInferenceApiManager {
        override suspend fun selectPreferredBackend(): PreferredNpuBackend {
            failure?.let { throw it }
            return backend
        }
    }

    private fun sam2Delegate(block: Sam2Block): Sam2Delegate =
        object : Sam2Delegate {
            override suspend fun segment(
                frame: RgbFrameBuffer,
                prompts: List<Sam2PromptPoint>,
                backend: PreferredNpuBackend,
            ): SubjectMatteResult? = block(frame, prompts, backend)
        }

    private fun depthDelegate(block: DepthBlock): DepthDelegate =
        object : DepthDelegate {
            override suspend fun estimateDepth(
                frame: RgbFrameBuffer,
                backend: PreferredNpuBackend,
            ): DepthMapResult? = block(frame, backend)
        }

    private fun whisperDelegate(block: WhisperBlock): WhisperDelegate =
        object : WhisperDelegate {
            override suspend fun transcribe(
                audio: MonoPcmBuffer,
                backend: PreferredNpuBackend,
            ): WhisperCaptionResult? = block(audio, backend)
        }

    private fun rifeDelegate(block: RifeBlock): RifeDelegate =
        object : RifeDelegate {
            override suspend fun interpolate(
                frameA: RgbFrameBuffer,
                frameB: RgbFrameBuffer,
                t: Float,
                backend: PreferredNpuBackend,
            ): RgbFrameBuffer? = block(frameA, frameB, t, backend)
        }

    // ---- Model pack validation & registry ---------------------------------

    @Test
    fun manifest_valid_sam2_kmodel_passes() {
        val manifest = packManifest()
        assertEquals(Valid(manifest), OfflineModelPackValidator.validateManifest(manifest))
    }

    @Test
    fun manifest_valid_whisper_tflite_passes() {
        val manifest = packManifest(kind = AiModelKind.WHISPER, fileName = "whisper.tflite")
        assertTrue(OfflineModelPackValidator.validateManifest(manifest) is Valid)
    }

    @Test
    fun manifest_rejects_blank_and_illegal_pack_id() {
        for (packId in listOf("", "-dash", "pack id", "a".repeat(65))) {
            assertTrue(errorsOf(packManifest(packId = packId)).contains(INVALID_PACK_ID))
        }
    }

    @Test
    fun manifest_rejects_path_traversal_and_separators() {
        for (name in listOf("../evil.kmodel", "sub/evil.kmodel", "sub\\evil.kmodel", "sam2..kmodel")) {
            assertTrue(errorsOf(packManifest(fileName = name)).contains(UNSAFE_FILE_NAME))
        }
        assertTrue(errorsOf(packManifest(packId = "pack..id")).contains(INVALID_PACK_ID))
    }

    @Test
    fun manifest_rejects_nul_and_control_chars() {
        for (name in listOf("sam2\u0000.kmodel", "sam2\n.kmodel", "sam2\u007f.kmodel", "sam2\u0085.kmodel")) {
            assertTrue(errorsOf(packManifest(fileName = name)).contains(UNSAFE_FILE_NAME))
        }
    }

    @Test
    fun manifest_rejects_unsupported_extension() {
        assertTrue(errorsOf(packManifest(fileName = "sam2.onnx")).contains(UNSUPPORTED_EXTENSION))
        assertTrue(errorsOf(packManifest(fileName = ".kmodel")).contains(UNSAFE_FILE_NAME))
        assertTrue(OfflineModelPackValidator.validateManifest(packManifest(fileName = "SAM2.KMODEL")) is Valid)
    }

    @Test
    fun manifest_rejects_non_lowercase_or_short_sha256() {
        val upper = OfflineModelPackValidator.computeSha256Hex(PAYLOAD).uppercase()
        for (sha in listOf(upper, "abc123")) {
            assertTrue(errorsOf(packManifest(sha256Hex = sha)).contains(INVALID_SHA256_FORMAT))
        }
    }

    @Test
    fun manifest_rejects_zero_negative_and_oversized_bytes() {
        for (size in listOf(0L, -1L, MAX_MODEL_PACK_BYTES + 1L)) {
            assertTrue(errorsOf(packManifest(sizeBytes = size)).contains(SIZE_OUT_OF_BOUNDS))
        }
    }

    @Test
    fun manifest_rejects_unsupported_schema_version() {
        val bad = packManifest(schemaVersion = SCHEMA_VERSION + 1)
        assertTrue(errorsOf(bad).contains(UNSUPPORTED_SCHEMA_VERSION))
    }

    @Test
    fun verify_stream_and_bytes_accept_matching_sha256_and_reject_mismatch_or_size() {
        val manifest = packManifest()
        assertTrue(OfflineModelPackValidator.verifyBytes(manifest, PAYLOAD) is Valid)
        assertTrue(OfflineModelPackValidator.verifyStream(manifest, PAYLOAD.inputStream()) is Valid)
        val otherSha = OfflineModelPackValidator.computeSha256Hex(byteArrayOf(9))
        val mismatch = OfflineModelPackValidator.verifyBytes(manifest.copy(sha256Hex = otherSha), PAYLOAD) as Invalid
        assertTrue(mismatch.errors.contains(SHA256_MISMATCH))
        for (size in listOf(PAYLOAD.size + 1L, PAYLOAD.size - 1L)) {
            val result = OfflineModelPackValidator.verifyBytes(manifest.copy(sizeBytes = size), PAYLOAD) as Invalid
            assertTrue(result.errors.contains(ACTUAL_SIZE_MISMATCH))
        }
    }

    @Test
    fun registry_install_stream_replace_remove_and_snapshot_isolation() {
        val registry = OfflineModelPackRegistry()
        val before = registry.snapshot()
        val first = packManifest(preferredBackend = PreferredNpuBackend.QNN_HTP)
        assertTrue(registry.installOrReplace(first, "/packs/a.kmodel", 100L, PAYLOAD) is Valid)
        assertEquals(ModelPackStatus.INSTALLED, registry.statusOf(AiModelKind.SAM2))
        assertEquals(PreferredNpuBackend.QNN_HTP, registry.get(AiModelKind.SAM2)?.activeBackend)
        assertEquals(0, before.size)
        val second = first.copy(packId = "sam2-pack-b")
        assertTrue(registry.installOrReplaceStream(second, "/packs/b.kmodel", 200L, PAYLOAD.inputStream()) is Valid)
        assertEquals("sam2-pack-b", registry.get(AiModelKind.SAM2)?.manifest?.packId)
        val snapshot = registry.snapshot()
        assertTrue(registry.remove(AiModelKind.SAM2))
        assertFalse(registry.remove(AiModelKind.SAM2))
        assertEquals(1, snapshot.size)
        assertEquals(ModelPackStatus.NOT_INSTALLED, registry.statusOf(AiModelKind.SAM2))
    }

    @Test
    fun registry_rejects_invalid_or_unsafe_local_path_without_mutating_existing_valid_pack() {
        val registry = OfflineModelPackRegistry()
        val manifest = packManifest()
        assertTrue(registry.installOrReplace(manifest, "/packs/a.kmodel", 1L, PAYLOAD) is Valid)
        for (path in listOf("", "/packs/../escape.kmodel", "/packs/\u0000.kmodel", "./.\u0000..")) {
            val result = registry.installOrReplace(manifest, path, 2L, PAYLOAD) as Invalid
            assertTrue(result.errors.contains(UNSAFE_FILE_NAME))
        }
        val unreadable =
            object : InputStream() {
                override fun read(): Int = error("must not read")
            }
        val badManifest = manifest.copy(sha256Hex = "not-a-sha")
        val preStream = registry.installOrReplaceStream(badManifest, "/packs/b.kmodel", 3L, unreadable) as Invalid
        assertTrue(preStream.errors.contains(INVALID_SHA256_FORMAT))
        val tampered = registry.installOrReplace(manifest, "/packs/b.kmodel", 4L, byteArrayOf(1)) as Invalid
        assertTrue(tampered.errors.contains(ACTUAL_SIZE_MISMATCH))
        assertEquals("/packs/a.kmodel", registry.get(AiModelKind.SAM2)?.localPath)
    }

    // ---- SAM2 runner ------------------------------------------------------

    @Test
    fun sam2_prompt_validation_rejects_nan_and_out_of_range() {
        for (bad in listOf(Float.NaN, -0.01f, 1.01f, Float.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { Sam2PromptPoint(bad, 0.5f, true) }
            assertFailsWith<IllegalArgumentException> { Sam2PromptPoint(0.5f, bad, false) }
        }
        assertTrue(Sam2PromptPoint(0f, 1f, true).isForeground)
    }

    @Test
    fun sam2_rejects_more_than_32_prompts() =
        runBlocking {
            val runner = Sam2SegmentationRunner()
            val tooMany = List(Sam2SegmentationRunner.MAX_SAM2_PROMPTS + 1) { Sam2PromptPoint(0.5f, 0.5f, true) }
            assertFailsWith<IllegalArgumentException> { runner.segment(frame(), tooMany) }
            val allowed = tooMany.take(Sam2SegmentationRunner.MAX_SAM2_PROMPTS)
            assertEquals(8, runner.segment(frame(), allowed).matte.width)
        }

    @Test
    fun sam2_cpu_fallback_is_deterministic_with_prompts() =
        runBlocking {
            val runner = Sam2SegmentationRunner()
            val prompts = listOf(Sam2PromptPoint(0.2f, 0.2f, true), Sam2PromptPoint(0.9f, 0.9f, false))
            val first = runner.segment(frame(), prompts)
            assertEquals(first.matte, runner.segment(frame(), prompts).matte)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, first.usedBackend)
            assertEquals("delegate_unavailable", first.fallbackReason)
            assertTrue(first.matte.foregroundCoverage.isFinite() && first.matte.foregroundCoverage in 0f..1f)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, runner.segment(frame(), emptyList()).matte.backendUsed)
        }

    @Test
    fun sam2_delegate_success_and_error_fallback_record_reason() =
        runBlocking {
            val input = frame()
            val okDelegate = sam2Delegate { _, _, _ -> matte(backend = PreferredNpuBackend.QNN_HTP) }
            val okRunner = Sam2SegmentationRunner(npuManager = FakeNpu(), delegate = okDelegate)
            val success = okRunner.segment(input, emptyList())
            assertNull(success.fallbackReason)
            assertEquals(PreferredNpuBackend.QNN_HTP, success.usedBackend)
            val failing = Sam2SegmentationRunner(delegate = sam2Delegate { _, _, _ -> boom() })
            val failed = failing.segment(input, emptyList())
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, failed.usedBackend)
            assertEquals("delegate_error: IllegalStateException", failed.fallbackReason)
            val wrongSize = Sam2SegmentationRunner(delegate = sam2Delegate { _, _, _ -> matte(width = 7) })
            assertEquals("delegate_invalid_output", wrongSize.segment(input, emptyList()).fallbackReason)
            val nullDelegate = Sam2SegmentationRunner(delegate = sam2Delegate { _, _, _ -> null })
            assertEquals("delegate_returned_null", nullDelegate.segment(input, emptyList()).fallbackReason)
        }

    @Test
    fun sam2_rethrows_cancellation_exception() =
        runBlocking {
            val cancelling = sam2Delegate { _, _, _ -> cancelNow() }
            val runner = Sam2SegmentationRunner(delegate = cancelling)
            val error = assertFailsWith<CancellationException> { runner.segment(frame(), emptyList()) }
            assertEquals("cancel", error.message)
        }

    // ---- DepthAnythingV2 runner -------------------------------------------

    @Test
    fun depth_cpu_fallback_outputs_finite_01_values() =
        runBlocking {
            val runner = DepthAnythingV2Runner()
            val result = runner.estimateDepth(frame())
            assertEquals(8, result.width)
            assertEquals(6, result.height)
            assertEquals(48, result.depth01.size)
            assertTrue(result.depth01.all { it.isFinite() && it in 0f..1f })
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, result.usedBackend)
            assertEquals("delegate_unavailable", result.fallbackReason)
        }

    @Test
    fun depth_cpu_fallback_is_deterministic_across_runs() =
        runBlocking {
            val runner = DepthAnythingV2Runner()
            val first = runner.estimateDepth(frame())
            val second = runner.estimateDepth(frame())
            assertEquals(first, second)
            assertTrue(first.depth01.contentEquals(second.depth01))
        }

    @Test
    fun depth_edge_and_vertical_prior_affect_depth_map() =
        runBlocking {
            val runner = DepthAnythingV2Runner()
            val flat = runner.estimateDepth(frame { _, _ -> 128 })
            assertTrue(flat.depth01[0] < flat.depth01[(6 - 1) * 8])
            val edge = runner.estimateDepth(frame { x, _ -> if (x < 4) 0 else 255 })
            assertTrue(edge.depth01[3 * 8 + 4] > flat.depth01[3 * 8 + 4])
        }

    @Test
    fun depth_delegate_success_and_error_fallback_record_reason() =
        runBlocking {
            val input = frame()
            val npu = FakeNpu(PreferredNpuBackend.TENSOR_TPU)
            val okDelegate = depthDelegate { _, _ -> depthMap(backend = PreferredNpuBackend.TENSOR_TPU) }
            val okRunner = DepthAnythingV2Runner(npuManager = npu, delegate = okDelegate)
            assertEquals(PreferredNpuBackend.TENSOR_TPU, okRunner.estimateDepth(input).usedBackend)
            val failing = DepthAnythingV2Runner(delegate = depthDelegate { _, _ -> boom() })
            val failed = failing.estimateDepth(input)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, failed.usedBackend)
            assertEquals("delegate_error: IllegalStateException", failed.fallbackReason)
            val nanRunner = DepthAnythingV2Runner(delegate = depthDelegate { _, _ -> depthMap(value = Float.NaN) })
            assertEquals("delegate_error: IllegalArgumentException", nanRunner.estimateDepth(input).fallbackReason)
            val wrongSize = DepthAnythingV2Runner(delegate = depthDelegate { _, _ -> depthMap(width = 7) })
            assertEquals("delegate_invalid_output", wrongSize.estimateDepth(input).fallbackReason)
        }

    @Test
    fun depth_rethrows_cancellation_exception() =
        runBlocking {
            val cancelling = depthDelegate { _, _ -> cancelNow() }
            val runner = DepthAnythingV2Runner(delegate = cancelling)
            val error = assertFailsWith<CancellationException> { runner.estimateDepth(frame()) }
            assertEquals("cancel", error.message)
        }

    // ---- Whisper runner ---------------------------------------------------

    @Test
    fun whisper_pcm_buffer_rejects_invalid_rate_and_oversized_samples() {
        assertFailsWith<IllegalArgumentException> { MonoPcmBuffer(7_999, FloatArray(0)) }
        assertFailsWith<IllegalArgumentException> { MonoPcmBuffer(48_001, FloatArray(0)) }
        assertFailsWith<IllegalArgumentException> {
            MonoPcmBuffer(16_000, FloatArray(MonoPcmBuffer.MAX_WHISPER_SAMPLES + 1))
        }
        assertEquals(48_000, MonoPcmBuffer(48_000, FloatArray(0)).sampleRateHz)
    }

    @Test
    fun whisper_silent_and_empty_audio_emit_no_segments() =
        runBlocking {
            val runner = WhisperCaptionRunner()
            assertTrue(runner.transcribe(MonoPcmBuffer(16_000, FloatArray(0))).segments.isEmpty())
            assertTrue(runner.transcribe(MonoPcmBuffer(16_000, FloatArray(16_000))).segments.isEmpty())
            assertTrue(runner.transcribe(MonoPcmBuffer(16_000, FloatArray(4_000) { Float.NaN })).segments.isEmpty())
            assertEquals("delegate_unavailable", runner.transcribe(MonoPcmBuffer(16_000, FloatArray(0))).fallbackReason)
        }

    @Test
    fun whisper_vad_emits_non_overlapping_segments_and_maps_to_subtitle_cue() =
        runBlocking {
            val samples = FloatArray(16_000)
            for (i in 3_200 until 9_600) samples[i] = if ((i / 40) % 2 == 0) 0.5f else -0.5f
            val runner = WhisperCaptionRunner()
            val result = runner.transcribe(MonoPcmBuffer(16_000, samples))
            val segment = result.segments.single()
            assertTrue(segment.startUs >= 0L && segment.startUs < segment.endUs)
            assertTrue(segment.confidence in 0f..1f)
            assertEquals(SubtitleCue(3, segment.startUs, segment.endUs, segment.text), segment.toSubtitleCue(3))
            val track = result.toSubtitleTrack()
            assertEquals(SubtitleFormat.WEBVTT, track.format)
            assertEquals(listOf(1), track.cues.map { it.index })
            assertTrue(result.segments.zipWithNext().all { (a, b) -> a.endUs <= b.startUs })
        }

    @Test
    fun whisper_delegate_success_and_error_fallback_record_reason() =
        runBlocking {
            val audio = MonoPcmBuffer(16_000, FloatArray(0))
            val segment = WhisperCaptionSegment(0L, 10_000L, "hello", 0.9f)
            val result = WhisperCaptionResult(listOf(segment), PreferredNpuBackend.OPENCL_GPU, null)
            val npu = FakeNpu(PreferredNpuBackend.OPENCL_GPU)
            val okRunner = WhisperCaptionRunner(npuManager = npu, delegate = whisperDelegate { _, _ -> result })
            assertEquals(result, okRunner.transcribe(audio))
            val overlapping = listOf(segment, WhisperCaptionSegment(5_000L, 15_000L, "overlap", 0.5f))
            val badDelegate = whisperDelegate { _, _ -> result.copy(segments = overlapping) }
            val badRunner = WhisperCaptionRunner(delegate = badDelegate)
            assertEquals("delegate_invalid_output", badRunner.transcribe(audio).fallbackReason)
            val failing = WhisperCaptionRunner(delegate = whisperDelegate { _, _ -> boom() })
            assertEquals("delegate_error: IllegalStateException", failing.transcribe(audio).fallbackReason)
        }

    @Test
    fun whisper_rethrows_cancellation_exception() =
        runBlocking {
            val cancelling = whisperDelegate { _, _ -> cancelNow() }
            val runner = WhisperCaptionRunner(delegate = cancelling)
            val silent = MonoPcmBuffer(16_000, FloatArray(0))
            val error = assertFailsWith<CancellationException> { runner.transcribe(silent) }
            assertEquals("cancel", error.message)
        }

    // ---- RIFE runner ------------------------------------------------------

    @Test
    fun rife_rejects_dimension_mismatch_and_non_finite_t() =
        runBlocking {
            val runner = RifeSlowMoRunner()
            val a = frame()
            assertFailsWith<IllegalArgumentException> { runner.interpolate(a, frame(width = 7), 0.5f) }
            for (bad in listOf(Float.NaN, -0.1f, 1.1f, Float.POSITIVE_INFINITY)) {
                assertFailsWith<IllegalArgumentException> { runner.interpolate(a, frame(), bad) }
            }
        }

    @Test
    fun rife_t0_and_t1_return_exact_endpoint_frames() =
        runBlocking {
            val runner = RifeSlowMoRunner()
            val a = frame { x, _ -> x * 10 }
            val b = frame { _, y -> 200 - y }
            val atZero = runner.interpolate(a, b, 0f)
            assertTrue(atZero.frame.rgbBytes.contentEquals(a.rgbBytes))
            val atOne = runner.interpolate(a, b, 1f)
            assertTrue(atOne.frame.rgbBytes.contentEquals(b.rgbBytes))
        }

    @Test
    fun rife_midpoint_blend_is_deterministic_and_bounded() =
        runBlocking {
            val runner = RifeSlowMoRunner()
            val a = frame { x, y -> x * 30 + y }
            val b = frame { x, y -> 255 - x * 20 - y }
            val first = runner.interpolate(a, b, 0.5f)
            val second = runner.interpolate(a, b, 0.5f)
            assertTrue(first.frame.rgbBytes.contentEquals(second.frame.rgbBytes))
            assertEquals(0.5f, first.t)
            for (i in first.frame.rgbBytes.indices) {
                val av = a.rgbBytes[i].toInt() and 0xFF
                val bv = b.rgbBytes[i].toInt() and 0xFF
                val blended = first.frame.rgbBytes[i].toInt() and 0xFF
                assertTrue(blended in minOf(av, bv)..maxOf(av, bv))
            }
        }

    @Test
    fun rife_delegate_success_and_error_fallback_record_reason() =
        runBlocking {
            val a = frame()
            val b = frame { _, _ -> 200 }
            val okRunner = RifeSlowMoRunner(npuManager = FakeNpu(), delegate = rifeDelegate { _, _, _, _ -> a })
            assertNull(okRunner.interpolate(a, b, 0.25f).fallbackReason)
            val wrong = RifeSlowMoRunner(delegate = rifeDelegate { _, _, _, _ -> frame(width = 7) })
            assertEquals("delegate_invalid_output", wrong.interpolate(a, b, 0.5f).fallbackReason)
            val failing = RifeSlowMoRunner(delegate = rifeDelegate { _, _, _, _ -> boom() })
            val failed = failing.interpolate(a, b, 0.5f)
            assertEquals(PreferredNpuBackend.XNNPACK_CPU, failed.usedBackend)
            assertEquals("delegate_error: IllegalStateException", failed.fallbackReason)
        }

    @Test
    fun rife_rethrows_cancellation_exception() =
        runBlocking {
            val cancelling = rifeDelegate { _, _, _, _ -> cancelNow() }
            val runner = RifeSlowMoRunner(delegate = cancelling)
            val error = assertFailsWith<CancellationException> { runner.interpolate(frame(), frame(), 0.5f) }
            assertEquals("cancel", error.message)
        }
}
