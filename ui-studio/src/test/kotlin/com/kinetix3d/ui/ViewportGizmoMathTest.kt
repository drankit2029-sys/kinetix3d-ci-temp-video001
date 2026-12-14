package com.kinetix3d.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.model.Vec3
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.render.ResolvedClipTransform
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewportGizmoMathTest {
    private fun applyMat(
        m: FloatArray,
        x: Float,
        y: Float,
    ): Pair<Float, Float> {
        val px = m[0] * x + m[3] * y + m[6]
        val py = m[1] * x + m[4] * y + m[7]
        val pw = m[2] * x + m[5] * y + m[8]
        return (px / pw) to (py / pw)
    }

    @Test
    fun identityCornersMatchRect() {
        val rect = Rect(0f, 0f, 1080f, 1920f)
        val geom = ViewportGizmoMath.computeGizmoGeometry(rect, ResolvedClipTransform(), 80f, 60f)
        assertEquals(0f, geom.corners[0].x, 1e-3f)
        assertEquals(0f, geom.corners[0].y, 1e-3f)
        assertEquals(1080f, geom.corners[1].x, 1e-3f)
    }

    @Test
    fun anchorParityRoundTrip() {
        val rect = Rect(100f, 50f, 100f + 1280f, 50f + 720f)
        val t = ResolvedClipTransform(rotationZDeg = 35f, scaleX = 1.4f, anchorX = 0f, anchorY = 0.2f)
        val aspect = 16f / 9f
        val geom = ViewportGizmoMath.computeGizmoGeometry(rect, t, 80f, 60f)
        // Round-trip each screen corner back through buildUvMatrix to GL source UV
        val m = ClipTransformMath.buildUvMatrix(t, aspectRatio = aspect)
        val srcCorners = listOf(0f to 1f, 1f to 1f, 1f to 0f, 0f to 0f)
        for (i in geom.corners.indices) {
            val c = geom.corners[i]
            val gx = (c.x - rect.left) / rect.width
            val gy = 1f - (c.y - rect.top) / rect.height
            val (sx, sy) = applyMat(m, gx, gy)
            assertTrue(abs(sx - srcCorners[i].first) < 1e-3f, "corner $i x $sx vs ${srcCorners[i].first}")
            assertTrue(abs(sy - srcCorners[i].second) < 1e-3f, "corner $i y $sy vs ${srcCorners[i].second}")
        }
        // anchorPos round-trips to pivot GL (0.5, 0.7)
        val ax = (geom.anchorPos.x - rect.left) / rect.width
        val ay = 1f - (geom.anchorPos.y - rect.top) / rect.height
        val (px, py) = applyMat(m, ax, ay)
        assertTrue(abs(px - 0.5f) < 1e-3f, "pivot x $px")
        assertTrue(abs(py - 0.7f) < 1e-3f, "pivot y $py")
    }

    @Test
    fun compensateAnchorNoJump() {
        val rect = Rect(0f, 0f, 800f, 450f)
        val t =
            ResolvedClipTransform(
                posX = 0.1f,
                posY = -0.05f,
                scaleX = 1.4f,
                scaleY = 0.8f,
                rotationZDeg = 35f,
                anchorX = 0f,
                anchorY = 0f,
            )
        val before = ViewportGizmoMath.computeGizmoGeometry(rect, t, 80f, 60f)
        val (newPosX, newPosY) = ViewportGizmoMath.compensateAnchorDrag(t, 0.2f, 0.15f, 16f / 9f)
        val moved = t.copy(anchorX = 0.2f, anchorY = 0.15f, posX = newPosX, posY = newPosY)
        val after = ViewportGizmoMath.computeGizmoGeometry(rect, moved, 80f, 60f)
        for (i in before.corners.indices) {
            val d =
                kotlin.math.hypot(
                    (before.corners[i].x - after.corners[i].x).toDouble(),
                    (
                        before.corners[i].y -
                            after.corners[i].y
                    ).toDouble(),
                )
            assertTrue(d < 1e-2f, "corner $i jump $d px (${before.corners[i]} vs ${after.corners[i]})")
        }
    }

    @Test
    fun inwardStemAtFullScale() {
        val rect = Rect(0f, 0f, 800f, 450f)
        val geom = ViewportGizmoMath.computeGizmoGeometry(rect, ResolvedClipTransform(), 150f, 62f)
        assertTrue(geom.rotateStemInward)
        assertTrue(geom.rotateKnob.y >= 62f - 1e-3f)
    }

    @Test
    fun bodyPriorityOverAnchorOnSmallPip() {
        val rect = Rect(0f, 0f, 600f, 1600f)
        val t = ResolvedClipTransform(scaleX = 0.5f, scaleY = 0.5f)
        val geom = ViewportGizmoMath.computeGizmoGeometry(rect, t, 80f, 60f)
        val hit = ViewportGizmoMath.hitTestGizmo(geom.anchorPos, geom, 30f, 337.5f, allowAnchorDrag = false)
        assertEquals(GizmoHandle.BODY, hit)
        val hit2 = ViewportGizmoMath.hitTestGizmo(geom.anchorPos, geom, 30f, 337.5f, allowAnchorDrag = true)
        assertEquals(GizmoHandle.ANCHOR, hit2)
    }

    @Test
    fun snaps() {
        assertEquals(0f, ViewportGizmoMath.applyGizmoSnap(0.01f, false), 1e-4f)
        assertEquals(45f, ViewportGizmoMath.applyGizmoSnap(46f, true), 1e-4f)
        assertEquals(90f, ViewportGizmoMath.applyGizmoSnap(88f, true), 1e-4f)
    }

    @Test
    fun commitPolygonDegenerateRejected() {
        val holder =
            com.kinetix3d.ui.state
                .StudioStateHolder(initialProject = demoProjectState())
        val comp = holder.timeline.demoState.activeComposition()
        val clipId = comp.clips.keys.first()
        val beforeUndo = holder.timeline.undoStack.size
        val shape =
            com.kinetix3d.model.PolygonShape(
                polygonId = "bad",
                vertices = listOf(com.kinetix3d.model.PolygonVertex(0f, 0f), com.kinetix3d.model.PolygonVertex(1f, 1f)),
                closed = true,
            )
        val ok = holder.timeline.commitPolygonContour(clipId, shape)
        assertTrue(!ok)
        assertEquals(beforeUndo, holder.timeline.undoStack.size)
    }

    // ---------------- TASK-013A WS-2 §2.1 pure-JVM math ----------------

    @Test
    fun computeGizmoBaseScale_nonCompoundingWithNonUnitScaleZ() {
        val targetId = "gizmo-clip"
        // Clip has base.scale.z = 2, so resolveTransform already reports scaleX = 2 * baseX.
        val base = TransformBlock(scale = Vec3(1f, 1f, 2f))
        val nsx = computeGizmoBaseScale(resolvedScale = 2f, scaleZ = 2f, factor = 1f)
        val nsy = computeGizmoBaseScale(resolvedScale = 2f, scaleZ = 2f, factor = 1f)
        assertEquals(1f, nsx, 1e-4f)
        assertEquals(1f, nsy, 1e-4f)
        val overrides =
            TransientOverrideMap.of(
                mapOf(
                    OverrideKey(targetId, ClipTransformMath.PROP_SCALE_X) to nsx,
                    OverrideKey(targetId, ClipTransformMath.PROP_SCALE_Y) to nsy,
                ),
            )
        val resolved = ClipTransformMath.resolveTransform(base, overrides, targetId)
        assertEquals(2f, resolved.scaleX, 1e-4f) // 1 * scaleZ 2, never 4 (compounded)
        assertEquals(2f, resolved.scaleY, 1e-4f)
        val committed = ClipTransformMath.applyCommittedOverrides(base, overrides, targetId)
        assertEquals(Vec3(1f, 1f, 2f), committed.scale)

        // factor 1.5: base 1 -> 1.5, effective 3.0, scale.z preserved at 2.
        val nsx15 = computeGizmoBaseScale(resolvedScale = 2f, scaleZ = 2f, factor = 1.5f)
        assertEquals(1.5f, nsx15, 1e-4f)
        val overrides15 =
            TransientOverrideMap.of(
                mapOf(
                    OverrideKey(targetId, ClipTransformMath.PROP_SCALE_X) to nsx15,
                    OverrideKey(targetId, ClipTransformMath.PROP_SCALE_Y) to nsx15,
                ),
            )
        val resolved15 = ClipTransformMath.resolveTransform(base, overrides15, targetId)
        assertEquals(3f, resolved15.scaleX, 1e-4f)
        val committed15 = ClipTransformMath.applyCommittedOverrides(base, overrides15, targetId)
        assertEquals(Vec3(1.5f, 1.5f, 2f), committed15.scale)
        // degenerate inputs stay safe
        assertEquals(1f, computeGizmoBaseScale(Float.NaN, Float.NaN, Float.NaN), 1e-4f)
    }

    @Test
    fun screenRotationDelta_clockwiseScreenDragYieldsNegativeGlAngle() {
        // Compose screen space is Y-down: an increasing atan2 angle is a clockwise drag,
        // which must map to a negative GL (Y-up, CCW-positive) rotation delta.
        val delta = computeScreenRotationDeltaDeg(0f, (Math.PI / 4).toFloat())
        assertEquals(-45f, delta, 1e-3f)
        assertTrue(delta < 0f)
    }

    @Test
    fun screenRotationDelta_counterClockwiseScreenDragYieldsPositiveGlAngle() {
        val delta = computeScreenRotationDeltaDeg(0f, (-Math.PI / 4).toFloat())
        assertEquals(45f, delta, 1e-3f)
        assertTrue(delta > 0f)
    }

    @Test
    fun screenRotationDelta_wrapsSmoothlyAcrossPiSeam() {
        val start = (Math.PI - 0.05).toFloat()
        val now = (-Math.PI + 0.05).toFloat()
        val wrapped = computeScreenRotationDeltaDeg(start, now)
        val reference = computeScreenRotationDeltaDeg(0f, 0.1f)
        assertEquals(reference, wrapped, 1e-3f)
        assertTrue(abs(wrapped) < 180f, "seam delta stays short-way: $wrapped")
        val justBefore = computeScreenRotationDeltaDeg(start, (-Math.PI + 0.06).toFloat())
        val justAfter = computeScreenRotationDeltaDeg(start, (-Math.PI + 0.04).toFloat())
        assertTrue(abs(justBefore - justAfter) < 1.5f, "continuous across seam")
    }

    @Test
    fun screenRotationDelta_nonFiniteAnglesReturnZero() {
        val nonFinite = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (bad in nonFinite) {
            assertEquals(0f, computeScreenRotationDeltaDeg(bad, 0f))
            assertEquals(0f, computeScreenRotationDeltaDeg(0f, bad))
            assertEquals(0f, computeScreenRotationDeltaDeg(bad, bad))
        }
    }

    @Test
    fun cumulativePositionSnap_snapsWithinRadiusAndEmitsAxisLock() {
        val (x, y, lock) =
            applyCumulativePositionSnap(
                startPosX = 0.01f,
                startPosY = 0.2f,
                totalDxPx = 0f,
                totalDyPx = 0f,
                compWidthPx = 1000f,
                compHeightPx = 1000f,
            )
        assertEquals(0f, x, 1e-4f)
        assertEquals(0.2f, y, 1e-4f)
        assertEquals(AxisLock.LOCKED_Y, lock)
        // Center-only condition: a rule-of-thirds snap (±1/6) never raises the axis guide.
        val (thirdX, _, thirdLock) =
            applyCumulativePositionSnap(
                startPosX = 1f / 6f,
                startPosY = 0.2f,
                totalDxPx = 0f,
                totalDyPx = 0f,
                compWidthPx = 1000f,
                compHeightPx = 1000f,
            )
        assertEquals(1f / 6f, thirdX, 1e-4f)
        assertEquals(AxisLock.NONE, thirdLock)
        // Locked X when only posY is centered.
        val (_, _, lockX) =
            applyCumulativePositionSnap(
                startPosX = 0.2f,
                startPosY = -0.02f,
                totalDxPx = 0f,
                totalDyPx = 0f,
                compWidthPx = 1000f,
                compHeightPx = 1000f,
            )
        assertEquals(AxisLock.LOCKED_X, lockX)
    }

    @Test
    fun cumulativePositionSnap_escapesSnapLineOnContinuedSmallIncrements() {
        // Each 4px increment is 0.004 normalized: individually inside the 0.025 snap
        // radius, so reading back the snapped position would never escape.
        var totalDx = 0f
        repeat(6) {
            totalDx += 4f
            val (_, _, lock) = applyCumulativePositionSnap(0f, 0.2f, totalDx, 0f, 1000f, 1000f)
            assertEquals(AxisLock.LOCKED_Y, lock, "still snapped at ${totalDx}px")
        }
        totalDx += 4f // 28px total = 0.028 > 0.025
        val (x, _, lock) = applyCumulativePositionSnap(0f, 0.2f, totalDx, 0f, 1000f, 1000f)
        assertEquals(0.028f, x, 1e-4f)
        assertEquals(AxisLock.NONE, lock)
    }

    @Test
    fun cumulativePositionSnap_zeroCompRectReturnsStartUnchanged() {
        val (x, y, lock) =
            applyCumulativePositionSnap(
                startPosX = 0.3f,
                startPosY = -0.4f,
                totalDxPx = 250f,
                totalDyPx = -250f,
                compWidthPx = 0f,
                compHeightPx = 0f,
            )
        assertEquals(0.3f, x, 1e-4f)
        assertEquals(-0.4f, y, 1e-4f)
        assertEquals(AxisLock.NONE, lock)
    }
}
