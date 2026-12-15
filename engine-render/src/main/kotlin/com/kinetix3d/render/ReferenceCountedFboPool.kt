/*
 * Kinetix3D Studio — engine-render
 * Reference-counted RGBA8 FBO pool. The budget is the interactive preview pool
 * cap; the planner decides when a pass must be tiled or reduced.
 */

package com.kinetix3d.render

import android.opengl.GLES20
import android.util.Log

class ReferenceCountedFboPool internal constructor(
    private val budgetBytes: Long,
    private val glOps: FboGlOps,
) : AutoCloseable {
    constructor(budgetBytes: Long) : this(budgetBytes, Gles20FboOps)

    /** GL seam so pure-JVM unit tests can inject a fake without Robolectric. */
    internal interface FboGlOps {
        fun createColor(
            width: Int,
            height: Int,
            bytes: Long,
        ): Handle?

        fun createDepth(
            width: Int,
            height: Int,
            bytes: Long,
        ): DepthFboHandle?

        fun createWboit(
            width: Int,
            height: Int,
            bytes: Long,
        ): WboitMrtHandle?

        fun deleteResources(
            fb: Int,
            vararg textures: Int,
        )
    }

    data class Handle(
        val framebufferId: Int,
        val textureId: Int,
        val width: Int,
        val height: Int,
        val bytes: Long,
    )

    /** FBO with a color attachment + a DEPTH16 attachment. */
    data class DepthFboHandle(
        val framebufferId: Int,
        val colorTextureId: Int,
        val depthTextureId: Int,
        val width: Int,
        val height: Int,
        /** Exact VRAM: color (RGBA8=4) + depth (DEPTH16=2) per pixel. */
        val bytes: Long,
    )

    /** WBOIT MRT: accum + revealage + DEPTH16. */
    data class WboitMrtHandle(
        val framebufferId: Int,
        val accumTextureId: Int,
        val revealageTextureId: Int,
        val depthTextureId: Int,
        val width: Int,
        val height: Int,
        /** Exact VRAM: accum(4) + revealage(4) + depth(2) per pixel. */
        val bytes: Long,
    )

    private val free = mutableListOf<Handle>()
    private val inUse = mutableSetOf<Handle>()
    private var allocatedBytes = 0L
    private var closed = false

    fun acquire(
        width: Int,
        height: Int,
    ): Handle? {
        if (closed || width <= 0 || height <= 0) return null
        val bytes = width.toLong() * height.toLong() * BYTES_PER_PIXEL
        free.firstOrNull { it.width == width && it.height == height }?.let { handle ->
            free.remove(handle)
            inUse.add(handle)
            return handle
        }
        if (allocatedBytes + bytes > budgetBytes) {
            trim()
            if (allocatedBytes + bytes > budgetBytes) return null
        }
        val handle = glOps.createColor(width, height, bytes) ?: return null
        allocatedBytes += bytes
        inUse.add(handle)
        return handle
    }

    fun release(handle: Handle) {
        if (closed) return
        if (inUse.remove(handle)) free.add(handle)
    }

    fun trim() {
        free.forEach { delete(it) }
        free.clear()
        depthFree.forEach { deleteDepth(it) }
        depthFree.clear()
        wboitFree.forEach { deleteWboit(it) }
        wboitFree.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        free.forEach { delete(it) }
        inUse.forEach { delete(it) }
        free.clear()
        inUse.clear()
        depthFree.forEach { deleteDepth(it) }
        depthInUse.forEach { deleteDepth(it) }
        depthFree.clear()
        depthInUse.clear()
        wboitFree.forEach { deleteWboit(it) }
        wboitInUse.forEach { deleteWboit(it) }
        wboitFree.clear()
        wboitInUse.clear()
        allocatedBytes = 0L
    }

    private fun delete(handle: Handle) {
        glOps.deleteResources(handle.framebufferId, handle.textureId)
        allocatedBytes = (allocatedBytes - handle.bytes).coerceAtLeast(0L)
    }

    private fun deleteDepth(handle: DepthFboHandle) {
        glOps.deleteResources(handle.framebufferId, handle.colorTextureId, handle.depthTextureId)
        allocatedBytes = (allocatedBytes - handle.bytes).coerceAtLeast(0L)
    }

    private fun deleteWboit(handle: WboitMrtHandle) {
        glOps.deleteResources(
            handle.framebufferId,
            handle.accumTextureId,
            handle.revealageTextureId,
            handle.depthTextureId,
        )
        allocatedBytes = (allocatedBytes - handle.bytes).coerceAtLeast(0L)
    }

    // ---- Phase 6B depth + WBOIT MRT handles ----

    private val depthFree = mutableListOf<DepthFboHandle>()
    private val depthInUse = mutableSetOf<DepthFboHandle>()
    private val wboitFree = mutableListOf<WboitMrtHandle>()
    private val wboitInUse = mutableSetOf<WboitMrtHandle>()

    /** Acquire an RGBA8 + DEPTH16 FBO. GL_FRAMEBUFFER_COMPLETE guard. */
    fun acquireDepth(
        width: Int,
        height: Int,
    ): DepthFboHandle? {
        if (closed || width <= 0 || height <= 0) return null
        val bytes = width.toLong() * height.toLong() * DEPTH_FBO_BYTES_PER_PIXEL
        depthFree.firstOrNull { it.width == width && it.height == height }?.let { h ->
            depthFree.remove(h)
            depthInUse.add(h)
            return h
        }
        if (allocatedBytes + bytes > budgetBytes) {
            trim()
            if (allocatedBytes + bytes > budgetBytes) return null
        }
        val handle = glOps.createDepth(width, height, bytes) ?: return null
        allocatedBytes += bytes
        depthInUse.add(handle)
        return handle
    }

    fun release(handle: DepthFboHandle) {
        if (closed) return
        if (depthInUse.remove(handle)) depthFree.add(handle)
    }

    /** Acquire a WBOIT MRT (accum + revealage + DEPTH16). GL_FRAMEBUFFER_COMPLETE guard. */
    fun acquireWboitMrt(
        width: Int,
        height: Int,
    ): WboitMrtHandle? {
        if (closed || width <= 0 || height <= 0) return null
        val bytes = width.toLong() * height.toLong() * WBOIT_MRT_BYTES_PER_PIXEL
        wboitFree.firstOrNull { it.width == width && it.height == height }?.let { h ->
            wboitFree.remove(h)
            wboitInUse.add(h)
            return h
        }
        if (allocatedBytes + bytes > budgetBytes) {
            trim()
            if (allocatedBytes + bytes > budgetBytes) return null
        }
        val handle = glOps.createWboit(width, height, bytes) ?: return null
        allocatedBytes += bytes
        wboitInUse.add(handle)
        return handle
    }

    fun release(handle: WboitMrtHandle) {
        if (closed) return
        if (wboitInUse.remove(handle)) wboitFree.add(handle)
    }

    /** Current allocated VRAM bytes (all handle types). */
    val allocatedVramBytes: Long get() = allocatedBytes

    /** Tier-3 VRAM budget in bytes (18 MB). */
    val tier3VramBudgetBytes: Long get() = TIER3_VRAM_BUDGET_MB.toLong() * 1024L * 1024L

    companion object {
        private const val TAG = "KinetixFboPool"
        private const val BYTES_PER_PIXEL = 4L

        /** DEPTH16 = 2 bytes/px. */
        private const val DEPTH_BYTES_PER_PIXEL = 2L

        /** color RGBA8(4) + depth DEPTH16(2). */
        private const val DEPTH_FBO_BYTES_PER_PIXEL = 4L + DEPTH_BYTES_PER_PIXEL

        /** accum RGBA16F(8) + revealage R8/R16F(<=2) + depth DEPTH16(2) = 12 Bpp. */
        private const val WBOIT_MRT_BYTES_PER_PIXEL = 8L + 2L + DEPTH_BYTES_PER_PIXEL

        /** GL_DEPTH_COMPONENT16 (GLES30; literal for minSdk safety). */
        private const val GL_DEPTH_COMPONENT16: Int = 0x81A5

        /** GL_COLOR_ATTACHMENT1 (GLES30; literal for minSdk safety). */
        private const val GL_COLOR_ATTACHMENT1: Int = 0x8CE1

        /** Tier-3 VRAM budget (MB). */
        const val TIER3_VRAM_BUDGET_MB: Int = 18

        /** Tier-3 VRAM budget (bytes). */
        const val TIER3_VRAM_BUDGET_BYTES: Long = TIER3_VRAM_BUDGET_MB.toLong() * 1024L * 1024L
    }
}

internal typealias FboGlOps = ReferenceCountedFboPool.FboGlOps

private object Gles20FboOps : FboGlOps {
    private const val TAG = "KinetixFboPool"
    private const val GL_DEPTH_COMPONENT16: Int = 0x81A5
    private const val GL_COLOR_ATTACHMENT1: Int = 0x8CE1

    override fun createColor(
        width: Int,
        height: Int,
        bytes: Long,
    ): ReferenceCountedFboPool.Handle? {
        val textures = IntArray(1)
        val framebuffers = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        GLES20.glGenFramebuffers(1, framebuffers, 0)
        if (textures[0] == 0 || framebuffers[0] == 0) {
            if (textures[0] != 0) GLES20.glDeleteTextures(1, textures, 0)
            if (framebuffers[0] != 0) GLES20.glDeleteFramebuffers(1, framebuffers, 0)
            return null
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0])
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            width,
            height,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffers[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            textures[0],
            0,
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "FBO incomplete: 0x${Integer.toHexString(status)}")
            GLES20.glDeleteFramebuffers(1, framebuffers, 0)
            GLES20.glDeleteTextures(1, textures, 0)
            return null
        }
        return ReferenceCountedFboPool.Handle(
            framebufferId = framebuffers[0],
            textureId = textures[0],
            width = width,
            height = height,
            bytes = bytes,
        )
    }

    override fun createDepth(
        width: Int,
        height: Int,
        bytes: Long,
    ): ReferenceCountedFboPool.DepthFboHandle? {
        val framebuffers = IntArray(1)
        val color = IntArray(1)
        val depth = IntArray(1)
        GLES20.glGenFramebuffers(1, framebuffers, 0)
        GLES20.glGenTextures(1, color, 0)
        GLES20.glGenTextures(1, depth, 0)
        val fb = framebuffers[0]
        val ct = color[0]
        val dt = depth[0]
        if (fb == 0 || ct == 0 || dt == 0) {
            cleanup(fb, ct, dt)
            return null
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ct)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            width,
            height,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )
        texParamsLinear()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dt)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GL_DEPTH_COMPONENT16,
            width,
            height,
            0,
            GLES20.GL_DEPTH_COMPONENT,
            GLES20.GL_UNSIGNED_SHORT,
            null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        // NPOT depth textures are incomplete without CLAMP_TO_EDGE on GLES 3.0 drivers.
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, ct, 0)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, dt, 0)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        if (status !=
            GLES20.GL_FRAMEBUFFER_COMPLETE
        ) {
            Log.w(TAG, "Depth FBO incomplete 0x${Integer.toHexString(status)}")
            cleanup(fb, ct, dt)
            return null
        }
        return ReferenceCountedFboPool.DepthFboHandle(fb, ct, dt, width, height, bytes)
    }

    override fun createWboit(
        width: Int,
        height: Int,
        bytes: Long,
    ): ReferenceCountedFboPool.WboitMrtHandle? {
        val framebuffers = IntArray(1)
        val accum = IntArray(1)
        val revealage = IntArray(1)
        val depth = IntArray(1)
        GLES20.glGenFramebuffers(1, framebuffers, 0)
        GLES20.glGenTextures(1, accum, 0)
        GLES20.glGenTextures(1, revealage, 0)
        GLES20.glGenTextures(1, depth, 0)
        val fb = framebuffers[0]
        val at = accum[0]
        val rt = revealage[0]
        val dt = depth[0]
        if (fb == 0 || at == 0 || rt == 0 || dt == 0) {
            cleanup(fb, at, rt, dt)
            return null
        }
        // Half-float accum (RGBA16F): WBOIT sums up to 3e3 must not clamp to UNORM8.
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, at)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            android.opengl.GLES30.GL_RGBA16F,
            width,
            height,
            0,
            GLES20.GL_RGBA,
            android.opengl.GLES30.GL_HALF_FLOAT,
            null,
        )
        texParamsLinear()
        // Single-channel revealage (R8).
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, rt)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            android.opengl.GLES30.GL_R8,
            width,
            height,
            0,
            android.opengl.GLES30.GL_RED,
            GLES20.GL_UNSIGNED_BYTE,
            null,
        )
        texParamsLinear()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dt)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GL_DEPTH_COMPONENT16,
            width,
            height,
            0,
            GLES20.GL_DEPTH_COMPONENT,
            GLES20.GL_UNSIGNED_SHORT,
            null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        // NPOT depth textures are incomplete without CLAMP_TO_EDGE on GLES 3.0 drivers.
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, at, 0)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GLES20.GL_TEXTURE_2D, rt, 0)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_TEXTURE_2D, dt, 0)
        // Draw buffers (GLES3.0); guard via runCatching for safety.
        runCatching {
            android.opengl.GLES30.glDrawBuffers(
                2,
                intArrayOf(GLES20.GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1),
                0,
            )
        }
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        if (status !=
            GLES20.GL_FRAMEBUFFER_COMPLETE
        ) {
            Log.w(TAG, "WBOIT FBO incomplete 0x${Integer.toHexString(status)}")
            cleanup(fb, at, rt, dt)
            return null
        }
        return ReferenceCountedFboPool.WboitMrtHandle(fb, at, rt, dt, width, height, bytes)
    }

    private fun texParamsLinear() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun cleanup(
        fb: Int,
        vararg textures: Int,
    ) {
        if (fb != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(fb), 0)
        val ids = textures.filter { it != 0 }.toIntArray()
        if (ids.isNotEmpty()) GLES20.glDeleteTextures(ids.size, ids, 0)
    }

    override fun deleteResources(
        fb: Int,
        vararg textures: Int,
    ) {
        cleanup(fb, *textures)
    }
}
