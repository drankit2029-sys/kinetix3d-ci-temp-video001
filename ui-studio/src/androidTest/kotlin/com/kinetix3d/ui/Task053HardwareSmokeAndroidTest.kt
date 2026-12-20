package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.LutCubeCodec
import com.kinetix3d.model.LutDiagnosticCode
import com.kinetix3d.model.LutInterpolation
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.round

/**
 * TASK-053: Wave-053 hardware smoke (no Compose test rules, no UI-test framework).
 * Pure model checks for the .cube LUT codec, interpolation and security guards,
 * plus the SDK and PSS budgets.
 */
@RunWith(AndroidJUnit4::class)
class Task053HardwareSmokeAndroidTest {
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
                peakPssKb =
                    maxOf(peakPssKb, Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss)
                        .coerceAtLeast(1)
                if (peakPssKb !in 1 until PSS_LIMIT_KB) hasFailure = true
                val json =
                    JSONObject().put(
                        "status",
                        if (hasFailure ||
                            verifiedChecks.size < EXPECTED_CHECKS
                        ) {
                            "FAIL"
                        } else {
                            "PASS"
                        },
                    )
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(peakPssKb / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_053_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lut_3d_parse_and_roundtrip() {
        val entries = (0 until 8).joinToString("\r\n") { i -> "$i 0 0 # entry $i" }
        val raw = "\uFEFF# BOM + CRLF + comments\r\nTITLE \"Smoke\"\r\nLUT_3D_SIZE 2\r\n$entries\r\n"
        val parsed = LutCubeCodec.parse(raw)
        assertTrue("diagnostics ${parsed.diagnostics}", parsed.isValid)
        val lut = requireNotNull(parsed.lut)
        assertEquals(2, lut.size)
        val text = LutCubeCodec.toCubeString(lut)
        val again = LutCubeCodec.parse(text)
        assertTrue("round-trip ${again.diagnostics}", again.isValid)
        val roundTrip = requireNotNull(again.lut)
        assertEquals(lut.size, roundTrip.size)
        lut.table.zip(roundTrip.table).forEach { (a, b) -> assertTrue("$a vs $b", abs(a - b) <= 1e-5f) }
        verifiedChecks += "lut_3d_parse_and_roundtrip"
    }

    @Test
    fun lut_3d_tetrahedral_and_trilinear_identity() {
        val lut = LutCubeCodec.identity3D(9)
        for (interpolation in LutInterpolation.values()) {
            listOf(
                Triple(0f, 0f, 0f),
                Triple(1f, 1f, 1f),
                Triple(0.5f, 0.25f, 0.75f),
                Triple(0.125f, 0.875f, 0.375f),
            ).forEach { (r, g, b) ->
                val out = LutCubeCodec.evaluate(lut, r, g, b, interpolation = interpolation)
                assertTrue("$interpolation r ${out[0]} vs $r", abs(out[0] - r) <= 1e-5f)
                assertTrue("$interpolation g ${out[1]} vs $g", abs(out[1] - g) <= 1e-5f)
                assertTrue("$interpolation b ${out[2]} vs $b", abs(out[2] - b) <= 1e-5f)
            }
        }
        verifiedChecks += "lut_3d_tetrahedral_and_trilinear_identity"
    }

    @Test
    fun lut_security_oom_and_nan_guards() {
        val huge = LutCubeCodec.parse("LUT_3D_SIZE 512\n")
        assertNull(huge.lut)
        assertEquals(LutDiagnosticCode.SIZE_OUT_OF_RANGE, huge.diagnostics.first().code)
        val conflicting = LutCubeCodec.parse("LUT_1D_SIZE 4\nLUT_3D_SIZE 2\n")
        assertNull(conflicting.lut)
        assertTrue(conflicting.diagnostics.any { it.code == LutDiagnosticCode.CONFLICTING_LUT_TYPES })
        val identity = LutCubeCodec.identity3D(5)
        val nanOut = LutCubeCodec.evaluate(identity, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        assertTrue(nanOut.all { it.isFinite() })
        val badIntensity = LutCubeCodec.evaluate(identity, 0.5f, 0.5f, 0.5f, intensity = Float.NaN)
        assertTrue(badIntensity.all { it.isFinite() })
        verifiedChecks += "lut_security_oom_and_nan_guards"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val pss = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        assertTrue("pss $pss", pss in 1 until PSS_LIMIT_KB)
        assertTrue(Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private const val PSS_LIMIT_KB = 389120
        private const val EXPECTED_CHECKS = 4
        private var peakPssKb = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
