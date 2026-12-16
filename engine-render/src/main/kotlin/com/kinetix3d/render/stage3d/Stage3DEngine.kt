/*
 * Kinetix3D Studio — engine-render
 * Phase 6B Filament 3D stage. Lazy headless offscreen RenderTarget bridge.
 *
 * - Lazy [Engine]/[Renderer]/[Scene]/[View] creation on the GL thread.
 * - `GLES20.glFlush()` before `Texture.Builder.importTexture(...)`.
 * - `engine.flushAndWait()` after `renderStandaloneView`.
 * - [destroy] is callable before `eglCore.destroy()`.
 * - Runtime-gate `GLES32.glBlendFuncSeparatei` behind
 *   `eglCore.isEs32 && profile.supportsGles32 && profile.tier != TIER_3` +
 *   `GL_FRAMEBUFFER_COMPLETE`.
 * - Auto-fallback to half-res (<= 960x540) RGBA8 + DEPTH16 (~5.2 MB) on Tier-3
 *   (<= 18 MB VRAM) or GLES 3.0/3.1.
 * - [trimCaches] + [release].
 *
 * Constructed with a [EglCore]; no emulator / physical phone required to
 * compile; runtime requires a GLES 3.0+ context + Filament native libs.
 */

package com.kinetix3d.render.stage3d

import android.annotation.SuppressLint
import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.EGLDisplay
import android.opengl.GLES20
import android.opengl.GLES32
import android.os.Build
import androidx.annotation.RequiresApi
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Fence
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.utils.Utils
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.render.EglCore

/** Resolved render configuration after tier fallback. */
data class Stage3DRenderConfig(
    val width: Int,
    val height: Int,
    val vramBytes: Long,
    val rgba8Color: Boolean,
    val depth16: Boolean,
    val halfResolutionFallback: Boolean,
    val blendFuncSeparatei: Boolean,
    val transparencyMode: Stage3DTransparencyMode,
)

/** Transparency mode for the 3D stage. */
enum class Stage3DTransparencyMode {
    OPAQUE,
    TRANSLUCENT,
    WBOIT,
    ;

    val filamentBlendMode: View.BlendMode
        get() = if (this == OPAQUE) View.BlendMode.OPAQUE else View.BlendMode.TRANSLUCENT

    companion object {
        fun fromSchemaInt(v: Int): Stage3DTransparencyMode =
            when (v) {
                1 -> TRANSLUCENT
                2 -> WBOIT
                else -> OPAQUE
            }
    }
}

class Stage3DEngine(
    private val eglCore: EglCore,
    private val profile: DeviceCapabilityProfile = DeviceCapabilityProfile.tier2Default(),
    private val quirks: GpuCodecQuirks = GpuCodecQuirks(),
) {
    var engine: Engine? = null
        private set
    var renderer: Renderer? = null
        private set
    var scene: Scene? = null
        private set
    var view: View? = null
        private set
    var lightRig: PbrLightRig? = null
        private set
    var gltfModelLoader: GltfModelLoader? = null
        private set
    var cameraController: Camera3DController = Camera3DController()
        private set

    private var renderTarget: RenderTarget? = null
    private var colorTexture: Texture? = null
    private var depthTexture: Texture? = null
    private var glColorTexture: Int = 0
    private var glDepthTexture: Int = 0
    private var glFramebuffer: Int = 0
    internal var allocatedWidth: Int = 0
        private set
    internal var allocatedHeight: Int = 0
        private set
    private var cameraEntity: Int = 0
    private var created = false

    /** Currently loaded GLB path (null = procedural demo mesh). */
    var loadedModelPath: String? = null
        private set

    private var activeLoadedModel: LoadedModel? = null

    /** Current VRAM accounted for the offscreen target (color + depth). */
    val allocatedVramBytes: Long
        get() =
            allocatedWidth.toLong() * allocatedHeight.toLong() * COLOR_BYTES_PER_PIXEL +
                allocatedWidth.toLong() * allocatedHeight.toLong() * DEPTH_BYTES_PER_PIXEL

    /** Tier-3 VRAM budget in bytes. */
    val vramBudgetBytes: Long get() = profile.safeVramBudgetMb.toLong() * 1024L * 1024L

    /** Whether `glBlendFuncSeparatei` may be used this run. */
    fun blendFuncSeparateiEnabled(): Boolean =
        eglCore.isEs32 && profile.supportsGles32 && profile.tier != HardwareTier.TIER_3

    /** Lazily create Filament + offscreen render target. */
    fun ensureCreated(
        requestedWidth: Int,
        requestedHeight: Int,
        transparencyMode: Stage3DTransparencyMode = Stage3DTransparencyMode.OPAQUE,
    ): Boolean {
        val config = resolveRenderConfig(requestedWidth, requestedHeight, transparencyMode)
        if (created && engine != null && view != null) {
            if (renderTarget != null &&
                !needsTargetReallocation(allocatedWidth, allocatedHeight, config.width, config.height)
            ) {
                return true
            }
            // Resolution changed: reallocate ONLY the offscreen target (never a
            // second Engine/Filament instance).
            view?.renderTarget = null
            releaseOffscreenTarget()
            val allocOk = allocateOffscreenTarget(config.width, config.height)
            view?.viewport = Viewport(0, 0, config.width, config.height)
            view?.renderTarget = renderTarget
            return allocOk && renderTarget != null
        }
        // Filament native init (safe no-op if already loaded).
        runCatching { Utils.init() }
        runCatching { Gltfio.init() }

        // Share our EGL context and force the OpenGL backend: Filament must not
        // auto-select Vulkan on Android 15/16 when we import GL_TEXTURE_2D handles.
        val e =
            runCatching {
                if (eglCore.eglContext != EGL14.EGL_NO_CONTEXT) {
                    Engine
                        .Builder()
                        .backend(Engine.Backend.OPENGL)
                        .sharedContext(eglCore.eglContext)
                        .build()
                } else {
                    Engine.create()
                }
            }.getOrNull() ?: return false
        engine = e
        renderer = e.createRenderer()
        scene = e.createScene()
        val v = e.createView()
        view = v
        cameraEntity = EntityManager.get().create()
        val cam = e.createCamera(cameraEntity)
        v.camera = cam
        v.scene = scene
        v.blendMode = View.BlendMode.TRANSLUCENT

        lightRig = PbrLightRig(e, scene!!).apply { build() }
        gltfModelLoader = GltfModelLoader(e)

        val allocOk = allocateOffscreenTarget(config.width, config.height)
        val ready = allocOk && renderTarget != null
        if (!ready) {
            destroy()
            return false
        }
        v.viewport = Viewport(0, 0, config.width, config.height)
        v.renderTarget = renderTarget
        created = true
        return true
    }

    /** Compute render config applying half-res fallback. */
    fun resolveRenderConfig(
        requestedWidth: Int,
        requestedHeight: Int,
        transparencyMode: Stage3DTransparencyMode = Stage3DTransparencyMode.OPAQUE,
    ): Stage3DRenderConfig {
        val blend = blendFuncSeparateiEnabled()
        val tier3 = profile.tier == HardwareTier.TIER_3
        val gles32 = profile.supportsGles32 && eglCore.isEs32
        val lowVram = vramBudgetBytes <= TIER3_VRAM_BUDGET_BYTES

        val halfRes = tier3 || !gles32 || lowVram
        var w = requestedWidth.coerceAtLeast(1)
        var h = requestedHeight.coerceAtLeast(1)
        if (halfRes) {
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
        }
        // Half-res ceiling 960x540.
        if (w > MAX_HALF_RES_WIDTH && halfRes) w = MAX_HALF_RES_WIDTH
        if (h > MAX_HALF_RES_HEIGHT && halfRes) h = MAX_HALF_RES_HEIGHT
        // Non-half-res still respects maxTextureSize.
        val maxTex = profile.maxTextureSize.coerceAtLeast(1)
        w = w.coerceAtMost(maxTex)
        h = h.coerceAtMost(maxTex)

        val vram = w.toLong() * h.toLong() * (COLOR_BYTES_PER_PIXEL + DEPTH_BYTES_PER_PIXEL)
        return Stage3DRenderConfig(
            width = w,
            height = h,
            vramBytes = vram,
            rgba8Color = true,
            depth16 = true,
            halfResolutionFallback = halfRes,
            blendFuncSeparatei = blend,
            transparencyMode = transparencyMode,
        )
    }

    /** Allocate our own GL color+depth textures + FBO, import into Filament. */
    private fun allocateOffscreenTarget(
        width: Int,
        height: Int,
    ): Boolean {
        val e = engine ?: return false
        releaseOffscreenTarget()

        // GL framebuffer completeness check (mandatory).
        val fbos = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        glFramebuffer = fbos[0]

        val colTex = IntArray(1)
        GLES20.glGenTextures(1, colTex, 0)
        glColorTexture = colTex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glColorTexture)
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

        val depTex = IntArray(1)
        GLES20.glGenTextures(1, depTex, 0)
        glDepthTexture = depTex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, glDepthTexture)
        // DEPTH16
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES30_GL_DEPTH_COMPONENT16,
            width,
            height,
            0,
            GLES20.GL_DEPTH_COMPONENT,
            GLES20.GL_UNSIGNED_SHORT,
            null,
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, glFramebuffer)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            glColorTexture,
            0,
        )
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_DEPTH_ATTACHMENT,
            GLES20.GL_TEXTURE_2D,
            glDepthTexture,
            0,
        )
        val fbStatus = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)

        if (fbStatus != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            // Mandatory GL_FRAMEBUFFER_COMPLETE guard.
            releaseOffscreenTarget()
            return false
        }

        // Flush pending GL work BEFORE importing textures into Filament.
        // When the device quirk disables EGL 1.5 sync, fall back to a plain
        // glFlush (paired with engine.flushAndWait after the render).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !quirks.disableEgl15Sync) {
            flushWithEgl15Sync(eglCore.eglDisplay)
        } else {
            GLES20.glFlush()
        }

        colorTexture =
            Texture
                .Builder()
                .width(width)
                .height(height)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.RGBA8)
                .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE)
                .importTexture(glColorTexture.toLong())
                .build(e)
        depthTexture =
            Texture
                .Builder()
                .width(width)
                .height(height)
                .levels(1)
                .sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.DEPTH16)
                // Filament requires imported textures to be SAMPLEABLE even for depth.
                .usage(Texture.Usage.DEPTH_ATTACHMENT or Texture.Usage.SAMPLEABLE)
                .importTexture(glDepthTexture.toLong())
                .build(e)

        renderTarget =
            RenderTarget
                .Builder()
                .texture(RenderTarget.AttachmentPoint.COLOR, colorTexture)
                .texture(RenderTarget.AttachmentPoint.DEPTH, depthTexture)
                .build(e)

        allocatedWidth = width
        allocatedHeight = height
        return renderTarget != null
    }

    /** Flush GL and wait on an EGL fence (API 29+), so imports see finished work. */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun flushWithEgl15Sync(dpy: EGLDisplay) {
        if (dpy == EGL14.EGL_NO_DISPLAY) {
            GLES20.glFlush()
            return
        }
        val sync =
            EGL15.eglCreateSync(
                dpy,
                EGL15.EGL_SYNC_FENCE,
                longArrayOf(EGL14.EGL_NONE.toLong()),
                0,
            )
        if (sync != EGL15.EGL_NO_SYNC) {
            try {
                EGL15.eglClientWaitSync(
                    dpy,
                    sync,
                    EGL15.EGL_SYNC_FLUSH_COMMANDS_BIT,
                    100_000_000L,
                )
            } finally {
                EGL15.eglDestroySync(dpy, sync)
            }
        } else {
            GLES20.glFlush()
        }
    }

    /** WBOIT runtime gating. */
    fun applyBlendFuncSeparatei(
        index: Int,
        srcRgb: Int,
        dstRgb: Int,
        srcAlpha: Int,
        dstAlpha: Int,
    ) {
        if (blendFuncSeparateiEnabled()) {
            GLES32.glBlendFuncSeparatei(index, srcRgb, dstRgb, srcAlpha, dstAlpha)
        } else {
            // Fallback: non-indexed blend func.
            GLES20.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha)
        }
    }

    /**
     * Render one standalone frame into the offscreen target. Returns the GL
     * color texture id. `glFlush()` before import; `engine.flushAndWait()`
     * after `renderStandaloneView`.
     */
    @SuppressLint("Range") // WAIT_FOR_EVER is -1 by design ("wait forever").
    fun renderStandaloneView(transparencyMode: Stage3DTransparencyMode = Stage3DTransparencyMode.OPAQUE): Int {
        val e = engine ?: return 0
        val v = view ?: return 0
        if (renderTarget == null) return 0
        // Always TRANSLUCENT for the offscreen composited target (TASK-P0D §2.4):
        // AlphaOverCompositePass needs alpha; OPAQUE would black out the video bg.
        v.blendMode = View.BlendMode.TRANSLUCENT
        renderer?.clearOptions =
            Renderer.ClearOptions().apply {
                clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
                clear = true
                discard = true
            }
        v.camera?.let { cam ->
            cameraController.applyToFilament(
                cam,
                allocatedWidth.toDouble() / allocatedHeight.coerceAtLeast(1).toDouble(),
            )
        }

        renderer?.renderStandaloneView(v)
        // Wait for Filament to finish GPU work before using the GL texture.
        if (quirks.disableEgl15Sync) {
            // Quirked path: no EGL sync objects, just flush + block on Filament.
            GLES20.glFlush()
            e.flushAndWait()
        } else {
            runCatching {
                val fence = e.createFence()
                try {
                    fence.wait(Fence.Mode.FLUSH, Fence.WAIT_FOR_EVER)
                } finally {
                    e.destroyFence(fence)
                }
            }.onFailure { e.flushAndWait() }
        }
        return glColorTexture
    }

    /** Apply WBOIT separate-blend for a pass if supported, restoring GL_BLEND after. */
    fun withWboitBlending(block: () -> Unit) {
        val wasBlendEnabled = GLES20.glIsEnabled(GLES20.GL_BLEND)
        GLES20.glEnable(GLES20.GL_BLEND)
        try {
            if (blendFuncSeparateiEnabled()) {
                // WBOIT accum + revealage separate blending.
                applyBlendFuncSeparatei(0, GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ONE)
                applyBlendFuncSeparatei(
                    1,
                    GLES20.GL_ZERO,
                    GLES20.GL_ONE_MINUS_SRC_ALPHA,
                    GLES20.GL_ZERO,
                    GLES20.GL_ONE_MINUS_SRC_ALPHA,
                )
            } else {
                GLES20.glBlendFuncSeparate(GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ONE, GLES20.GL_ONE)
            }
            block()
        } finally {
            if (!wasBlendEnabled) GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    /**
     * Ensure [modelPath] is loaded into the scene (GL thread). Swapping frees
     * the previous asset via [GltfModelLoader.destroyModel]; blank falls back
     * to the procedural demo mesh. Auto-frames via frameBounds (dolly = 0f).
     */
    fun ensureModelLoaded(modelPath: String?): Boolean {
        val normalized = modelPath?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized == loadedModelPath) return activeLoadedModel != null || normalized == null
        val scn = scene
        val loader = gltfModelLoader
        activeLoadedModel?.let { prev ->
            if (scn != null && loader != null) runCatching { loader.removeFromScene(prev, scn) }
            loader?.destroyModel(prev)
            activeLoadedModel = null
        }
        loadedModelPath = null
        if (normalized == null) return true
        if (scn == null || loader == null) return false
        val loaded =
            loader.loadGlbFile(
                java.io.File(normalized),
                maxTriangles = maxTrianglesFor(profile.tier),
            ) ?: return false
        loader.addToScene(loaded, scn)
        activeLoadedModel = loaded
        // Latch only after the model is fully in the scene (failed loads stay retryable).
        loadedModelPath = normalized
        cameraController.frameBounds(loaded.boundingBoxCenter, loaded.boundingBoxHalfExtent)
        return true
    }

    /** GL color texture id (0 if none). */
    val outputTextureId: Int get() = glColorTexture

    fun setTransparencyMode(mode: Stage3DTransparencyMode) {
        // Offscreen target is always composited via alpha-over (see renderStandaloneView).
        view?.blendMode = View.BlendMode.TRANSLUCENT
    }

    fun trimCaches() {
        engine?.flush()
        // Drop no persistent CPU caches; let GPU caches drain.
    }

    /** Release Filament + GL resources. Callable before `eglCore.destroy()`. */
    fun release() = destroy()

    /** Callable before `eglCore.destroy()`. */
    fun destroy() {
        activeLoadedModel?.let { prev ->
            val loader = gltfModelLoader
            val scn = scene
            if (loader != null && scn != null) runCatching { loader.removeFromScene(prev, scn) }
            loader?.destroyModel(prev)
        }
        activeLoadedModel = null
        loadedModelPath = null
        lightRig?.release()
        lightRig = null
        gltfModelLoader?.release()
        gltfModelLoader = null
        releaseOffscreenTarget()
        val e = engine
        if (e != null) {
            if (cameraEntity != 0) {
                runCatching { e.destroyCameraComponent(cameraEntity) }
                runCatching { EntityManager.get().destroy(cameraEntity) }
                cameraEntity = 0
            }
            view?.let { e.destroy(it) }
            scene?.let { e.destroy(it) }
            renderer?.let { e.destroy(it) }
            e.destroy()
        }
        cameraEntity = 0
        view = null
        scene = null
        renderer = null
        engine = null
        created = false
    }

    private fun releaseOffscreenTarget() {
        val e = engine
        renderTarget?.let { e?.destroy(it) }
        colorTexture?.let { e?.destroy(it) }
        depthTexture?.let { e?.destroy(it) }
        renderTarget = null
        colorTexture = null
        depthTexture = null
        if (glFramebuffer != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(glFramebuffer), 0)
            glFramebuffer = 0
        }
        if (glColorTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(glColorTexture), 0)
            glColorTexture = 0
        }
        if (glDepthTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(glDepthTexture), 0)
            glDepthTexture = 0
        }
        allocatedWidth = 0
        allocatedHeight = 0
    }

    companion object {
        /** Tier-3 triangle ceiling enforced in addition to [GlbValidator.MAX_TRIANGLES]. */
        const val TIER3_MAX_TRIANGLES: Long = 25_000L

        /** Pure-JVM resize check: true when the offscreen target must be reallocated. */
        internal fun needsTargetReallocation(
            allocatedWidth: Int,
            allocatedHeight: Int,
            resolvedWidth: Int,
            resolvedHeight: Int,
        ): Boolean = allocatedWidth != resolvedWidth || allocatedHeight != resolvedHeight

        /**
         * Pure-JVM creation gate: the engine is only marked created when the
         * offscreen target allocation succeeded and produced a render target.
         */
        fun resolveInitialCreationState(
            allocOk: Boolean,
            hasRenderTarget: Boolean,
        ): Boolean = allocOk && hasRenderTarget

        /** Triangle ceiling for [tier]: Tier-3 devices get the hardened 25k cap. */
        fun maxTrianglesFor(tier: HardwareTier): Long =
            if (tier == HardwareTier.TIER_3) TIER3_MAX_TRIANGLES else GlbValidator.MAX_TRIANGLES

        const val TIER3_VRAM_BUDGET_MB: Int = DeviceCapabilityProfile.TIER3_VRAM_BUDGET_MB
        const val TIER3_VRAM_BUDGET_BYTES: Long = TIER3_VRAM_BUDGET_MB.toLong() * 1024L * 1024L
        const val MAX_HALF_RES_WIDTH: Int = 960
        const val MAX_HALF_RES_HEIGHT: Int = 540
        const val COLOR_BYTES_PER_PIXEL: Long = 4L
        const val DEPTH_BYTES_PER_PIXEL: Long = 2L

        // GLES30.GL_DEPTH_COMPONENT16 = 0x81A5 (GLES20 has no constant; avoid API pulls).
        const val GLES30_GL_DEPTH_COMPONENT16: Int = 0x81A5

        /** ~5.2 MB half-res RGBA8+DEPTH16 at 960x540. */
        const val HALF_RES_960X540_BYTES: Long = 960L * 540L * (COLOR_BYTES_PER_PIXEL + DEPTH_BYTES_PER_PIXEL)
    }
}
