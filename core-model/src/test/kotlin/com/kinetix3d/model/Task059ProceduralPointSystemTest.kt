/*
 * Kinetix3D Studio — core-model
 * TASK-059 WS-1: pure-JVM tests for ProceduralPointSystem (JUnit5 + kotlin.test).
 */

package com.kinetix3d.model

import org.junit.jupiter.api.Test
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task059ProceduralPointSystemTest {
    private fun unitQuaternionLength(
        x: Float,
        y: Float,
        z: Float,
        w: Float,
    ): Float = sqrt(x * x + y * y + z * z + w * w)

    private fun assertTierCap(
        expected: Int,
        tier: HardwareTier,
        export: Boolean,
        message: String,
    ) {
        assertEquals(expected, ProceduralPointSystem.maxPointsForTier(tier, export), message)
    }

    private fun squareCloud(count: Int = 4): PointCloud3D {
        val points = PointCloud3D(count)
        repeat(count) { index ->
            points.append(index.toFloat(), 1f, -1f, id = index)
        }
        return points
    }

    // 1.
    @Test
    fun `splitmix64 and xorshift32 are deterministic and seed separated`() {
        val splitA = SplitMix64(42L)
        val splitB = SplitMix64(42L)
        repeat(16) { draw ->
            assertEquals(splitA.nextLong(), splitB.nextLong(), "splitmix64 must be deterministic at draw $draw")
        }
        val splitOther = SplitMix64(43L)
        val splitBase = SplitMix64(42L)
        assertTrue(
            (0 until 8).any { splitOther.nextLong() != splitBase.nextLong() },
            "splitmix64 must diverge for different seeds",
        )
        val xorA = XorShift32(7L)
        val xorB = XorShift32(7L)
        repeat(16) { draw ->
            assertEquals(xorA.nextInt(), xorB.nextInt(), "xorshift32 must be deterministic at draw $draw")
        }
        val xorOther = XorShift32(8L)
        val xorBase = XorShift32(7L)
        assertTrue(
            (0 until 8).any { xorOther.nextInt() != xorBase.nextInt() },
            "xorshift32 must diverge for different seeds",
        )
        val floats = SplitMix64(5L)
        repeat(64) {
            val value = floats.nextFloat()
            assertTrue(value >= 0f && value < 1f, "splitmix64 nextFloat must stay in [0,1): $value")
        }
    }

    // 2.
    @Test
    fun `xorshift32 zero seed guard yields a non zero stream`() {
        val rng = XorShift32(0L)
        assertTrue(rng.nextInt() != 0, "zero seed must be replaced by the guard state")
        repeat(8) {
            assertTrue(rng.nextInt() != 0, "guarded xorshift32 must never reach the zero state")
        }
        val floatRng = XorShift32(0L)
        repeat(8) {
            val value = floatRng.nextFloat()
            assertTrue(value >= 0f && value < 1f, "guarded nextFloat must stay in [0,1): $value")
        }
    }

    // 3.
    @Test
    fun `point cloud 2d sanitizes positions normals and scales`() {
        val cloud = PointCloud2D(8)
        cloud.append(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            nx = Float.NaN,
            ny = 0f,
            rotation = Float.NEGATIVE_INFINITY,
            sx = 0f,
            sy = -2f,
        )
        assertEquals(0f, cloud.posX[0], "non finite x must become 0")
        assertEquals(0f, cloud.posY[0], "non finite y must become 0")
        assertEquals(0f, cloud.normalX[0], "non finite normal x must become 0")
        assertEquals(1f, cloud.normalY[0], "zero normal must fall back to +Y")
        assertEquals(0f, cloud.rotationRad[0], "non finite rotation must become 0")
        assertEquals(1f, cloud.scaleX[0], "zero scale must become 1")
        assertEquals(1f, cloud.scaleY[0], "negative scale must become 1")
        cloud.append(1f, 2f, nx = 0f, ny = 0f)
        assertEquals(1f, cloud.normalY[1], "explicit zero normal must fall back to +Y")
        assertEquals(2, cloud.size, "both appends must be stored")
    }

    // 4.
    @Test
    fun `point cloud 3d normalizes quaternions and falls back to identity`() {
        val cloud = PointCloud3D(4)
        cloud.append(0f, 0f, 0f, qx = 0f, qy = 0f, qz = 0f, qw = 2f)
        assertEquals(1f, cloud.rotW[0], 1e-6f, "w of (0,0,0,2) must normalize to 1")
        assertEquals(0f, cloud.rotX[0], 1e-6f, "x of (0,0,0,2) must normalize to 0")
        cloud.append(0f, 0f, 0f, qx = 0f, qy = 0f, qz = 0f, qw = 0f)
        assertEquals(1f, cloud.rotW[1], "degenerate quaternion must fall back to identity w")
        cloud.append(0f, 0f, 0f, qx = Float.NaN, qy = 1f, qz = 0f, qw = 1f)
        assertEquals(0f, cloud.rotX[2], "non finite quaternion must fall back to identity x")
        assertEquals(1f, cloud.rotW[2], "non finite quaternion must fall back to identity w")
        cloud.append(0f, 0f, 0f, qx = 1f, qy = 2f, qz = 3f, qw = 4f)
        assertEquals(
            1f,
            unitQuaternionLength(cloud.rotX[3], cloud.rotY[3], cloud.rotZ[3], cloud.rotW[3]),
            1e-5f,
            "stored quaternion must be unit length",
        )
    }

    // 5.
    @Test
    fun `point clouds enforce hard capacity without overflow`() {
        val cloud2 = PointCloud2D(3)
        var accepted2 = 0
        repeat(10) { index ->
            if (cloud2.append(index.toFloat(), index.toFloat())) accepted2++
        }
        assertEquals(3, accepted2, "only capacity appends may succeed on 2d")
        assertEquals(3, cloud2.size, "2d size must clamp to capacity")
        assertEquals(3, cloud2.posX.size, "2d storage must match capacity")
        val cloud3 = PointCloud3D(2)
        repeat(10) { index ->
            cloud3.append(index.toFloat(), 0f, 0f)
        }
        assertEquals(2, cloud3.size, "3d size must clamp to capacity")
        assertEquals(2, cloud3.ids.size, "3d storage must match capacity")
        val empty = PointCloud3D(0)
        assertTrue(!empty.append(0f, 0f, 0f), "zero capacity must reject appends")
        assertEquals(0, empty.size, "zero capacity cloud stays empty")
    }

    // 6.
    @Test
    fun `poisson disk is deterministic for identical seed and bounds`() {
        val first = DistributePoints.poissonDisk(16f, 12f, 1f, seed = 99L, maxPoints = 300)
        val second = DistributePoints.poissonDisk(16f, 12f, 1f, seed = 99L, maxPoints = 300)
        assertTrue(first.size > 1, "sampling a large area must find several points")
        assertEquals(first.size, second.size, "identical seeds must produce identical counts")
        for (index in 0 until first.size) {
            assertEquals(first.posX[index], second.posX[index], "x[$index] must match")
            assertEquals(first.posY[index], second.posY[index], "y[$index] must match")
        }
    }

    // 7.
    @Test
    fun `poisson disk strictly obeys the pairwise minimum distance`() {
        val minDistance = 0.8f
        val cloud = DistributePoints.poissonDisk(20f, 20f, minDistance, seed = 5L, maxPoints = 400)
        assertTrue(cloud.size > 1, "sampling must produce multiple points")
        for (i in 0 until cloud.size) {
            for (j in i + 1 until cloud.size) {
                val dx = cloud.posX[i] - cloud.posX[j]
                val dy = cloud.posY[i] - cloud.posY[j]
                val distance = sqrt(dx * dx + dy * dy)
                assertTrue(
                    distance >= minDistance - 1e-4f,
                    "points $i/$j are $distance apart, expected >= $minDistance",
                )
            }
        }
    }

    // 8.
    @Test
    fun `poisson disk respects maxPoints cap and kAttempts bounds`() {
        val capped = DistributePoints.poissonDisk(64f, 64f, 0.5f, seed = 3L, maxPoints = 10)
        assertEquals(10, capped.size, "a dense area must stop exactly at maxPoints")
        val oneAttempt = DistributePoints.poissonDisk(16f, 16f, 1f, seed = 3L, maxPoints = 100, kAttempts = 1)
        val manyAttempts = DistributePoints.poissonDisk(16f, 16f, 1f, seed = 3L, maxPoints = 100, kAttempts = 30)
        assertTrue(oneAttempt.size in 1..100, "kAttempts=1 must stay within the cap: ${oneAttempt.size}")
        assertTrue(manyAttempts.size <= 100, "kAttempts=30 must stay within the cap: ${manyAttempts.size}")
        val clamped = DistributePoints.poissonDisk(16f, 16f, 1f, seed = 3L, maxPoints = 100, kAttempts = 10_000)
        assertTrue(clamped.size <= 100, "huge kAttempts must be clamped and capped: ${clamped.size}")
        val repeatLow = DistributePoints.poissonDisk(16f, 16f, 1f, seed = 3L, maxPoints = 100, kAttempts = 1)
        assertEquals(oneAttempt.size, repeatLow.size, "kAttempts must be deterministic")
    }

    // 9.
    @Test
    fun `poisson disk rejects invalid distance and extents`() {
        assertEquals(0, DistributePoints.poissonDisk(10f, 10f, Float.NaN).size, "NaN minDistance must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(10f, 10f, 0f).size, "zero minDistance must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(10f, 10f, -1f).size, "negative minDistance must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(0f, 10f, 1f).size, "zero width must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(10f, -1f, 1f).size, "negative height must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(Float.NaN, 10f, 1f).size, "NaN width must be rejected")
        assertEquals(0, DistributePoints.poissonDisk(10f, 10f, 1f, maxPoints = 0).size, "zero maxPoints must be empty")
        val huge = DistributePoints.poissonDisk(1e10f, 1e10f, 1f, maxPoints = 16)
        assertTrue(huge.size <= 16, "huge extents must stay bounded and not overflow: ${huge.size}")
    }

    // 10.
    @Test
    fun `grid produces exact lattice counts and positions without jitter`() {
        val cloud = DistributePoints.grid2D(2f, 1f, 4, 2, jitter = 0f)
        assertEquals(8, cloud.size, "4x2 lattice must contain 8 points")
        assertEquals(0.25f, cloud.posX[0], 1e-6f, "first cell center x")
        assertEquals(0.25f, cloud.posY[0], 1e-6f, "first cell center y")
        assertEquals(1.75f, cloud.posX[3], 1e-6f, "last column center x")
        assertEquals(0.75f, cloud.posY[7], 1e-6f, "last row center y")
        val volume = DistributePoints.grid3D(2f, 2f, 2f, 2, 2, 2, jitter = 0f)
        assertEquals(8, volume.size, "2x2x2 lattice must contain 8 points")
        assertEquals(0.5f, volume.posX[0], 1e-6f, "3d first x")
        assertEquals(0.5f, volume.posY[0], 1e-6f, "3d first y")
        assertEquals(1.5f, volume.posZ[7], 1e-6f, "3d last z")
    }

    // 11.
    @Test
    fun `grid jitter stays inside cells and respects maxPoints`() {
        val cloud = DistributePoints.grid2D(4f, 4f, 4, 4, jitter = 1f, seed = 11L)
        assertEquals(16, cloud.size, "full lattice must be emitted")
        for (index in 0 until cloud.size) {
            val cellX = index % 4
            val cellY = index / 4
            assertTrue(
                cloud.posX[index] >= cellX - 1e-5f && cloud.posX[index] <= cellX + 1f + 1e-5f,
                "jittered x[$index] must stay inside its cell: ${cloud.posX[index]}",
            )
            assertTrue(
                cloud.posY[index] >= cellY - 1e-5f && cloud.posY[index] <= cellY + 1f + 1e-5f,
                "jittered y[$index] must stay inside its cell: ${cloud.posY[index]}",
            )
        }
        val capped = DistributePoints.grid2D(4f, 4f, 4, 4, jitter = 0.5f, maxPoints = 7)
        assertEquals(7, capped.size, "maxPoints must cap the lattice")
        val repeatCloud = DistributePoints.grid2D(4f, 4f, 4, 4, jitter = 1f, seed = 11L)
        for (index in 0 until cloud.size) {
            assertEquals(cloud.posX[index], repeatCloud.posX[index], "jitter must be deterministic at $index")
        }
    }

    // 12.
    @Test
    fun `grid guards zero counts and non finite extents`() {
        assertEquals(0, DistributePoints.grid2D(1f, 1f, 0, 4).size, "zero countX must be rejected")
        assertEquals(0, DistributePoints.grid2D(1f, 1f, 4, -2).size, "negative countY must be rejected")
        assertEquals(0, DistributePoints.grid2D(Float.NaN, 1f, 2, 2).size, "NaN width must be rejected")
        assertEquals(
            0,
            DistributePoints.grid2D(1f, Float.POSITIVE_INFINITY, 2, 2).size,
            "infinite height must be rejected",
        )
        assertEquals(0, DistributePoints.grid3D(1f, 1f, -1f, 2, 2, 2).size, "negative depth must be rejected")
        assertEquals(0, DistributePoints.grid3D(1f, 1f, 1f, 2, 2, 0).size, "zero countZ must be rejected")
    }

    // 13.
    @Test
    fun `path samples are uniformly spaced by arc length`() {
        val points = floatArrayOf(0f, 0f, 50f, 0f, 50f, 40f)
        val cloud = DistributePoints.pathSamples2D(points, count = 9)
        assertEquals(9, cloud.size, "every requested sample must be emitted")
        for (index in 0 until cloud.size) {
            val expected = (index + 0.5f) * 90f / 9f
            val actual = if (cloud.posY[index] > 0f) 50f + cloud.posY[index] else cloud.posX[index]
            assertEquals(expected, actual, 1e-3f, "sample $index must sit at the expected arc length")
        }
        assertEquals(0f, cloud.posY[0], "samples on the first segment keep y=0")
        assertEquals(1f, cloud.normalY[0], "first segment normal must point +Y")
        assertEquals(-1f, cloud.normalX[8], 1e-4f, "second segment normal must point -X")
    }

    // 14.
    @Test
    fun `path samples skip degenerate and non finite segments`() {
        val points =
            floatArrayOf(
                0f,
                0f,
                0f,
                0f,
                10f,
                0f,
                Float.NaN,
                5f,
                20f,
                0f,
            )
        val cloud = DistributePoints.pathSamples2D(points, count = 8)
        assertEquals(8, cloud.size, "valid segments must still be sampled")
        for (index in 0 until cloud.size) {
            assertTrue(
                cloud.posX[index].isFinite() && cloud.posY[index].isFinite(),
                "sample $index must be finite",
            )
            assertTrue(
                cloud.posX[index] >= 0f && cloud.posX[index] <= 10f + 1e-4f,
                "sample $index must stay on the only valid segment: ${cloud.posX[index]}",
            )
        }
        assertEquals(
            0,
            DistributePoints.pathSamples2D(floatArrayOf(0f, 0f, 0f, 0f), count = 5).size,
            "all-degenerate path must be empty",
        )
        assertEquals(
            0,
            DistributePoints.pathSamples3D(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), count = 5).size,
            "all-degenerate 3d path must be empty",
        )
    }

    // 15.
    @Test
    fun `mesh surface area weighting favors larger triangles`() {
        val vertices =
            floatArrayOf(
                0f,
                0f,
                0f,
                3f,
                0f,
                0f,
                0f,
                3f,
                0f,
                10f,
                0f,
                0f,
                11f,
                0f,
                0f,
                10f,
                1f,
                0f,
            )
        val indices = intArrayOf(0, 1, 2, 3, 4, 5)
        val cloud = DistributePoints.meshSurface(vertices, indices, count = 200, seed = 1L)
        assertEquals(200, cloud.size, "every sample must be emitted")
        val large = (0 until cloud.size).count { cloud.posX[it] < 5f }
        val small = cloud.size - large
        assertTrue(large > small * 4, "9x larger triangle must dominate: large=$large small=$small")
    }

    // 16.
    @Test
    fun `mesh surface skips zero area and out of bounds triangles`() {
        val vertices =
            floatArrayOf(
                0f,
                0f,
                0f,
                1f,
                0f,
                0f,
                0f,
                1f,
                0f,
                2f,
                0f,
                0f,
                2f,
                0f,
                0f,
                2f,
                1f,
                0f,
            )
        val indices =
            intArrayOf(
                0,
                1,
                2,
                3,
                4,
                5,
                0,
                1,
                99,
                0,
                1,
                -1,
            )
        val cloud = DistributePoints.meshSurface(vertices, indices, count = 30, seed = 2L)
        assertEquals(30, cloud.size, "samples must come from the single valid triangle")
        for (index in 0 until cloud.size) {
            assertTrue(
                cloud.posX[index].isFinite() && cloud.posY[index].isFinite() && cloud.posZ[index].isFinite(),
                "sample $index must be finite",
            )
            assertTrue(
                cloud.posX[index] in 0f..1f && cloud.posY[index] in 0f..1f,
                "sample $index must stay inside the valid triangle",
            )
            assertEquals(1f, cloud.normalZ[index], "face normal must point +Z on the xy triangle")
        }
        val degenerate = DistributePoints.meshSurface(vertices, intArrayOf(3, 4, 5), count = 30)
        assertEquals(0, degenerate.size, "all-degenerate mesh must produce no samples")
    }

    // 17.
    @Test
    fun `mesh surface samples lie inside the triangle plane with unit normals`() {
        val vertices = floatArrayOf(0f, 0f, 0f, 2f, 0f, 0f, 0f, 2f, 1f)
        val indices = intArrayOf(0, 1, 2)
        val cloud = DistributePoints.meshSurface(vertices, indices, count = 50, seed = 3L)
        assertEquals(50, cloud.size, "every sample must be emitted")
        for (index in 0 until cloud.size) {
            assertEquals(
                cloud.posY[index] * 0.5f,
                cloud.posZ[index],
                1e-5f,
                "sample $index must lie on the triangle plane",
            )
            assertEquals(
                1f,
                unitQuaternionLength(cloud.normalX[index], cloud.normalY[index], cloud.normalZ[index], 0f),
                1e-5f,
                "sample $index face normal must be unit length",
            )
            val barycentric0 = 1f - cloud.posX[index] / 2f - cloud.posY[index] / 2f
            assertTrue(barycentric0 >= -1e-5f, "sample $index must have a non-negative barycentric weight")
        }
    }

    // 18.
    @Test
    fun `instance on points is deterministic for identical seed and config`() {
        val points = PointCloud3D(16)
        repeat(16) { index ->
            points.append(index.toFloat(), 0f, 0f, nx = 0f, ny = 0f, nz = 1f, id = index)
        }
        val config =
            InstanceOnPointsConfig(
                alignToNormal = false,
                baseScale = Vec3(1f, 2f, 3f),
                scaleJitter = 0.7f,
                seed = 21L,
            )
        val first = InstanceOnPoints.buildInstances(points, config)
        val second = InstanceOnPoints.buildInstances(points, config)
        assertEquals(first.size, second.size, "instance counts must match")
        for (index in 0 until first.size) {
            assertEquals(first.tx[index], second.tx[index], "tx[$index] must match")
            assertEquals(first.qw[index], second.qw[index], "qw[$index] must match")
            assertEquals(first.sz[index], second.sz[index], "sz[$index] must match")
            assertEquals(first.instanceIds[index], second.instanceIds[index], "id[$index] must match")
        }
    }

    // 19.
    @Test
    fun `instance alignment rotates up onto the unit normal including antipodal`() {
        val points = PointCloud3D(3)
        points.append(0f, 0f, 0f, nx = 0f, ny = 0f, nz = 1f)
        points.append(0f, 0f, 0f, nx = 0f, ny = -1f, nz = 0f)
        points.append(0f, 0f, 0f, nx = 1f, ny = 1f, nz = 0f)
        val expected = listOf(Vec3(0f, 0f, 1f), Vec3(0f, -1f, 0f), Vec3(1f, 1f, 0f).normalized())
        val instances = InstanceOnPoints.buildInstances(points, InstanceOnPointsConfig(alignToNormal = true))
        for (index in 0 until instances.size) {
            val rotation =
                Quaternion(
                    instances.qx[index],
                    instances.qy[index],
                    instances.qz[index],
                    instances.qw[index],
                )
            val rotated = rotation.rotate(Vec3.UP)
            assertEquals(expected[index].x, rotated.x, 1e-4f, "rotated x[$index] must match the normal")
            assertEquals(expected[index].y, rotated.y, 1e-4f, "rotated y[$index] must match the normal")
            assertEquals(expected[index].z, rotated.z, 1e-4f, "rotated z[$index] must match the normal")
        }
    }

    // 20.
    @Test
    fun `instance scales stay finite and strictly positive under jitter`() {
        val points = PointCloud3D(32)
        repeat(32) { points.append(0f, 0f, 0f) }
        val instances =
            InstanceOnPoints.buildInstances(
                points,
                InstanceOnPointsConfig(
                    baseScale = Vec3(Float.MAX_VALUE, 3f, 1e-20f),
                    scaleJitter = 1f,
                    seed = 5L,
                ),
            )
        assertEquals(32, instances.size, "one instance per point")
        for (index in 0 until instances.size) {
            assertTrue(
                instances.sx[index].isFinite() && instances.sx[index] > 0f,
                "sx[$index] must be finite and positive: ${instances.sx[index]}",
            )
            assertTrue(
                instances.sy[index].isFinite() && instances.sy[index] > 0f,
                "sy[$index] must be finite and positive: ${instances.sy[index]}",
            )
            assertTrue(
                instances.sz[index].isFinite() && instances.sz[index] > 0f,
                "sz[$index] must be finite and positive: ${instances.sz[index]}",
            )
            assertEquals(
                1f,
                unitQuaternionLength(
                    instances.qx[index],
                    instances.qy[index],
                    instances.qz[index],
                    instances.qw[index],
                ),
                1e-5f,
                "q[$index] must stay unit length",
            )
        }
    }

    // 21.
    @Test
    fun `simulation zone batched and split frame deltas reach identical state`() {
        val config =
            SimulationZoneConfig(
                fixedDt = 0.25f,
                maxSubSteps = 64,
                maxPoints = 64,
                damping = 0.1f,
                gravityY = -9.8f,
            )
        val points = squareCloud(8)
        val batched = SimulationZoneSolver(config)
        val split = SimulationZoneSolver(config)
        batched.loadPoints(points)
        split.loadPoints(points)
        val batchedSteps = batched.step(1f)
        var splitSteps = 0
        repeat(4) { splitSteps += split.step(0.25f) }
        assertEquals(4, batchedSteps, "one second at 0.25 dt must execute 4 substeps")
        assertEquals(batchedSteps, splitSteps, "split calls must execute the same substeps")
        assertEquals(batched.stepIndex, split.stepIndex, "step indices must match")
        for (index in 0 until batched.pointCount) {
            assertEquals(batched.px[index], split.px[index], "px[$index] must match after batching")
            assertEquals(batched.py[index], split.py[index], "py[$index] must match after batching")
            assertEquals(batched.vy[index], split.vy[index], "vy[$index] must match after batching")
        }
    }

    // 22.
    @Test
    fun `simulation zone ignores invalid frame deltas and caps substeps`() {
        val config = SimulationZoneConfig(fixedDt = 0.25f, maxSubSteps = 3, maxPoints = 8)
        val solver = SimulationZoneSolver(config)
        solver.loadPoints(squareCloud(4))
        assertEquals(0, solver.step(Float.NaN), "NaN delta must be ignored")
        assertEquals(0, solver.step(Float.POSITIVE_INFINITY), "infinite delta must be ignored")
        assertEquals(0, solver.step(0f), "zero delta must be ignored")
        assertEquals(0, solver.step(-1f), "negative delta must be ignored")
        assertEquals(0, solver.stepIndex, "ignored deltas must not advance steps")
        val executed = solver.step(100f)
        assertEquals(3, executed, "substeps must cap at maxSubSteps")
        assertEquals(3, solver.stepIndex, "capped run must advance exactly maxSubSteps")
    }

    // 23.
    @Test
    fun `simulation zone seek rewinds to a matching state and truncates future checkpoints`() {
        val config = SimulationZoneConfig(fixedDt = 1f / 60f, maxSubSteps = 8, maxPoints = 32)
        val points = squareCloud(6)
        val fresh = SimulationZoneSolver(config)
        val scrubbed = SimulationZoneSolver(config)
        fresh.loadPoints(points)
        scrubbed.loadPoints(points)
        val dt = fresh.fixedStepSeconds
        repeat(75) { fresh.step(dt) }
        repeat(90) { scrubbed.step(dt) }
        assertEquals(90, scrubbed.stepIndex, "scrub run must reach step 90")
        val replayed = scrubbed.seekToStep(75)
        assertEquals(15, replayed, "seek must replay 15 substeps from the step-60 checkpoint")
        assertEquals(75, scrubbed.stepIndex, "seek must land exactly on the target step")
        assertEquals(fresh.stepIndex, scrubbed.stepIndex, "step indices must match a fresh run")
        for (index in 0 until fresh.pointCount) {
            assertEquals(fresh.px[index], scrubbed.px[index], "px[$index] must match a fresh run")
            assertEquals(fresh.py[index], scrubbed.py[index], "py[$index] must match a fresh run")
            assertEquals(fresh.vy[index], scrubbed.vy[index], "vy[$index] must match a fresh run")
        }
        assertEquals(60, scrubbed.checkpointRing.latestStep(), "future checkpoints must be truncated")
        for (logical in 0 until scrubbed.checkpointRing.size) {
            assertTrue(
                scrubbed.checkpointRing.stepAt(logical) <= 75,
                "checkpoint $logical must not exceed the target step",
            )
        }
    }

    // 24.
    @Test
    fun `checkpoint ring enforces tier memory caps and reuses slots`() {
        assertEquals(
            4L * 1024L * 1024L,
            SimZoneCheckpointRing.maxBytesForTier(HardwareTier.TIER_3),
            "tier 3 checkpoint cap must be 4 MB",
        )
        assertEquals(
            16L * 1024L * 1024L,
            SimZoneCheckpointRing.maxBytesForTier(HardwareTier.TIER_1),
            "tier 1 checkpoint cap must be 16 MB",
        )
        assertEquals(
            16L * 1024L * 1024L,
            SimZoneCheckpointRing.maxBytesForTier(HardwareTier.TIER_2),
            "tier 2 checkpoint cap must be 16 MB",
        )
        val ring = SimZoneCheckpointRing(SimZoneCheckpointRing.TIER3_CHECKPOINT_MAX_BYTES, floatsPerSnapshot = 64)
        val expectedCapacity = (4L * 1024L * 1024L / (64L * 4L)).toInt()
        assertEquals(expectedCapacity, ring.capacity, "capacity must be derived from the byte budget")
        val snapshot = FloatArray(64) { it.toFloat() }
        repeat(ring.capacity * 2 + 5) { ring.push(it, snapshot) }
        assertTrue(
            ring.usedBytes <= SimZoneCheckpointRing.TIER3_CHECKPOINT_MAX_BYTES,
            "used bytes must stay within the tier cap: ${ring.usedBytes}",
        )
        assertEquals(ring.capacity, ring.allocatedSlotCount(), "slots must be reused after warm up")
        assertEquals(ring.capacity, ring.size, "ring must stay full")
        val destination = FloatArray(64)
        assertEquals(
            ring.capacity * 2 + 4,
            ring.copyNearestInto(Int.MAX_VALUE, destination),
            "newest checkpoint must be addressed",
        )
        assertEquals(-1, ring.copyNearestInto(-1, destination), "nothing exists at or before step -1")
        val small = SimZoneCheckpointRing(1024L, floatsPerSnapshot = 4)
        repeat(10) { small.push(it, floatArrayOf(it.toFloat(), 0f, 0f, 0f)) }
        small.truncateAfterStep(4)
        assertEquals(5, small.size, "truncate must keep checkpoints 0..4")
        assertEquals(4, small.latestStep(), "latest checkpoint must be 4 after truncation")
        val disabled = SimZoneCheckpointRing(3L, floatsPerSnapshot = 1)
        assertEquals(0, disabled.capacity, "snapshot larger than the budget must disable the ring")
        disabled.push(0, floatArrayOf(1f))
        assertEquals(0, disabled.size, "disabled ring must drop pushes")
        assertEquals(0, SimZoneCheckpointRing(-1L, 4).capacity, "negative budget must disable the ring")
        assertEquals(0, SimZoneCheckpointRing(1024L, 0).capacity, "zero snapshot size must disable the ring")
    }

    // 25.
    @Test
    fun `tier point caps align with hardware budgets`() {
        assertTierCap(2_000, HardwareTier.TIER_3, export = false, message = "tier 3 preview")
        assertTierCap(8_000, HardwareTier.TIER_3, export = true, message = "tier 3 export")
        assertTierCap(20_000, HardwareTier.TIER_1, export = false, message = "tier 1 preview")
        assertTierCap(50_000, HardwareTier.TIER_1, export = true, message = "tier 1 export")
        assertTierCap(20_000, HardwareTier.TIER_2, export = false, message = "tier 2 preview")
        assertTierCap(50_000, HardwareTier.TIER_2, export = true, message = "tier 2 export")
        val tier3 = SimulationZoneSolver(SimulationZoneConfig(maxPoints = 50_000), HardwareTier.TIER_3)
        assertEquals(2_000, tier3.maxPoints, "tier 3 solver must clamp to the preview cap")
        val tier3Export =
            SimulationZoneSolver(SimulationZoneConfig(maxPoints = 50_000), HardwareTier.TIER_3, export = true)
        assertEquals(8_000, tier3Export.maxPoints, "tier 3 export solver must clamp to the export cap")
        val tier2 = SimulationZoneSolver(SimulationZoneConfig(maxPoints = 50_000), HardwareTier.TIER_2)
        assertEquals(20_000, tier2.maxPoints, "tier 2 solver must clamp to the preview cap")
        val points = PointCloud3D(2_010)
        repeat(2_010) { points.append(it.toFloat(), 0f, 0f) }
        tier3.loadPoints(points)
        assertEquals(2_000, tier3.pointCount, "loading must clamp to the tier cap")
    }

    // 26.
    @Test
    fun `v15 registry registers three plugins without touching the v100 catalog`() {
        val registry = ProceduralPointSystem.createV15PluginRegistry()
        assertEquals(3, registry.all().size, "exactly 3 v1.5 schemas must register")
        assertNotNull(registry.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID), "distribute-points must resolve")
        assertNotNull(registry.byId(ProceduralPointSystem.V15_INSTANCE_ON_POINTS_ID), "instance-on-points must resolve")
        assertNotNull(registry.byId(ProceduralPointSystem.V15_SIMULATION_ZONE_ID), "simulation-zone must resolve")
        assertNotNull(
            ProceduralPointSystem.v15Registry.byId(ProceduralPointSystem.V15_SIMULATION_ZONE_ID),
            "lazy registry must resolve",
        )
        assertEquals(14, KinetixOperatorCatalog.coreV100.size, "coreV100 must stay exactly 14")
        assertNull(
            KinetixOperatorCatalog.byId(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID),
            "v1.5 ids must stay out of the v1.0 catalog",
        )
        val distribute = registry.requireById(ProceduralPointSystem.V15_DISTRIBUTE_POINTS_ID)
        assertEquals(
            listOf("mode", "minDistance", "maxPoints", "seed"),
            distribute.params.map { it.key },
            "distribute-points param schema",
        )
        assertEquals(
            TilingCapability.GlobalSpatialBarrier,
            distribute.tiling,
            "procedural operators must request a global spatial barrier",
        )
        val simulation = registry.requireById(ProceduralPointSystem.V15_SIMULATION_ZONE_ID)
        assertEquals(
            listOf("fixedDt", "maxSubSteps", "damping", "gravityY", "maxPoints", "seed"),
            simulation.params.map { it.key },
            "simulation-zone param schema",
        )
    }
}
