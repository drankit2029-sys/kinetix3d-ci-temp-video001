package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.BuiltInTransitions
import com.kinetix3d.model.PresetBundleCodec
import com.kinetix3d.model.StarterTemplateCatalog
import com.kinetix3d.render.scopes.VideoScopeAnalyzer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * TASK-049 WS-2: Wave-049 hardware smoke (no Compose test rules, no UI-test framework).
 * Pure-JVM-deterministic checks for scopes, preset codec and the starter catalog
 * plus the platform/PSS budgets.
 */
@RunWith(AndroidJUnit4::class)
class Task049HardwareSmokeAndroidTest {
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
                val json = JSONObject().put("status", if (hasFailure || verifiedChecks.size < 5) "FAIL" else "PASS")
                json.put("sdk_int", Build.VERSION.SDK_INT).put("pss_mb", round(pss / 1024.0 * 10.0) / 10.0)
                json.put("verified_checks", JSONArray(verifiedChecks.toList()))
                val dir = ctx.filesDir.resolve("wave_049_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(json.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun video_scopes_are_deterministic_and_finite() {
        val width = 32
        val height = 16
        val rgba = ByteArray(width * height * 4)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = (y * width + x) * 4
                rgba[i] = (x * 8).toByte()
                rgba[i + 1] = (y * 16).toByte()
                rgba[i + 2] = ((x + y) * 4).toByte()
                rgba[i + 3] = 255.toByte()
            }
        }
        val frame1 = VideoScopeAnalyzer.analyzeRgba8888(rgba, width, height)
        val frame2 = VideoScopeAnalyzer.analyzeRgba8888(rgba, width, height)
        assertTrue("frames differ", frame1 == frame2)
        assertTrue("no samples", frame1.sampledPixelCount > 0)
        assertTrue(
            "null scope",
            frame1.histogram != null && frame1.waveform != null && frame1.parade != null && frame1.vectorscope != null,
        )
        val arrays =
            listOf(
                frame1.histogram!!.lumaNormalized,
                frame1.waveform!!.density,
                frame1.parade!!.rDensity,
                frame1.parade!!.gDensity,
                frame1.parade!!.bDensity,
                frame1.vectorscope!!.density,
            )
        arrays.forEach { array -> array.forEach { assertTrue("non-finite $it", it.isFinite()) } }
        assertTrue("non-finite mean", frame1.histogram!!.meanLuma.isFinite())
        verifiedChecks += "video_scopes_are_deterministic_and_finite"
    }

    @Test
    fun preset_bundle_codec_round_trips() {
        val original = BuiltInTransitions.all.first()
        val decoded = PresetBundleCodec.decode(PresetBundleCodec.encode(original)).getOrThrow()
        assertTrue("round-trip mismatch", decoded == original)
        verifiedChecks += "preset_bundle_codec_round_trips"
    }

    @Test
    fun starter_template_catalog_coverage() {
        val all = StarterTemplateCatalog.ALL
        assertTrue("catalog size ${all.size}", all.size == 6)
        val aspects = all.map { it.aspectLabel }.toSet()
        assertTrue("aspects $aspects", aspects.containsAll(setOf("9:16", "16:9", "1:1")))
        verifiedChecks += "starter_template_catalog_coverage"
    }

    @Test
    fun platform_sdk_check() {
        // Sweep-248: >= 26 on the emulator runner; == 37 on the physical SM-M366B.
        assertTrue("SDK ${Build.VERSION.SDK_INT}", Build.VERSION.SDK_INT >= 26)
        verifiedChecks += "platform_sdk_check"
    }

    @Test
    fun hw_smoke_pss_within_budget() {
        val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        assertTrue("PSS ${info.totalPss} KB outside (0, 380 MB)", info.totalPss in 1 until 389120)
        verifiedChecks += "hw_smoke_pss_within_budget"
    }

    private companion object {
        private var pss = 0
        private var hasFailure = false
        private val verifiedChecks = linkedSetOf<String>()
    }
}
