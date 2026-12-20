package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.Easing
import com.kinetix3d.model.EasingCurveCodec
import com.kinetix3d.model.EasingCurveDiagnosticCode
import com.kinetix3d.model.Extrapolation
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.LottieTangent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task056HardwareSmokeAndroidTest {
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
                pss = maxOf(pss, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss).coerceAtLeast(1)
                if (pss !in 1 until 389120) hasFailure = true
                val j = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 4) "FAIL" else "PASS")
                j.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                j.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_056_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun parse(input: String): Easing =
        EasingCurveCodec.parseCssEasing(input).easing ?: error("failed to parse $input")

    @Test
    fun easing_css_and_lottie_roundtrip() {
        listOf("ease-in-out", "cubic-bezier(0.2, -0.5, 0.8, 1.4)", "spring(180, 18)", "step-end").forEach { parse(it) }
        val bezier = parse("cubic-bezier(0.2, -0.5, 0.8, 1.4)") as Easing.CubicBezier
        val (out, incoming) = EasingCurveCodec.toLottieTangents(bezier)
        assertEquals(bezier, EasingCurveCodec.fromLottieTangents(out, incoming).easing)
        val hold = EasingCurveCodec.toLottieTangents(parse("step-end"))
        assertEquals(LottieTangent(0f, 0f) to LottieTangent(0f, 0f), hold)
        assertEquals(
            Easing.CubicBezier(0f, 0f, 0f, 0f),
            EasingCurveCodec.fromLottieTangents(hold.first, hold.second).easing,
        )
        val spring = EasingCurveCodec.toLottieTangents(parse("spring(180, 18)"))
        assertEquals(LottieTangent(0.25f, 0.1f) to LottieTangent(0.25f, 1f), spring)
        assertEquals(
            Easing.CubicBezier(0.25f, 0.1f, 0.25f, 1f),
            EasingCurveCodec.fromLottieTangents(spring.first, spring.second).easing,
        )
        verifiedChecks += "easing_css_and_lottie_roundtrip"
    }

    @Test
    fun easing_curve_block_roundtrip() {
        val curve =
            KeyframeCurve(
                listOf(
                    Keyframe(0L, 0f, Easing.Linear),
                    Keyframe(250_000L, 1f, Easing.CubicBezier(0.42f, 0f, 0.58f, 1f)),
                    Keyframe(500_000L, 0.5f, Easing.Spring(180f, 18f)),
                    Keyframe(750_000L, 0.25f, Easing.Hold),
                ),
                Extrapolation.PING_PONG,
            )
        val exported = EasingCurveCodec.exportCurveBlock(curve)
        val parsed = EasingCurveCodec.parseCurveBlock(exported)
        assertTrue(parsed.diagnostics.toString(), parsed.isValid)
        assertEquals(curve, parsed.curve)
        verifiedChecks += "easing_curve_block_roundtrip"
    }

    @Test
    fun easing_codec_limits_and_guards() {
        val oversized = "x".repeat(EasingCurveCodec.MAX_INPUT_BYTES + 1)
        val tooLarge = EasingCurveCodec.parseCssEasing(oversized)
        assertEquals(EasingCurveDiagnosticCode.INPUT_TOO_LARGE, tooLarge.diagnostics.first().code)
        assertTrue(tooLarge.diagnostics.first().isFatal())
        val outOfRange = EasingCurveCodec.parseCssEasing("cubic-bezier(1.5, 0, 1, 1)")
        assertEquals(EasingCurveDiagnosticCode.BEZIER_X_OUT_OF_RANGE, outOfRange.diagnostics.first().code)
        verifiedChecks += "easing_codec_limits_and_guards"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue(info.totalPss in 1 until 389120)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
