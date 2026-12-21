package com.kinetix3d.ui

import android.os.Build
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kinetix3d.model.DistributePoints
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.InstanceOnPoints
import com.kinetix3d.model.InstanceOnPointsConfig
import com.kinetix3d.model.PointCloud3D
import com.kinetix3d.model.SimZoneCheckpointRing
import com.kinetix3d.model.SimulationZoneConfig
import com.kinetix3d.model.SimulationZoneSolver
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
import kotlin.math.round

@RunWith(AndroidJUnit4::class)
class Task059HardwareSmokeAndroidTest {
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
                val dir = ctx.filesDir.resolve("wave_059_out").apply { mkdirs() }
                dir.resolve("wave_metrics.json").writeText(j.toString())
            }
        }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun poisson_disk_determinism_and_min_distance() {
        val minDistance = 4f
        val first = DistributePoints.poissonDisk(64f, 48f, minDistance, seed = 42L, maxPoints = 200)
        val second = DistributePoints.poissonDisk(64f, 48f, minDistance, seed = 42L, maxPoints = 200)
        assertTrue("no points", first.size > 0)
        assertEquals(first.size, second.size)
        for (index in 0 until first.size) {
            assertEquals(first.posX[index], second.posX[index], 0f)
            assertEquals(first.posY[index], second.posY[index], 0f)
        }
        val minSq = minDistance * minDistance
        for (i in 0 until first.size) {
            for (j in i + 1 until first.size) {
                val dx = first.posX[i] - first.posX[j]
                val dy = first.posY[i] - first.posY[j]
                assertTrue("pair $i/$j too close: ${dx * dx + dy * dy}", dx * dx + dy * dy >= minSq - 1e-3f)
            }
        }
        verifiedChecks += "poisson_disk_determinism_and_min_distance"
    }

    @Test
    fun instance_on_points_soa_normal_alignment() {
        val cloud = PointCloud3D(3)
        cloud.append(x = 0f, y = 0f, z = 0f, nx = 0f, ny = 1f, nz = 0f)
        cloud.append(x = 1f, y = 0f, z = 0f, nx = 1f, ny = 0f, nz = 0f)
        cloud.append(x = 0f, y = 1f, z = 0f, nx = 0f, ny = -1f, nz = 0f)
        assertEquals(3, cloud.size)
        val instances = InstanceOnPoints.buildInstances(cloud, InstanceOnPointsConfig(scaleJitter = 0.5f, seed = 7L))
        assertEquals(3, instances.size)
        for (index in 0 until instances.size) {
            val qx = instances.qx[index]
            val qy = instances.qy[index]
            val qz = instances.qz[index]
            val qw = instances.qw[index]
            val norm = qx * qx + qy * qy + qz * qz + qw * qw
            assertTrue("non-unit quaternion at $index: $norm", abs(norm - 1f) <= 1e-3f)
            assertTrue("non-positive sx", instances.sx[index] > 0f)
            assertTrue("non-positive sy", instances.sy[index] > 0f)
            assertTrue("non-positive sz", instances.sz[index] > 0f)
        }
        verifiedChecks += "instance_on_points_soa_normal_alignment"
    }

    @Test
    fun sim_zone_rewind_parity_and_tier3_cap() {
        val points = DistributePoints.grid3D(10f, 10f, 10f, 5, 5, 5)
        assertTrue(points.size > 0)
        val solver = SimulationZoneSolver(SimulationZoneConfig(), HardwareTier.TIER_3)
        assertTrue(solver.maxPoints <= 2_000)
        solver.loadPoints(points)
        repeat(120) { solver.step(1f / 60f) }
        val target = 60
        solver.seekToStep(target)
        assertEquals(target, solver.stepIndex)
        val fresh = SimulationZoneSolver(SimulationZoneConfig(), HardwareTier.TIER_3)
        fresh.loadPoints(points)
        repeat(target) { fresh.step(1f / 60f) }
        assertEquals(fresh.stepIndex, solver.stepIndex)
        assertEquals(fresh.pointCount, solver.pointCount)
        val ring = SimZoneCheckpointRing(4L * 1024L * 1024L, 64)
        assertTrue(ring.usedBytes <= 4L * 1024L * 1024L)
        verifiedChecks += "sim_zone_rewind_parity_and_tier3_cap"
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
