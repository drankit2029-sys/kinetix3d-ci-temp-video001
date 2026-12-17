/*
 * Kinetix3D Studio — engine-render
 * SurfaceView host for the Phase 2 RenderThread. The demo ticket exercises the
 * planner and the test kernel until the timeline/UI project state lands.
 */

package com.kinetix3d.render

import android.content.Context
import android.graphics.PixelFormat
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.CompositionGraph
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.glsl.GlslError
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class KinetixRenderView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : SurfaceView(context, attrs),
        SurfaceHolder.Callback {
        private val appContext = context.applicationContext

        // TASK-011A contract: applicationInfo.dataDir keeps StrictMode disk I/O
        // off the main thread (never context.filesDir on cold start).
        private val renderThread =
            RenderThread(
                filesDir = File(context.applicationInfo.dataDir, "files"),
                proxyCacheDirProvider = {
                    File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "proxies")
                },
            )
        private var profile = DeviceCapabilityProfile.tier2Default()

        @Volatile
        private var quirks = GpuCodecQuirks()

        /** Latest applied GPU/codec quirks (export service reads this off the UI thread). */
        val currentQuirks: GpuCodecQuirks get() = quirks

        private var projectState: ProjectState? = null
        private var projectGraph: NodeGraph? = null
        private var currentSourcePath: String? = null
        private var hasSetSourcePath = false
        private var playheadUs = 0L
        private var lastPostedPlayheadUs = -1L
        private var lastPostedOverlayPtsUs = -1L
        private var ticketPosted = false
        private var isPlaying = false
        private var previewScale = 0.25f
        private var overlayPtsUs = 0L
        private var transientOverrides: TransientOverrideMap = TransientOverrideMap.EMPTY
        private var onionSkinConfig: OnionSkinConfig = OnionSkinConfig()
        private var loupeSpec: LoupeSpec = LoupeSpec()
        private var polygons: Map<String, com.kinetix3d.model.PolygonShape> = emptyMap()
        private var viewerCompareNodeId: String? = null
        private var viewerSplitFraction: Float = 1f
        private var audioBass = 0f
        private var audioMid = 0f
        private var audioHigh = 0f
        private var audioRms = 0f
        private var selectedClipId: String? = null
        private val released = AtomicBoolean(false)

        // TASK-032 §2.2: fixture lookup runs off the UI thread (StrictMode
        // DiskReadViolation during view construction); cancelled in release().
        private val autoloadScope = CoroutineScope(SupervisorJob() + autoloadDispatcher)

        fun setSelectedClipId(clipId: String?) {
            if (selectedClipId == clipId) return
            selectedClipId = clipId
            if (ticketPosted) postDemoTicket()
        }

        /** Preview telemetry callback, delivered on the UI thread. */
        var onStats: ((RenderStats) -> Unit)? = null

        /** Human-readable media/source error, delivered on the UI thread; null clears it. */
        var onSourceError: ((String?) -> Unit)? = null

        private val glslErrorsMutable = MutableStateFlow<List<GlslError>>(emptyList())

        /** Structured live-GLSL compile errors from the last sandbox compile. */
        val glslErrors: StateFlow<List<GlslError>> = glslErrorsMutable.asStateFlow()

        init {
            if (allowTestFixtureAutoload) {
                autoloadScope.launch {
                    val autoloadPath = findTestMedia(appContext)
                    if (autoloadPath != null && !released.get()) {
                        post {
                            // An explicit setSourcePath(...) or release() always wins.
                            if (!released.get() && !hasSetSourcePath) {
                                currentSourcePath = autoloadPath
                                hasSetSourcePath = true
                                renderThread.setSourcePath(autoloadPath)
                            }
                        }
                    }
                }
            }
            renderThread.setStatsListener { stats -> post { onStats?.invoke(stats) } }
            renderThread.setSourceErrorListener { message -> post { onSourceError?.invoke(message) } }
            renderThread.setGlslErrorsListener { errors -> glslErrorsMutable.value = errors }
            holder.addCallback(this)
            holder.setFormat(PixelFormat.RGBX_8888)
        }

        fun setDecoderPool(pool: DecoderPool) {
            renderThread.setSharedDecoderPool(pool)
        }

        fun setSourcePath(path: String?) {
            // Deduplicate identical pushes only after an explicit set (or for non-null
            // matches) so an initial setSourcePath(null) still clears cleanly.
            if ((hasSetSourcePath && currentSourcePath == path) ||
                (path != null && currentSourcePath == path)
            ) {
                return
            }
            hasSetSourcePath = true
            currentSourcePath = path
            renderThread.setSourcePath(path)
        }

        fun setOverlaySourcePath(path: String?) {
            renderThread.setOverlaySourcePath(path)
        }

        fun setOverlayPtsUs(ptsUs: Long) {
            setPlaybackState(playheadUs, ptsUs, isPlaying)
        }

        fun setDeviceProfile(profile: DeviceCapabilityProfile) {
            if (this.profile == profile) return
            this.profile = profile
            renderThread.setProfile(profile)
            if (ticketPosted) postDemoTicket()
        }

        /** Applies live GPU/codec quirks; unchanged values are deduplicated. */
        fun setQuirks(quirks: GpuCodecQuirks) {
            if (this.quirks == quirks) return
            this.quirks = quirks
            renderThread.setQuirks(quirks)
            if (ticketPosted) postDemoTicket()
        }

        fun setTransientOverrides(overrides: TransientOverrideMap) {
            transientOverrides = overrides
            renderThread.setTransientOverrides(overrides)
            if (ticketPosted) postDemoTicket()
        }

        fun setOnionSkinConfig(config: OnionSkinConfig) {
            onionSkinConfig = config
            renderThread.setOnionSkinConfig(config)
            if (ticketPosted) postDemoTicket()
        }

        fun setLoupeSpec(spec: LoupeSpec) {
            loupeSpec = spec
            renderThread.setLoupeSpec(spec)
            if (ticketPosted) postDemoTicket()
        }

        /** Phase 5B A/B split: compare node id + split fraction. */
        fun setViewerSplit(
            compareNodeId: String?,
            splitFraction: Float,
        ) {
            viewerCompareNodeId = compareNodeId
            viewerSplitFraction = RenderViewInputSanitizer.sanitizeViewerSplitFraction(splitFraction)
            if (ticketPosted) postDemoTicket()
        }

        fun setPolygons(polygons: Map<String, com.kinetix3d.model.PolygonShape>) {
            this.polygons = polygons
            if (ticketPosted) postDemoTicket()
        }

        fun trimMemory() {
            renderThread.trimTransientCaches()
        }

        fun setProjectState(
            state: ProjectState,
            graph: NodeGraph,
        ) {
            if (projectState == state && projectGraph == graph) return
            projectState = state
            projectGraph = graph
            if (ticketPosted) postDemoTicket()
        }

        fun setPlayheadUs(ptsUs: Long) {
            setPlaybackState(ptsUs, overlayPtsUs, isPlaying)
        }

        fun setPlaying(playing: Boolean) {
            setPlaybackState(playheadUs, overlayPtsUs, playing)
        }

        fun setPlaybackState(
            playheadUs: Long,
            overlayPtsUs: Long,
            playing: Boolean,
        ) {
            val isColdStart = lastPostedPlayheadUs < 0L
            if (!AutoloadPlaybackPolicy.shouldPostPlaybackTicket(
                    isColdStart = isColdStart,
                    playheadUs = playheadUs,
                    lastPostedPlayheadUs = lastPostedPlayheadUs,
                    overlayPtsUs = overlayPtsUs,
                    lastPostedOverlayPtsUs = lastPostedOverlayPtsUs,
                    playing = playing,
                    currentPlaying = isPlaying,
                )
            ) {
                return
            }
            this.playheadUs = playheadUs
            this.overlayPtsUs = overlayPtsUs
            this.isPlaying = playing
            lastPostedPlayheadUs = playheadUs
            lastPostedOverlayPtsUs = overlayPtsUs
            if (ticketPosted) postDemoTicket()
        }

        fun setPreviewScale(scale: Float) {
            val clamped = RenderViewInputSanitizer.sanitizePreviewScale(scale)
            if (previewScale == clamped) return
            previewScale = clamped
            if (ticketPosted) postDemoTicket()
        }

        /**
         * Feeds live audio-reactive bands without Compose recomposition: updates
         * the posted [RenderTicket] only when a band moves by more than the
         * 0.005f hysteresis deadband (or transitions to exact 0f on clear).
         * Sub-deadband samples keep the last posted bands as the reference.
         */
        fun setAudioBands(
            bass: Float,
            mid: Float,
            high: Float,
            rms: Float,
        ) {
            val newBass = sanitizeBand(bass)
            val newMid = sanitizeBand(mid)
            val newHigh = sanitizeBand(high)
            val newRms = sanitizeBand(rms)
            val changed =
                abs(newBass - audioBass) > AUDIO_BAND_HYSTERESIS ||
                    abs(newMid - audioMid) > AUDIO_BAND_HYSTERESIS ||
                    abs(newHigh - audioHigh) > AUDIO_BAND_HYSTERESIS ||
                    abs(newRms - audioRms) > AUDIO_BAND_HYSTERESIS ||
                    (newBass == 0f && audioBass != 0f) ||
                    (newMid == 0f && audioMid != 0f) ||
                    (newHigh == 0f && audioHigh != 0f) ||
                    (newRms == 0f && audioRms != 0f)
            if (!changed) return
            audioBass = newBass
            audioMid = newMid
            audioHigh = newHigh
            audioRms = newRms
            if (ticketPosted) postDemoTicket()
        }

        private fun sanitizeBand(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

        fun pauseForExport(timeoutMs: Long = 1_500L) {
            renderThread.pauseForExport(timeoutMs)
        }

        fun resumeAfterExport() {
            renderThread.resumeAfterExport()
        }

        fun release() {
            if (!released.compareAndSet(false, true)) return
            autoloadScope.cancel()
            holder.removeCallback(this)
            onStats = null
            onSourceError = null
            renderThread.close()
        }

        override fun surfaceCreated(holder: SurfaceHolder) {
            renderThread.onSurfaceCreated(holder.surface)
            postDemoTicket()
        }

        override fun surfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {
            renderThread.onSurfaceChanged(width, height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            renderThread.onSurfaceDestroyed()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
        }

        private fun postDemoTicket() {
            ticketPosted = true
            val state = projectState ?: demoState()
            val comp = state.activeComposition()
            val activeClip = selectBaseVideoClip(comp, playheadUs)
            val remappedPtsUs =
                if (activeClip != null) {
                    ClipTimeRemapEvaluator.evaluateSourcePtsUs(activeClip, playheadUs)
                } else {
                    playheadUs
                }
            val clipLocalPtsUs =
                activeClip?.let { (playheadUs - it.timelineInUs).coerceIn(0L, it.durationUs) } ?: playheadUs
            val activeOverlayClip = selectOverlayVideoClip(comp, playheadUs, selectedClipId)
            val remappedOverlayPtsUs =
                if (activeOverlayClip != null) {
                    ClipTimeRemapEvaluator.evaluateSourcePtsUs(activeOverlayClip, playheadUs)
                } else {
                    overlayPtsUs
                }
            val overlayClipLocalPtsUs =
                activeOverlayClip?.let { (playheadUs - it.timelineInUs).coerceIn(0L, it.durationUs) } ?: overlayPtsUs
            renderThread.setTicket(
                RenderTicket(
                    state = state,
                    overrides = transientOverrides,
                    ptsUs = remappedPtsUs,
                    previewScale = previewScale,
                    generation = 1L,
                    graph = projectGraph ?: demoClipGraph(),
                    playing = isPlaying,
                    overlayPtsUs = remappedOverlayPtsUs,
                    onionSkinConfig = onionSkinConfig,
                    loupeSpec = loupeSpec,
                    polygons = comp.polygons + this.polygons,
                    compareNodeId = viewerCompareNodeId,
                    splitFraction = viewerSplitFraction,
                    clipTransform = activeClip?.transform ?: TransformBlock(),
                    activeClipId = activeClip?.clipId ?: "",
                    clipLocalPtsUs = clipLocalPtsUs,
                    overlayClipTransform = activeOverlayClip?.transform ?: TransformBlock(),
                    overlayClipId = activeOverlayClip?.clipId ?: "",
                    overlayClipLocalPtsUs = overlayClipLocalPtsUs,
                    audioBass = audioBass,
                    audioMid = audioMid,
                    audioHigh = audioHigh,
                    audioRms = audioRms,
                ),
            )
        }

        private fun demoState(): ProjectState {
            val settings = CompSettings(width = 3840, height = 2160, fps = 60.0)
            return ProjectState(
                projectId = "demo",
                settings = settings,
                compositions =
                    persistentMapOf(
                        "main" to CompositionGraph("main", "Main", settings),
                    ),
                activeCompId = "main",
            )
        }

        companion object {
            /** Minimum audio-band delta that re-posts a [RenderTicket]. */
            const val AUDIO_BAND_HYSTERESIS: Float = 0.005f

            /**
             * TASK-008E P0-1: production/user launches must never auto-load leftover
             * kinetix-test.mp4 / kinetix-test.png color bars. Debug automation opts in
             * explicitly via the FLAG_DEBUGGABLE-gated kinetix_autoload_test_fixture extra.
             */
            @Volatile
            var allowTestFixtureAutoload: Boolean = false

            /**
             * TASK-032 §2.2: dispatcher for the background test-fixture lookup.
             * Tests may swap it before construction to hold/cancel the lookup
             * deterministically instead of racing real disk I/O.
             */
            @Volatile
            var autoloadDispatcher: CoroutineDispatcher = Dispatchers.IO

            /** Demo media lookup shared by the preview and the export session. */
            fun findTestMedia(context: Context): String? {
                val directory = context.getExternalFilesDir(null) ?: return null
                return listOf(
                    "kinetix-test.png",
                    "kinetix-test.jpg",
                    "kinetix-test.jpeg",
                    "kinetix-test.mp4",
                    "kinetix-test.mov",
                ).map { File(directory, it) }
                    .firstOrNull { it.isFile }
                    ?.absolutePath
            }
        }
    }

object RenderViewInputSanitizer {
    fun sanitizePreviewScale(scale: Float): Float =
        if (scale.isFinite()) scale.coerceIn(0.1f, 1f) else 0.25f

    fun sanitizeViewerSplitFraction(splitFraction: Float): Float =
        (if (splitFraction.isFinite()) splitFraction.coerceIn(0f, 1f) else 1f)
            .let { if (it == 0f) 0f else it }
}

/**
 * Pure-JVM policy for the autoload direct-source playback state machine: a ticket is posted
 * on cold start, on any playhead/overlay change, and on a paused->playing transition even when
 * the playhead is unchanged (an autoload source parked by an initial paused seek).
 */
object AutoloadPlaybackPolicy {
    fun shouldPostPlaybackTicket(
        isColdStart: Boolean,
        playheadUs: Long,
        lastPostedPlayheadUs: Long,
        overlayPtsUs: Long,
        lastPostedOverlayPtsUs: Long,
        playing: Boolean,
        currentPlaying: Boolean,
    ): Boolean =
        isColdStart ||
            playheadUs != lastPostedPlayheadUs ||
            overlayPtsUs != lastPostedOverlayPtsUs ||
            playing != currentPlaying
}
