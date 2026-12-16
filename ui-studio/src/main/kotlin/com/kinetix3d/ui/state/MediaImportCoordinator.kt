/*
 * Kinetix3D Studio — :ui-studio
 * Media import owner: active source path, proxy maps/worker, thumbnails,
 * waveforms and the TASK-006F asset-selection policy. Android glue is
 * injected by the composition; the state itself is plain Compose runtime.
 */

package com.kinetix3d.ui.state

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.kinetix3d.media.AllIntraProxyWorker
import com.kinetix3d.media.DecoderPool
import com.kinetix3d.media.DetailedCacheStats
import com.kinetix3d.media.MediaImportProbe
import com.kinetix3d.media.ProxyCacheManager
import com.kinetix3d.media.ProxyDecisionPolicy
import com.kinetix3d.media.WaveformGenerator
import com.kinetix3d.model.AssetKind
import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier
import com.kinetix3d.model.MediaAssetDescriptor
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.VideoMime
import com.kinetix3d.platform.project.ProjectStore
import com.kinetix3d.render.stage3d.GlbValidator
import com.kinetix3d.render.stage3d.Stage3DEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** TASK-012A: validated/atomic .glb import prepared off-main, committed on Main. */
internal data class GlbImportPrepared(
    val asset: MediaAssetDescriptor,
    val modelPath: String,
    val isTier3: Boolean,
    val triangleCount: Long,
)

/** Result of off-main probing: no Compose state is touched until this returns to Main. */
internal data class ProbedAssetResult(
    val asset: MediaAssetDescriptor,
    val sourceFps: Int,
    val isVfr: Boolean,
    val videoMime: String?,
)

/** SAF source copied into the import dir, with the probe metadata captured on IO. */
private data class SafImportSource(
    val target: File,
    val displayName: String?,
    val mime: String,
)

/** Safety headroom required beyond the reported SAF import size (16 MB). */
private const val IMPORT_FREE_SPACE_HEADROOM_BYTES = 16L * 1024L * 1024L

/** TASK-012C filmstrip extraction: max in-flight frame decoders and frames per video clip. */
private const val FILMSTRIP_DECODE_PARALLELISM = 2
private const val FILMSTRIP_FRAME_COUNT = 6

@Stable
class MediaImportCoordinator(
    initialMediaPath: String?,
) {
    val activeMediaPathState = mutableStateOf(initialMediaPath)
    val proxyBySourceState = mutableStateOf<Map<String, String>>(emptyMap())
    val verifiedProxyBySourceState = mutableStateOf<Map<String, String>>(emptyMap())
    val proxyWorkerState = mutableStateOf<AllIntraProxyWorker?>(null)
    val proxyBuildingState = mutableStateOf(false)
    val importedSourceFpsState = mutableIntStateOf(30)
    val importedSourceVfrState = mutableStateOf(false)
    val importedSourceVideoMimeState = mutableStateOf<String?>(null)

    /** TASK-012C: bounded 96×54 RGB_565 filmstrip tile cache (<= 12 MB). */
    val filmstripCache = FilmstripLruCache()

    /** TASK-012C: bumped on Main after each async filmstrip batch so draws invalidate only. */
    val filmstripRevisionState = mutableIntStateOf(0)

    val waveformsByPathState = mutableStateOf<Map<String, FloatArray>>(emptyMap())
    val importStatusState = mutableStateOf<String?>(null)
    val mediaErrorState = mutableStateOf<String?>(null)

    // TASK-012A: isolated .glb error state; never writes mediaErrorState so a
    // .glb failure never triggers the fatal video overlay.
    val glbErrorState = mutableStateOf<String?>(null)
    val importedGlbUriState = mutableStateOf<String?>(null)
    private val importSeq = AtomicLong(0L)

    // TASK-024: proxy/import job ownership so cancellation can never orphan a worker.
    private val proxyWorkerSourcePathState = mutableStateOf<String?>(null)
    private var batchProxyJob: Job? = null
    private var singleImportJob: Job? = null

    /** TASK-026 §3.5: test-visible ownership probes (never null after completion). */
    internal val hasActiveBatchProxyJob: Boolean get() = batchProxyJob != null
    internal val hasActiveSingleImportJob: Boolean get() = singleImportJob != null
    private val cancelledBrokenPaths = mutableSetOf<String>()

    /** TASK-012C: bounded frame-decode concurrency (2) so filmstrip extraction never starves proxies. */
    private val filmstripDecodeSemaphore = Semaphore(FILMSTRIP_DECODE_PARALLELISM)

    @Volatile private var cacheManagerInstance: ProxyCacheManager? = null

    // ---- Injected by the composition (Android glue only; never touched by JVM tests) ----
    lateinit var context: Context
    lateinit var prefs: SharedPreferences
    lateinit var scope: CoroutineScope
    var decoderPool: DecoderPool? = null
    var canStartProxy: () -> Boolean = { true }
    var onRegisterProxyWorker: (AllIntraProxyWorker) -> Unit = {}
    var onUnregisterProxyWorker: (AllIntraProxyWorker) -> Unit = {}
    var deviceProfileProvider: () -> DeviceCapabilityProfile? = { null }
    var projectStoreProvider: () -> ProjectStore? = { null }
    var projectStateProvider: () -> ProjectState = { com.kinetix3d.ui.emptyProjectState() }
    var playheadUsProvider: () -> Long = { 0L }
    var applyEdit: (ProjectState) -> Unit = {}
    var onPlayheadChange: (Long) -> Unit = {}
    var persistSnapshot: (ProjectState, String) -> Unit = { _, _ -> }
    var saveSourcePath: (String) -> Unit = {}
    var latestStateSetter: (ProjectState) -> Unit = {}

    // TASK-012A: wired by the composition (KinetixStudioApp SideEffect).
    var onCommitGlbImport: (asset: MediaAssetDescriptor, modelPath: String, isTier3: Boolean) -> Unit =
        { _, _, _ -> }
    var onGlbStatusBanner: (String) -> Unit = {}

    // ---- Launchers installed by the composition ----
    var launchImport: () -> Unit = {}
    var launchGlbImport: () -> Unit = {}
    var launchKpresetImport: () -> Unit = {}
    var launchKpresetExport: (String) -> Unit = {}

    /**
     * TASK-006F unified media selection: rebind V1 first so an older clip never
     * overrides the chosen asset, then move the playhead onto the bound clip.
     */
    fun selectAssetForPreview(
        asset: MediaAssetDescriptor,
        persistToPrefs: Boolean = true,
        persistToStore: Boolean = true,
    ) {
        val (updated, targetPlayheadUs) =
            com.kinetix3d.ui.rebindV1ClipForAsset(projectStateProvider(), asset, playheadUsProvider())
        applyEdit(updated)
        onPlayheadChange(targetPlayheadUs)
        activeMediaPathState.value = asset.uri
        if (persistToPrefs) {
            saveSourcePath(asset.uri)
        }
        if (persistToStore) {
            persistSnapshot(updated, "asset selected")
        }
    }

    /**
     * TASK-FIX-001: drop a broken/stale source so cold launch and preview never
     * re-feed it to the renderer. Clears the persisted source_path, any running
     * proxy worker and proxy maps, and removes dead media-pool entries while
     * clearing `assetId` on clips that referenced them.
     */
    fun clearBrokenSource(brokenPath: String? = activeMediaPathState.value) {
        if (brokenPath != null) {
            // TOCTOU guard: a proxy pipeline still suspended on IO must never cache
            // or launch a worker for a source that was just cleared.
            cancelledBrokenPaths.add(brokenPath)
        } else {
            cancelActiveProxyAndJobs(clearBrokenHistory = false)
        }
        if (brokenPath != null && proxyWorkerSourcePathState.value == brokenPath) {
            proxyWorkerState.value?.let { worker ->
                worker.cancel()
                onUnregisterProxyWorker(worker)
            }
            proxyWorkerState.value = null
            proxyWorkerSourcePathState.value = null
            proxyBuildingState.value = false
        }
        if (brokenPath != null) {
            verifiedProxyBySourceState.value =
                verifiedProxyBySourceState.value.filter { (key, value) -> key != brokenPath && value != brokenPath }
            proxyBySourceState.value =
                proxyBySourceState.value.filter { (key, value) -> key != brokenPath && value != brokenPath }
        } else {
            verifiedProxyBySourceState.value = emptyMap()
            proxyBySourceState.value = emptyMap()
        }
        if (brokenPath == null ||
            activeMediaPathState.value == brokenPath ||
            (::prefs.isInitialized && prefs.getString("source_path", null) == brokenPath)
        ) {
            activeMediaPathState.value = null
            if (::prefs.isInitialized) {
                prefs.edit().remove("source_path").apply()
            }
        }
        mediaErrorState.value = null
        if (brokenPath != null) {
            val state = projectStateProvider()
            val brokenAssetIds =
                state.mediaPool.values
                    .filter { it.uri == brokenPath || it.proxyUri == brokenPath }
                    .map { it.assetId }
                    .toSet()
            if (brokenAssetIds.isNotEmpty()) {
                var mediaPool = state.mediaPool
                brokenAssetIds.forEach { assetId -> mediaPool = mediaPool.remove(assetId) }
                var compositions = state.compositions
                state.compositions.values.forEach { composition ->
                    if (composition.clips.values.any { it.assetId in brokenAssetIds }) {
                        var clips = composition.clips
                        composition.clips.values
                            .filter { it.assetId in brokenAssetIds }
                            .forEach { clip ->
                                clips = clips.putting(clip.clipId, clip.copy(assetId = null))
                            }
                        val updatedComposition = composition.copy(clips = clips)
                        compositions = compositions.putting(composition.compositionId, updatedComposition)
                    }
                }
                val updated = state.copy(mediaPool = mediaPool, compositions = compositions)
                applyEdit(updated)
                persistSnapshot(updated, "broken source cleared")
            }
        }
    }

    /** Import [file] as a media asset, updating the media pool and proxy pipeline. */
    suspend fun importMediaFile(
        file: File,
        persistToPrefs: Boolean = true,
    ): MediaAssetDescriptor? {
        cancelActiveProxyAndJobs(clearBrokenHistory = true)
        return coroutineScope {
            val importJob = currentCoroutineContext()[Job]
            singleImportJob = importJob
            try {
                val probe = describeFile(file, file.name, mimeForFile(file))
                applyProbeState(probe)
                val asset = probe.asset
                activeMediaPathState.value = asset.uri
                val state = projectStateProvider()
                val updated = state.copy(mediaPool = state.mediaPool.putting(asset.assetId, asset))
                applyEdit(updated)
                // automated test fixtures must never overwrite persisted source_path
                if (persistToPrefs) {
                    saveSourcePath(asset.uri)
                    persistSnapshot(updated, "asset added")
                }
                importStatusState.value = "imported"
                Log.d(
                    "KinetixProxy",
                    "imported asset=${asset.assetId} path=${asset.uri} mime=${asset.mimeType}",
                )
                startProxyPipeline(asset, persistOnComplete = false)
                asset
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                importStatusState.value = "import failed: ${t.message}"
                null
            } finally {
                if (singleImportJob === importJob) singleImportJob = null
            }
        }
    }

    /** Probe a SAF-imported file into a descriptor (same pipeline as [importMediaFile]). */
    suspend fun importTarget(
        target: File,
        displayName: String,
        mime: String,
    ): MediaAssetDescriptor {
        val probe = describeFile(target, displayName, mime)
        applyProbeState(probe)
        return probe.asset
    }

    /** Publishes probe results to Compose state strictly on the Main dispatcher. */
    private fun applyProbeState(probe: ProbedAssetResult) {
        importedSourceFpsState.intValue = probe.sourceFps.coerceIn(1, 240)
        importedSourceVfrState.value = probe.isVfr
        importedSourceVideoMimeState.value = probe.videoMime
    }

    /**
     * Shared image/video probing; records source fps/VFR/mime for proxy decisions.
     * TASK-008E P0-1: runs entirely inside Dispatchers.IO and returns a
     * [ProbedAssetResult] with ZERO writes to Compose MutableState.
     */
    private suspend fun describeFile(
        file: File,
        displayName: String,
        mime: String,
    ): ProbedAssetResult =
        withContext(Dispatchers.IO) {
            val lowerMime = mime.lowercase()
            val kind =
                when {
                    lowerMime.startsWith("image/") -> AssetKind.IMAGE
                    lowerMime.startsWith("audio/") -> AssetKind.AUDIO
                    else -> AssetKind.VIDEO
                }
            if (kind == AssetKind.AUDIO) {
                val retriever =
                    runCatching {
                        MediaMetadataRetriever().apply { setDataSource(file.absolutePath) }
                    }.getOrNull()
                try {
                    val durationUs =
                        (
                            retriever
                                ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull() ?: 0L
                        ).coerceAtLeast(0L) * 1000L
                    return@withContext ProbedAssetResult(
                        asset =
                            MediaAssetDescriptor(
                                assetId = "asset-${System.currentTimeMillis()}-${importSeq.incrementAndGet()}",
                                uri = file.absolutePath,
                                mimeType = mime.ifBlank { "audio/*" },
                                sizeBytes = file.length(),
                                kind = AssetKind.AUDIO,
                                fastFingerprint = MediaImportProbe.computeFastFingerprint(file),
                                durationUs = durationUs,
                                width = 0,
                                height = 0,
                                rotationDegrees = 0,
                                name = displayName,
                            ),
                        sourceFps = 30,
                        isVfr = false,
                        videoMime = null,
                    )
                } finally {
                    retriever?.runCatching { release() }
                }
            }
            if (kind == AssetKind.IMAGE) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val fingerprint = MediaImportProbe.computeFastFingerprint(file)
                ProbedAssetResult(
                    asset =
                        MediaAssetDescriptor(
                            assetId = "asset-${System.currentTimeMillis()}-${importSeq.incrementAndGet()}",
                            uri = file.absolutePath,
                            mimeType = mime.ifBlank { "image/*" },
                            sizeBytes = file.length(),
                            kind = AssetKind.IMAGE,
                            fastFingerprint = fingerprint,
                            durationUs = 0L,
                            width = bounds.outWidth.coerceAtLeast(0),
                            height = bounds.outHeight.coerceAtLeast(0),
                            rotationDegrees = 0,
                            name = displayName,
                        ),
                    sourceFps = 30,
                    isVfr = false,
                    videoMime = null,
                )
            } else {
                val probe = runCatching { MediaImportProbe.probe(file.absolutePath) }.getOrNull()
                val retriever =
                    runCatching {
                        MediaMetadataRetriever().apply { setDataSource(file.absolutePath) }
                    }.getOrNull()
                try {
                    val durationMs =
                        (
                            probe?.durationUs?.let { it / 1000L }
                                ?: retriever
                                    ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull()
                                ?: 0L
                        ).coerceAtLeast(0L)
                    val width =
                        (
                            probe?.width?.takeIf { it > 0 }
                                ?: retriever
                                    ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                    ?.toIntOrNull()
                                ?: 0
                        ).coerceAtLeast(0)
                    val height =
                        (
                            probe?.height?.takeIf { it > 0 }
                                ?: retriever
                                    ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                    ?.toIntOrNull()
                                ?: 0
                        ).coerceAtLeast(0)
                    // TASK-008E: METADATA_KEY_VIDEO_ROTATION (24) fallback keeps
                    // 90/270 Samsung/Pixel portrait videos correctly oriented.
                    val rotationDegrees =
                        probe?.rotationDegrees
                            ?: retriever
                                ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull()
                            ?: 0
                    // TASK-008E: METADATA_KEY_CAPTURE_FRAMERATE (25), never the
                    // old magic 21 (METADATA_KEY_LOCATION).
                    val sourceFps =
                        probe
                            ?.fps
                            ?.takeIf { it > 0.0 }
                            ?.toInt()
                            ?.coerceIn(1, 240)
                            ?: retriever
                                ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                                ?.toDoubleOrNull()
                                ?.roundToInt()
                                ?.takeIf { it in 1..240 }
                            ?: 30
                    ProbedAssetResult(
                        asset =
                            MediaAssetDescriptor(
                                assetId = "asset-${System.currentTimeMillis()}-${importSeq.incrementAndGet()}",
                                uri = file.absolutePath,
                                mimeType = mime.ifBlank { "video/mp4" },
                                sizeBytes = file.length(),
                                kind = AssetKind.VIDEO,
                                fastFingerprint =
                                    probe?.fastFingerprint ?: MediaImportProbe.computeFastFingerprint(file),
                                durationUs =
                                    (
                                        if (probe !=
                                            null
                                        ) {
                                            probe.durationUs
                                        } else {
                                            durationMs * 1000L
                                        }
                                    ).coerceAtLeast(0L),
                                width = width,
                                height = height,
                                rotationDegrees = rotationDegrees,
                                colorStandard = probe?.colorStandard ?: com.kinetix3d.model.ColorStandard.UNKNOWN,
                                colorTransfer = probe?.colorTransfer ?: com.kinetix3d.model.ColorTransfer.UNKNOWN,
                                colorRange = probe?.colorRange ?: com.kinetix3d.model.ColorRange.UNKNOWN,
                                name = displayName,
                            ),
                        sourceFps = sourceFps,
                        isVfr = probe?.isVfr ?: false,
                        videoMime = probe?.videoMime,
                    )
                } finally {
                    retriever?.runCatching { release() }
                }
            }
        }

    /**
     * Decide + start the all-intra proxy worker for [asset] (shared by both import paths).
     * [probe] pins per-asset fps/VFR/mime decisions so a batch never races on the global
     * importedSource* state; [onBatchCancel] lets the sequential batch loop abort early.
     */
    internal suspend fun startProxyPipeline(
        asset: MediaAssetDescriptor,
        persistOnComplete: Boolean = false,
        probe: ProbedAssetResult? = null,
        onBatchCancel: (() -> Unit)? = null,
    ): AllIntraProxyWorker? {
        if (asset.kind != AssetKind.VIDEO || proxyBySourceState.value.containsKey(asset.uri)) return null
        // TASK-008E P0-1: never call ProxyDecisionPolicy.targetSize(0, 0, ...) or
        // AllIntraProxyWorker for an unprobeable/zero-dimension source.
        if (asset.width <= 0 || asset.height <= 0) {
            Log.w(
                "KinetixProxy",
                "proxy skipped: unsupported ${asset.width}x${asset.height} source=${asset.uri}",
            )
            importStatusState.value = "proxy skipped: unsupported dimensions"
            return null
        }
        val proxyFps = (probe?.sourceFps ?: importedSourceFpsState.intValue).coerceIn(1, 120)
        val profile = deviceProfileProvider() ?: DeviceCapabilityProfile.tier2Default()
        val mimeForDecision = probe?.videoMime ?: importedSourceVideoMimeState.value ?: asset.mimeType
        val vMime =
            when {
                mimeForDecision.contains("hevc", ignoreCase = true) ||
                    mimeForDecision.contains("h265", ignoreCase = true) -> VideoMime.HEVC

                mimeForDecision.contains("av01", ignoreCase = true) ||
                    mimeForDecision.contains("av1", ignoreCase = true) -> VideoMime.AV1

                else -> VideoMime.H264
            }
        if (!ProxyDecisionPolicy.shouldProxy(
                vfr = probe?.isVfr ?: importedSourceVfrState.value,
                width = asset.width,
                height = asset.height,
                fps = proxyFps.toDouble(),
                mime = vMime,
                profile = profile,
            )
        ) {
            return null
        }
        val (w, h) =
            ProxyDecisionPolicy.targetSize(
                asset.width,
                asset.height,
                profile.tier,
                profile.largeMemoryClassMb,
            )
        val key = ProxyDecisionPolicy.cacheKey(asset.fastFingerprint ?: asset.assetId, h, proxyFps)
        val cacheMgr = proxyCacheManager()
        syncActivePinnedKeys(cacheMgr)
        cacheMgr.pin(asset.fastFingerprint ?: asset.assetId)
        cacheMgr.pin(asset.assetId)
        val out =
            withContext(Dispatchers.IO) {
                File(resolveWritableDir(context, "proxies"), "$key.mp4")
            }
        val outExists = withContext(Dispatchers.IO) { out.isFile }
        // TASK-024 TOCTOU: clearBrokenSource may have run while out.isFile suspended on IO,
        // so never cache a proxy or launch an orphaned worker for a cleared source.
        if (asset.uri in cancelledBrokenPaths) return null
        if (outExists) {
            proxyBySourceState.value = proxyBySourceState.value + (asset.uri to out.absolutePath)
            Log.d("KinetixProxy", "reuse cached proxy path=${out.absolutePath}")
            importStatusState.value = "proxy ready"
            return null
        }
        if (!canStartProxy()) {
            Log.d("KinetixProxy", "proxy disabled or preempted source=${asset.uri}")
            return null
        }
        Log.d("KinetixProxy", "proxy start source=${asset.uri} out=${out.absolutePath}")
        proxyBuildingState.value = true
        lateinit var worker: AllIntraProxyWorker
        worker =
            AllIntraProxyWorker(
                sourcePath = asset.uri,
                targetWidth = w,
                targetHeight = h,
                cfrFps = proxyFps,
                bitRate = ProxyDecisionPolicy.targetBitRate(proxyFps.toDouble()),
                outputPath = out.absolutePath,
                decoderPool = decoderPool,
                canRun = canStartProxy,
                cacheManager = cacheMgr,
                onComplete = { path ->
                    scope.launch(Dispatchers.Main.immediate) {
                        // TOCTOU: a preempted worker or a source cleared mid-transcode must
                        // never resurrect proxy state or the media pool entry.
                        if (proxyWorkerState.value !== worker || asset.uri in cancelledBrokenPaths) {
                            return@launch
                        }
                        proxyBySourceState.value = proxyBySourceState.value + (asset.uri to path)
                        val latest = projectStateProvider()
                        val updatedState =
                            latest.copy(
                                mediaPool =
                                    latest.mediaPool.putting(
                                        asset.assetId,
                                        (latest.mediaPool[asset.assetId] ?: asset).copy(proxyUri = path),
                                    ),
                            )
                        latestStateSetter(updatedState)
                        if (persistOnComplete) {
                            projectStoreProvider()?.let { store ->
                                scope.launch { runCatching { store.recordSnapshot(updatedState) } }
                            }
                        }
                        if (proxyWorkerState.value === worker) {
                            proxyWorkerSourcePathState.value = null
                            proxyBuildingState.value = false
                            onUnregisterProxyWorker(worker)
                            proxyWorkerState.value = null
                            importStatusState.value = "proxy ready"
                        }
                        Log.d("KinetixProxy", "proxy ready path=$path")
                    }
                },
                onFailure = { err ->
                    scope.launch(Dispatchers.Main.immediate) {
                        if (proxyWorkerState.value === worker) {
                            proxyWorkerSourcePathState.value = null
                            proxyBuildingState.value = false
                            onUnregisterProxyWorker(worker)
                            proxyWorkerState.value = null
                            importStatusState.value = "proxy failed: ${err.message}"
                        }
                        Log.w("KinetixProxy", "proxy failed", err)
                    }
                },
                onCancelled = {
                    // The worker owns an independent scope: signal the batch loop
                    // synchronously before the Main-thread cleanup runs.
                    onBatchCancel?.invoke()
                    scope.launch(Dispatchers.Main.immediate) {
                        onUnregisterProxyWorker(worker)
                        if (proxyWorkerState.value === worker) {
                            proxyWorkerSourcePathState.value = null
                            proxyBuildingState.value = false
                            proxyWorkerState.value = null
                        }
                    }
                },
            )
        proxyWorkerState.value?.let { prior ->
            prior.cancel()
            onUnregisterProxyWorker(prior)
        }
        onRegisterProxyWorker(worker)
        proxyWorkerState.value = worker
        proxyWorkerSourcePathState.value = asset.uri
        worker.start()
        return worker
    }

    /**
     * Cancels every proxy/import job this coordinator owns, including a running
     * [AllIntraProxyWorker] (it has an independent scope, so cancelling the parent
     * job is not enough). Broken-source history survives unless [clearBrokenHistory].
     */
    private fun cancelActiveProxyAndJobs(clearBrokenHistory: Boolean) {
        batchProxyJob?.cancel()
        batchProxyJob = null
        singleImportJob?.cancel()
        singleImportJob = null
        proxyWorkerState.value?.let { worker ->
            worker.cancel()
            onUnregisterProxyWorker(worker)
        }
        proxyWorkerState.value = null
        proxyWorkerSourcePathState.value = null
        proxyBuildingState.value = false
        if (clearBrokenHistory) cancelledBrokenPaths.clear()
    }

    private fun resolvedPrefs(): SharedPreferences =
        if (::prefs.isInitialized) {
            prefs
        } else {
            context.applicationContext.getSharedPreferences("kinetix", Context.MODE_PRIVATE)
        }

    private fun syncActivePinnedKeys(cacheMgr: ProxyCacheManager) {
        val keys = mutableSetOf<String>()
        projectStateProvider().mediaPool.values.forEach { asset ->
            keys.add(asset.fastFingerprint ?: asset.assetId)
            keys.add(asset.assetId)
        }
        if (keys.isNotEmpty()) cacheMgr.setPinnedKeys(keys)
    }

    /** Lazy StrictMode-safe unified cache manager; resolution strictly on Dispatchers.IO. */
    suspend fun proxyCacheManager(): ProxyCacheManager =
        withContext(Dispatchers.IO) {
            cacheManagerInstance ?: run {
                val savedCap = resolvedPrefs().getLong("proxy_cache_cap_bytes", -1L)
                val activityManager =
                    context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                activityManager?.getMemoryInfo(memInfo)
                val totalMem = memInfo.totalMem
                val isBudgetRam =
                    if (totalMem > 0L) {
                        totalMem in 1L..(8L * 1024L * 1024L * 1024L)
                    } else {
                        deviceProfileProvider()?.tier == HardwareTier.TIER_3
                    }
                val cap =
                    if (savedCap > 0L) savedCap else ProxyCacheManager.defaultCapBytesFor(isBudgetRam)
                val manager =
                    ProxyCacheManager(
                        cacheDir = resolveWritableDir(context, "proxies"),
                        maxBytes = cap,
                        extraManagedDirs = listOf(File(context.cacheDir, "peaks")),
                    )
                syncActivePinnedKeys(manager)
                cacheManagerInstance = manager
                manager
            }
        }

    suspend fun cacheStats(): DetailedCacheStats =
        withContext(Dispatchers.IO) {
            val manager = proxyCacheManager()
            syncActivePinnedKeys(manager)
            manager.detailedStats()
        }

    suspend fun updateCacheCapBytes(bytes: Long): DetailedCacheStats =
        withContext(Dispatchers.IO) {
            val manager = proxyCacheManager()
            syncActivePinnedKeys(manager)
            resolvedPrefs().edit().putLong("proxy_cache_cap_bytes", bytes).apply()
            manager.setMaxBytes(bytes)
            manager.detailedStats()
        }

    suspend fun clearUnpinnedCache(): Pair<Int, DetailedCacheStats> {
        val preIoKeys = waveformsByPathState.value.keys.toSet()
        val result =
            withContext(Dispatchers.IO) {
                val manager = proxyCacheManager()
                syncActivePinnedKeys(manager)
                manager.clearUnpinned() to manager.detailedStats()
            }
        verifyProxies()
        pruneMissingWaveformPaths(preIoKeys)
        return result
    }

    suspend fun clearAllCache(): Pair<Int, DetailedCacheStats> {
        val preIoKeys = waveformsByPathState.value.keys.toSet()
        val result =
            withContext(Dispatchers.IO) {
                val manager = proxyCacheManager()
                syncActivePinnedKeys(manager)
                manager.clearAll() to manager.detailedStats()
            }
        verifyProxies()
        pruneMissingWaveformPaths(preIoKeys)
        return result
    }

    /**
     * Drops waveform entries whose backing file disappeared. The File.isFile checks run
     * strictly on Dispatchers.IO (main-thread callers would trip StrictMode DiskReadViolation)
     * and [preIoKeys] is retained so concurrent generateThumbnailsAndWaveforms() additions are
     * never dropped.
     */
    private suspend fun pruneMissingWaveformPaths(preIoKeys: Set<String>) {
        val validKeys =
            withContext(Dispatchers.IO) {
                waveformsByPathState.value.keys
                    .filter { path -> path.startsWith("content://") || File(path).isFile }
                    .toSet()
            }
        waveformsByPathState.value =
            waveformsByPathState.value.filterKeys { it in validKeys || it !in preIoKeys }
    }

    /** Drop proxy entries whose files disappeared. */
    suspend fun verifyProxies() {
        verifiedProxyBySourceState.value =
            withContext(Dispatchers.IO) {
                proxyBySourceState.value.filterValues { path -> File(path).isFile }
            }
    }

    /** Decode thumbnails + generate/cache waveforms for every distinct asset. */
    suspend fun generateThumbnailsAndWaveforms(
        distinctAssets: List<Triple<String, String, String?>>,
        cacheDir: File,
    ) {
        val peaksDir = File(cacheDir, "peaks")
        val waveUpdates = mutableMapOf<String, FloatArray>()
        val cacheMgr = proxyCacheManager()
        syncActivePinnedKeys(cacheMgr)
        var filmstripDecoded = false
        withContext(Dispatchers.IO) {
            peaksDir.mkdirs()
            for ((assetKey, uri, fastFingerprint) in distinctAssets) {
                if (!waveformsByPathState.value.containsKey(uri)) {
                    val fp = fastFingerprint ?: assetKey
                    waveUpdates[uri] =
                        WaveformGenerator.generateOrLoadCached(
                            path = uri,
                            fastFingerprint = fp,
                            cacheDir = peaksDir,
                            buckets = 256,
                            context = context,
                            cacheManager = cacheMgr,
                        )
                }
                if (extractFilmstripFramesLocked(uri) > 0) filmstripDecoded = true
            }
        }
        if (waveUpdates.isNotEmpty()) waveformsByPathState.value = waveformsByPathState.value + waveUpdates
        if (filmstripDecoded) {
            // Compose state is only touched back on Main (MediaImportCoordinator Main-thread rule).
            withContext(Dispatchers.Main.immediate) {
                filmstripRevisionState.intValue += 1
            }
        }
    }

    /** Drops cached filmstrip tiles under memory pressure (level >= TRIM_MEMORY_RUNNING_LOW). */
    fun onTrimMemory(level: Int) {
        filmstripCache.onTrimMemory(level)
    }

    /** Frees every filmstrip tile before a Low-RAM direct export starts. */
    fun evictFilmstripForLowRamExport() {
        filmstripCache.evictForLowRamExport()
    }

    /**
     * TASK-012C: decodes up to [FILMSTRIP_FRAME_COUNT] evenly spaced 96×54 RGB_565 frames for
     * [sourcePath] on bounded Dispatchers.IO concurrency, then bumps [filmstripRevisionState]
     * strictly on Dispatchers.Main.immediate so timeline draws invalidate without recomposing.
     */
    suspend fun buildFilmstripFrames(sourcePath: String): Int {
        val decoded = withContext(Dispatchers.IO) { extractFilmstripFramesLocked(sourcePath) }
        if (decoded > 0) {
            withContext(Dispatchers.Main.immediate) {
                filmstripRevisionState.intValue += 1
            }
        }
        return decoded
    }

    /** Caller must already be on Dispatchers.IO; bounds native decodes with a Semaphore(2). */
    private suspend fun extractFilmstripFramesLocked(sourcePath: String): Int =
        filmstripDecodeSemaphore.withPermit {
            if (hasAllFilmstripBuckets(filmstripCache, sourcePath)) return@withPermit 0
            val retriever = MediaMetadataRetriever()
            var decoded = 0
            try {
                retriever.setDataSource(sourcePath)
                val durationMs =
                    retriever
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()
                        ?: 0L
                if (durationMs <= 0L) return@withPermit 0
                val durationUs = durationMs * 1000L
                for (bucketIndex in 0 until FILMSTRIP_FRAME_COUNT) {
                    val timeUs = durationUs * bucketIndex / FILMSTRIP_FRAME_COUNT
                    val raw =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                timeUs,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                FilmstripLruCache.TILE_WIDTH_PX,
                                FilmstripLruCache.TILE_HEIGHT_PX,
                            )
                        } else {
                            retriever
                                .getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                ?.let { frame ->
                                    val scaled =
                                        android.graphics.Bitmap.createScaledBitmap(
                                            frame,
                                            FilmstripLruCache.TILE_WIDTH_PX,
                                            FilmstripLruCache.TILE_HEIGHT_PX,
                                            true,
                                        )
                                    if (scaled !== frame) frame.recycle()
                                    scaled
                                }
                        } ?: continue
                    // Recycle the intermediate ARGB_8888 frame as soon as the bounded tile exists.
                    val bounded = FilmstripLruCache.ensureBoundedRgb565(raw)
                    if (bounded !== raw) raw.recycle()
                    filmstripCache.putBitmap(sourcePath, bucketIndex, bounded)
                    decoded++
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Malformed streams never crash the import pipeline; partial tiles stay cached.
            } finally {
                runCatching { retriever.release() }
            }
            decoded
        }

    /**
     * TASK-012A: hardened .glb import from a SAF [uri]. All size checks, reads,
     * validation and the atomic filesDir write run strictly on Dispatchers.IO;
     * Compose state and the commit callback are only touched back on Main.
     * Failures land in [glbErrorState] only — never [mediaErrorState].
     */
    fun handleGlbImportUri(uri: android.net.Uri): Job =
        scope.launch {
            val outcome =
                try {
                    withContext(Dispatchers.IO) {
                        val declaredSize = queryOpenableSize(uri)
                        if (declaredSize > GlbValidator.MAX_BYTES) {
                            throw IOException(
                                "GLB size $declaredSize bytes exceeds max ${GlbValidator.MAX_BYTES} (15 MB)",
                            )
                        }
                        val displayName =
                            context.contentResolver
                                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                                ?.takeIf { it.isNotBlank() }
                                ?: uri.lastPathSegment
                                ?: "model.glb"
                        val input =
                            context.contentResolver.openInputStream(uri)
                                ?: throw IOException("Unable to open the selected GLB file")
                        val bytes = input.use { readBoundedGlbBytes(it) }
                        Result.success(prepareGlbImport(bytes, displayName))
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure<GlbImportPrepared>(t)
                }
            outcome.fold(
                onSuccess = { prepared ->
                    glbErrorState.value = null
                    onCommitGlbImport(prepared.asset, prepared.modelPath, prepared.isTier3)
                    importedGlbUriState.value = prepared.modelPath
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=glb_import ok=true tris=${prepared.triangleCount}",
                        )
                    }
                },
                onFailure = { error ->
                    val message = error.message ?: "Invalid GLB file"
                    glbErrorState.value = message
                    onGlbStatusBanner(message)
                    runCatching {
                        Log.w("KinetixWorkflow", "event=glb_import ok=false error=$message")
                    }
                },
            )
        }

    /**
     * TASK-012A: hardened .glb import from a local [file] (debug automation).
     * Same IO-only discipline as [handleGlbImportUri]; never touches prefs.
     */
    fun handleGlbImportFile(localFile: File): Job =
        scope.launch {
            val outcome =
                try {
                    withContext(Dispatchers.IO) {
                        if (localFile.length() > GlbValidator.MAX_BYTES) {
                            throw IOException(
                                "GLB size ${localFile.length()} bytes exceeds max " +
                                    "${GlbValidator.MAX_BYTES} (15 MB)",
                            )
                        }
                        val bytes = localFile.inputStream().use { readBoundedGlbBytes(it) }
                        Result.success(prepareGlbImport(bytes, localFile.name.ifBlank { "model.glb" }))
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure<GlbImportPrepared>(t)
                }
            outcome.fold(
                onSuccess = { prepared ->
                    glbErrorState.value = null
                    onCommitGlbImport(prepared.asset, prepared.modelPath, prepared.isTier3)
                    importedGlbUriState.value = prepared.modelPath
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=glb_import ok=true tris=${prepared.triangleCount}",
                        )
                    }
                },
                onFailure = { error ->
                    val message = error.message ?: "Invalid GLB file"
                    glbErrorState.value = message
                    onGlbStatusBanner(message)
                    runCatching {
                        Log.w("KinetixWorkflow", "event=glb_import ok=false error=$message")
                    }
                },
            )
        }

    /** Bounded 15 MB + 1 read so oversized files fail before full allocation. Caller is on IO. */
    private fun readBoundedGlbBytes(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read.toLong()
            if (total > GlbValidator.MAX_BYTES) {
                throw IOException(
                    "GLB size exceeds max ${GlbValidator.MAX_BYTES} (15 MB)",
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Validates [bytes], enforces the Tier-3 triangle cap, and persistently
     * stores the model atomically (*.tmp -> rename) under filesDir/models.
     * MUST be called inside Dispatchers.IO (filesDir + disk writes stay off Main).
     */
    private fun prepareGlbImport(
        bytes: ByteArray,
        displayName: String,
    ): GlbImportPrepared {
        val validation = GlbValidator.validate(bytes)
        if (!validation.ok) {
            throw IOException(validation.errors.firstOrNull() ?: "GLB validation failed")
        }
        val isTier3 = deviceProfileProvider()?.tier == HardwareTier.TIER_3
        val maxTriangles =
            if (isTier3) {
                Stage3DEngine.TIER3_MAX_TRIANGLES
            } else {
                GlbValidator.MAX_TRIANGLES
            }
        if (validation.triangleCount > maxTriangles) {
            throw IOException(
                "triangle count ${validation.triangleCount} exceeds max $maxTriangles",
            )
        }
        val sha256Hex16 =
            MessageDigest
                .getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
                .take(16)
        val dir = File(context.filesDir, "models")
        dir.mkdirs()
        val destFile = File(dir, "$sha256Hex16.glb")
        val tmpFile = File(dir, "$sha256Hex16.glb.tmp")
        tmpFile.writeBytes(bytes)
        if (destFile.isFile) {
            destFile.delete()
        }
        if (!tmpFile.renameTo(destFile)) {
            tmpFile.copyTo(destFile, overwrite = true)
            tmpFile.delete()
        }
        val asset =
            MediaAssetDescriptor(
                assetId = "model-$sha256Hex16",
                uri = destFile.absolutePath,
                mimeType = "model/gltf-binary",
                sizeBytes = bytes.size.toLong(),
                kind = AssetKind.MODEL,
                name = displayName,
            )
        return GlbImportPrepared(
            asset = asset,
            modelPath = destFile.absolutePath,
            isTier3 = isTier3,
            triangleCount = validation.triangleCount,
        )
    }

    /** Copies [uri]'s SAF stream into the import dir on IO; CancellationException is never swallowed. */
    private suspend fun copyUriToImportDir(uri: android.net.Uri): SafImportSource {
        var mime = ""
        var displayName: String? = null
        val target =
            withContext(Dispatchers.IO) {
                mime = context.contentResolver.getType(uri).orEmpty()
                displayName =
                    context.contentResolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        ?.takeIf { it.isNotBlank() }
                val extension = resolveImportExtension(displayName, mime)
                val dir = resolveWritableDir(context)
                val requiredBytes = queryOpenableSize(uri)
                if (requiredBytes > 0L && requiredBytes + IMPORT_FREE_SPACE_HEADROOM_BYTES > dir.usableSpace) {
                    throw IOException("Not enough free storage to import video")
                }
                val destination =
                    File(dir, "kinetix-import-${System.currentTimeMillis()}-${importSeq.incrementAndGet()}.$extension")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    destination.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Unable to open the selected file")
                destination
            }
        return SafImportSource(target = target, displayName = displayName, mime = mime)
    }

    /** SAF import entry point used by the OpenDocument launcher (and debug automation). */
    fun handleImportUri(
        uri: android.net.Uri,
        appendToV1: Boolean = true,
        persistToPrefs: Boolean = true,
        persistToStore: Boolean = true,
    ): Job {
        cancelActiveProxyAndJobs(clearBrokenHistory = true)
        // LAZY binding: an eager dispatcher's finally block can never clear the field
        // before singleImportJob is assigned.
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                // TASK-008E P0-1: end-to-end guard so no import vector can crash the app.
                try {
                    val source = copyUriToImportDir(uri)
                    val asset =
                        importTarget(source.target, source.displayName ?: source.target.name, source.mime)
                    if (appendToV1) {
                        // TASK-009A §3.4 / P0-A §4: append a NEW clip non-overlapping (never rebind/replace).
                        val (updated, clipStartUs) =
                            com.kinetix3d.ui.appendClipNonOverlappingForAsset(projectStateProvider(), asset)
                        applyEdit(updated)
                        if (asset.kind != AssetKind.AUDIO) {
                            activeMediaPathState.value = asset.uri
                            if (persistToPrefs) saveSourcePath(asset.uri)
                        }
                        onPlayheadChange(clipStartUs)
                        if (persistToStore) persistSnapshot(updated, "asset appended")
                        importStatusState.value = "imported"
                        if (asset.kind == AssetKind.VIDEO) {
                            startProxyPipeline(asset, persistOnComplete = persistToStore)
                        }
                        Log.d(
                            "KinetixProxy",
                            "import kind=${asset.kind} mode=append rotation=${asset.rotationDegrees} " +
                                "durationUs=${asset.durationUs} clipCount=${updated.activeComposition().clips.size}",
                        )
                    } else {
                        selectAssetForPreview(asset, persistToPrefs = persistToPrefs, persistToStore = persistToStore)
                        importStatusState.value = "imported"
                        Log.d(
                            "KinetixProxy",
                            "import kind=${asset.kind} ${asset.width}x${asset.height} " +
                                "rotation=${asset.rotationDegrees} durationUs=${asset.durationUs} " +
                                "mime=${asset.mimeType} " +
                                "sourceFps=${importedSourceFpsState.intValue.coerceIn(1, 240)} " +
                                "tier=${(deviceProfileProvider() ?: DeviceCapabilityProfile.tier2Default()).tier}",
                        )
                        startProxyPipeline(asset, persistOnComplete = persistToStore)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w("KinetixImport", "import failed", t)
                    importStatusState.value = "Import failed: ${t.message ?: "unsupported media"}"
                    mediaErrorState.value = t.message ?: "Unsupported media"
                } finally {
                    if (singleImportJob === job) singleImportJob = null
                }
            }
        singleImportJob = job
        if (!job.start() && singleImportJob === job) singleImportJob = null
        return job
    }

    /**
     * TASK-022 SCR-01: SAF import that only materializes [uri] into the media
     * pool (matching [importMediaFile]'s pool upsert) - it never rebinds V1,
     * replaces the active source or selects the asset for preview.
     */
    suspend fun importUriAssetOnly(uri: android.net.Uri): MediaAssetDescriptor? =
        try {
            val source = copyUriToImportDir(uri)
            val asset = importTarget(source.target, source.displayName ?: source.target.name, source.mime)
            val state = projectStateProvider()
            applyEdit(state.copy(mediaPool = state.mediaPool.putting(asset.assetId, asset)))
            importStatusState.value = "imported"
            asset
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w("KinetixImport", "import failed", t)
            importStatusState.value = "Import failed: ${t.message ?: "unsupported media"}"
            mediaErrorState.value = t.message ?: "Unsupported media"
            null
        }

    fun handleImportUris(
        uris: List<android.net.Uri>,
        appendToTimeline: Boolean = true,
    ) {
        if (uris.isEmpty()) return
        cancelActiveProxyAndJobs(clearBrokenHistory = true)
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val imported = mutableListOf<MediaAssetDescriptor>()
                    val probes = mutableListOf<ProbedAssetResult>()
                    var failedCount = 0
                    for (uri in uris) {
                        var destination: File? = null
                        try {
                            val asset =
                                withContext(Dispatchers.IO) {
                                    val mime = context.contentResolver.getType(uri).orEmpty()
                                    val displayName =
                                        context.contentResolver
                                            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                                            ?.takeIf { it.isNotBlank() }
                                    val extension = resolveImportExtension(displayName, mime)
                                    val dir = resolveWritableDir(context)
                                    val requiredBytes = queryOpenableSize(uri)
                                    if (requiredBytes > 0L &&
                                        requiredBytes + IMPORT_FREE_SPACE_HEADROOM_BYTES > dir.usableSpace
                                    ) {
                                        throw IOException("Not enough free storage to import video")
                                    }
                                    val dest =
                                        File(
                                            dir,
                                            "kinetix-import-${System.currentTimeMillis()}-" +
                                                "${importSeq.incrementAndGet()}.$extension",
                                        )
                                    destination = dest
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        dest.outputStream().use { output -> input.copyTo(output) }
                                    } ?: error("Unable to open the selected file")
                                    val probe = describeFile(dest, displayName ?: dest.name, mime)
                                    probes.add(probe)
                                    probe.asset
                                }
                            imported.add(asset)
                        } catch (ce: CancellationException) {
                            destination?.delete()
                            throw ce
                        } catch (t: Throwable) {
                            destination?.delete()
                            failedCount++
                            Log.w("KinetixImport", "batch import item failed uri=$uri", t)
                        }
                    }
                    if (imported.isEmpty()) {
                        importStatusState.value = "Import failed"
                        return@launch
                    }
                    if (!appendToTimeline) {
                        var pooled = projectStateProvider()
                        for (asset in imported) {
                            pooled = pooled.copy(mediaPool = pooled.mediaPool.putting(asset.assetId, asset))
                        }
                        applyEdit(pooled)
                        probes.firstOrNull { it.asset.kind == AssetKind.VIDEO }?.let { applyProbeState(it) }
                        // Selected last so the mediaPool upserts and the V1 rebind land in ONE persistSnapshot.
                        selectAssetForPreview(imported.first(), persistToPrefs = true, persistToStore = true)
                        importStatusState.value = "imported"
                    } else {
                        probes.lastOrNull()?.let { applyProbeState(it) }
                        var updated = projectStateProvider()
                        for (asset in imported) {
                            updated =
                                com.kinetix3d.ui
                                    .appendClipNonOverlappingForAsset(updated, asset)
                                    .first
                        }
                        applyEdit(updated)
                        persistSnapshot(updated, "assets appended")
                        val previewAsset = imported.lastOrNull { it.kind != AssetKind.AUDIO }
                        if (previewAsset != null) {
                            activeMediaPathState.value = previewAsset.uri
                            saveSourcePath(previewAsset.uri)
                        }
                        importStatusState.value = "imported"
                        val lastAsset = imported.last()
                        Log.d(
                            "KinetixProxy",
                            "import kind=${lastAsset.kind} mode=append batchImported=${imported.size} " +
                                "batchFailed=$failedCount batchSize=${uris.size} " +
                                "clipCount=${updated.activeComposition().clips.size}",
                        )
                    }
                    // Sequential proxy generation for every imported video in both import modes.
                    val videoProbes = probes.filter { it.asset.kind == AssetKind.VIDEO }
                    for (videoProbe in videoProbes) {
                        if (!isActive) break
                        if (videoProbe.asset.uri in cancelledBrokenPaths) continue
                        var workerCancelled = false
                        val worker =
                            startProxyPipeline(
                                videoProbe.asset,
                                persistOnComplete = true,
                                probe = videoProbe,
                                onBatchCancel = { workerCancelled = true },
                            )
                        worker?.await()
                        if (!isActive) break
                        if (workerCancelled && videoProbe.asset.uri !in cancelledBrokenPaths) break
                    }
                } finally {
                    if (batchProxyJob === job) batchProxyJob = null
                }
            }
        batchProxyJob = job
        if (!job.start() && batchProxyJob === job) batchProxyJob = null
    }

    /** Reads the SAF OpenableColumns.SIZE (or -1 when unavailable). */
    private fun queryOpenableSize(uri: android.net.Uri): Long =
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
            } ?: -1L

    /** Null-safe writable app directory (external files dir, else internal files dir). */
    internal fun resolveWritableDir(
        context: Context,
        subDir: String? = null,
    ): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = if (subDir != null) File(base, subDir) else base
        dir.mkdirs()
        return dir
    }

    /**
     * TASK-008E: display-name-first import extension. A sanitized known
     * extension from DISPLAY_NAME wins; otherwise the mime table decides.
     */
    internal fun resolveImportExtension(
        displayName: String?,
        mimeType: String?,
    ): String {
        val knownExtensions =
            setOf(
                "mp4",
                "mov",
                "m4v",
                "mkv",
                "webm",
                "3gp",
                "png",
                "jpg",
                "jpeg",
                "webp",
                "heic",
                "heif",
                "gif",
                "wav",
                "mp3",
                "m4a",
                "aac",
                "ogg",
                "flac",
            )
        val fromName =
            displayName
                ?.substringAfterLast('.', "")
                ?.lowercase()
                ?.takeIf { it in knownExtensions }
        if (fromName != null) return fromName
        return when (mimeType?.lowercase()) {
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/3gpp" -> "3gp"
            "video/quicktime" -> "mov"
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "image/heic", "image/heif" -> "heic"
            "image/gif" -> "gif"
            "audio/x-wav", "audio/wav", "audio/wave" -> "wav"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/aac", "audio/x-aac" -> "aac"
            "audio/ogg", "audio/vorbis" -> "ogg"
            "audio/flac", "audio/x-flac" -> "flac"
            else -> if (mimeType?.lowercase()?.startsWith("audio/") == true) "mp3" else "mp4"
        }
    }

    internal companion object {
        /** Mime table for local-file imports; unknown extensions fall back to video/mp4. */
        internal fun mimeForFile(file: File): String =
            when (file.extension.lowercase()) {
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "gif" -> "image/gif"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "wav" -> "audio/wav"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "ogg" -> "audio/ogg"
                "flac" -> "audio/flac"
                else -> "video/mp4"
            }

        /** True only when every filmstrip bucket is still cached (partial eviction re-extracts). */
        internal fun hasAllFilmstripBuckets(
            cache: FilmstripLruCache,
            sourcePath: String,
        ): Boolean = (0 until FILMSTRIP_FRAME_COUNT).all { cache.get(sourcePath, it) != null }
    }
}
