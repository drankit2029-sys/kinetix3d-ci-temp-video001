package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.SvgPathCodec
import com.kinetix3d.model.SvgPathDiagnosticCode
import com.kinetix3d.model.SvgViewBox
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task055HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_055_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun svg_path_cubic_and_quad_roundtrip() {
        val d = "M 0 0 L 10 0 Q 15 5 20 0 T 30 0 C 32 2 34 4 36 6 S 38 8 40 10 Z"
        val parsed = SvgPathCodec.parseSvgPath(d, idPrefix = "hws", namePrefix = "HW")
        assertTrue(parsed.diagnostics.toString(), parsed.isValid)
        val shape = parsed.shapes.single()
        assertTrue(shape.closed)
        assertTrue(shape.vertices.all { it.x.isFinite() && it.y.isFinite() && it.inX.isFinite() && it.inY.isFinite() })
        val exported = SvgPathCodec.exportSvgPath(shape)
        assertTrue(exported.startsWith("M "))
        assertTrue(exported.endsWith("Z"))
        val reparsed = SvgPathCodec.parseSvgPath(exported)
        assertTrue(reparsed.diagnostics.toString(), reparsed.isValid)
        assertEquals(
            shape.vertices.size,
            reparsed.shapes
                .single()
                .vertices.size,
        )
        assertEquals(shape.closed, reparsed.shapes.single().closed)
        verifiedChecks += "svg_path_cubic_and_quad_roundtrip"
    }

    @Test
    fun svg_path_elliptical_arc_and_flags() {
        val compact = SvgPathCodec.parseSvgPath("M 0 0 a25,25 0 0150,0")
        assertTrue(compact.diagnostics.toString(), compact.isValid)
        val verts = compact.shapes.single().vertices
        assertTrue("segments ${verts.size - 1}", verts.size - 1 in 1..4)
        assertTrue("endpoint ${verts.last().x}", abs(verts.last().x - 50f) < 1e-2f)
        assertTrue("endpoint ${verts.last().y}", abs(verts.last().y) < 1e-2f)
        val scaled = SvgPathCodec.parseSvgPath("M 0 0 A 1 1 0 0 1 10 0")
        assertTrue(scaled.diagnostics.any { it.code == SvgPathDiagnosticCode.ARC_RADII_SCALED })
        assertTrue(
            abs(
                scaled.shapes
                    .single()
                    .vertices
                    .last()
                    .x - 10f,
            ) < 1e-2f,
        )
        val semicircle =
            SvgPathCodec
                .parseSvgPath("M 1 0 A 1 1 0 0 1 -1 0")
                .shapes
                .single()
                .vertices
        val p0 = semicircle[0]
        val p1 = semicircle[1]
        val p2 = semicircle[2]
        val mx = (p0.x + 3 * (p0.x + p0.outX) + 3 * (p2.x + p1.inX) + p2.x) / 8f
        val my = (p0.y + 3 * (p0.y + p0.outY) + 3 * (p2.y + p1.inY) + p2.y) / 8f
        assertTrue("midpoint radius ${hypot(mx, my)}", abs(hypot(mx, my) - 1f) < 1e-3f)
        verifiedChecks += "svg_path_elliptical_arc_and_flags"
    }

    @Test
    fun svg_path_byte_limit_and_viewbox() {
        val oversized = "M 0 0" + "x".repeat(SvgPathCodec.MAX_INPUT_BYTES)
        val tooLarge = SvgPathCodec.parseSvgPath(oversized)
        assertEquals(SvgPathDiagnosticCode.INPUT_TOO_LARGE, tooLarge.diagnostics.first().code)
        assertTrue(tooLarge.diagnostics.first().isFatal())
        val box = SvgViewBox(0f, 0f, 100f, 200f)
        val normalized = SvgPathCodec.parseSvgPath("M 10 20 L 60 120", viewBox = box)
        assertTrue(normalized.isValid)
        val verts = normalized.shapes.single().vertices
        assertTrue(verts.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals(0.1f, verts[0].x)
        assertEquals(0.6f, verts[1].x)
        val invalid = SvgPathCodec.parseSvgPath("M 0 0", viewBox = SvgViewBox(0f, 0f, 0f, 10f))
        assertEquals(SvgPathDiagnosticCode.INVALID_VIEWBOX, invalid.diagnostics.first().code)
        verifiedChecks += "svg_path_byte_limit_and_viewbox"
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
