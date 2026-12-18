/*
 * Kinetix3D Studio — app
 * Foreground export service: long renders keep running while the studio is
 * backgrounded, with a progress notification and atomic MediaStore publish.
 *
 * Phase 6D routes every ExportFormat: MP4 (H.264/HEVC/AV1 via
 * ExportCodecSelector + HardwareExportSession), image sequences (PNG/WebP),
 * GIF and WAV stems (OfflineAudioMixer + WavStemWriter). Rate-control and
 * Low-RAM requests are honored by the codec ladder / project load.
 */

package com.kinetix3d.studio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kinetix3d.media.AndroidThermalMonitor
import com.kinetix3d.media.AudioClipSource
import com.kinetix3d.media.ClipAudioDuckingConfig
import com.kinetix3d.media.ClipAudioDuckingStore
import com.kinetix3d.media.ExportThermalProfile
import com.kinetix3d.media.OfflineAudioMixer
import com.kinetix3d.media.PtsIndexRepository
import com.kinetix3d.media.ThermalLevel
import com.kinetix3d.media.ThermalThrottlePolicy
import com.kinetix3d.media.TimelineAudioMixPlan
import com.kinetix3d.media.WavStemWriter
import com.kinetix3d.model.CompSettings
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.GpuCodecQuirks
import com.kinetix3d.model.ProjectFileCodec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.platform.HardwareCapabilityProfiler
import com.kinetix3d.platform.PlatformApiProvider
import com.kinetix3d.platform.project.LoadResult
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.render.demoClipGraph
import com.kinetix3d.render.demoCompositeGraph
import com.kinetix3d.render.demoEffectsGraph
import com.kinetix3d.render.demoKernelGraph
import com.kinetix3d.render.export.AndroidEncoderProbe
import com.kinetix3d.render.export.EncoderProbe
import com.kinetix3d.render.export.ExportCodecRequest
import com.kinetix3d.render.export.ExportCodecSelector
import com.kinetix3d.render.export.ExportRangePolicy
import com.kinetix3d.render.export.ExportVideoCodec
import com.kinetix3d.render.export.GifExporter
import com.kinetix3d.render.export.HardwareExportSession
import com.kinetix3d.render.export.ImageSequenceExporter
import com.kinetix3d.render.export.ImageSequenceFormat
import com.kinetix3d.render.export.OffscreenAlphaFormat
import com.kinetix3d.render.export.OffscreenDagFrameReader
import com.kinetix3d.ui.ExportFormat
import com.kinetix3d.ui.ExportRequest
import com.kinetix3d.ui.ExportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.kinetix3d.render.export.RateControlMode as EngineRateControlMode
import com.kinetix3d.ui.RateControlMode as UiRateControlMode

class ExportForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** Monotonic run gate: only the newest export may publish state or stop the service. */
    private val exportRunGate = ExportRunGate()

    /** Process-scoped offscreen GL session; null in non-Kinetix hosts (tests). */
    private val offscreenCache: OffscreenReaderCache?
        get() = (application as? KinetixApplication)?.offscreenReaderCache

    private val serviceThermalMonitor: AndroidThermalMonitor by lazy { AndroidThermalMonitor(this) }

    private fun currentThermalLevel(): ThermalLevel {
        val status =
            (application as? KinetixApplication)
                ?.platformApi
                ?.thermalAndMemory
                ?.thermalStatus
                ?.value
        return if (status != null) {
            ThermalThrottlePolicy.fromStatusName(status.name)
        } else {
            serviceThermalMonitor.currentLevel()
        }
    }

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var timedOut = false

    @Volatile
    private var emaFrameMs: Double = 0.0

    @Volatile
    private var lastProgressEmitMs: Long = 0L

    @Volatile
    private var lastProgressValue: Float = 0f

    /** Throttled (>=100 ms) progress emission with EMA ETA (TASK-P0D §3.5). */
    private fun emitRunningProgress(
        request: ExportRequest,
        progress: Float,
        adjusted: ThermalAdjustedExportParams,
        isJobCancelled: () -> Boolean,
        generation: Long,
    ) {
        if (isJobCancelled() || !exportRunGate.isCurrent(generation)) return
        val safeProgress = sanitizeExportProgress(progress)
        val totalFrames = computeTotalExportFrames(request.durationUs, request.fps)
        val completed = (safeProgress * totalFrames).toInt().coerceAtMost(totalFrames)
        val now = System.currentTimeMillis()
        val deltaFrames = completed - (lastProgressValue * totalFrames).toInt()
        if (deltaFrames > 0 && lastProgressEmitMs > 0L) {
            val frameMs = (now - lastProgressEmitMs).toDouble() / deltaFrames
            emaFrameMs = if (emaFrameMs == 0.0) frameMs else 0.2 * frameMs + 0.8 * emaFrameMs
        }
        if (shouldThrottleExportProgress(now, lastProgressEmitMs, safeProgress)) return
        lastProgressEmitMs = now
        lastProgressValue = safeProgress
        val remaining = (totalFrames - completed).coerceAtLeast(0)
        val etaSeconds = if (emaFrameMs > 0.0) (remaining * emaFrameMs / 1000.0).toInt() else null
        mutableState.value =
            ExportState.Running(
                progress = safeProgress,
                completedFrames = completed,
                totalFrames = totalFrames,
                etaSeconds = etaSeconds,
                thermalWarning = resolveExportThermalWarning(adjusted, currentThermalLevel()),
                thermalNotice = adjusted.userNotice,
            )
    }

    /** Decode the binary ProtoBuf project snapshot when present (TASK-P0D §3.1). */
    private suspend fun decodeSnapshotProject(request: ExportRequest): ProjectState? {
        val path = request.projectSnapshotPath ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { ProjectFileCodec.decode(File(path).readBytes()) }.getOrNull()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // Always track the newest startId: a finishing stale job must never stop this one.
        exportRunGate.recordStartId(startId)
        if (intent?.action == ACTION_CANCEL) {
            cancelRequested = true
            mutableState.value = ExportState.Cancelled
            if (job?.isActive == true) {
                job?.cancel()
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        val request = intent?.toExportRequest()
        if (request == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        android.util.Log.d(
            "KinetixExport",
            "start format=${request.format} rc=${request.rateControl} range=${request.startUs}+${request.durationUs} " +
                "lowRam=${request.lowRamMode} project=${request.projectId} src=${request.sourcePath}",
        )
        createChannel()
        val prepNotification = notification(0f, getString(R.string.export_notification_preparing))
        // API 35+ requires the explicit mediaProcessing type; ServiceCompat masks it
        // off below API 35's bitmask and the platform then rejects the start with
        // type none (targetSdk 37). Call the platform directly with the right type
        // for each API level instead (zero NewApi lint errors on minSdk 26).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            startForeground(
                NOTIFICATION_ID,
                prepNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                prepNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST,
            )
        } else {
            startForeground(NOTIFICATION_ID, prepNotification)
        }
        cancelRequested = false
        timedOut = false
        // Per-export EMA/progress state: a new export must never inherit the last ETA.
        emaFrameMs = 0.0
        lastProgressEmitMs = 0L
        lastProgressValue = 0f
        val generation = exportRunGate.begin()
        // Generation-scoped cancellation: a stale run is cancelled even after
        // cancelRequested was reset for the new one.
        val isJobCancelled = { cancelRequested || !exportRunGate.isCurrent(generation) }
        if (!isJobCancelled() && exportRunGate.isCurrent(generation)) {
            mutableState.value =
                ExportState.Running(
                    0f,
                    thermalWarning = currentThermalLevel().ordinal >= ThermalLevel.MODERATE.ordinal,
                )
        }
        val priorJob = job
        priorJob?.cancel()
        job =
            scope.launch {
                val kinetix = application as? KinetixApplication
                var outputRef: File? = null
                var preemptionBegun = false
                try {
                    // Serialize overlap inside try/finally: the prior run fully unwinds
                    // before this one begins, and a mid-join cancel still runs cleanup.
                    priorJob?.cancelAndJoin()
                    android.util.Log.d(
                        "KinetixExport",
                        "started format=${request.format} durationUs=${request.durationUs}",
                    )
                    val profile =
                        HardwareCapabilityProfiler(this@ExportForegroundService).loadCachedProfile()
                            ?: DeviceCapabilityProfile.tier2Default()
                    kinetix?.proxyPreemptionController?.beginExportPreemption()
                    preemptionBegun = true
                    val snapshotProject = decodeSnapshotProject(request)
                    val project = snapshotProject ?: loadProjectState(request.projectId)
                    val effectiveProjectId = request.projectId ?: project?.projectId
                    val duckingByClipId =
                        effectiveProjectId
                            ?.let { pid ->
                                withContext(Dispatchers.IO) {
                                    ClipAudioDuckingStore.load(
                                        File(filesDir, "projects"),
                                        pid,
                                    )
                                }
                            }.orEmpty()
                    val projectSource =
                        when {
                            snapshotProject != null -> "snapshot"
                            project != null -> "store"
                            else -> "null"
                        }
                    val audioClips = audioClipsFor(request, project)
                    val mixPlanForLog =
                        if (request.includeAudio && project != null) {
                            TimelineAudioMixPlan.fromProjectState(project, duckingByClipId)
                        } else {
                            null
                        }
                    android.util.Log.d(
                        "KinetixExport",
                        "project loaded projectPresent=${project != null} source=$projectSource " +
                            "audioClips=${audioClips.map { it.sourcePath }} " +
                            "mixPlanTracks=${mixPlanForLog?.tracks?.size ?: 0} " +
                            "mixPlanClips=${mixPlanForLog?.tracks?.sumOf { it.clips.size } ?: 0} " +
                            "mixPlanClipPaths=${mixPlanForLog?.tracks?.flatMap { t ->
                                t.clips.map { it.sourcePath }
                            }.orEmpty()}",
                    )
                    val diagComp =
                        project?.compositions?.get(project.activeCompId)
                    val diagTracks =
                        mixPlanForLog
                            ?.tracks
                            ?.map { t ->
                                "${t.trackId}:busDb=${t.audioBus.volumeDb},busPan=${t.audioBus.pan}," +
                                    "clips=${t.clips.map { c ->
                                        "${c.clipId}@${c.sourcePath}:volDb=${c.volumeDb},pan=${c.pan}," +
                                            "tl=${c.timelineInUs}-${c.timelineOutUs}," +
                                            "src=${c.sourceInUs}-${c.sourceOutUs},speed=${c.speed}," +
                                            "fadeIn=${c.fadeInUs},fadeOut=${c.fadeOutUs}"
                                    }}"
                            }.orEmpty()
                    android.util.Log.d(
                        "KinetixAudioDiag",
                        "project format=${request.format} includeAudio=${request.includeAudio} " +
                            "sourcePath=${request.sourcePath} overlayPath=${request.overlayPath} " +
                            "projectId=${request.projectId} snapshot=${request.projectSnapshotPath != null} " +
                            "source=$projectSource audioClips=${audioClips.map { it.sourcePath }} " +
                            "masterGain=${mixPlanForLog?.master?.masterGain} " +
                            "compTracks=${diagComp?.tracks?.size} compClips=${diagComp?.clips?.size} " +
                            "mediaPool=${project?.mediaPool?.values?.map { "${it.kind}:${it.uri}" }.orEmpty()} " +
                            "tracks=$diagTracks",
                    )
                    val output =
                        File(cacheDir, "kinetix-export-${System.currentTimeMillis()}.${request.format.extension()}")
                    outputRef = output
                    val frames =
                        when (request.format) {
                            ExportFormat.MP4_H264,
                            ExportFormat.MP4_HEVC,
                            ExportFormat.MP4_AV1,
                            -> {
                                exportVideo(
                                    request,
                                    profile,
                                    output,
                                    kinetix,
                                    audioClips,
                                    project,
                                    duckingByClipId,
                                    isJobCancelled,
                                    generation,
                                )
                            }

                            ExportFormat.WAV_STEM -> {
                                exportWavStem(
                                    request,
                                    output,
                                    audioClips,
                                    project,
                                    duckingByClipId,
                                    isJobCancelled,
                                    generation,
                                )
                            }

                            ExportFormat.IMAGE_SEQUENCE_PNG,
                            ExportFormat.IMAGE_SEQUENCE_WEBP,
                            -> {
                                exportImageSequence(request, output, profile, project, isJobCancelled, generation)
                            }

                            ExportFormat.GIF -> {
                                exportGif(request, output, profile, project, isJobCancelled, generation)
                            }
                        }
                    // Never report success for a stale/cancelled generation.
                    if (isJobCancelled()) throw CancellationException("Export cancelled")
                    check(frames > 0) { "Export produced no frames" }
                    val api = PlatformApiProvider.create(this@ExportForegroundService, profile)
                    val uri =
                        api.storageAndExport.publishExportAtomically(
                            output,
                            output.name,
                            request.format.mimeType(),
                        )
                    android.util.Log.d("KinetixExport", "done frames=$frames uri=$uri")
                    if (exportRunGate.isCurrent(generation) && !isJobCancelled()) {
                        mutableState.value = ExportState.Success(uri.toString(), frames)
                        notifyCompletion(uri.toString(), frames)
                    }
                } catch (throwable: Throwable) {
                    if (throwable is CancellationException || isJobCancelled()) {
                        android.util.Log.d("KinetixExport", "cancelled")
                        // A stale run never overwrites the state of the run that replaced it.
                        if (exportRunGate.isCurrent(generation)) {
                            mutableState.value =
                                if (timedOut) {
                                    ExportState.Failure(getString(R.string.export_notification_timeout))
                                } else {
                                    ExportState.Cancelled
                                }
                        }
                    } else {
                        android.util.Log.e("KinetixExport", "export failed", throwable)
                        // A failing stale run never overwrites a newer active export.
                        if (exportRunGate.isCurrent(generation)) {
                            mutableState.value =
                                ExportState.Failure(throwable.message ?: getString(R.string.export_notification_failed))
                            updateNotification(
                                0f,
                                getString(R.string.export_notification_failed),
                                isJobCancelled,
                                generation,
                            )
                        }
                    }
                } finally {
                    // Zero-leak cleanup on success/cancel/timeout/failure (TASK-P0D §3.1).
                    outputRef?.let { runCatching { it.delete() } }
                    deleteSnapshotSafely(request.projectSnapshotPath, cacheDir)
                    withContext(NonCancellable) {
                        if (preemptionBegun) {
                            runCatching { kinetix?.proxyPreemptionController?.endExportPreemption() }
                        }
                        if (exportRunGate.isCurrent(generation) && isJobCancelled()) {
                            runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
                        }
                        if (exportRunGate.isCurrent(generation)) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf(exportRunGate.latestStartId)
                        }
                    }
                }
            }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ foreground-service timeout callback. mediaProcessing services
     * have a limited runtime budget; record the timeout and stop cleanly so the
     * platform never raises RemoteServiceException.
     */
    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        timedOut = true
        cancelRequested = true
        mutableState.value = ExportState.Failure(getString(R.string.export_notification_timeout))
        job?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ------------------------------------------------------------------
    // Format routing
    // ------------------------------------------------------------------

    private suspend fun exportVideo(
        request: ExportRequest,
        profile: DeviceCapabilityProfile,
        output: File,
        kinetix: KinetixApplication?,
        audioClips: List<AudioClipSource>,
        project: ProjectState?,
        duckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
        isCancelled: () -> Boolean = { cancelRequested },
        generation: Long = 0L,
    ): Int =
        withContext(Dispatchers.Default) {
            val preferred =
                when (request.format) {
                    ExportFormat.MP4_HEVC -> ExportVideoCodec.HEVC
                    ExportFormat.MP4_AV1 -> ExportVideoCodec.AV1
                    else -> ExportVideoCodec.H264
                }
            val thermalMonitor = AndroidThermalMonitor(this@ExportForegroundService)
            // Live profile shared between the listener thread and the pacing callback.
            val thermalProfileRef = AtomicReference(thermalMonitor.currentExportProfile())
            val thermalListener =
                thermalMonitor.registerLiveListener { level ->
                    thermalProfileRef.set(
                        com.kinetix3d.media.ThermalThrottlePolicy
                            .profileFor(level),
                    )
                }
            var adjusted = applyThermalExportProfile(request, thermalProfileRef.get())
            android.util.Log.d(
                "KinetixExport",
                "thermal level=${thermalProfileRef.get().level} fps=${adjusted.fps} " +
                    "res=${adjusted.width}x${adjusted.height} br=${adjusted.bitRate} pause=${adjusted.shouldPause}",
            )
            val baseQuirks = kinetix?.quirks?.value ?: GpuCodecQuirks()
            val exportQuirks =
                if (Build.VERSION.SDK_INT in 1..30) {
                    baseQuirks.copy(forceSdrToneMap = true)
                } else {
                    baseQuirks
                }
            val ptsIndexRepository =
                PtsIndexRepository(File(getExternalFilesDir(null) ?: filesDir, "proxies"))
            try {
                // CRITICAL pause/resume: wait (never throw) until back to <= MODERATE.
                while (adjusted.shouldPause && !isCancelled()) {
                    val notice = adjusted.userNotice ?: getString(R.string.export_notification_thermal_pause)
                    updateNotification(0f, notice, isCancelled, generation)
                    if (!isCancelled() && exportRunGate.isCurrent(generation)) {
                        mutableState.value =
                            ExportState.Running(
                                progress = 0f,
                                thermalWarning = true,
                                thermalNotice = notice,
                            )
                    }
                    delay(250L)
                    adjusted = applyThermalExportProfile(request, thermalProfileRef.get())
                }
                if (isCancelled()) throw CancellationException("Export cancelled")
                val rateControl = request.rateControl.toEngine()
                val probe =
                    EncoderProbe { mime, w, h, fps, bitrate, profileId, rc ->
                        rc == rateControl &&
                            AndroidEncoderProbe().isSupported(mime, w, h, fps, bitrate, profileId, rc)
                    }
                val codecRequest =
                    ExportCodecRequest(
                        sourceWidth = adjusted.width,
                        sourceHeight = adjusted.height,
                        sourceFps = adjusted.fps,
                        profile = profile,
                        targetBitrate = adjusted.bitRate,
                        preferredCodec = preferred,
                    )
                val choice =
                    runCatching { ExportCodecSelector.select(codecRequest, probe) }
                        .getOrElse { ExportCodecSelector.select(codecRequest, AndroidEncoderProbe()) }
                val builtPlan =
                    ExportProjectPlanBuilder.build(
                        project = project,
                        fallbackSourcePath = request.sourcePath,
                        startUs = request.startUs,
                        durationUs = request.durationUs,
                        includeAudio = request.includeAudio,
                        duckingByClipId = duckingByClipId,
                    )
                val result =
                    HardwareExportSession(
                        sourcePath = request.sourcePath,
                        graph = graphFor(request.effects),
                        comp = CompSettings(width = choice.width, height = choice.height, fps = adjusted.fps),
                        profile = profile,
                        outputFile = output,
                        durationUs = request.durationUs,
                        startUs = request.startUs,
                        overlayPath = request.overlayPath,
                        overlayPtsOffsetUs = request.overlayPtsOffsetUs,
                        mimeType = choice.mimeType,
                        bitRate = choice.bitrate,
                        decoderPool = kinetix?.decoderPool,
                        multiClipPlan = builtPlan.multiClipPlan,
                        audioClips = builtPlan.audioClips,
                        audioMixer =
                            if (builtPlan.mixPlan?.tracks?.any { it.clips.isNotEmpty() } == true ||
                                builtPlan.audioClips.isNotEmpty()
                            ) {
                                // No decoderPool: audio software AAC is
                                // decoupled from the video pool (Q2).
                                OfflineAudioMixer(context = applicationContext)
                            } else {
                                null
                            },
                        rateControl = rateControl,
                        projectState = project,
                        mixPlan = builtPlan.mixPlan,
                        quirks = exportQuirks,
                        ptsIndexRepository = ptsIndexRepository,
                    ).export(
                        onProgress = { progress ->
                            // Live-recomputed pacing: thermal level can rise mid-export.
                            val liveAdjusted = applyThermalExportProfile(request, thermalProfileRef.get())
                            if (liveAdjusted.interFrameDelayMs > 0L) {
                                Thread.sleep(liveAdjusted.interFrameDelayMs)
                            }
                            emitRunningProgress(request, progress, liveAdjusted, isCancelled, generation)
                            if (liveAdjusted.userNotice != null) {
                                updateNotification(progress, liveAdjusted.userNotice, isCancelled, generation)
                            } else {
                                updateNotification(progress, isJobCancelled = isCancelled, generation = generation)
                            }
                        },
                        isCancelled = isCancelled,
                    )
                result.frames
            } finally {
                ptsIndexRepository.close()
                thermalListener.close()
            }
        }

    private suspend fun exportWavStem(
        request: ExportRequest,
        output: File,
        audioClips: List<AudioClipSource>,
        project: ProjectState?,
        duckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
        isCancelled: () -> Boolean = { cancelRequested },
        generation: Long = 0L,
    ): Int =
        withContext(Dispatchers.IO) {
            val mixer = OfflineAudioMixer(context = applicationContext)
            var writtenFrames = 0
            var lastWavProgressEmitMs = 0L
            WavStemWriter(output, sampleRate = 48_000, channels = 2, bitsPerSample = 16).use { writer ->
                val plan = project?.let { TimelineAudioMixPlan.fromProjectState(it, duckingByClipId) }
                if (plan != null && plan.tracks.any { it.clips.isNotEmpty() }) {
                    // Shared StreamingMultiTrackMixer -> PCM16 bytes (16 KB buffered writes).
                    mixer.mixToPcmConsumer(
                        plan = plan,
                        startUs = request.startUs,
                        endUs = request.startUs + request.durationUs,
                        onBlockPcm16 = { bytes, offset, length ->
                            if (isCancelled()) throw CancellationException("Export cancelled")
                            writer.writePcm16Bytes(bytes, offset, length)
                            writtenFrames += length / 4
                            val progress = computeWavProgress(writtenFrames, request.durationUs)
                            val now = System.currentTimeMillis()
                            if (now - lastWavProgressEmitMs >= 100L || progress >= 0.99f) {
                                lastWavProgressEmitMs = now
                                if (!isCancelled() && exportRunGate.isCurrent(generation)) {
                                    mutableState.value =
                                        ExportState.Running(
                                            progress,
                                            thermalWarning =
                                                currentThermalLevel().ordinal >= ThermalLevel.MODERATE.ordinal,
                                        )
                                }
                            }
                        },
                        isCancelled = isCancelled,
                    )
                } else if (audioClips.isNotEmpty()) {
                    mixer.mix(audioClips, request.startUs, request.durationUs) { block ->
                        if (isCancelled()) throw CancellationException("Export cancelled")
                        writer.writeSamples(block)
                        writtenFrames += block.size / 2
                        val progress = computeWavProgress(writtenFrames, request.durationUs)
                        if (!isCancelled() && exportRunGate.isCurrent(generation)) {
                            mutableState.value =
                                ExportState.Running(
                                    progress,
                                    thermalWarning = currentThermalLevel().ordinal >= ThermalLevel.MODERATE.ordinal,
                                )
                        }
                    }
                }
                writer.finish()
            }
            writtenFrames
        }

    private suspend fun exportImageSequence(
        request: ExportRequest,
        output: File,
        profile: DeviceCapabilityProfile,
        project: ProjectState?,
        isCancelled: () -> Boolean = { cancelRequested },
        generation: Long = 0L,
    ): Int {
        val offscreen = offscreenCache
        return withContext(offscreen?.dispatcher ?: Dispatchers.IO) {
            offscreen?.exportStarted()
            val frameDir = File(cacheDir, "kinetix-frames-${System.currentTimeMillis()}")
            try {
                val sequenceFormat =
                    when {
                        request.format != ExportFormat.IMAGE_SEQUENCE_WEBP -> {
                            ImageSequenceFormat.PNG
                        }

                        request.webpLossless && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                            ImageSequenceFormat.WEBP_LOSSLESS
                        }

                        request.format == ExportFormat.IMAGE_SEQUENCE_WEBP -> {
                            ImageSequenceFormat.WEBP_LOSSY
                        }

                        else -> {
                            ImageSequenceFormat.PNG
                        }
                    }
                val frameCount = requestedFrameCount(request)
                val reader =
                    offscreen?.readerFor(project, profile, request.width, request.height)
                        ?: project?.let {
                            OffscreenDagFrameReader(it, profile, request.width, request.height)
                        }
                val retriever = if (reader == null) MediaMetadataRetriever() else null
                try {
                    if (retriever != null &&
                        !configureRetrieverDataSource(retriever, request.sourcePath)
                    ) {
                        throw IllegalArgumentException("Unable to configure retriever for export source")
                    }
                    val safeFps = if (request.fps.isFinite()) request.fps.coerceAtLeast(1.0) else 1.0
                    val result =
                        ImageSequenceExporter.export(
                            outputDir = frameDir,
                            frameCount = frameCount,
                            format = sequenceFormat,
                            isCancelled = isCancelled,
                            frameProvider = { index ->
                                if (!isCancelled() && exportRunGate.isCurrent(generation)) {
                                    mutableState.value =
                                        ExportState.Running(
                                            progress = (index + 1).toFloat() / frameCount.coerceAtLeast(1),
                                            thermalWarning =
                                                currentThermalLevel().ordinal >= ThermalLevel.MODERATE.ordinal,
                                        )
                                }
                                val ptsUs = request.startUs + (index * 1_000_000L / safeFps).toLong()
                                if (reader != null) {
                                    reader.readFrame(
                                        ptsUs,
                                        alphaFormat =
                                            if (request.format == ExportFormat.IMAGE_SEQUENCE_WEBP) {
                                                OffscreenAlphaFormat.IMAGE_SEQUENCE_WEBP
                                            } else {
                                                OffscreenAlphaFormat.IMAGE_SEQUENCE_PNG
                                            },
                                    )
                                } else {
                                    retriever?.getFrameAtTime(
                                        ptsUs,
                                        MediaMetadataRetriever.OPTION_CLOSEST,
                                    )
                                }
                            },
                        )
                    zipDirectory(frameDir, output)
                    check(result.framesWritten > 0) { "Image sequence export wrote 0 frames" }
                    result.framesWritten
                } finally {
                    if (offscreen == null) runCatching { reader?.close() } else offscreen.readerFinished(reader)
                    runCatching { retriever?.release() }
                }
            } finally {
                runCatching { frameDir.deleteRecursively() }
                offscreen?.exportFinished()
            }
        }
    }

    private suspend fun exportGif(
        request: ExportRequest,
        output: File,
        profile: DeviceCapabilityProfile,
        project: ProjectState?,
        isCancelled: () -> Boolean = { cancelRequested },
        generation: Long = 0L,
    ): Int {
        val offscreen = offscreenCache
        return withContext(offscreen?.dispatcher ?: Dispatchers.IO) {
            offscreen?.exportStarted()
            try {
                val frameCount = requestedFrameCount(request)
                val width = request.width.coerceAtLeast(1)
                val height = request.height.coerceAtLeast(1)
                val reader =
                    offscreen?.readerFor(project, profile, width, height)
                        ?: project?.let { OffscreenDagFrameReader(it, profile, width, height) }
                val retriever = if (reader == null) MediaMetadataRetriever() else null
                try {
                    if (retriever != null &&
                        !configureRetrieverDataSource(retriever, request.sourcePath)
                    ) {
                        throw IllegalArgumentException("Unable to configure retriever for export source")
                    }
                    val safeFps = if (request.fps.isFinite()) request.fps.coerceAtLeast(1.0) else 1.0
                    var recycle: Bitmap? = null
                    var pixelBuffer: IntArray? = null
                    val writtenFrames =
                        output.outputStream().buffered().use { stream ->
                            GifExporter().encodeStreaming(
                                width = width,
                                height = height,
                                frameCount = frameCount,
                                fps = safeFps.toInt().coerceIn(1, 24),
                                outputStream = stream,
                                isCancelled = isCancelled,
                                onProgress = { done ->
                                    if (!isCancelled() && exportRunGate.isCurrent(generation)) {
                                        mutableState.value =
                                            ExportState.Running(
                                                progress = done.toFloat() / frameCount.coerceAtLeast(1),
                                                thermalWarning =
                                                    currentThermalLevel().ordinal >= ThermalLevel.MODERATE.ordinal,
                                            )
                                    }
                                },
                                frameProvider = { index ->
                                    val ptsUs = request.startUs + (index * 1_000_000L / safeFps).toLong()
                                    val fromRetriever = reader == null
                                    val rawBitmap =
                                        if (reader != null) {
                                            reader.readFrame(ptsUs, recycle).also { recycle = it }
                                        } else {
                                            retriever?.getFrameAtTime(
                                                ptsUs,
                                                MediaMetadataRetriever.OPTION_CLOSEST,
                                            )
                                        } ?: return@encodeStreaming null
                                    var softwareCopy: Bitmap? = null
                                    var scaled: Bitmap? = null
                                    var sourceBitmap: Bitmap = rawBitmap
                                    try {
                                        val rawWidth = rawBitmap.width
                                        val rawHeight = rawBitmap.height
                                        if (!GifFallbackFramePolicy.isValidFrameSize(rawWidth, rawHeight)) {
                                            return@encodeStreaming null
                                        }
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                            rawBitmap.config == Bitmap.Config.HARDWARE
                                        ) {
                                            val copy =
                                                rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                                    ?: return@encodeStreaming null
                                            softwareCopy = copy
                                            sourceBitmap = copy
                                        }
                                        if (fromRetriever &&
                                            GifFallbackFramePolicy.needsScaling(
                                                sourceBitmap.width,
                                                sourceBitmap.height,
                                                width,
                                                height,
                                            )
                                        ) {
                                            scaled = Bitmap.createScaledBitmap(sourceBitmap, width, height, true)
                                        }
                                        val targetBitmap = scaled ?: sourceBitmap
                                        if (targetBitmap.width < width || targetBitmap.height < height) {
                                            return@encodeStreaming null
                                        }
                                        // Single reused pixel buffer (bounded-RAM streaming):
                                        // encoder consumes synchronously; pass-1 samples are copied there.
                                        val needed = GifFallbackFramePolicy.expectedPixelCount(width, height)
                                        val pixels =
                                            pixelBuffer?.takeIf { it.size >= needed }
                                                ?: IntArray(needed).also { pixelBuffer = it }
                                        targetBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                                        pixels
                                    } finally {
                                        scaled?.let {
                                            if (it !== sourceBitmap && !it.isRecycled) it.recycle()
                                        }
                                        softwareCopy?.let {
                                            if (it !== rawBitmap && !it.isRecycled) it.recycle()
                                        }
                                        if (GifFallbackFramePolicy.shouldRecycleBitmap(fromRetriever) &&
                                            !rawBitmap.isRecycled
                                        ) {
                                            rawBitmap.recycle()
                                        }
                                    }
                                },
                            )
                        }
                    // Never report success for a 0-frame encode (e.g. reader
                    // returning null for every frame): fail closed instead.
                    check(writtenFrames > 0) { "GIF export wrote 0 frames" }
                    writtenFrames
                } finally {
                    if (offscreen == null) runCatching { reader?.close() } else offscreen.readerFinished(reader)
                    runCatching { retriever?.release() }
                }
            } finally {
                offscreen?.exportFinished()
            }
        }
    }

    private fun requestedFrameCount(request: ExportRequest): Int =
        computeTotalExportFrames(request.durationUs, request.fps, MAX_SEQUENCE_FRAMES)

    private fun configureRetrieverDataSource(
        retriever: MediaMetadataRetriever,
        sourcePath: String,
    ): Boolean =
        when (classifyRetrieverSourcePath(sourcePath)) {
            RetrieverSourceKind.BLANK -> {
                false
            }

            RetrieverSourceKind.CONTENT_URI -> {
                runCatching {
                    retriever.setDataSource(applicationContext, Uri.parse(sourcePath))
                }.isSuccess
            }

            RetrieverSourceKind.FILE_PATH -> {
                if (sourcePath.contains("://")) return false
                runCatching { retriever.setDataSource(sourcePath) }.isSuccess
            }
        }

    private suspend fun loadProjectState(projectId: String?): ProjectState? =
        if (projectId == null) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    // Low-RAM / project-aware exports load the project off the main thread.
                    ProjectStore.create(applicationContext, projectId).use { store ->
                        (store.loadResult() as? LoadResult.Loaded)?.state
                    }
                }.getOrNull()
            }
        }

    private fun audioClipsFor(
        request: ExportRequest,
        project: ProjectState?,
    ): List<AudioClipSource> {
        if (!request.includeAudio) return emptyList()
        if (project != null) {
            // Single source of truth: honours mute/solo and never un-mutes a non-empty project.
            return ExportProjectPlanBuilder.audioClipsFromProject(
                project = project,
                fallbackSourcePath = request.sourcePath,
                startUs = request.startUs,
                durationUs = request.durationUs,
            )
        }
        // Single-source fallback: mix the export window of the active source.
        return listOf(
            AudioClipSource(
                clipId = "source",
                sourcePath = request.sourcePath,
                timelineInUs = request.startUs,
                timelineOutUs = request.startUs + request.durationUs,
                sourceInUs = request.startUs,
                sourceOutUs = request.startUs + request.durationUs,
            ),
        )
    }

    private fun zipDirectory(
        directory: File,
        target: File,
    ) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            directory.listFiles()?.sortedBy { it.name }?.forEach { file ->
                zip.putNextEntry(ZipEntry(file.name))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun graphFor(effects: List<String>) =
        when {
            effects.isEmpty() -> demoClipGraph()
            effects == listOf("color") -> demoEffectsGraph()
            effects == listOf("composite") -> demoCompositeGraph()
            else -> demoKernelGraph(effects)
        }

    // ------------------------------------------------------------------
    // Notification plumbing
    // ------------------------------------------------------------------

    override fun onDestroy() {
        // Never block the main thread on a running export: cancel asynchronously
        // and let the job's finally perform its zero-leak cleanup.
        cancelRequested = true
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.export_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                )
            channel.description = getString(R.string.export_notification_channel_description)
            manager.createNotificationChannel(channel)
        }
    }

    private fun notification(
        progress: Float,
        text: String,
    ): android.app.Notification {
        val safeProgress = sanitizeExportProgress(progress)
        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(getString(R.string.export_notification_title))
            .setContentText(text)
            .setProgress(100, (safeProgress * 100f).toInt(), false)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            ).addAction(0, getString(R.string.export_notification_cancel), cancelPendingIntent())
            .build()
    }

    private fun notifyCompletion(
        uri: String,
        frames: Int,
    ) {
        // Never build a notification PendingIntent from a raw file:// URI.
        val viewIntent = ExportUriHelper.buildViewIntent(this, uri)
        val pending =
            viewIntent?.let {
                PendingIntent.getActivity(
                    this,
                    2,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
        val notification =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(getString(R.string.export_notification_complete_title))
                .setContentText(getString(R.string.export_notification_frames_fmt, frames))
                .apply { if (pending != null) setContentIntent(pending) }
                .setAutoCancel(true)
                .build()
        getSystemService(NotificationManager::class.java).notify(COMPLETION_ID, notification)
    }

    private fun cancelPendingIntent(): PendingIntent {
        val intent = Intent(this, ExportForegroundService::class.java).setAction(ACTION_CANCEL)
        return PendingIntent.getService(
            this,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun updateNotification(
        progress: Float,
        text: String = getString(R.string.export_notification_exporting),
        isJobCancelled: () -> Boolean,
        generation: Long,
    ) {
        if (isJobCancelled() || !exportRunGate.isCurrent(generation)) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(progress, text))
    }

    companion object {
        private const val CHANNEL_ID = "kinetix-export"
        private const val NOTIFICATION_ID = 4101
        private const val COMPLETION_ID = 4102
        private const val ACTION_CANCEL = "com.kinetix3d.studio.action.CANCEL_EXPORT"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_START_US = "startUs"
        private const val EXTRA_DURATION_US = "durationUs"
        private const val EXTRA_WIDTH = "width"
        private const val EXTRA_HEIGHT = "height"
        private const val EXTRA_FPS = "fps"
        private const val EXTRA_EFFECTS = "effects"
        private const val EXTRA_OVERLAY_PATH = "overlayPath"
        private const val EXTRA_OVERLAY_OFFSET_US = "overlayOffsetUs"
        private const val EXTRA_BIT_RATE = "bitRate"

        // Phase 6D routing extras.
        private const val EXTRA_FORMAT = "format"
        private const val EXTRA_RATE_CONTROL = "rateControl"
        private const val EXTRA_INCLUDE_AUDIO = "includeAudio"
        private const val EXTRA_LOW_RAM = "lowRamMode"
        private const val EXTRA_PROJECT_ID = "projectId"
        private const val EXTRA_PROJECT_SNAPSHOT_PATH = "projectSnapshotPath"
        private const val EXTRA_IN_OUT_RANGE_ENABLED = "inOutRangeEnabled"
        private const val EXTRA_WEBP_LOSSLESS = "webpLossless"
        private const val MAX_SEQUENCE_FRAMES = 300

        private val mutableState = MutableStateFlow<ExportState>(ExportState.Idle)
        val state: StateFlow<ExportState> = mutableState.asStateFlow()

        fun start(
            context: Context,
            request: ExportRequest,
        ) {
            val intent =
                Intent(context, ExportForegroundService::class.java).apply {
                    putExtra(EXTRA_SOURCE, request.sourcePath)
                    putExtra(EXTRA_START_US, request.startUs)
                    putExtra(EXTRA_DURATION_US, request.durationUs)
                    putExtra(EXTRA_WIDTH, request.width)
                    putExtra(EXTRA_HEIGHT, request.height)
                    putExtra(EXTRA_FPS, request.fps)
                    putStringArrayListExtra(EXTRA_EFFECTS, ArrayList(request.effects))
                    putExtra(EXTRA_OVERLAY_PATH, request.overlayPath)
                    putExtra(EXTRA_OVERLAY_OFFSET_US, request.overlayPtsOffsetUs)
                    putExtra(EXTRA_BIT_RATE, request.bitRate)
                    putExtra(EXTRA_FORMAT, request.format.name)
                    putExtra(EXTRA_RATE_CONTROL, request.rateControl.name)
                    putExtra(EXTRA_INCLUDE_AUDIO, request.includeAudio)
                    putExtra(EXTRA_LOW_RAM, request.lowRamMode)
                    putExtra(EXTRA_PROJECT_ID, request.projectId)
                    putExtra(EXTRA_PROJECT_SNAPSHOT_PATH, request.projectSnapshotPath)
                    putExtra(EXTRA_IN_OUT_RANGE_ENABLED, request.inOutRangeEnabled)
                    putExtra(EXTRA_WEBP_LOSSLESS, request.webpLossless)
                }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context) {
            val intent =
                Intent(context, ExportForegroundService::class.java).setAction(ACTION_CANCEL)
            // Backgrounded apps may not start services (API 26+): a cancel tap must never crash.
            runCatching { context.startService(intent) }
        }

        private fun Intent.toExportRequest(): ExportRequest? {
            val source = getStringExtra(EXTRA_SOURCE) ?: return null
            return ExportRequest(
                sourcePath = source,
                startUs = getLongExtra(EXTRA_START_US, 0L),
                durationUs = getLongExtra(EXTRA_DURATION_US, 1_000_000L),
                width = getIntExtra(EXTRA_WIDTH, 1920),
                height = getIntExtra(EXTRA_HEIGHT, 1080),
                fps = getDoubleExtra(EXTRA_FPS, 30.0),
                effects = getStringArrayListExtra(EXTRA_EFFECTS).orEmpty(),
                overlayPath = getStringExtra(EXTRA_OVERLAY_PATH),
                overlayPtsOffsetUs = getLongExtra(EXTRA_OVERLAY_OFFSET_US, 0L),
                bitRate = getIntExtra(EXTRA_BIT_RATE, 12_000_000),
                format =
                    getStringExtra(EXTRA_FORMAT)
                        ?.let { name -> runCatching { ExportFormat.valueOf(name) }.getOrNull() }
                        ?: ExportFormat.MP4_H264,
                rateControl =
                    getStringExtra(EXTRA_RATE_CONTROL)
                        ?.let { name -> runCatching { UiRateControlMode.valueOf(name) }.getOrNull() }
                        ?: UiRateControlMode.VBR,
                includeAudio = getBooleanExtra(EXTRA_INCLUDE_AUDIO, true),
                lowRamMode = getBooleanExtra(EXTRA_LOW_RAM, false),
                projectId = getStringExtra(EXTRA_PROJECT_ID),
                projectSnapshotPath = getStringExtra(EXTRA_PROJECT_SNAPSHOT_PATH),
                inOutRangeEnabled = getBooleanExtra(EXTRA_IN_OUT_RANGE_ENABLED, false),
                webpLossless = getBooleanExtra(EXTRA_WEBP_LOSSLESS, false),
            )
        }
    }
}

private fun ExportFormat.extension(): String =
    when (this) {
        ExportFormat.MP4_H264, ExportFormat.MP4_HEVC, ExportFormat.MP4_AV1 -> "mp4"
        ExportFormat.IMAGE_SEQUENCE_PNG, ExportFormat.IMAGE_SEQUENCE_WEBP -> "zip"
        ExportFormat.GIF -> "gif"
        ExportFormat.WAV_STEM -> "wav"
    }

private fun ExportFormat.mimeType(): String =
    when (this) {
        ExportFormat.MP4_H264, ExportFormat.MP4_HEVC, ExportFormat.MP4_AV1 -> "video/mp4"
        ExportFormat.IMAGE_SEQUENCE_PNG, ExportFormat.IMAGE_SEQUENCE_WEBP -> "application/zip"
        ExportFormat.GIF -> "image/gif"
        ExportFormat.WAV_STEM -> "audio/wav"
    }

private fun UiRateControlMode.toEngine(): EngineRateControlMode =
    when (this) {
        UiRateControlMode.VBR -> EngineRateControlMode.VBR
        UiRateControlMode.CBR -> EngineRateControlMode.CBR
        UiRateControlMode.CRF -> EngineRateControlMode.CRF
    }

internal data class ThermalAdjustedExportParams(
    val width: Int,
    val height: Int,
    val fps: Double,
    val bitRate: Int,
    val shouldPause: Boolean,
    val userNotice: String?,
    val interFrameDelayMs: Long = 0L,
    val thermalWarning: Boolean = false,
)

internal fun resolveExportThermalWarning(
    adjusted: ThermalAdjustedExportParams,
    liveLevel: ThermalLevel,
): Boolean =
    adjusted.thermalWarning ||
        adjusted.userNotice != null ||
        liveLevel.ordinal >= ThermalLevel.MODERATE.ordinal

internal fun applyThermalExportProfile(
    request: ExportRequest,
    thermal: ExportThermalProfile,
): ThermalAdjustedExportParams {
    // Pace-only policy (TASK-P0D §3.5): width/height/fps/bitrate preserved verbatim.
    return ThermalAdjustedExportParams(
        width = request.width,
        height = request.height,
        fps = if (request.fps.isFinite()) request.fps.coerceAtLeast(1.0) else 1.0,
        bitRate = request.bitRate,
        shouldPause = thermal.shouldPauseExport,
        userNotice = thermal.userNotice,
        interFrameDelayMs = thermal.interFrameDelayMs,
        thermalWarning = thermal.thermalWarning,
    )
}

internal enum class RetrieverSourceKind { BLANK, CONTENT_URI, FILE_PATH }

internal fun classifyRetrieverSourcePath(sourcePath: String): RetrieverSourceKind =
    when {
        sourcePath.isBlank() -> RetrieverSourceKind.BLANK
        sourcePath.startsWith("content://", ignoreCase = true) -> RetrieverSourceKind.CONTENT_URI
        else -> RetrieverSourceKind.FILE_PATH
    }

internal fun computeTotalExportFrames(
    durationUs: Long,
    fps: Double,
    maxFrames: Int = Int.MAX_VALUE,
): Int =
    ExportRangePolicy
        .frameCount(durationUs.coerceAtLeast(1L), if (fps.isFinite()) fps else 1.0)
        .coerceIn(1, maxFrames.coerceAtLeast(1))

/** WAV stem progress with a hard guard against durationUs <= 0 (NaN/Infinity). */
internal fun computeWavProgress(
    writtenFrames: Int,
    durationUs: Long,
): Float {
    if (durationUs <= 0L) return 0f
    val totalFrames = durationUs / 1_000_000.0 * 48_000.0
    if (totalFrames <= 0.0) return 0f
    return (writtenFrames / totalFrames.toFloat()).coerceIn(0f, 0.99f)
}

internal fun sanitizeExportProgress(progress: Float): Float =
    if (progress.isFinite()) progress.coerceIn(0f, 1f).let { if (it == 0f) 0f else it } else 0f

internal fun shouldThrottleExportProgress(
    nowMs: Long,
    lastEmitMs: Long,
    safeProgress: Float,
    minIntervalMs: Long = 100L,
): Boolean = (nowMs - lastEmitMs) < minIntervalMs && safeProgress < 1f

/**
 * Deletes a per-run project snapshot only when it is an export snapshot file
 * inside [cacheDir] (blocks `..` traversal). Never throws; true only when deleted.
 */
internal fun deleteSnapshotSafely(
    path: String?,
    cacheDir: File,
): Boolean {
    if (path.isNullOrBlank()) return false
    return runCatching {
        val file = File(path)
        if (!file.isFile || !file.name.startsWith("export_snapshot_")) return@runCatching false
        if (!file.canonicalFile.toPath().startsWith(cacheDir.canonicalFile.toPath())) return@runCatching false
        file.delete()
    }.getOrDefault(false)
}

/**
 * Monotonic export-run gate: only the newest run may publish state or stop the
 * service, and [latestStartId] always tracks the newest start command so a
 * stale run can never stop a freshly arrived one.
 */
internal class ExportRunGate {
    private val generation = AtomicLong(0L)

    @Volatile
    var latestStartId: Int = 0
        private set

    fun recordStartId(startId: Int) {
        latestStartId = startId
    }

    fun begin(): Long = generation.incrementAndGet()

    fun isCurrent(runGeneration: Long): Boolean = generation.get() == runGeneration
}

/**
 * Pure-JVM frame policy for the GIF retriever fallback: validates decoded
 * frame sizes, decides when scaling is required, computes the exact pixel
 * count (overflow-checked) and keeps retriever-owned bitmaps recyclable while
 * the reader's shared recycle buffer stays untouched.
 */
internal object GifFallbackFramePolicy {
    fun isValidFrameSize(
        srcWidth: Int,
        srcHeight: Int,
    ): Boolean = srcWidth > 0 && srcHeight > 0

    fun needsScaling(
        srcWidth: Int,
        srcHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Boolean = srcWidth != targetWidth || srcHeight != targetHeight

    fun expectedPixelCount(
        targetWidth: Int,
        targetHeight: Int,
    ): Int {
        require(targetWidth > 0 && targetHeight > 0) {
            "GIF frame dimensions must be positive: ${targetWidth}x$targetHeight"
        }
        return Math.multiplyExact(targetWidth, targetHeight)
    }

    /** Retriever bitmaps are owned by the fallback path; reader bitmaps are the shared recycle buffer. */
    fun shouldRecycleBitmap(fromRetriever: Boolean): Boolean = fromRetriever
}
