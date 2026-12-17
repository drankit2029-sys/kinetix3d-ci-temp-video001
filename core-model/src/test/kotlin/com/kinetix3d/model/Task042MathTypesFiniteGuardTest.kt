package com.kinetix3d.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TASK-042 WS-1: finite guards across the shared vector/quaternion math. */
class Task042MathTypesFiniteGuardTest {
    @Test
    fun `vec2 normalized rejects non finite components and tiny lengths`() {
        assertEquals(Vec2.ZERO, Vec2(Float.NaN, 0f).normalized())
        assertEquals(Vec2.ZERO, Vec2(Float.POSITIVE_INFINITY, 1f).normalized())
        assertEquals(Vec2.ZERO, Vec2(1e-7f, 0f).normalized())
        val unit = Vec2(3f, 4f).normalized()
        assertEquals(0.6f, unit.x)
        assertEquals(0.8f, unit.y)
    }

    @Test
    fun `vec3 normalized and anyPerpendicular stay finite`() {
        assertEquals(Vec3.ZERO, Vec3(Float.NaN, 1f, 1f).normalized())
        assertEquals(Vec3.ZERO, Vec3(1f, Float.NEGATIVE_INFINITY, 1f).normalized())
        assertEquals(Vec3.ZERO, Vec3.ZERO.anyPerpendicular())
        val perp = Vec3.UP.anyPerpendicular()
        assertTrue(perp.x.isFinite() && perp.y.isFinite() && perp.z.isFinite())
        assertEquals(1f, perp.length(), 1e-5f)
    }

    @Test
    fun `quaternion normalized falls back to identity on non finite input`() {
        assertEquals(Quaternion.IDENTITY, Quaternion(Float.NaN, 0f, 0f, 1f).normalized())
        assertEquals(Quaternion.IDENTITY, Quaternion(0f, Float.POSITIVE_INFINITY, 0f, 1f).normalized())
        assertEquals(Quaternion.IDENTITY, Quaternion(0f, 0f, 0f, 0f).normalized())
        assertEquals(1f, Quaternion(1f, 2f, 3f, 4f).normalized().length(), 1e-5f)
    }

    @Test
    fun `fromAxisAngle rejects non finite angles and zero axes`() {
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3.UP, Float.NaN))
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3.UP, Float.POSITIVE_INFINITY))
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3.ZERO, 1f))
        assertEquals(Quaternion.IDENTITY, Quaternion.fromAxisAngle(Vec3(Float.NaN, 0f, 0f), 1f))
        val q = Quaternion.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2).toFloat())
        assertEquals(0f, q.x, 1e-5f)
        assertEquals(0f, q.y, 1e-5f)
        assertEquals(0.70710677f, q.z, 1e-5f)
        assertEquals(0.70710677f, q.w, 1e-5f)
    }

    @Test
    fun `slerp sanitizes t near parallel and non finite ends`() {
        val start = Quaternion.IDENTITY
        val target = Quaternion.fromAxisAngle(Vec3(0f, 0f, 1f), (Math.PI / 2).toFloat())
        assertEquals(start, Quaternion.slerp(start, target, Float.NaN))
        assertEquals(start, Quaternion.slerp(start, target, Float.POSITIVE_INFINITY))
        assertEquals(1f, Quaternion.slerp(start, Quaternion(0.0001f, 0f, 0f, 1f), 0.5f).length(), 1e-5f)
        val mid = Quaternion.slerp(start, target, 0.5f)
        assertEquals(1f, mid.length(), 1e-5f)
        assertTrue(mid.z > 0f)
        val guarded = Quaternion.slerp(Quaternion(Float.NaN, 0f, 0f, 1f), Quaternion(0f, Float.NaN, 0f, 1f), 0.3f)
        assertEquals(Quaternion.IDENTITY, guarded)
    }
}
