/*
 * Kinetix3D Studio — engine-render
 * Dedicated EGL/GLES render thread with a single-slot, non-blocking mailbox.
 * Phase 2 draws the test-only kernel; the DAG executor consumes the same plan.
 */

package com.kinetix3d.render

import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.MediaSourcePathValidator
import com.kinetix3d.media.MediaSourceValidation
import com.kinetix3d.media.PtsIndexRepository
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.DirtyRenderLock
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.render.plan.DagRenderPlanner
import com.kinetix3d.render.plan.RenderPlan
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RenderThread(
    filesDir: File,
    @Volatile
    private var sharedDecoderPool: DecoderPool? = null,
    private val ptsIndexRepository: PtsIndexRepository? = null,
    private val proxyCacheDirProvider: (() -> File)? = null,
) : AutoCloseable {
    private val thread = HandlerThread(THREAD_NAME).apply { start() }
    private val handler = Handler(thread.looper)
    private val pendingTicket = AtomicReference<RenderTicket?>(null)
    private val frameRequested = AtomicBoolean(false)
    private val planner = DagRenderPlanner()
    private val renderLock = DirtyRenderLock(File(filesDir, DirtyRenderLock.DIRECTORY_NAME))

    @Volatile
    private var profile: DeviceCapabilityProfile? = null

    @Volatile
    private var quirks: GpuCodecQuirks = GpuCodecQuirks()

    /** Last quirks actually applied on the GL thread (render-thread confined). */
    private var appliedQuirks: GpuCodecQuirks = GpuCodecQuirks()

    @Volatile
    private var sourcePath: String? = null

    @Volatile
    private var overlaySourcePath: String? = null

    @Volatile
    private var pausedForExport = false

    /** Last created source; used for honest backend/latched telemetry. */
    private var activeSource: SourceTexture? = null

    private var overlaySource: SourceTexture? = null

    @Volatile
    private var sourceErrorListener: ((String?) -> Unit)? = null

    /** Latest ticket ever submitted; never mutated in place (overrides merge on the render thread). */
    private val lastTicketRef = AtomicReference<RenderTicket?>(null)

    private var eglCore: EglCore? = null
    private var renderer: TestPatternRenderer? = null
    private var executor: DagRenderExecutor? = null
    private var pool: ReferenceCountedFboPool? = null
    private var fallbackDecoderPool: DecoderPool? = null

    /** Repository this thread created itself (never an externally injected one). */
    private var ownedPtsIndexRepository: PtsIndexRepository? = null

    /**
     * Resolves the `.ptsidx` repository on the render HandlerThread only
     * (never the UI thread): an injected repository wins, otherwise one is
     * lazily created over the proxy cache dir.
     */
    private fun resolvePtsIndexRepository(): PtsIndexRepository? {
        ptsIndexRepository?.let { return it }
        ownedPtsIndexRepository?.let { return it }
        val cacheDir = proxyCacheDirProvider?.invoke() ?: return null
        return PtsIndexRepository(cacheDir).also { ownedPtsIndexRepository = it }
    }

    /** API 26-30 have no OS SDR transfer key: the GLSL tone-mapper must own HDR->SDR. */
    private fun effectiveQuirks(
        base: GpuCodecQuirks,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): GpuCodecQuirks = if (sdkInt in 1..30) base.copy(forceSdrToneMap = true) else base

    private var surface: Surface? = null
    private var width = 1
    private var height = 1
    private var generation = 0L
    private var lastFrameNanos = 0L
    private var hasRenderedTicket = false
    private var unlatchedTicketRetries = 0
    private var latchWatchdogScheduled = false
    private var retryTicket: RenderTicket? = null
    private var lastRenderNanos = 0L
    private var emaFrameNanos = 0.0
    private var emaFps = 0.0
    private var lastStatsPostNanos = 0L
    private var lastLoggedLatched = false
    private var totalRenderedFrames = 0L

    @Volatile
    private var statsListener: ((RenderStats) -> Unit)? = null

    fun setStatsListener(listener: ((RenderStats) -> Unit)?) {
        statsListener = listener
    }

    /** Receives human-readable source failures (null when a source is clean/absent). */
    fun setSourceErrorListener(listener: ((String?) -> Unit)?) {
        sourceErrorListener = listener
    }

    @Volatile
    private var glslErrorsListener: ((List<com.kinetix3d.render.glsl.GlslError>) -> Unit)? = null

    fun setGlslErrorsListener(listener: ((List<com.kinetix3d.render.glsl.GlslError>) -> Unit)?) {
        glslErrorsListener = listener
    }

    fun setProfile(profile: DeviceCapabilityProfile) {
        this.profile = profile
        requestRender()
    }

    /**
     * Stores the latest quirks and applies them on the GL thread: when they
     * changed, the executor is rebuilt so DagRenderExecutor / Stage3DEngine
     * pick up the new kill-switch state, then the active ticket is re-rendered.
     */
    fun setQuirks(quirks: GpuCodecQuirks) {
        if (this.quirks == quirks) return
        this.quirks = quirks
        handler.post {
            if (appliedQuirks == quirks) return@post
            appliedQuirks = quirks
            cancelLatchWatchdog()
            unlatchedTicketRetries = 0
            retryTicket = null
            runCatching { eglCore?.makeCurrent() }
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            createSource()
            lastTicketRef.get()?.let { pendingTicket.set(it) }
            renderFrame()
        }
    }

    fun setSharedDecoderPool(pool: DecoderPool) {
        sharedDecoderPool = pool
    }

    @Volatile private var transientOverrides: com.kinetix3d.model.TransientOverrideMap =
        com.kinetix3d.model.TransientOverrideMap.EMPTY

    @Volatile private var onionSkinConfig: OnionSkinConfig = OnionSkinConfig()

    @Volatile private var loupeSpec: LoupeSpec = LoupeSpec()

    fun setTransientOverrides(overrides: com.kinetix3d.model.TransientOverrideMap) {
        transientOverrides = overrides
        // Never clobber a newer in-flight ticket and never mutate the last ticket:
        // the render thread merges overrides via ticket.overrides.merge(transientOverrides).
        if (pendingTicket.get() == null) {
            lastTicketRef.get()?.let { pendingTicket.compareAndSet(null, it) }
        }
        requestRender()
    }

    fun setOnionSkinConfig(config: OnionSkinConfig) {
        onionSkinConfig = config
        requestRender()
    }

    fun setLoupeSpec(spec: LoupeSpec) {
        loupeSpec = spec
        requestRender()
    }

    /** Releases transient Phase 4 caches (onion-skin rasters, etc.). Safe on render thread. */
    fun trimTransientCaches() {
        handler.post {
            // GL program/texture deletion requires the EGL context to be current.
            runCatching { eglCore?.makeCurrent() }
            executor?.trimCaches()
            executor?.onionSkinPass?.trimCaches()
            pool?.trim()
        }
    }

    fun pauseForExport(timeoutMs: Long = 1_500L) {
        pausedForExport = true
        if (Thread.currentThread() === thread) {
            cancelLatchWatchdog()
            runCatching { eglCore?.makeCurrent() }
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            return
        }
        val latch = CountDownLatch(1)
        val posted =
            handler.post {
                try {
                    cancelLatchWatchdog()
                    runCatching { eglCore?.makeCurrent() }
                    executor?.close()
                    executor = null
                    activeSource = null
                    overlaySource = null
                } finally {
                    latch.countDown()
                }
            }
        if (posted) {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        }
    }

    fun resumeAfterExport() {
        pausedForExport = false
        handler.post {
            cancelLatchWatchdog()
            unlatchedTicketRetries = 0
            retryTicket = null
            if (eglCore != null && executor == null) {
                createSource()
                lastTicketRef.get()?.let { pendingTicket.set(it) }
                renderFrame()
            }
        }
    }

    fun setSourcePath(path: String?) {
        handler.post {
            if (sourcePath == path) return@post
            sourcePath = path
            runCatching { eglCore?.makeCurrent() }
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            cancelLatchWatchdog()
            unlatchedTicketRetries = 0
            createSource()
            frameRequested.set(false)
            lastLoggedLatched = false
            hasRenderedTicket = false
            lastTicketRef.get()?.let { pendingTicket.set(it) }
            renderFrame()
        }
    }

    fun setOverlaySourcePath(path: String?) {
        handler.post {
            if (overlaySourcePath == path) return@post
            overlaySourcePath = path
            runCatching { eglCore?.makeCurrent() }
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            cancelLatchWatchdog()
            unlatchedTicketRetries = 0
            createSource()
            frameRequested.set(false)
            lastLoggedLatched = false
            hasRenderedTicket = false
            lastTicketRef.get()?.let { pendingTicket.set(it) }
            renderFrame()
        }
    }

    fun setTicket(ticket: RenderTicket) {
        lastTicketRef.set(ticket)
        pendingTicket.set(ticket)
        requestRender()
    }

    fun onSurfaceCreated(surface: Surface) {
        handler.post {
            this.surface = surface
            initializeGl()
        }
    }

    fun onSurfaceChanged(
        width: Int,
        height: Int,
    ) {
        handler.post {
            cancelLatchWatchdog()
            unlatchedTicketRetries = 0
            retryTicket = null
            this.width = width.coerceAtLeast(1)
            this.height = height.coerceAtLeast(1)
            val core = eglCore
            val window = surface
            if (core != null && window != null && core.querySurfaceSize() != (this.width to this.height)) {
                val recreated = core.createWindowSurface(window) && core.makeCurrent()
                if (!recreated) {
                    Log.w(TAG, "EGL window surface recreate failed on size change")
                }
            }
            lastTicketRef.get()?.let { pendingTicket.set(it) }
            renderFrame()
        }
    }

    fun onSurfaceDestroyed() {
        if (Thread.currentThread() === thread) {
            releaseGl()
            return
        }
        val latch = CountDownLatch(1)
        if (handler.post {
                try {
                    releaseGl()
                } finally {
                    latch.countDown()
                }
            }
        ) {
            runCatching { latch.await(SURFACE_DESTROY_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
    }

    fun requestRender() {
        handler.post { renderFrame() }
    }

    /** Coalesced re-render triggered by a decoded video frame. */
    private fun requestFrame() {
        if (!frameRequested.compareAndSet(false, true)) return
        handler.post {
            frameRequested.set(false)
            lastTicketRef.get()?.let { pendingTicket.compareAndSet(null, it) }
            renderFrame()
        }
    }

    private fun initializeGl() {
        releaseGl()
        val core = EglCore()
        if (!core.initialize()) {
            Log.e(TAG, "EGL initialize failed")
            return
        }
        val window = surface
        if (window == null || !core.createWindowSurface(window)) {
            Log.e(TAG, "EGL window surface failed")
            core.destroy()
            return
        }
        if (!core.makeCurrent()) {
            Log.e(TAG, "EGL makeCurrent failed")
            core.destroy()
            return
        }
        val pattern = TestPatternRenderer()
        if (!pattern.initialize()) {
            Log.e(TAG, "test pattern shader failed")
            runCatching { pattern.release() }
            core.destroy()
            return
        }
        val budgetMb = profile?.safeVramBudgetMb ?: DeviceCapabilityProfile.TIER2_VRAM_BUDGET_MB
        val fboPool = ReferenceCountedFboPool(budgetMb.toLong() * 1024L * 1024L)
        eglCore = core
        renderer = pattern
        pool = fboPool
        hasRenderedTicket = false
        Log.d(TAG, "EGL ready es3=${core.isEs3}")
        lastTicketRef.get()?.let { pendingTicket.compareAndSet(null, it) }
        createSource()
        renderFrame()
    }

    private fun ensureDecoderPool(): DecoderPool {
        sharedDecoderPool?.let { return it }
        val existing = fallbackDecoderPool
        if (existing != null) return existing
        val decoders = (profile?.maxHwDecoders ?: DEFAULT_HW_DECODERS).coerceAtLeast(1)
        val created = DecoderPool(capacity = decoders, reserved = if (decoders > 1) 1 else 0)
        fallbackDecoderPool = created
        Log.d(TAG, "fallback decoder pool capacity=${created.capacity} reserved=${created.stats().reserved}")
        return created
    }

    private fun createSource() {
        val core = eglCore ?: return
        val fboPool = pool ?: return
        if (pausedForExport) return
        if (!core.isEs3) {
            Log.w(TAG, "ES2 context; DAG executor disabled")
            return
        }
        val path = sourcePath
        if (path == null) {
            // Clean Obsidian empty canvas: never a synthetic checkerboard pattern.
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            sourceErrorListener?.invoke(null)
            return
        }
        val validation = MediaSourcePathValidator.validateLocalPath(path)
        if (validation !is MediaSourceValidation.Valid) {
            executor?.close()
            executor = null
            activeSource = null
            overlaySource = null
            pendingTicket.set(null)
            Log.w(TAG, "Source validation failed for $path: $validation")
            sourceErrorListener?.invoke(
                MediaSourcePathValidator.userMessageFor(validation, File(path).name),
            )
            return
        }
        val resolvedPath = validation.path
        val decoderLeases = ensureDecoderPool()
        val renderQuirks = effectiveQuirks(quirks)
        val ptsRepo = resolvePtsIndexRepository()
        val source =
            if (isVideoPath(resolvedPath)) {
                MediaCodecSource(
                    path = resolvedPath,
                    decoderPool = decoderLeases,
                    onFrameAvailable = { requestFrame() },
                    onSourceError = { msg -> sourceErrorListener?.invoke(msg) },
                    quirks = renderQuirks,
                    ptsIndexRepository = ptsRepo,
                )
            } else {
                MediaSource(resolvedPath)
            }
        val overlayPath = overlaySourcePath
        // A bad overlay path must never abort the primary video: validate it and
        // fall back to no overlay instead of failing dag.initialize().
        val overlayValidation = overlayPath?.let { MediaSourcePathValidator.validateLocalPath(it) }
        val overlay =
            if (overlayValidation is MediaSourceValidation.Valid) {
                if (isVideoPath(overlayValidation.path)) {
                    MediaCodecSource(
                        path = overlayValidation.path,
                        decoderPool = decoderLeases,
                        onFrameAvailable = { requestFrame() },
                        onSourceError = { msg -> sourceErrorListener?.invoke(msg) },
                        quirks = renderQuirks,
                        ptsIndexRepository = ptsRepo,
                    )
                } else {
                    MediaSource(overlayValidation.path)
                }
            } else {
                if (overlayPath != null) {
                    Log.w(TAG, "Overlay source validation failed for $overlayPath: $overlayValidation")
                }
                null
            }
        val dag =
            DagRenderExecutor(
                fboPool,
                source,
                overlay,
                eglCore = core,
                profile = profile ?: DeviceCapabilityProfile.tier2Default(),
                quirks = quirks,
                onGlslErrors = { errors -> glslErrorsListener?.invoke(errors) },
            )
        val initResult =
            runCatching { dag.initialize() }
                .onFailure { t ->
                    Log.e(
                        TAG,
                        "DAG executor init failed for $resolvedPath: ${t.javaClass.simpleName}: ${t.message}",
                        t,
                    )
                }
        if (initResult.getOrDefault(false)) {
            executor = dag
            activeSource = source
            overlaySource = overlay
            sourceErrorListener?.invoke(null)
        } else {
            val cause = initResult.exceptionOrNull()
            val detail =
                cause?.let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
                    ?: "decoder/GL init returned false"
            Log.e(TAG, "DAG executor initialization failed for $resolvedPath ($detail)")
            sourceErrorListener?.invoke("Could not open ${File(resolvedPath).name}: $detail")
            activeSource = null
            overlaySource = null
            pendingTicket.set(null)
            dag.close()
        }
    }

    private fun renderFrame() {
        renderFrameInternal()
    }

    private fun renderFrameInternal() {
        val core = eglCore ?: return
        val pattern = renderer ?: return
        val fboPool = pool ?: return
        // Phase 5B hardening: makeCurrent BEFORE any GL; single fence inside; always glDeleteSync in finally.
        if (!core.makeCurrent()) return
        var sync: Long = 0L
        try {
            renderFrameContent(core, pattern, fboPool)
            // Single-fence pacing: at most one glFenceSync per frame, and a bounded
            // client wait so CPU submission never runs unboundedly ahead of the GPU.
            if (core.isEs3) {
                sync = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                if (sync != 0L) {
                    GLES30.glClientWaitSync(
                        sync,
                        GLES30.GL_SYNC_FLUSH_COMMANDS_BIT,
                        FENCE_WAIT_TIMEOUT_NANOS,
                    )
                }
            }
        } finally {
            if (sync != 0L) GLES30.glDeleteSync(sync)
        }
    }

    private fun renderFrameContent(
        core: EglCore,
        pattern: TestPatternRenderer,
        fboPool: ReferenceCountedFboPool,
    ) {
        val startNanos = System.nanoTime()
        // Phase 6D: every rendered frame advances the breadcrumb generation exactly once.
        generation = (generation + 1L).coerceAtLeast(1L)

        if (sourcePath == null) {
            pendingTicket.set(null)
            renderEmptyCanvas(core, startNanos)
            return
        }

        val ticket = pendingTicket.get()
        if (ticket != null) {
            if (ticket !== retryTicket) {
                retryTicket = ticket
                unlatchedTicketRetries = 0
            }
            if (executor == null) {
                if (!pausedForExport) {
                    cancelLatchWatchdog()
                    unlatchedTicketRetries = 0
                    pendingTicket.compareAndSet(ticket, null)
                }
                return
            }
            val plan =
                runCatching {
                    planner.plan(
                        graph = ticket.graph,
                        comp = ticket.state.activeComposition().settings,
                        previewScale = ticket.previewScale,
                        profile = profile ?: DeviceCapabilityProfile.tier2Default(),
                    )
                }.getOrNull()
            if (plan == null) {
                cancelLatchWatchdog()
                unlatchedTicketRetries = 0
                pendingTicket.compareAndSet(ticket, null)
            } else {
                val needsCompositeFbo =
                    (ticket.loupeSpec.active || ticket.onionSkinConfig.enabled)
                val compositeHandle =
                    if (needsCompositeFbo) {
                        fboPool.acquire(width, height)
                    } else {
                        null
                    }
                val targetFboId = compositeHandle?.framebufferId ?: 0
                try {
                    // Phase 6D: breadcrumb + Safe Recovery auto-bypass around the DAG frame.
                    runCatching {
                        renderLock.beginFrame(
                            generation,
                            ticket.compareNodeId?.hashCode()?.toLong() ?: 0L,
                        )
                    }
                    val rendered =
                        executor?.render(
                            plan = plan,
                            graph = ticket.graph,
                            windowWidth = width,
                            windowHeight = height,
                            ptsUs = ticket.ptsUs,
                            playing = ticket.playing,
                            overlayPtsUs = ticket.overlayPtsUs,
                            targetFboId = targetFboId,
                            polygons = ticket.polygons,
                            overrides = ticket.overrides.merge(transientOverrides),
                            clipTransform = ticket.clipTransform,
                            activeClipId = ticket.activeClipId,
                            clipLocalPtsUs = ticket.clipLocalPtsUs,
                            overlayClipTransform = ticket.overlayClipTransform,
                            overlayClipId = ticket.overlayClipId,
                            overlayClipLocalPtsUs = ticket.overlayClipLocalPtsUs,
                            compareNodeId = ticket.compareNodeId,
                            splitFraction = ticket.splitFraction,
                            profile = profile ?: DeviceCapabilityProfile.tier2Default(),
                            export = false,
                            audioBass = ticket.audioBass,
                            audioMid = ticket.audioMid,
                            audioHigh = ticket.audioHigh,
                            audioRms = ticket.audioRms,
                        ) ?: false
                    if (rendered) {
                        if (compositeHandle != null) {
                            // Bind FBO 0 for preview overlays/output.
                            android.opengl.GLES20.glBindFramebuffer(android.opengl.GLES20.GL_FRAMEBUFFER, 0)
                            android.opengl.GLES20.glViewport(0, 0, width, height)
                            android.opengl.GLES20.glDisable(android.opengl.GLES20.GL_SCISSOR_TEST)
                            android.opengl.GLES20.glClearColor(0f, 0f, 0f, 1f)
                            android.opengl.GLES20.glClear(android.opengl.GLES20.GL_COLOR_BUFFER_BIT)

                            // Blit composite to window (base image).
                            android.opengl.GLES30.glBindFramebuffer(
                                android.opengl.GLES30.GL_READ_FRAMEBUFFER,
                                compositeHandle.framebufferId,
                            )
                            android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_DRAW_FRAMEBUFFER, 0)
                            android.opengl.GLES30.glBlitFramebuffer(
                                0,
                                0,
                                width,
                                height,
                                0,
                                0,
                                width,
                                height,
                                android.opengl.GLES20.GL_COLOR_BUFFER_BIT,
                                android.opengl.GLES20.GL_LINEAR,
                            )
                            android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_READ_FRAMEBUFFER, 0)
                            android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_DRAW_FRAMEBUFFER, 0)

                            // Onion skin overlay (analytical-only when budget <= 18MB).
                            val onionPlan =
                                OnionSkinPolicy.plan(
                                    config = ticket.onionSkinConfig,
                                    isExport = false,
                                    safeVramBudgetMb =
                                        (profile ?: DeviceCapabilityProfile.tier2Default())
                                            .safeVramBudgetMb,
                                )
                            if (onionPlan.enabled) {
                                // Analytical-only mode: no raster snapshots drawn (0 MB extra VRAM).
                                // Raster slots (when enabled by policy) would be drawn here.
                                executor?.onionSkinPass?.ensureCreated()
                            }

                            // Loupe overlay samples the compositeFbo texture.
                            executor?.loupeOverlayPass?.render(
                                sourceTextureId = compositeHandle.textureId,
                                spec = ticket.loupeSpec,
                                viewportWidthPx = width,
                                viewportHeightPx = height,
                                isExport = false,
                            )
                        }
                        if (core.swapBuffers()) {
                            val fullyLatched =
                                MediaCodecProxyLatchPolicy.shouldMarkTicketRendered(
                                    hasActiveSource = activeSource != null,
                                    isSourceFrameReady = activeSource?.isFrameReady == true,
                                    hasOverlaySource = overlaySource != null,
                                    isOverlayFrameReady = overlaySource?.isFrameReady == true,
                                )
                            // A presented frame must never be overwritten by TestPatternRenderer.
                            hasRenderedTicket = true
                            if (fullyLatched) {
                                unlatchedTicketRetries = 0
                                cancelLatchWatchdog()
                                pendingTicket.compareAndSet(ticket, null)
                            } else {
                                noteUnlatchedRetry(ticket)
                            }
                            recordFrame(
                                startNanos = startNanos,
                                plan = plan,
                                backend = backendFor(activeSource),
                                latched = activeSource?.isFrameReady ?: false,
                                sourceName = sourceName(),
                                passCount = plan.passes.size,
                            )
                            return
                        }
                        noteUnlatchedRetry(ticket)
                    } else {
                        noteUnlatchedRetry(ticket)
                    }
                } finally {
                    // Never strand the breadcrumb in ACTIVE_RECORD on a recoverable
                    // failure (render false/throw or failed swap); process death skips this.
                    runCatching { renderLock.clearAfterSwap() }
                    compositeHandle?.let { fboPool.release(it) }
                }
            }
        }

        if (hasRenderedTicket) return

        val now = System.nanoTime()
        val timeSeconds =
            if (lastFrameNanos == 0L) {
                0f
            } else {
                ((now - lastFrameNanos) / 1_000_000_000f).coerceAtMost(10f)
            }
        lastFrameNanos = now
        runCatching { renderLock.beginFrame(generation, 0L) }
        try {
            val drawn = pattern.drawToWindow(fboPool, width, height, timeSeconds, core.isEs3)
            if (drawn && core.swapBuffers()) {
                recordFrame(
                    startNanos = startNanos,
                    plan = null,
                    backend = RenderBackend.TEST_PATTERN,
                    latched = false,
                    sourceName = sourceName(),
                    passCount = 0,
                )
            } else {
                Log.w(TAG, "frame draw/swap failed")
            }
        } finally {
            runCatching { renderLock.clearAfterSwap() }
        }
    }

    /** Delayed watchdog: re-queues the last ticket when a missed frame callback strands a paused player. */
    private val latchWatchdogRunnable =
        Runnable {
            latchWatchdogScheduled = false
            if (eglCore == null || pausedForExport) return@Runnable
            if (pendingTicket.get() == null) {
                if (unlatchedTicketRetries > 0 &&
                    unlatchedTicketRetries < LatchWatchdogPolicy.DEFAULT_MAX_RETRIES
                ) {
                    lastTicketRef.get()?.let { pendingTicket.compareAndSet(null, it) }
                }
            }
            if (pendingTicket.get() != null) renderFrame()
        }

    private fun cancelLatchWatchdog() {
        handler.removeCallbacks(latchWatchdogRunnable)
        latchWatchdogScheduled = false
    }

    /** Bounded retry for a ticket that is not yet fully latched; never re-plans forever. */
    private fun noteUnlatchedRetry(ticket: RenderTicket) {
        val decision =
            LatchWatchdogPolicy.nextRetryDecision(
                currentRetries = unlatchedTicketRetries,
                watchdogAlreadyScheduled = latchWatchdogScheduled,
                hasEgl = eglCore != null,
                pausedForExport = pausedForExport,
            )
        unlatchedTicketRetries = decision.nextRetries
        if (decision.clearPendingTicket) pendingTicket.compareAndSet(ticket, null)
        if (decision.cancelWatchdog) cancelLatchWatchdog()
        if (decision.scheduleWatchdog) {
            latchWatchdogScheduled = true
            handler.postDelayed(latchWatchdogRunnable, UNLATCHED_WATCHDOG_DELAY_MS)
        }
    }

    /**
     * Clean Obsidian empty canvas for sourcePath == null: clears the window
     * surface to #0A0B0E, swaps, and reports backend=EMPTY latched=false.
     */
    private fun renderEmptyCanvas(
        core: EglCore,
        startNanos: Long,
    ) {
        cancelLatchWatchdog()
        unlatchedTicketRetries = 0
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0.039f, 0.043f, 0.055f, 1.0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        runCatching { renderLock.beginFrame(generation, 0L) }
        try {
            if (core.swapBuffers()) {
                recordFrame(
                    startNanos = startNanos,
                    plan = null,
                    backend = RenderBackend.EMPTY,
                    latched = false,
                    sourceName = "none",
                    passCount = 0,
                )
            } else {
                Log.w(TAG, "empty canvas swap failed")
            }
        } finally {
            runCatching { renderLock.clearAfterSwap() }
        }
    }

    private fun backendFor(source: SourceTexture?): RenderBackend =
        when (source) {
            is MediaCodecSource -> RenderBackend.DAG_VIDEO
            is MediaSource -> RenderBackend.DAG_IMAGE
            else -> RenderBackend.EMPTY
        }

    private fun sourceName(): String = sourcePath?.let { File(it).name } ?: "none"

    private fun recordFrame(
        startNanos: Long,
        plan: RenderPlan?,
        backend: RenderBackend,
        latched: Boolean,
        sourceName: String,
        passCount: Int,
    ) {
        val now = System.nanoTime()
        val frameNanos = (now - startNanos).coerceAtLeast(0L)
        totalRenderedFrames++
        emaFrameNanos =
            if (emaFrameNanos == 0.0) {
                frameNanos.toDouble()
            } else {
                emaFrameNanos * 0.9 + frameNanos * 0.1
            }
        if (lastRenderNanos != 0L) {
            val interval = (now - lastRenderNanos).coerceAtLeast(1L)
            val fps = 1_000_000_000.0 / interval
            emaFps = if (emaFps == 0.0) fps else emaFps * 0.9 + fps * 0.1
        }
        lastRenderNanos = now
        val latchRisingEdge = latched && !lastLoggedLatched
        if (!latchRisingEdge && now - lastStatsPostNanos < STATS_INTERVAL_NANOS) return
        lastStatsPostNanos = now
        lastLoggedLatched = latched
        Log.d(
            "KinetixRenderStats",
            "frames=$totalRenderedFrames fps=${String.format(java.util.Locale.US, "%.1f", emaFps)} " +
                "frameMs=${String.format(java.util.Locale.US, "%.2f", emaFrameNanos / 1_000_000.0)} " +
                "tiles=${plan?.tiles?.size ?: 0} backend=${backend.name} latched=$latched " +
                "source=$sourceName passes=$passCount",
        )
        statsListener?.invoke(
            RenderStats(
                fps = emaFps.toFloat(),
                frameMillis = (emaFrameNanos / 1_000_000.0).toFloat(),
                tiles = plan?.tiles?.size ?: 0,
                format = plan?.format?.name.orEmpty(),
            ),
        )
    }

    private fun releaseGl() {
        cancelLatchWatchdog()
        unlatchedTicketRetries = 0
        retryTicket = null
        runCatching { eglCore?.makeCurrent() }
        // Phase 6D: Filament stage must be destroyed while the EGL context is current,
        // strictly BEFORE eglCore.destroy().
        runCatching { executor?.destroyStage3D() }
        executor?.close()
        executor = null
        activeSource = null
        overlaySource = null
        renderer?.release()
        renderer = null
        pool?.close()
        pool = null
        eglCore?.destroy()
        eglCore = null
    }

    override fun close() {
        handler.post {
            releaseGl()
            ownedPtsIndexRepository?.close()
            ownedPtsIndexRepository = null
            fallbackDecoderPool?.close()
            fallbackDecoderPool = null
            renderLock.close()
            cancelLatchWatchdog()
            thread.quitSafely()
        }
        if (Thread.currentThread() !== thread) {
            runCatching { thread.join(SURFACE_DESTROY_TIMEOUT_MS) }
        }
    }

    companion object {
        private const val TAG = "KinetixRenderThread"
        private const val THREAD_NAME = "KinetixRenderThread"
        private const val DEFAULT_HW_DECODERS = 4
        private const val STATS_INTERVAL_NANOS = 250_000_000L
        private const val SURFACE_DESTROY_TIMEOUT_MS = 1_500L
        private const val UNLATCHED_WATCHDOG_DELAY_MS = 32L

        /** Bounded GPU fence wait: never ANR/hang on a stalled driver. */
        private const val FENCE_WAIT_TIMEOUT_NANOS: Long = 16_000_000L
    }
}

/** Honest classification of the output actually presented for a frame. */
enum class RenderBackend { DAG_VIDEO, DAG_IMAGE, EMPTY, TEST_PATTERN }

/** Case-insensitive video container check shared across source selection. */
fun isVideoPath(path: String): Boolean {
    val p = path.lowercase()
    return p.endsWith(".mp4") ||
        p.endsWith(".mov") ||
        p.endsWith(".m4v") ||
        p.endsWith(".mkv") ||
        p.endsWith(".webm") ||
        p.endsWith(".3gp")
}

/** Outcome of one unlatched retry: counter advance plus the watchdog actions to apply. */
data class WatchdogDecision(
    val nextRetries: Int,
    val clearPendingTicket: Boolean,
    val scheduleWatchdog: Boolean,
    val cancelWatchdog: Boolean,
)

/** Pure-JVM latch-watchdog policy, public so :ui-studio smoke tests can verify it cross-module. */
object LatchWatchdogPolicy {
    const val DEFAULT_MAX_RETRIES: Int = 6

    fun nextRetryDecision(
        currentRetries: Int,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        watchdogAlreadyScheduled: Boolean,
        hasEgl: Boolean,
        pausedForExport: Boolean,
    ): WatchdogDecision {
        val nextRetries = currentRetries + 1
        val exhausted = nextRetries >= maxRetries
        return WatchdogDecision(
            nextRetries = nextRetries,
            clearPendingTicket = exhausted,
            scheduleWatchdog = !exhausted && !watchdogAlreadyScheduled && hasEgl && !pausedForExport,
            cancelWatchdog = exhausted,
        )
    }
}
