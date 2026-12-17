/*
 * Kinetix3D Studio — :ui-studio
 * Cancellable AI motion-tracking and subject-cutout jobs. Progress is always
 * dispatched onto Main, cleanup runs under NonCancellable + Main, and every
 * commit goes through the track-lock-guarded commitClipNodeGraph path.
 */

package com.kinetix3d.ui.inspector

import android.content.Context
import android.util.Log
import com.kinetix3d.ai.AiBackendBridge
import com.kinetix3d.ai.KmatMatteCodec
import com.kinetix3d.ai.LumaFrameBuffer
import com.kinetix3d.ai.PlanarHomographyTracker
import com.kinetix3d.ai.PlanarQuad
import com.kinetix3d.ai.PlanarTrackSample
import com.kinetix3d.ai.PyramidalLkOpticalFlowTracker
import com.kinetix3d.ai.TrackPoint
import com.kinetix3d.ai.VideoFrameSampler
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.platform.api.PlatformApi
import com.kinetix3d.ui.AudioReactivePresets
import com.kinetix3d.ui.seededClipGraph
import com.kinetix3d.ui.state.StudioStateHolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Atomic .kmat publication: unique temp file, fsync, then ATOMIC_MOVE onto the destination. */
object MattePublishPolicy {
    fun writeMatteAtomically(
        destFile: File,
        encoded: ByteArray,
    ): String {
        val dir = destFile.absoluteFile.parentFile ?: File(".")
        dir.mkdirs()
        val tmpFile = Files.createTempFile(dir.toPath(), "kinetix-${destFile.name}.", ".tmp").toFile()
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(encoded)
                out.flush()
                out.fd.sync()
            }
            val source = tmpFile.toPath()
            val destination = destFile.toPath()
            try {
                Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
        return destFile.absolutePath
    }
}

/** Resolves the source media path for [clipId] (asset URI, else the active import path). */
internal fun aiSourcePathForClip(
    holder: StudioStateHolder,
    clipId: String,
): String? {
    val clip =
        holder.timeline.demoState
            .activeComposition()
            .clips[clipId] ?: return null
    return clip.assetId?.let {
        holder.timeline.demoState.mediaPool[it]
            ?.uri
    }
        ?: holder.mediaImport.activeMediaPathState.value
}

/**
 * Shared motion-tracking job (point / planar). A prior job is cancelled first,
 * sampling runs on IO, tracking on Default, progress and every state write on
 * Main, and the final graph commit is a single track-lock-guarded transaction.
 */
internal fun launchMotionTrackingJob(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    mode: String,
) {
    if (holder.timeline.isClipOnLockedTrack(targetClipId)) {
        holder.postStatusBanner("Unlock track to edit")
        return
    }
    val sourcePath = aiSourcePathForClip(holder, targetClipId)
    if (sourcePath.isNullOrBlank()) {
        holder.trackingStatusMessageState.value = "Select a video clip first"
        holder.postStatusBanner("Select a video clip first")
        return
    }
    val clipAtLaunch =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetClipId] ?: return
    val compWidth = holder.timeline.demoState.settings.width
    val compHeight = holder.timeline.demoState.settings.height
    val sampleStartUs = clipAtLaunch.sourceInUs
    val sampleEndUs =
        if (clipAtLaunch.sourceOutUs > clipAtLaunch.sourceInUs) {
            clipAtLaunch.sourceOutUs
        } else {
            clipAtLaunch.sourceInUs + clipAtLaunch.durationUs
        }
    holder.motionTrackJob?.cancel()
    lateinit var currentJob: Job
    currentJob =
        holder.mediaImport.scope.launch(start = CoroutineStart.LAZY) {
            holder.isTrackingMotionState.value = true
            holder.trackingProgressState.floatValue = 0f
            holder.trackingStatusMessageState.value = "Tracking motion\u2026"
            try {
                val frames = mutableListOf<LumaFrameBuffer>()
                val times = mutableListOf<Long>()
                withContext(Dispatchers.IO) {
                    VideoFrameSampler().sampleLumaSequence(
                        context = context.applicationContext,
                        sourcePath = sourcePath,
                        startUs = sampleStartUs,
                        endUs = sampleEndUs.coerceAtLeast(sampleStartUs),
                        maxFrames = 45,
                    ) { timeUs, frame, index, total ->
                        frames += frame
                        times += timeUs
                        val progress = if (total > 0) (index + 1).toFloat() / total.toFloat() else 0f
                        // State writes are Main-dispatched from the IO sampler callback.
                        holder.mediaImport.scope.launch(Dispatchers.Main) {
                            if (holder.motionTrackJob === currentJob) holder.trackingProgressState.floatValue = progress
                        }
                    }
                }
                if (frames.size < 2) {
                    withContext(Dispatchers.Main) {
                        if (holder.motionTrackJob !== currentJob) return@withContext
                        holder.trackingStatusMessageState.value =
                            "Unable to decode enough video frames for tracking"
                        holder.postStatusBanner("Unable to decode enough video frames for tracking")
                    }
                    return@launch
                }
                val baked =
                    withContext(Dispatchers.Default) {
                        if (mode == "planar") {
                            val tracker = PlanarHomographyTracker()
                            val quad = PlanarQuad(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
                            val tracked = tracker.trackSequence(frames.toList(), quad, times.toList())
                            val samples =
                                listOf(
                                    PlanarTrackSample(
                                        timeUs = times.first(),
                                        quad = quad,
                                        homography3x3 = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
                                        confidence = 1f,
                                    ),
                                ) + tracked
                            val curves = tracker.bakeCornerPinCurves(samples, compWidth, compHeight)
                            Pair<Int, (NodeGraph) -> NodeGraph>(curves.tlX.keyframes.size) { base ->
                                AudioReactivePresets.upsertCornerPinPlanar(base, curves)
                            }
                        } else {
                            val tracker = PyramidalLkOpticalFlowTracker()
                            val track = tracker.trackSequence(frames.toList(), TrackPoint(0.5f, 0.5f), times.toList())
                            val curves = tracker.bakeCornerPinTranslationCurves(track, compWidth, compHeight)
                            Pair<Int, (NodeGraph) -> NodeGraph>(curves.first.keyframes.size) { base ->
                                AudioReactivePresets.upsertCornerPinTranslation(
                                    base,
                                    curves.first,
                                    curves.second,
                                )
                            }
                        }
                    }
                withContext(Dispatchers.Main) {
                    if (holder.motionTrackJob !== currentJob) return@withContext
                    val liveClip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips[targetClipId]
                            ?: return@withContext
                    val freshBase = seededClipGraph(liveClip.nodeGraph)
                    holder.commitClipNodeGraph(
                        clipId = targetClipId,
                        baseGraph = freshBase,
                        label = if (mode == "planar") "motion track planar" else "motion track point",
                    ) { base -> baked.second(base) }
                    holder.trackingStatusMessageState.value = "Motion tracked"
                    holder.postStatusBanner("Motion tracked")
                    runCatching {
                        Log.i("KinetixWorkflow", "event=motion_track mode=$mode keyframes=${baked.first}")
                    }
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.motionTrackJob === currentJob) {
                        holder.trackingStatusMessageState.value = "Tracking cancelled"
                    }
                }
                throw ce
            } catch (t: Throwable) {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.motionTrackJob === currentJob) {
                        holder.trackingStatusMessageState.value =
                            "Tracking failed: ${t.message ?: t::class.simpleName}"
                        holder.postStatusBanner("Tracking failed")
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.motionTrackJob === currentJob) {
                        holder.isTrackingMotionState.value = false
                        holder.trackingProgressState.floatValue = 0f
                        holder.motionTrackJob = null
                    }
                }
            }
        }
    holder.motionTrackJob = currentJob
    if (!currentJob.start() && holder.motionTrackJob === currentJob) holder.motionTrackJob = null
}

/**
 * Shared Auto Cutout job. A prior job is cancelled first; decode/matte/encode
 * run off Main, while progress, commit and cleanup are Main-dispatched.
 */
internal fun launchAutoCutoutJob(
    holder: StudioStateHolder,
    context: Context,
    targetClipId: String,
    platformApi: PlatformApi?,
) {
    if (holder.timeline.isClipOnLockedTrack(targetClipId)) {
        holder.postStatusBanner("Unlock track to edit")
        return
    }
    val sourcePath = aiSourcePathForClip(holder, targetClipId)
    if (sourcePath.isNullOrBlank()) {
        holder.matteStatusMessageState.value = "Select a video clip first"
        holder.postStatusBanner("Select a video clip first")
        return
    }
    val clipAtLaunch =
        holder.timeline.demoState
            .activeComposition()
            .clips[targetClipId] ?: return
    val sampleTimeUs = clipAtLaunch.sourceInUs + (clipAtLaunch.durationUs / 2L).coerceIn(0L, 1_000_000L)
    holder.matteGenJob?.cancel()
    lateinit var currentJob: Job
    currentJob =
        holder.mediaImport.scope.launch(start = CoroutineStart.LAZY) {
            holder.isGeneratingMatteState.value = true
            holder.matteStatusMessageState.value = "Generating cutout\u2026"
            try {
                val frame =
                    withContext(Dispatchers.IO) {
                        VideoFrameSampler().sampleRgbFrame(
                            context = context.applicationContext,
                            sourcePath = sourcePath,
                            timeUs = sampleTimeUs,
                        )
                    }
                if (frame == null) {
                    withContext(Dispatchers.Main) {
                        if (holder.matteGenJob !== currentJob) return@withContext
                        holder.matteStatusMessageState.value = "Unable to decode video frame for cutout"
                        holder.postStatusBanner("Unable to decode video frame for cutout")
                    }
                    return@launch
                }
                val result =
                    withContext(Dispatchers.Default) {
                        AiBackendBridge(platformApi?.npuAiInference).estimateSubjectMatte(frame)
                    }
                if (result.foregroundCoverage == 0f) {
                    withContext(Dispatchers.Main) {
                        if (holder.matteGenJob !== currentJob) return@withContext
                        holder.matteStatusMessageState.value = "No distinct foreground subject detected"
                        holder.postStatusBanner("No distinct foreground subject detected")
                    }
                    return@launch
                }
                val mattePath =
                    withContext(Dispatchers.IO) {
                        val encoded = KmatMatteCodec.encode(result.width, result.height, result.alphaBytes)
                        val sha8 =
                            MessageDigest
                                .getInstance("SHA-256")
                                .digest(encoded)
                                .joinToString("") { "%02x".format(it) }
                                .take(8)
                        val safeClipId = targetClipId.replace(Regex("[^A-Za-z0-9_-]"), "_")
                        val dir = File(context.applicationContext.filesDir, "mattes")
                        val destFile = File(dir, "${safeClipId}_$sha8.kmat")
                        MattePublishPolicy.writeMatteAtomically(destFile, encoded)
                    }
                withContext(Dispatchers.Main) {
                    if (holder.matteGenJob !== currentJob) return@withContext
                    val liveClip =
                        holder.timeline.demoState
                            .activeComposition()
                            .clips[targetClipId]
                            ?: return@withContext
                    val freshBase = seededClipGraph(liveClip.nodeGraph)
                    holder.commitClipNodeGraph(
                        clipId = targetClipId,
                        baseGraph = freshBase,
                        label = "subject matte",
                    ) { base -> AudioReactivePresets.upsertKeyerMatte(base, mattePath) }
                    holder.activeMattePathState.value = mattePath
                    holder.matteStatusMessageState.value = "Subject cutout ready"
                    holder.postStatusBanner("Subject cutout ready")
                    runCatching {
                        Log.i(
                            "KinetixWorkflow",
                            "event=subject_matte coverage=${result.foregroundCoverage} " +
                                "backend=${result.backendUsed}",
                        )
                    }
                }
            } catch (ce: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.matteGenJob === currentJob) {
                        holder.matteStatusMessageState.value = "Cutout cancelled"
                    }
                }
                throw ce
            } catch (t: Throwable) {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.matteGenJob === currentJob) {
                        holder.matteStatusMessageState.value =
                            "Cutout failed: ${t.message ?: t::class.simpleName}"
                        holder.postStatusBanner("Cutout failed")
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    if (holder.matteGenJob === currentJob) {
                        holder.isGeneratingMatteState.value = false
                        holder.matteGenJob = null
                    }
                }
            }
        }
    holder.matteGenJob = currentJob
    if (!currentJob.start() && holder.matteGenJob === currentJob) holder.matteGenJob = null
}
