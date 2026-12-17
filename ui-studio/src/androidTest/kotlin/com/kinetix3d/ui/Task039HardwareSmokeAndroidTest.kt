package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.media.AudioDuckingEnvelope
import com.kinetix3d.media.AudioFadeMath
import com.kinetix3d.media.AudioTrackExtractorInputPolicy
import com.kinetix3d.media.FadeCurveType
import com.kinetix3d.platform.api.OtgPublishPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.round

/**
 * TASK-039 hardware smoke (SM-M366B SDK 37 and AVD): bounded null input-buffer slot policy,
 * OTG atomic publish cancellation propagation and NaN-safe fade/ducking math. No Compose or
 * UI-test framework is used here.
 */
@RunWith(AndroidJUnit4::class)
class Task039HardwareSmokeAndroidTest {
    @get:Rule
    val testWatcher: TestWatcher =
        object : TestWatcher() {
            override fun failed(
                e: Throwable,
                description: Description,
            ) {
                hasFailure = true
            }

            override fun finished(description: Description) {
                val pssKb = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
                peakPssKb = maxOf(peakPssKb, pssKb).coerceAtLeast(1)
                if (pssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val outDir = File(context.filesDir, "task039_out").apply { mkdirs() }
                val pass = !hasFailure && verifiedChecks.size >= EXPECTED_CHECKS && peakPssKb in 1 until PSS_LIMIT_KB
                val json =
                    JSONObject()
                        .put("status", if (pass) "PASS" else "FAIL")
                        .put("sdk_int", Build.VERSION.SDK_INT)
                        .put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                        .put("verified_checks", JSONArray(verifiedChecks.toList()))
                File(outDir, "task039_metrics.json").writeText(json.toString())
            }
        }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun audioExtractorSlotPolicyCapsNullInputs() {
        val policy = AudioTrackExtractorInputPolicy
        val cap = policy.MAX_NULL_INPUT_BUFFERS
        val reclaim = AudioTrackExtractorInputPolicy.InputBufferAction.RECLAIM_EMPTY
        val abort = AudioTrackExtractorInputPolicy.InputBufferAction.QUEUE_EOS_ABORT
        assertEquals(reclaim, policy.decideInputBufferAction(false, 0, 0))
        assertEquals(reclaim, policy.decideInputBufferAction(false, 0, cap - 1))
        assertEquals(abort, policy.decideInputBufferAction(false, 0, cap))
        assertEquals(0L, policy.sanitizePtsUs(-1L))
        assertEquals(0L, policy.sanitizePtsUs(Long.MIN_VALUE))
        assertEquals(1_234L, policy.sanitizePtsUs(1_234L))
        verifiedChecks += "audio_extractor_slot_policy_cap"
    }

    @Test
    fun otgPublishPolicyPropagatesCancellation() {
        val thrown =
            runCatching {
                runBlocking {
                    OtgPublishPolicy.writeAtomically(openStream = { ByteArrayOutputStream() }) {
                        throw CancellationException("export cancelled")
                    }
                }
            }.exceptionOrNull()
        assertTrue("CancellationException must propagate, got $thrown", thrown is CancellationException)
        val ioResult =
            runBlocking {
                OtgPublishPolicy.writeAtomically(openStream = { ByteArrayOutputStream() }) {
                    throw IOException("disk full")
                }
            }
        assertFalse(ioResult)
        verifiedChecks += "otg_publish_policy_cancellation"
    }

    @Test
    fun audioFadeAndDuckingMathStayNanSafe() {
        val nan = Float.NaN
        val gains =
            listOf(
                AudioFadeMath.fadeGainAt(0L, 0L, 0L, 0L),
                AudioFadeMath.fadeGainAt(100L, -5L, 10L, 10L),
                AudioFadeMath.fadeGainAt(250_000L, 1_000_000L, 500_000L, 500_000L),
                AudioFadeMath.fadeGainAt(500_000L, 1_000_000L, 500_000L, 500_000L, FadeCurveType.LINEAR),
                AudioFadeMath.dbToLinear(nan),
                AudioFadeMath.dbToLinear(Float.POSITIVE_INFINITY),
            )
        gains.forEach { gain -> assertTrue("gain $gain", gain.isFinite() && gain in 0f..1f) }
        val envelope =
            AudioDuckingEnvelope(
                thresholdLinear = nan,
                duckGainDb = Float.NEGATIVE_INFINITY,
                attackSeconds = nan,
                releaseSeconds = nan,
            )
        val applied = envelope.applyInPlace(FloatArray(64) { nan }, FloatArray(64) { 1f })
        assertTrue("ducking gain $applied", applied.isFinite() && applied in 0f..1f)
        assertTrue("current gain", envelope.currentGain().isFinite() && envelope.currentGain() in 0f..1f)
        verifiedChecks += "audio_fade_math_nan_safe"
    }

    private companion object {
        const val PSS_LIMIT_KB = 389120 // 380 MB
        const val EXPECTED_CHECKS = 3
        var hasFailure: Boolean = false
        val verifiedChecks: MutableSet<String> = linkedSetOf()
        var peakPssKb: Int = 0
    }
}
