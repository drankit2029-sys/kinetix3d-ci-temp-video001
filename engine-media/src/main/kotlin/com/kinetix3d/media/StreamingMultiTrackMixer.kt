/*
 * Kinetix3D Studio — :engine-media
 * Unified block-streaming 48 kHz stereo mixer for preview and offline export.
 */

package com.kinetix3d.media

import android.media.MediaCodec
import android.util.Log
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackType
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Bounded primitive ring buffer for interleaved stereo float frames. */
class FloatRingBuffer(
    capacityFloats: Int = 16_384,
) {
    private val buf = FloatArray(capacityFloats.coerceAtLeast(4))
    private var head = 0
    private var size = 0

    val sizeFloats: Int get() = size

    fun clear() {
        head = 0
        size = 0
    }

    fun write(
        src: FloatArray,
        offset: Int = 0,
        count: Int = src.size - offset,
    ): Int {
        val n = count.coerceIn(0, src.size - offset)
        val take = minOf(n, buf.size - size)
        if (take <= 0) return 0
        var written = 0
        while (written < take) {
            val tail = size + written
            val pos = (head + tail) % buf.size
            val chunk = minOf(take - written, buf.size - pos)
            System.arraycopy(src, offset + written, buf, pos, chunk)
            written += chunk
        }
        size += take
        return take
    }

    fun read(
        dst: FloatArray,
        offset: Int = 0,
        count: Int = dst.size - offset,
    ): Int {
        val n = count.coerceIn(0, dst.size - offset)
        val take = minOf(n, size)
        if (take <= 0) return 0
        var read = 0
        while (read < take) {
            val pos = (head + read) % buf.size
            val chunk = minOf(take - read, buf.size - pos)
            System.arraycopy(buf, pos, dst, offset + read, chunk)
            read += chunk
        }
        head = (head + take) % buf.size
        size -= take
        return take
    }
}

/** One clip resolved for mixing (pure data; readers are opened lazily). */
data class ClipMixEntry(
    val clipId: String,
    val trackId: String,
    val sourcePath: String,
    val timelineInUs: Long,
    val timelineOutUs: Long,
    val sourceInUs: Long,
    val sourceOutUs: Long,
    val reversed: Boolean = false,
    val speed: Float = 1f,
    val volumeDb: Float = 0f,
    val pan: Float = 0f,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    val muted: Boolean = false,
    val fadeCurve: FadeCurveType = FadeCurveType.RAISED_COSINE,
    val duckingRole: AudioDuckingRole = AudioDuckingRole.NONE,
    val duckGainDb: Float = -12f,
    val timeRemap: TimeRemapSpec =
        TimeRemapSpec.ConstantRate(if (speed.isFinite() && speed > 0f) speed.coerceAtLeast(0.01f) else 1f),
)

/** One track (V* or A*) with its bus + clips. */
data class TrackMixEntry(
    val trackId: String,
    val name: String,
    val audioBus: AudioBusSpec,
    val clips: List<ClipMixEntry>,
)

/** Master-bus DSP configuration derived from [AudioBusSpec]. */
data class MasterDspConfig(
    val masterGain: Float = 1f,
    val lowDb: Float = 0f,
    val midDb: Float = 0f,
    val highDb: Float = 0f,
    val highPassEnabled: Boolean = false,
    val compThresholdDb: Float = 0f,
    val compRatio: Float = 1f,
    val compAttackMs: Float = 10f,
    val compReleaseMs: Float = 120f,
    val compMakeupDb: Float = 0f,
    val limiterCeiling: Float = 0.98f,
) {
    companion object {
        fun fromBus(bus: AudioBusSpec): MasterDspConfig {
            val volumeDb = bus.volumeDb.finiteOr(0f)
            val gain = if (volumeDb <= -96f) 0f else 10f.pow(volumeDb.coerceAtMost(12f) / 20f)
            return MasterDspConfig(
                masterGain = gain,
                lowDb = bus.eqLowDb.finiteOr(0f).coerceIn(-12f, 12f),
                midDb = bus.eqMidDb.finiteOr(0f).coerceIn(-12f, 12f),
                highDb = bus.eqHighDb.finiteOr(0f).coerceIn(-12f, 12f),
                highPassEnabled = bus.highPassEnabled,
                compThresholdDb =
                    if (bus.compressorEnabled) bus.compressorThresholdDb.finiteOr(-12f).coerceIn(-60f, 0f) else 0f,
                compRatio = if (bus.compressorEnabled) bus.compressorRatio.finiteOr(1f).coerceIn(1f, 20f) else 1f,
            )
        }
    }
}

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback

/** Resolved multi-track mix plan (solo/mute + TASK-009A link de-duplication applied). */
data class TimelineAudioMixPlan(
    val tracks: List<TrackMixEntry>,
    val master: MasterDspConfig,
) {
    companion object {
        fun fromProjectState(
            state: ProjectState,
            duckingByClipId: Map<String, ClipAudioDuckingConfig> = emptyMap(),
        ): TimelineAudioMixPlan {
            val comp = state.activeComposition()
            val anySolo = comp.tracks.any { it.isSolo }
            // Link groups present on an A* track suppress the V* embedded audio.
            val audioLinkGroups = HashSet<String>()
            for (clip in comp.clips.values) {
                val track = comp.trackById(clip.trackId)
                if (track?.type == TrackType.AUDIO) {
                    clip.linkGroupId?.let { audioLinkGroups.add(it) }
                }
            }
            val entries =
                comp.tracks.mapNotNull { track ->
                    val included =
                        if (anySolo) {
                            track.isSolo && !track.isMuted
                        } else {
                            !track.isMuted
                        }
                    if (!included) return@mapNotNull null
                    val clips =
                        comp.clips.values
                            .filter { it.trackId == track.trackId }
                            .sortedBy { it.timelineInUs }
                            .mapNotNull { clip ->
                                if (clip.isMuted) return@mapNotNull null
                                // Freeze-frame clips (sourceInUs == sourceOutUs) have no
                                // decodable audio range: never open a reader for them.
                                if (clip.sourceOutUs <= clip.sourceInUs) return@mapNotNull null
                                if (track.type == TrackType.VIDEO && clip.linkGroupId != null &&
                                    clip.linkGroupId in audioLinkGroups
                                ) {
                                    return@mapNotNull null
                                }
                                val asset = clip.assetId?.let { state.mediaPool[it] } ?: return@mapNotNull null
                                if (asset.uri.isBlank()) return@mapNotNull null
                                val rawSpeed = (clip.timeRemap as? TimeRemapSpec.ConstantRate)?.rate ?: 1f
                                val speed =
                                    if (rawSpeed.isFinite() && rawSpeed > 0f) rawSpeed.coerceAtLeast(0.01f) else 1f
                                val duck = duckingByClipId[clip.clipId]
                                ClipMixEntry(
                                    clipId = clip.clipId,
                                    trackId = track.trackId,
                                    sourcePath = asset.uri,
                                    timelineInUs = clip.timelineInUs,
                                    timelineOutUs = clip.timelineOutUs,
                                    sourceInUs = clip.sourceInUs,
                                    sourceOutUs = clip.sourceOutUs,
                                    reversed = clip.reversed,
                                    speed = speed,
                                    volumeDb = clip.volumeDb,
                                    pan = clip.pan,
                                    fadeInUs = clip.fadeInUs,
                                    fadeOutUs = clip.fadeOutUs,
                                    muted = clip.isMuted,
                                    fadeCurve = duck?.fadeCurve ?: FadeCurveType.RAISED_COSINE,
                                    duckingRole = duck?.duckingRole ?: AudioDuckingRole.NONE,
                                    duckGainDb =
                                        (duck?.duckGainDb ?: -12f).let {
                                            if (it.isFinite()) it.coerceIn(-36f, 0f) else -12f
                                        },
                                    timeRemap = clip.timeRemap,
                                )
                            }
                    TrackMixEntry(track.trackId, track.name.ifBlank { track.trackId }, track.audioBus, clips)
                }
            return TimelineAudioMixPlan(entries, MasterDspConfig.fromBus(comp.masterAudio))
        }

        /** dB -> linear (<= -96 dB is silence; capped at +12 dB). */
        fun dbToGain(db: Float): Float {
            if (!db.isFinite() || db <= -96f) return 0f
            return 10f.pow(db.coerceAtMost(12f) / 20f)
        }

        /** Equal-power pan gains for pan in [-1, 1]. */
        fun panGains(pan: Float): Pair<Float, Float> {
            val safePan = if (pan.isFinite()) pan.coerceIn(-1f, 1f) else 0f
            val angle = ((safePan + 1f) * 0.25f * PI.toFloat())
            return cos(angle) to sin(angle)
        }
    }
}

/**
 * Decoder-open outcome for one clip. [OPEN_FAILED] is sticky for the current
 * seek so blocks never re-probe (and leak another codec) on every retry.
 */
enum class ClipDecoderState {
    /** Decoder not attempted yet, or a reader that does not report state. */
    NOT_ATTEMPTED,

    /** Decoder opened successfully; zero reads are transient buffering or EOF. */
    OPEN,

    /** Source has no audio track; silence is legitimate and cached. */
    NO_AUDIO_TRACK,

    /** A track was found but extractor/codec open failed. */
    OPEN_FAILED,
}

/** Pull-based 48 kHz stereo block source for one clip. */
interface ClipBlockReader : AutoCloseable {
    /** Position the reader at a source time (µs). */
    fun seekSourceUs(sourceUs: Long)

    /** Read up to [maxFrames] stereo frames into [out] (48 kHz interleaved). Returns frames read. */
    fun readStereo48k(
        out: FloatArray,
        maxFrames: Int,
    ): Int

    /** Decoder-open outcome; defaults keep custom/preview readers source-compatible. */
    val decoderState: ClipDecoderState
        get() = ClipDecoderState.NOT_ATTEMPTED

    /** Cause of an [ClipDecoderState.OPEN_FAILED] outcome, when known. */
    val decoderFailure: Throwable?
        get() = null

    /** Stereo frames returned by [readStereo48k] since creation (diagnostics). */
    val diagFramesReturned: Long
        get() = 0L

    /** Peak absolute sample returned by [readStereo48k] since creation (diagnostics). */
    val diagPeak: Float
        get() = 0f

    /**
     * True once no more frames will ever arrive (source EOF / codec EOS
     * fully drained). The real [MediaClipBlockReader] reports its flag so
     * the offline starvation check does not fire at legitimate EOF.
     */
    val isAtEndOfStream: Boolean
        get() = false

    /**
     * Cached extractor probe result (true/false/null = unknown). Compared
     * with [decoderState] to tell a NO_AUDIO_TRACK misclassification apart
     * from legitimate no-track silence.
     */
    val diagProbeHasAudioTrack: Boolean?
        get() = null

    /** Cached extractor audio-track MIME from the probe, when a track was found. */
    val diagProbeAudioMime: String?
        get() = null

    /** Seeks both clocks: timeline playhead (ramp evaluation) and source position. */
    fun seekTimelineAndSourceUs(
        timelineUs: Long,
        sourceUs: Long,
    ) = seekSourceUs(sourceUs)

    /** True when the reader applies reverse/speed ramps itself ([MediaClipBlockReader]). */
    val handlesTimeRemapInternally: Boolean
        get() = false

    /** Extra resident bytes for reader-internal time-remap buffers (RAM accounting). */
    val estimatedExtraBytes: Long
        get() = 0L
}

/** Live VU snapshot (lock-free reads for the Audio Mixer UI). */
data class AudioVuSnapshot(
    val trackPeaks: FloatArray,
    val masterPeak: Float,
    val masterRms: Float,
    val momentaryLufs: Float = LufsLoudnessMeter.SILENCE_LUFS,
    val shortTermLufs: Float = LufsLoudnessMeter.SILENCE_LUFS,
    val integratedLufs: Float = LufsLoudnessMeter.SILENCE_LUFS,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioVuSnapshot) return false
        return masterPeak == other.masterPeak && masterRms == other.masterRms &&
            momentaryLufs == other.momentaryLufs && shortTermLufs == other.shortTermLufs &&
            integratedLufs == other.integratedLufs && trackPeaks.contentEquals(other.trackPeaks)
    }

    override fun hashCode(): Int {
        var r = trackPeaks.contentHashCode()
        r = 31 * r + masterPeak.hashCode()
        r = 31 * r + masterRms.hashCode()
        r = 31 * r + momentaryLufs.hashCode()
        r = 31 * r + shortTermLufs.hashCode()
        r = 31 * r + integratedLufs.hashCode()
        return r
    }
}

/**
 * Shared preview/export mixer. One instance per playback/export session.
 * [readerFactory] opens a [ClipBlockReader] per clip (lazy, preroll-aware).
 */
class StreamingMultiTrackMixer(
    var plan: TimelineAudioMixPlan,
    private val readerFactory: (ClipMixEntry) -> ClipBlockReader?,
    var masterDsp: MasterDspConfig = plan.master,
    val blockFrames: Int = BLOCK_FRAMES,
    /**
     * Offline/export only: throw when a clip whose decoder failed to open
     * ([ClipDecoderState.OPEN_FAILED]) yields zero frames, instead of silently
     * substituting digital silence for the whole clip window. Defaults to false
     * so live preview (same mixer class) keeps its never-throw behavior.
     */
    private val failOnDecoderOpenFailure: Boolean = false,
) {
    val mixScratch = FloatArray(blockFrames * 2)
    val trackScratch = FloatArray(blockFrames * 2)
    val clipScratch = FloatArray(blockFrames * 2)

    // Sidechain ducking bus scratch (preallocated: zero per-block allocation).
    private val triggerScratch = FloatArray(blockFrames * 2)
    private val duckedScratch = FloatArray(blockFrames * 2)
    private val neutralScratch = FloatArray(blockFrames * 2)
    private var duckingEnvelope: AudioDuckingEnvelope? = null
    private var duckingEnvelopeGainDb: Float = Float.NaN
    val pcm16Scratch = ShortArray(blockFrames * 2)
    val pcmBytesScratch = ByteArray(blockFrames * 4)
    val masterEqState = FloatArray(16)
    val compState = FloatArray(2)

    /**
     * Serializes reader lifecycle against [renderBlock] and [seekToUs]. Plans
     * are published via [pendingPlan] and applied by the next [renderBlock] on
     * the rendering thread, never mid-dequeue from the UI thread.
     */
    private val readerLock = Object()
    private val pendingPlan = AtomicReference<TimelineAudioMixPlan?>()

    private val trackEqStates = HashMap<String, FloatArray>()
    private val readers = HashMap<String, ClipBlockReader>()
    private val readerRing = HashMap<String, FloatRingBuffer>()
    private val zeroFrameStreaks = HashMap<String, Int>()
    private val exhaustedClipIds = HashSet<String>()
    private val clipDiags = HashMap<String, ClipDiag>()
    private val clipResamplers = HashMap<String, AudioTimeRemapResampler>()
    private val remapScratch = FloatArray(blockFrames * 2)
    private val lufsMeter = LufsLoudnessMeter(sampleRateHz = SAMPLE_RATE_HZ)

    @Volatile private var momentaryLufs = LufsLoudnessMeter.SILENCE_LUFS

    @Volatile private var shortTermLufs = LufsLoudnessMeter.SILENCE_LUFS

    @Volatile private var integratedLufs = LufsLoudnessMeter.SILENCE_LUFS

    private class ClipDiag(
        val clipId: String,
        val sourcePath: String,
    ) {
        var framesRead: Long = 0L
        var peak: Float = 0f
        var zeroStreakMax: Int = 0
        var lastState: ClipDecoderState = ClipDecoderState.NOT_ATTEMPTED
        var logged: Boolean = false
        var zeroPcmGuardFired: Boolean = false
    }

    @Volatile private var trackPeaks = FloatArray(plan.tracks.size.coerceAtLeast(1))
    private var blockPeaksScratch = FloatArray(plan.tracks.size.coerceAtLeast(1))

    @Volatile
    var masterPeak: Float = 0f
        private set

    @Volatile
    var masterRms: Float = 0f
        private set

    /** Estimated resident bytes of all scratch/ring buffers (< 2 MB by design). */
    fun estimatedRamBytes(): Long {
        var bytes = (mixScratch.size + trackScratch.size + clipScratch.size).toLong() * 4L
        bytes += pcm16Scratch.size * 2L + pcmBytesScratch.size + remapScratch.size * 4L
        bytes += (masterEqState.size + compState.size) * 4L
        bytes += trackEqStates.values.sumOf { it.size.toLong() * 4L }
        bytes += readers.size.toLong() * RING_BYTES_ESTIMATE
        bytes += readers.values.sumOf { it.estimatedExtraBytes }
        bytes += clipResamplers.values.sumOf { it.estimatedBytes() }
        return bytes
    }

    fun vuSnapshot(): AudioVuSnapshot {
        // Snapshot the reference first: ARM64 publication of a resized trackPeaks.
        val peaks = trackPeaks
        val n = minOf(peaks.size, plan.tracks.size)
        return AudioVuSnapshot(peaks.copyOf(n), masterPeak, masterRms, momentaryLufs, shortTermLufs, integratedLufs)
    }

    private fun resetLufs() {
        lufsMeter.reset()
        momentaryLufs = LufsLoudnessMeter.SILENCE_LUFS
        shortTermLufs = LufsLoudnessMeter.SILENCE_LUFS
        integratedLufs = LufsLoudnessMeter.SILENCE_LUFS
    }

    private fun findClip(clipId: String): ClipMixEntry? =
        plan.tracks.firstNotNullOfOrNull { track -> track.clips.firstOrNull { it.clipId == clipId } }

    /** Reset all DSP state + reader positions for a seek to [positionUs]. */
    fun seekToUs(positionUs: Long) {
        synchronized(readerLock) {
            masterEqState.fill(0f)
            compState.fill(0f)
            trackEqStates.clear()
            duckingEnvelope?.reset()
            duckingEnvelopeGainDb = Float.NaN
            readerRing.values.forEach { it.clear() }
            zeroFrameStreaks.clear()
            exhaustedClipIds.clear()
            trackPeaks.fill(0f)
            masterPeak = 0f
            masterRms = 0f
            resetLufs()
            clipResamplers.values.forEach { it.reset() }
            for ((clipId, reader) in readers) {
                val clip = findClip(clipId)
                val atUs = if (clip != null) maxOf(positionUs, clip.timelineInUs) else positionUs
                runCatching {
                    if (clip != null) {
                        reader.seekTimelineAndSourceUs(atUs, sourcePosUsAt(clip, atUs))
                    } else {
                        reader.seekSourceUs(positionUs)
                    }
                }
            }
        }
    }

    /**
     * Publish a new mix plan from any thread. [renderBlock] applies it (and
     * closes old readers) on the rendering thread; deep-equal plans are a
     * no-op so node-graph-only commits never churn readers/codecs.
     */
    fun updateMixPlan(newPlan: TimelineAudioMixPlan) {
        val current = pendingPlan.get() ?: plan
        if (newPlan == current) return
        pendingPlan.set(newPlan)
    }

    /** Applies a pending plan. Caller must hold [readerLock] (render thread). */
    private fun applyPendingPlanLocked() {
        val pending = pendingPlan.getAndSet(null) ?: return
        if (pending == plan) return
        plan = pending
        masterDsp = pending.master
        // A plan swap must not leak stale envelope / biquad / master DSP
        // state across the (possibly different) project graph.
        duckingEnvelope?.reset()
        duckingEnvelopeGainDb = Float.NaN
        trackEqStates.clear()
        masterEqState.fill(0f)
        compState.fill(0f)
        if (pending.tracks.size > trackPeaks.size) {
            trackPeaks = FloatArray(pending.tracks.size)
            blockPeaksScratch = FloatArray(pending.tracks.size)
        }
        trackPeaks.fill(0f)
        resetLufs()
        closeReaders()
    }

    fun updateMasterDsp(config: MasterDspConfig) {
        masterDsp = config
    }

    fun close() {
        synchronized(readerLock) {
            pendingPlan.set(null)
            duckingEnvelope?.reset()
            duckingEnvelopeGainDb = Float.NaN
            trackEqStates.clear()
            resetLufs()
            closeReaders()
        }
    }

    private fun logClipDiag(
        diag: ClipDiag,
        reader: ClipBlockReader?,
    ) {
        if (diag.logged || !failOnDecoderOpenFailure) return
        diag.logged = true
        val state = reader?.decoderState ?: diag.lastState
        runCatching {
            Log.d(
                AUDIO_DIAG_TAG,
                "clip final clip=${diag.clipId} path=${diag.sourcePath} state=$state " +
                    "framesRead=${diag.framesRead} readerFrames=${reader?.diagFramesReturned ?: 0L} " +
                    "peak=${diag.peak} readerPeak=${reader?.diagPeak ?: 0f} " +
                    "probeHasAudioTrack=${reader?.diagProbeHasAudioTrack} " +
                    "probeMime=${reader?.diagProbeAudioMime} " +
                    "zeroStreakMax=${diag.zeroStreakMax} eos=${reader?.isAtEndOfStream ?: false} " +
                    "fail=${reader?.decoderFailure}",
            )
        }
    }

    /**
     * Third silent-path guard (offline only): fires on a probe-vs-state
     * mismatch (probe found a track, reader says NO_AUDIO_TRACK) or on a
     * full-window zero-PCM window from an OPEN reader. A real but silent
     * track fails loud by design; no-track silence and muted clips do not.
     */
    private fun checkZeroPcmGuard(
        clipId: String,
        sourcePath: String,
        reader: ClipBlockReader,
        diag: ClipDiag,
        mismatchOnly: Boolean = false,
    ) {
        if (!failOnDecoderOpenFailure || diag.zeroPcmGuardFired) return
        val state = reader.decoderState
        val probeHasAudioTrack = reader.diagProbeHasAudioTrack
        val probeMime = reader.diagProbeAudioMime
        val mismatch = state == ClipDecoderState.NO_AUDIO_TRACK && probeHasAudioTrack == true
        val zeroPcm =
            !mismatchOnly &&
                state == ClipDecoderState.OPEN &&
                diag.framesRead > 0L &&
                diag.peak == 0f &&
                reader.diagPeak == 0f &&
                probeHasAudioTrack != false
        if (!mismatch && !zeroPcm) return
        diag.zeroPcmGuardFired = true
        diag.lastState = state
        runCatching {
            Log.w(
                AUDIO_DIAG_TAG,
                "zero-PCM guard clip=$clipId path=$sourcePath state=$state " +
                    "probeHasAudioTrack=$probeHasAudioTrack probeMime=$probeMime " +
                    "framesRead=${diag.framesRead} readerFrames=${reader.diagFramesReturned} " +
                    "peak=${diag.peak} readerPeak=${reader.diagPeak} mismatch=$mismatch zeroPcm=$zeroPcm",
            )
        }
        throw IllegalStateException(
            "Audio zero-PCM guard: clip $clipId path=$sourcePath state=$state " +
                "probeHasAudioTrack=$probeHasAudioTrack probeMime=$probeMime " +
                "framesRead=${diag.framesRead} readerFrames=${reader.diagFramesReturned} " +
                "peak=${diag.peak} readerPeak=${reader.diagPeak} mismatch=$mismatch zeroPcm=$zeroPcm",
            reader.decoderFailure,
        )
    }

    // Caller must hold readerLock (render thread via renderBlock, or close()).
    // Every reader is closed and all reader maps cleared before the
    // fail-loud guard below can throw, so state stays consistent on failure.
    private fun closeReaders() {
        val guardSnapshots = ArrayList<Pair<ClipDiag, ClipBlockReader>>()
        for ((clipId, reader) in readers) {
            clipDiags[clipId]?.let { diag ->
                diag.lastState = reader.decoderState
                logClipDiag(diag, reader)
                guardSnapshots.add(diag to reader)
            }
        }
        if (failOnDecoderOpenFailure) {
            for (track in plan.tracks) {
                for (clip in track.clips) {
                    if (clip.clipId !in clipDiags) {
                        val diag = ClipDiag(clip.clipId, clip.sourcePath)
                        clipDiags[clip.clipId] = diag
                        logClipDiag(diag, null)
                    }
                }
            }
        }
        readers.values.forEach { runCatching { it.close() } }
        readers.clear()
        readerRing.clear()
        zeroFrameStreaks.clear()
        exhaustedClipIds.clear()
        clipResamplers.clear()
        clipDiags.clear()
        // Zero-PCM guard runs only after every reader above is closed, so a
        // throw here can never leak a reader/codec.
        for ((diag, reader) in guardSnapshots) {
            checkZeroPcmGuard(diag.clipId, diag.sourcePath, reader, diag)
        }
    }

    /**
     * Render one block starting at [blockStartUs] into [out] (capacity >= frames*2).
     * Returns frames rendered. Identical math in preview and export by construction.
     */
    fun renderBlock(
        blockStartUs: Long,
        out: FloatArray,
        maxFrames: Int = blockFrames,
    ): Int =
        synchronized(readerLock) {
            // Confine plan application (reader close) to this rendering
            // thread, before the block that uses the new plan is rendered.
            // closeReaders() closes/clears every reader before its fail-loud
            // guard can throw, so a throw here propagates with consistent
            // (empty) reader state — never half-closed readers.
            applyPendingPlanLocked()
            renderBlockLocked(blockStartUs, out, maxFrames)
        }

    private fun renderBlockLocked(
        blockStartUs: Long,
        out: FloatArray,
        maxFrames: Int = blockFrames,
    ): Int {
        val frames = maxFrames.coerceIn(0, blockFrames)
        mixScratch.fill(0f)
        val blockEndUs = blockStartUs + frames * 1_000_000L / SAMPLE_RATE_HZ
        if (trackPeaks.size < plan.tracks.size) trackPeaks = FloatArray(plan.tracks.size)
        if (blockPeaksScratch.size < plan.tracks.size) blockPeaksScratch = FloatArray(plan.tracks.size)
        blockPeaksScratch.fill(0f)
        val peaks = blockPeaksScratch
        val hasDucking =
            plan.tracks.any { t -> t.clips.any { it.duckingRole == AudioDuckingRole.DUCKED } } &&
                plan.tracks.any { t -> t.clips.any { it.duckingRole == AudioDuckingRole.TRIGGER } }
        if (!hasDucking) {
            plan.tracks.forEachIndexed { trackIndex, track ->
                renderTrack(track, blockStartUs, blockEndUs, frames, peaks, trackIndex)
            }
        } else {
            renderDuckedMix(blockStartUs, blockEndUs, frames, peaks)
        }
        // Master bus: fused HPF/EQ/comp/gain/limiter (1:1 preview/export).
        System.arraycopy(mixScratch, 0, out, 0, frames * 2)
        KinetixAudioNative.processMasterBlockSafe(
            samples = out,
            frameCount = frames,
            sampleRate = SAMPLE_RATE_HZ.toFloat(),
            masterGain = masterDsp.masterGain,
            lowDb = masterDsp.lowDb,
            midDb = masterDsp.midDb,
            highDb = masterDsp.highDb,
            highPassEnabled = masterDsp.highPassEnabled,
            compThresholdDb = masterDsp.compThresholdDb,
            compRatio = masterDsp.compRatio,
            compAttackMs = masterDsp.compAttackMs,
            compReleaseMs = masterDsp.compReleaseMs,
            compMakeupDb = masterDsp.compMakeupDb,
            limiterCeiling = masterDsp.limiterCeiling,
            eqState = masterEqState,
            compState = compState,
        )
        var peak = 0f
        var sumSq = 0.0
        for (i in 0 until frames * 2) {
            val v = out[i]
            if (v.isFinite()) {
                val a = abs(v)
                if (a > peak) peak = a
                sumSq += (v * v).toDouble()
            } else {
                out[i] = 0f
            }
        }
        masterPeak = peak
        masterRms = if (frames > 0) sqrt(sumSq / (frames * 2)).toFloat() else 0f
        lufsMeter.process(out, frames, channels = 2)
        momentaryLufs = lufsMeter.momentaryLufs
        shortTermLufs = lufsMeter.shortTermLufs
        integratedLufs = lufsMeter.integratedLufs
        for (i in peaks.indices) {
            if (i < trackPeaks.size) trackPeaks[i] = peaks[i]
        }
        return frames
    }

    private fun renderTrack(
        track: TrackMixEntry,
        blockStartUs: Long,
        blockEndUs: Long,
        frames: Int,
        peaks: FloatArray,
        trackIndex: Int,
    ) {
        trackScratch.fill(0f)
        for (clip in track.clips) {
            renderClipWindow(clip, blockStartUs, blockEndUs, frames)
        }
        peaks[trackIndex] = applyTrackBus(track, frames, track.trackId, mixScratch)
    }

    /**
     * Sidechain-ducking render path: every track's clips are split by
     * [AudioDuckingRole] into trigger / ducked / neutral buses (per-role bus EQ
     * state keyed `${trackId}:${role}` so IIR state is never shared across
     * passes), then the ducked bus is attenuated by the trigger bus energy
     * before the three buses are summed into [mixScratch].
     */
    private fun renderDuckedMix(
        blockStartUs: Long,
        blockEndUs: Long,
        frames: Int,
        peaks: FloatArray,
    ) {
        triggerScratch.fill(0f)
        duckedScratch.fill(0f)
        neutralScratch.fill(0f)
        plan.tracks.forEachIndexed { trackIndex, track ->
            var trackPeak = 0f
            for (role in AudioDuckingRole.entries) {
                var hasClip = false
                for (clip in track.clips) {
                    if (clip.duckingRole == role) {
                        hasClip = true
                        break
                    }
                }
                if (!hasClip) continue
                trackScratch.fill(0f)
                for (clip in track.clips) {
                    if (clip.duckingRole != role) continue
                    renderClipWindow(clip, blockStartUs, blockEndUs, frames)
                }
                val target =
                    when (role) {
                        AudioDuckingRole.TRIGGER -> triggerScratch
                        AudioDuckingRole.DUCKED -> duckedScratch
                        AudioDuckingRole.NONE -> neutralScratch
                    }
                val peak = applyTrackBus(track, frames, "${track.trackId}:${role.name}", target)
                if (peak > trackPeak) trackPeak = peak
            }
            peaks[trackIndex] = trackPeak
        }
        var duckGainDb = Float.NaN
        for (track in plan.tracks) {
            for (clip in track.clips) {
                if (clip.duckingRole != AudioDuckingRole.DUCKED) continue
                duckGainDb =
                    if (duckGainDb.isNaN()) clip.duckGainDb else minOf(duckGainDb, clip.duckGainDb)
            }
        }
        if (duckGainDb.isNaN()) duckGainDb = -12f
        val existing = duckingEnvelope
        val envelope =
            if (existing == null || duckingEnvelopeGainDb != duckGainDb) {
                AudioDuckingEnvelope(sampleRate = SAMPLE_RATE_HZ, duckGainDb = duckGainDb).also {
                    duckingEnvelope = it
                    duckingEnvelopeGainDb = duckGainDb
                }
            } else {
                existing
            }
        envelope.applyInPlace(triggerScratch, duckedScratch, channels = 2, frameLimit = frames)
        for (i in 0 until frames * 2) {
            mixScratch[i] = triggerScratch[i] + duckedScratch[i] + neutralScratch[i]
        }
    }

    /** Renders one clip's block window (zero-PCM guard bookkeeping preserved). */
    private fun renderClipWindow(
        clip: ClipMixEntry,
        blockStartUs: Long,
        blockEndUs: Long,
        frames: Int,
    ) {
        if (clip.timelineOutUs <= blockStartUs) {
            // Clip window fully rendered in earlier blocks: judge the
            // zero-PCM guard over its whole window now (renderClipIntoTrack
            // is never called at/past timelineOut, so this skip is the
            // real clip-end evaluation point), then evict immediately so
            // >8 sequential clips never saturate MAX_CONCURRENT_AUDIO_CLIPS.
            readers[clip.clipId]?.let { reader ->
                clipDiags[clip.clipId]?.let { diag ->
                    diag.lastState = reader.decoderState
                    checkZeroPcmGuard(clip.clipId, clip.sourcePath, reader, diag)
                    logClipDiag(diag, reader)
                }
                evictReaderLocked(clip.clipId)
            }
            return
        }
        if (clip.timelineInUs >= blockEndUs) return
        renderClipIntoTrack(clip, blockStartUs, frames)
    }

    /** Closes and forgets one clip's reader and every per-clip auxiliary buffer. */
    private fun evictReaderLocked(clipId: String) {
        readers.remove(clipId)?.let { runCatching { it.close() } }
        readerRing.remove(clipId)
        zeroFrameStreaks.remove(clipId)
        clipResamplers.remove(clipId)
    }

    /**
     * Evicts readers that can no longer feed [blockStartUs] (strictly
     * out-of-window, or end-of-stream with an empty ring) so a later clip can
     * open. Still-active EOS clips are recorded in [exhaustedClipIds] so they
     * are never re-opened within the same playback window. Diagnostics and the
     * zero-PCM guard run after eviction, so a throw never leaks the reader.
     * Caller must hold [readerLock].
     */
    private fun evictOutOfWindowReadersLocked(blockStartUs: Long) {
        for (id in readers.keys.toList()) {
            val candidateReader = readers[id] ?: continue
            val ringEmptyAtEos = candidateReader.isAtEndOfStream && (readerRing[id]?.sizeFloats ?: 0) == 0
            val outOfWindow = findClip(id)?.let { it.timelineOutUs <= blockStartUs } == true
            if (!outOfWindow && !ringEmptyAtEos) continue
            val stillActive = findClip(id)?.let { it.timelineOutUs > blockStartUs } == true
            if (ringEmptyAtEos && stillActive) exhaustedClipIds.add(id)
            val diag = clipDiags[id]
            evictReaderLocked(id)
            if (diag != null) {
                diag.lastState = candidateReader.decoderState
                logClipDiag(diag, candidateReader)
                checkZeroPcmGuard(id, diag.sourcePath, candidateReader, diag)
            }
        }
    }

    /** Applies per-track bus EQ + gain/pan and accumulates into [target]; returns peak. */
    private fun applyTrackBus(
        track: TrackMixEntry,
        frames: Int,
        eqKey: String,
        target: FloatArray,
    ): Float {
        // Per-track bus EQ: in-place zero-alloc native/fallback EQ (NaN-safe).
        val bus = track.audioBus
        val safeLow = if (bus.eqLowDb.isFinite()) bus.eqLowDb else 0f
        val safeMid = if (bus.eqMidDb.isFinite()) bus.eqMidDb else 0f
        val safeHigh = if (bus.eqHighDb.isFinite()) bus.eqHighDb else 0f
        if (safeLow != 0f || safeMid != 0f || safeHigh != 0f) {
            KinetixAudioNative.applyEqSafe(
                samples = trackScratch,
                frameCount = frames,
                lowDb = safeLow.coerceIn(-12f, 12f),
                midDb = safeMid.coerceIn(-12f, 12f),
                highDb = safeHigh.coerceIn(-12f, 12f),
                sampleRate = SAMPLE_RATE_HZ.toFloat(),
                channels = 2,
                state = trackEqStates.getOrPut(eqKey) { FloatArray(12) },
            )
        }
        val gainDb = TimelineAudioMixPlan.dbToGain(bus.volumeDb)
        val (panL, panR) = TimelineAudioMixPlan.panGains(bus.pan)
        var peak = 0f
        for (f in 0 until frames) {
            val i = f * 2
            val l = trackScratch[i] * gainDb * panL
            val r = trackScratch[i + 1] * gainDb * panR
            target[i] += l
            target[i + 1] += r
            val a = maxOf(abs(l), abs(r))
            if (a > peak) peak = a
        }
        return peak
    }

    private fun renderClipIntoTrack(
        clip: ClipMixEntry,
        blockStartUs: Long,
        frames: Int,
    ) {
        // Lazy open with preroll; immediate close after the clip end.
        val needsReader = blockStartUs + frames * 1_000_000L / SAMPLE_RATE_HZ >= clip.timelineInUs - PREROLL_US
        var reader = readers[clip.clipId]
        if (reader == null && needsReader) {
            if (clip.clipId in exhaustedClipIds) return
            if (readers.size >= MAX_CONCURRENT_AUDIO_CLIPS) {
                evictOutOfWindowReadersLocked(blockStartUs)
            }
            if (readers.size >= MAX_CONCURRENT_AUDIO_CLIPS) {
                if (failOnDecoderOpenFailure) {
                    throw IllegalStateException(
                        "Exceeded MAX_CONCURRENT_AUDIO_CLIPS=$MAX_CONCURRENT_AUDIO_CLIPS " +
                            "while opening clip ${clip.clipId} path=${clip.sourcePath}",
                    )
                }
                return
            }
            val created = readerFactory(clip)
            if (created == null) {
                if (failOnDecoderOpenFailure) {
                    val diag = clipDiags.getOrPut(clip.clipId) { ClipDiag(clip.clipId, clip.sourcePath) }
                    logClipDiag(diag, null)
                    throw IllegalStateException(
                        "Audio reader factory returned null for clip ${clip.clipId} path=${clip.sourcePath}",
                    )
                }
                return
            }
            reader = created
            readers[clip.clipId] = reader
            clipDiags.getOrPut(clip.clipId) { ClipDiag(clip.clipId, clip.sourcePath) }
            readerRing.getOrPut(clip.clipId) { FloatRingBuffer() }
            val clampedTimeline = maxOf(blockStartUs, clip.timelineInUs)
            runCatching {
                reader.seekTimelineAndSourceUs(clampedTimeline, sourcePosUsAt(clip, clampedTimeline))
            }
        }
        if (reader == null) return
        val wantFrames = frames
        val ring = readerRing.getOrPut(clip.clipId) { FloatRingBuffer() }
        readClipFrames(clip, reader, ring, wantFrames, blockStartUs)
        val got = ring.read(clipScratch, 0, wantFrames * 2) / 2
        if (got > 0) {
            zeroFrameStreaks.remove(clip.clipId)
            clipDiags[clip.clipId]?.let { diag ->
                diag.framesRead += got
                diag.lastState = reader.decoderState
            }
        } else {
            val streak = (zeroFrameStreaks[clip.clipId] ?: 0) + 1
            zeroFrameStreaks[clip.clipId] = streak
            clipDiags[clip.clipId]?.let { diag ->
                diag.zeroStreakMax = maxOf(diag.zeroStreakMax, streak)
                diag.lastState = reader.decoderState
            }
            if (streak == 1 && reader.decoderState == ClipDecoderState.OPEN && !reader.isAtEndOfStream) {
                // First zero block of an episode only: no per-block spam.
                runCatching {
                    Log.w(
                        MEDIA_CLIP_BLOCK_READER_TAG,
                        "audio reader zero frames clip=${clip.clipId} path=${clip.sourcePath} " +
                            "state=${reader.decoderState} streak=$streak blockStartUs=$blockStartUs",
                    )
                }
            }
            // Fail loud only on a known decoder-open failure (sticky until
            // the next seek), never on transient short reads or EOF silence.
            if (failOnDecoderOpenFailure && reader.decoderState == ClipDecoderState.OPEN_FAILED) {
                throw IllegalStateException(
                    "Audio decoder open failed for clip ${clip.clipId} path=${clip.sourcePath} " +
                        "zeroFrameStreak=$streak",
                    reader.decoderFailure,
                )
            }
            // Second silent path: decoder OPENED but never yields frames
            // (starved codec / EOS mishandling). Fail loud after a bounded
            // streak unless the reader reports legitimate EOF; OPEN implies
            // a real track, so no-track silence cannot trip this.
            if (
                failOnDecoderOpenFailure &&
                reader.decoderState == ClipDecoderState.OPEN &&
                !reader.isAtEndOfStream &&
                streak >= STARVED_ZERO_BLOCK_LIMIT
            ) {
                throw IllegalStateException(
                    "Audio decoder starved (open but zero frames) for clip ${clip.clipId} " +
                        "path=${clip.sourcePath} zeroFrameStreak=$streak " +
                        "limit=$STARVED_ZERO_BLOCK_LIMIT decoderState=${reader.decoderState} " +
                        "blockStartUs=$blockStartUs",
                )
            }
            // Probe-vs-state mismatch (third silent path): cached probe
            // found a track, yet the reader says NO_AUDIO_TRACK. Fire
            // immediately — this classification is deterministic, unlike
            // the full-window zero-PCM branch (mismatchOnly=true).
            clipDiags[clip.clipId]?.let { diag ->
                checkZeroPcmGuard(clip.clipId, clip.sourcePath, reader, diag, mismatchOnly = true)
            }
            return
        }
        val clipGain = TimelineAudioMixPlan.dbToGain(clip.volumeDb)
        val (panL, panR) = TimelineAudioMixPlan.panGains(clip.pan)
        for (f in 0 until got) {
            val timelineUs = blockStartUs + f * 1_000_000L / SAMPLE_RATE_HZ
            if (timelineUs < clip.timelineInUs || timelineUs >= clip.timelineOutUs) continue
            // Selectable fade curve + proportional overlap clamp, shared 1:1
            // by preview and export.
            val env =
                AudioFadeMath.fadeGainAt(
                    offsetInClipUs = timelineUs - clip.timelineInUs,
                    clipDurationUs = clip.durationUs,
                    fadeInUs = clip.fadeInUs,
                    fadeOutUs = clip.fadeOutUs,
                    curve = clip.fadeCurve,
                )
            val g = clipGain * env
            val i = f * 2
            val gl = clipScratch[i] * g * panL
            val gr = clipScratch[i + 1] * g * panR
            trackScratch[i] += gl
            trackScratch[i + 1] += gr
            clipDiags[clip.clipId]?.let { diag ->
                val a = maxOf(abs(gl), abs(gr))
                if (a > diag.peak) diag.peak = a
            }
        }
    }

    private fun readClipFrames(
        clip: ClipMixEntry,
        reader: ClipBlockReader,
        ring: FloatRingBuffer,
        wantFrames: Int,
        blockStartUs: Long,
    ) {
        if (!reader.handlesTimeRemapInternally && !AudioTimeRemapEvaluator.isIdentityRate(clip.timeRemap)) {
            readTimeRemappedFrames(clip, reader, ring, wantFrames, blockStartUs)
            return
        }
        var guard = 0
        while (ring.sizeFloats < wantFrames * 2 && guard < 8) {
            guard++
            val n = reader.readStereo48k(clipScratch, wantFrames)
            if (n <= 0) break
            ring.write(clipScratch, 0, n * 2)
        }
    }

    private fun readTimeRemappedFrames(
        clip: ClipMixEntry,
        reader: ClipBlockReader,
        ring: FloatRingBuffer,
        wantFrames: Int,
        blockStartUs: Long,
    ) {
        val resampler = clipResamplers.getOrPut(clip.clipId) { AudioTimeRemapResampler() }
        val maxIterations = maxOf(8, ceil(clip.maxRateAt(maxOf(blockStartUs, clip.timelineInUs))).toInt() + 2)
        var guard = 0
        while (ring.sizeFloats < wantFrames * 2 && guard < maxIterations) {
            guard++
            val timelineStartUs = blockStartUs + (ring.sizeFloats / 2) * 1_000_000L / SAMPLE_RATE_HZ
            val eos = reader.isAtEndOfStream
            val pulled = resampler.pullRemapped(remapScratch, 0, wantFrames, timelineStartUs, clip, eos)
            if (pulled > 0) {
                ring.write(remapScratch, 0, pulled * 2)
                continue
            }
            val n = reader.readStereo48k(clipScratch, wantFrames)
            if (n <= 0) break
            resampler.pushStereoFrames(clipScratch, 0, n)
        }
    }

    fun sourcePosUsAt(
        clip: ClipMixEntry,
        timelineUs: Long,
    ): Long =
        AudioTimeRemapEvaluator.evaluateSourcePtsUs(
            timelineInUs = clip.timelineInUs,
            timelineOutUs = clip.timelineOutUs,
            sourceInUs = clip.sourceInUs,
            sourceOutUs = clip.sourceOutUs,
            timeRemap = clip.timeRemap,
            reversed = clip.reversed,
            playheadUs = timelineUs,
        )

    companion object {
        const val BLOCK_FRAMES = 2_048
        const val SAMPLE_RATE_HZ = 48_000
        const val PREROLL_US = 250_000L
        const val MAX_CONCURRENT_AUDIO_CLIPS = 8

        /** Consecutive zero-frame OPEN, non-EOF blocks that fail an offline render (~341 ms). */
        const val STARVED_ZERO_BLOCK_LIMIT = 8
        private const val RING_BYTES_ESTIMATE = 64 * 1024L
    }
}

private val ClipMixEntry.durationUs: Long get() = timelineOutUs - timelineInUs

/**
 * NEW-06: a reversed decode that returned nothing is only a genuine failure
 * unless the source simply has no audio track. Kept internal so the mapping is
 * unit-testable on the pure-JVM path.
 */
internal fun classifyReversedDecodeFailure(reportedState: ClipDecoderState?): ClipDecoderState =
    if (reportedState ==
        ClipDecoderState.NO_AUDIO_TRACK
    ) {
        ClipDecoderState.NO_AUDIO_TRACK
    } else {
        ClipDecoderState.OPEN_FAILED
    }

private fun ClipMixEntry.maxRateAt(playheadUs: Long): Double {
    val ev = AudioTimeRemapEvaluator
    return ev.instantaneousRateAt(timelineInUs, timelineOutUs, sourceInUs, sourceOutUs, timeRemap, playheadUs)
}

/** Pulls remapped frames, evaluating the ramp per output frame for bezier curves. */
private fun AudioTimeRemapResampler.pullRemapped(
    dst: FloatArray,
    dstOffsetFloats: Int,
    maxOutFrames: Int,
    timelineStartUs: Long,
    clip: ClipMixEntry,
    endOfStream: Boolean,
): Int =
    if (clip.timeRemap is TimeRemapSpec.VelocityBezierCurve) {
        resampleOutRamped(
            dst,
            dstOffsetFloats,
            maxOutFrames,
            timelineStartUs,
            clip.timelineInUs,
            clip.timelineOutUs,
            clip.sourceInUs,
            clip.sourceOutUs,
            clip.timeRemap,
            endOfStream = endOfStream,
        )
    } else {
        resampleOut(dst, dstOffsetFloats, maxOutFrames, clip.maxRateAt(timelineStartUs), endOfStream)
    }

/**
 * Seeds the preview/export resampler from MediaExtractor's KEY_SAMPLE_RATE before
 * the first decoded block; MediaCodec.INFO_OUTPUT_FORMAT_CHANGED still refreshes it.
 */
internal fun seedSourceSampleRate(extractorFormatRate: Int?): Int = extractorFormatRate?.takeIf { it > 0 } ?: 48_000

private const val MEDIA_CLIP_BLOCK_READER_TAG = "KinetixAudioReader"
private const val AUDIO_DIAG_TAG = "KinetixAudioDiag"

/**
 * Binds an opened SAF [android.content.res.AssetFileDescriptor] to a consumer
 * and guarantees it is closed when binding fails, without masking the
 * primary failure with a close failure.
 */
object SafExtractorDataSourcePolicy {
    inline fun <T : Any> bindAfdOrClose(
        afd: T,
        close: (T) -> Unit,
        bind: (T) -> Unit,
    ): T =
        try {
            bind(afd)
            afd
        } catch (t: Throwable) {
            runCatching { close(afd) }
            throw t
        }
}

/**
 * Points [extractor] at [sourcePath], resolving SAF `content://` URIs via
 * [context]. Returns the opened AssetFileDescriptor (caller closes it strictly
 * after the extractor) or null; pipe-backed providers with UNKNOWN_LENGTH
 * (< 0) use setDataSource(fd) instead of an invalid (offset, length) range.
 */
internal fun setExtractorDataSourceSaf(
    extractor: android.media.MediaExtractor,
    sourcePath: String,
    context: android.content.Context?,
): android.content.res.AssetFileDescriptor? {
    if (sourcePath.startsWith("content://") && context != null) {
        val uri = android.net.Uri.parse(sourcePath)
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
        if (afd != null) {
            return SafExtractorDataSourcePolicy.bindAfdOrClose(
                afd = afd,
                close = { it.close() },
            ) { descriptor ->
                if (descriptor.length >= 0L) {
                    extractor.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.length)
                } else {
                    extractor.setDataSource(descriptor.fileDescriptor)
                }
            }
        }
        extractor.setDataSource(context, uri, null)
        return null
    }
    extractor.setDataSource(sourcePath)
    return null
}

/**
 * Android [ClipBlockReader]: forward MediaExtractor/MediaCodec streaming, or
 * bounded reversed chunks drained through a time-remap ring. Deliberately
 * decoupled from the hardware video DecoderPool (DECISION-P0INT-CLOSURE Q2):
 * this software AAC decoder must never lease a video slot.
 */
class MediaClipBlockReader(
    private val entry: ClipMixEntry,
    /**
     * Offline/export only: spend one bounded wait (up to
     * [FIRST_FRAME_WAIT_ITERATIONS] dequeue rounds, ~1-2 s wall) on the first
     * frame after a seek, so a cold-start hardware codec under export-burst
     * contention is not misread as starved by the normal 16-round budget.
     * Preview leaves this false (realtime thread must not block that long).
     */
    private val boundedFirstFrameWait: Boolean = false,
    /** Android context for SAF `content://` sources (null in pure-JVM tests). */
    private val context: android.content.Context? = null,
) : ClipBlockReader {
    private var extractor: android.media.MediaExtractor? = null
    private var codec: android.media.MediaCodec? = null
    private var activeAfd: android.content.res.AssetFileDescriptor? = null
    private var resampler: StreamingLinearResampler? = null
    private var activeSourceRate: Int = 48_000
    private var activeSourceChannels: Int = 2
    private var activePcmEncoding: Int = android.media.AudioFormat.ENCODING_PCM_16BIT
    private var pendingPosUs: Long = entry.sourceInUs
    private var exhausted = false

    // Persistent across readForward calls (reset only on seek). Previously
    // inputDone was a per-call local, so after extractor EOF every call
    // re-queued an EOS buffer into a codec that had already been given EOS.
    private var inputEosQueued = false
    private var outputEosSeen = false
    private var emittedAnyFrame = false
    private var firstFrameWaitConsumed = false
    private var starvationLogged = false
    private var reversedCursorUs: Long = entry.sourceOutUs
    private var timelineCursorUs: Long = entry.timelineInUs

    // Exact frame→µs clock for the remap playhead: no cumulative truncation
    // drift over long clips (naive per-block integer division lost 2/3 µs per
    // 2048-frame block at 48 kHz).
    private val timelineClock = ExactAudioFrameClock()

    init {
        timelineClock.reset(entry.timelineInUs)
    }

    private var reversedDecodeFailed = false
    private var timeRemapResampler: AudioTimeRemapResampler? = null

    private var decoderStateInternal: ClipDecoderState = ClipDecoderState.NOT_ATTEMPTED

    private var decoderFailureInternal: Throwable? = null

    override val decoderState: ClipDecoderState get() = decoderStateInternal

    override val decoderFailure: Throwable? get() = decoderFailureInternal

    private var diagFramesReturnedInternal: Long = 0L
    private var diagPeakInternal: Float = 0f

    override val diagFramesReturned: Long get() = diagFramesReturnedInternal

    override val diagPeak: Float get() = diagPeakInternal

    override val isAtEndOfStream: Boolean get() = exhausted

    // Cached extractor probe (forward streaming path): set once in
    // ensureDecoder and kept across seeks — a seek cannot invent or remove
    // an audio track. Null until the first probe.
    private var probeHasAudioTrackInternal: Boolean? = null

    private var probeAudioMimeInternal: String? = null

    override val diagProbeHasAudioTrack: Boolean? get() = probeHasAudioTrackInternal

    override val diagProbeAudioMime: String? get() = probeAudioMimeInternal

    override val handlesTimeRemapInternally: Boolean
        get() = entry.reversed || !AudioTimeRemapEvaluator.isIdentityRate(entry.timeRemap)

    override val estimatedExtraBytes: Long get() = timeRemapResampler?.estimatedBytes() ?: 0L

    private fun ensureTimeRemapResampler(): AudioTimeRemapResampler =
        timeRemapResampler ?: AudioTimeRemapResampler().also { timeRemapResampler = it }

    override fun seekTimelineAndSourceUs(
        timelineUs: Long,
        sourceUs: Long,
    ) {
        seekSourceUs(sourceUs)
        timelineCursorUs = timelineUs
        timelineClock.reset(timelineUs)
        timeRemapResampler?.reset()
    }

    override fun seekSourceUs(sourceUs: Long) {
        pendingPosUs = sourceUs.coerceAtLeast(0L)
        reversedCursorUs = sourceUs.coerceAtLeast(0L)
        timelineCursorUs = entry.timelineInUs
        timelineClock.reset(entry.timelineInUs)
        reversedDecodeFailed = false
        exhausted = false
        inputEosQueued = false
        outputEosSeen = false
        emittedAnyFrame = false
        firstFrameWaitConsumed = false
        starvationLogged = false
        // A seek is the one place a cached open failure may be retried (e.g.
        // preview retry after a transient open failure). NO_AUDIO_TRACK
        // stays cached: a seek cannot invent an audio track. Between seeks,
        // failures are terminal so blocks never re-probe and leak another
        // codec per retry.
        if (decoderStateInternal == ClipDecoderState.OPEN_FAILED) {
            decoderStateInternal = ClipDecoderState.NOT_ATTEMPTED
            decoderFailureInternal = null
        }
        resampler?.let {
            // Fresh resampler state on seek (bounded, no allocation growth).
            resampler = StreamingLinearResampler(entrySourceRate(), 48_000, 2)
        }
        val ex = extractor
        if (ex != null && !entry.reversed) {
            runCatching { ex.seekTo(pendingPosUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
            codec?.let { safeRestartDecoder(it) }
        }
    }

    private fun entrySourceRate(): Int = activeSourceRate

    override fun readStereo48k(
        out: FloatArray,
        maxFrames: Int,
    ): Int {
        if (exhausted) return 0
        val n = if (entry.reversed) readReversed(out, maxFrames) else readForward(out, maxFrames)
        if (n > 0) {
            diagFramesReturnedInternal += n
            val limit = minOf(n * 2, out.size)
            for (i in 0 until limit) {
                val a = abs(out[i])
                if (a > diagPeakInternal) diagPeakInternal = a
            }
        }
        return n
    }

    private fun readForward(
        out: FloatArray,
        maxFrames: Int,
    ): Int {
        if (AudioTimeRemapEvaluator.isIdentityRate(entry.timeRemap)) return readForwardLinear(out, maxFrames)
        val resampler = ensureTimeRemapResampler()
        val maxIterations =
            maxOf(FORWARD_READ_ITERATIONS, (ceil(entry.maxRateAt(timelineCursorUs)).toInt() * 4).coerceAtMost(64))
        var written = 0
        var guard = 0
        while (written < maxFrames && guard < maxIterations) {
            guard++
            val pulled =
                resampler.pullRemapped(out, written * 2, maxFrames - written, timelineCursorUs, entry, exhausted)
            if (pulled > 0) {
                written += pulled
                timelineCursorUs = timelineClock.advance(pulled)
                continue
            }
            // `out` is only reused as decode scratch while nothing was
            // written yet; afterwards the partial block is returned as-is.
            if (written > 0) break
            val n = readForwardLinear(out, maxFrames)
            if (n <= 0) break
            resampler.pushStereoFrames(out, 0, n)
        }
        return written
    }

    private fun readForwardLinear(
        out: FloatArray,
        maxFrames: Int,
    ): Int {
        val existing = resampler
        if (existing != null) {
            // finish() is a terminal latch: latch only on true output EOS.
            if (outputEosSeen) existing.finish()
            val drainedExisting = existing.drain(maxFrames)
            if (drainedExisting.isNotEmpty()) {
                emittedAnyFrame = true
                System.arraycopy(drainedExisting, 0, out, 0, drainedExisting.size)
                return drainedExisting.size / 2
            }
            if (outputEosSeen) {
                exhausted = true
                return 0
            }
        }
        if (!ensureDecoder()) return 0
        // Create the resampler only after the decoder exposes KEY_SAMPLE_RATE.
        val rs = resampler ?: StreamingLinearResampler(entrySourceRate(), 48_000, 2).also { resampler = it }
        var drained = rs.drain(maxFrames)
        if (drained.isNotEmpty()) {
            emittedAnyFrame = true
            System.arraycopy(drained, 0, out, 0, drained.size)
            return drained.size / 2
        }
        val ex = extractor ?: return 0
        val dec = codec ?: return 0
        val info = android.media.MediaCodec.BufferInfo()
        // One bounded extended wait for the first frame after a seek (offline).
        val useFirstFrameWait = boundedFirstFrameWait && !emittedAnyFrame && !firstFrameWaitConsumed
        if (useFirstFrameWait) firstFrameWaitConsumed = true
        val maxIterations = if (useFirstFrameWait) FIRST_FRAME_WAIT_ITERATIONS else FORWARD_READ_ITERATIONS
        var guard = 0
        while (guard < maxIterations && !outputEosSeen) {
            guard++
            // Persistent inputEosQueued: EOS is queued exactly once, then the
            // loop only drains outputs (bounded by guard) instead of re-queuing
            // EOS while the codec still holds un-dequeued buffers (wedges real
            // codecs).
            if (!inputEosQueued) {
                val inIndex = dec.dequeueInputBuffer(10_000L)
                if (inIndex >= 0) {
                    val buf = dec.getInputBuffer(inIndex)
                    val size = if (buf != null) ex.readSampleData(buf, 0) else 0
                    val action = StreamingMixerInputPolicy.decideInputBufferAction(buf != null, size)
                    if (action == InputAction.RECLAIM_EMPTY) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                    } else if (action == InputAction.QUEUE_EOS) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEosQueued = true
                    } else {
                        dec.queueInputBuffer(inIndex, 0, size, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val outIndex = dec.dequeueOutputBuffer(info, 10_000L)
            if (outIndex >= 0) {
                val endOfStream = info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val buffer = dec.getOutputBuffer(outIndex)
                if (buffer != null && info.size > 0) {
                    val fmt = dec.outputFormat
                    val rate =
                        AudioFormatDecodeHelper.intOrDefault(
                            fmt,
                            android.media.MediaFormat.KEY_SAMPLE_RATE,
                            48_000,
                        )
                    val ch =
                        AudioFormatDecodeHelper
                            .intOrDefault(fmt, android.media.MediaFormat.KEY_CHANNEL_COUNT, 2)
                            .coerceAtLeast(1)
                    val floats =
                        AudioFormatDecodeHelper.decodePcmBytesToFloats(
                            buffer,
                            info.offset,
                            info.size,
                            activePcmEncoding,
                        )
                    if (rate > 0) rs.setSourceSampleRate(rate)
                    val frames = floats.size / ch
                    val stereo = OfflineAudioResampler.toStereo(floats, ch, frames)
                    rs.acceptStereo(stereo)
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (endOfStream) outputEosSeen = true
                drained = rs.drain(maxFrames)
                if (drained.isNotEmpty()) break
            } else if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val fmt = dec.outputFormat
                activeSourceRate =
                    AudioFormatDecodeHelper.intOrDefault(
                        fmt,
                        android.media.MediaFormat.KEY_SAMPLE_RATE,
                        activeSourceRate,
                    )
                activeSourceChannels =
                    AudioFormatDecodeHelper
                        .intOrDefault(fmt, android.media.MediaFormat.KEY_CHANNEL_COUNT, activeSourceChannels)
                        .coerceAtLeast(1)
                activePcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(fmt)
                rs.setSourceSampleRate(activeSourceRate)
            }
        }
        if (outputEosSeen && drained.isEmpty()) {
            // True stream end only: now (and only now) release the ceil-hold.
            rs.finish()
            drained = rs.drain(maxFrames)
        }
        if (drained.isEmpty() && !emittedAnyFrame && !starvationLogged && (outputEosSeen || useFirstFrameWait)) {
            // Once per seek: a bounded first-frame wait (or a whole-stream
            // EOS) produced nothing at all. Diagnostics only; the mixer
            // fail-loud streak check decides preview-vs-export outcome.
            starvationLogged = true
            runCatching {
                Log.w(
                    MEDIA_CLIP_BLOCK_READER_TAG,
                    "audio decoder starved clip=${entry.clipId} path=${entry.sourcePath} " +
                        "inputEos=$inputEosQueued outputEos=$outputEosSeen " +
                        "firstFrameWait=$useFirstFrameWait state=$decoderStateInternal",
                )
            }
        }
        if (drained.isNotEmpty()) {
            emittedAnyFrame = true
            System.arraycopy(drained, 0, out, 0, drained.size)
            return drained.size / 2
        }
        if (outputEosSeen) exhausted = true
        return 0
    }

    private fun readReversed(
        out: FloatArray,
        maxFrames: Int,
    ): Int {
        // Time-remapped backward playback: decoded ~250 ms chunks are pushed
        // into the ring (stereo-pair reversed) and drained across consecutive
        // blocks, so a full chunk is never truncated to one 2,048-frame read.
        val resampler = ensureTimeRemapResampler()
        var written = 0
        var guard = 0
        while (written < maxFrames && guard < FORWARD_READ_ITERATIONS) {
            guard++
            val eos = reversedDecodeFailed || reversedCursorUs <= entry.sourceInUs
            val drained = resampler.pullRemapped(out, written * 2, maxFrames - written, timelineCursorUs, entry, eos)
            if (drained > 0) {
                written += drained
                timelineCursorUs = timelineClock.advance(drained)
                continue
            }
            if (eos) break
            val freeUs = resampler.freeInputFrames() * 1_000_000L / StreamingMultiTrackMixer.SAMPLE_RATE_HZ
            if (freeUs <= 0L) break
            val chunkEnd = reversedCursorUs
            val chunkStart = maxOf(entry.sourceInUs, chunkEnd - minOf(REVERSED_CHUNK_US, freeUs))
            val isWav = entry.sourcePath.endsWith(".wav", ignoreCase = true)
            var reportedState: ClipDecoderState? = null
            val decoded =
                if (isWav) {
                    // Fast WAV path: reads PCM directly, no MediaCodec involved.
                    decodeRangeToStereo48k(
                        entry.sourcePath,
                        chunkStart,
                        chunkEnd - chunkStart,
                        context = context,
                        outState = { reportedState = it },
                    )
                } else {
                    // Non-WAV: stay on the reader's persistent extractor/codec
                    // instead of creating 4 codecs per second of reversed audio.
                    decodeReversedChunkPersistent(chunkStart, chunkEnd)
                }
            if (decoded == null) {
                reversedDecodeFailed = true
                val reported = if (isWav) reportedState else decoderStateInternal
                decoderStateInternal = classifyReversedDecodeFailure(reported)
                if (decoderStateInternal == ClipDecoderState.NO_AUDIO_TRACK) probeHasAudioTrackInternal = false
                continue
            }
            if (decoderStateInternal == ClipDecoderState.NOT_ATTEMPTED) {
                decoderStateInternal = ClipDecoderState.OPEN
            }
            resampler.pushReversedChunk(decoded, decoded.size / 2)
            reversedCursorUs = chunkStart
        }
        if (reversedDecodeFailed && resampler.availableInputFrames == 0) exhausted = true
        return written
    }

    /**
     * Decodes one reversed chunk through the reader's persistent extractor +
     * codec: flush, seek backwards to the chunk start, decode until
     * [chunkEndUs], trim keyframe lead-in and return 48 kHz stereo. The codec
     * is never released between chunks (only [close] does), so reversed
     * playback no longer pays 4 codec create/configure/start/stop cycles per
     * second. Returns null on failure.
     */
    private fun decodeReversedChunkPersistent(
        chunkStartUs: Long,
        chunkEndUs: Long,
    ): FloatArray? {
        val startUs = chunkStartUs.coerceAtLeast(0L)
        val endUs = maxOf(chunkEndUs, startUs)
        var retried = false
        while (true) {
            if (!ensureDecoder()) return null
            val ex = extractor ?: return null
            val dec = codec ?: return null
            try {
                dec.flush()
                ex.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                return decodeReversedRange(dec, ex, startUs, endUs)
            } catch (codecException: android.media.MediaCodec.CodecException) {
                decoderFailureInternal = codecException
                if (retried) return null
                retried = true
                // Broken codec: drop extractor + codec once and retry through
                // ensureDecoder() before giving up on this reversed chunk.
                releaseCodecAndExtractor()
            }
        }
    }

    /** Bounded decode of `[startUs, endUs)` from an already-seeked codec. */
    private fun decodeReversedRange(
        dec: android.media.MediaCodec,
        ex: android.media.MediaExtractor,
        startUs: Long,
        endUs: Long,
    ): FloatArray {
        val info = android.media.MediaCodec.BufferInfo()
        val collected = ArrayList<Float>()
        // dec.flush() runs before every reversed chunk: refresh the live format
        // rather than resetting to the values seeded at decoder open.
        runCatching { dec.outputFormat }.getOrNull()?.let { fmt ->
            activeSourceRate =
                AudioFormatDecodeHelper.intOrDefault(fmt, android.media.MediaFormat.KEY_SAMPLE_RATE, activeSourceRate)
            activeSourceChannels =
                AudioFormatDecodeHelper
                    .intOrDefault(fmt, android.media.MediaFormat.KEY_CHANNEL_COUNT, activeSourceChannels)
                    .coerceAtLeast(1)
            activePcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(fmt)
        }
        var srcRate = activeSourceRate
        var srcCh = activeSourceChannels.coerceAtLeast(1)
        var inputDone = false
        var outputDone = false
        var tryAgainAfterInputDone = 0
        var guard = 0
        while (!outputDone && guard < REVERSED_DECODE_ITERATIONS) {
            guard++
            if (!inputDone) {
                val inIndex = dec.dequeueInputBuffer(10_000L)
                if (inIndex >= 0) {
                    val buf = dec.getInputBuffer(inIndex)
                    val size = if (buf != null) ex.readSampleData(buf, 0) else 0
                    val pts = ex.sampleTime
                    val action = StreamingMixerInputPolicy.decideInputBufferAction(buf != null, size)
                    if (action == InputAction.RECLAIM_EMPTY) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                    } else if (action == InputAction.QUEUE_EOS || pts >= endUs) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(inIndex, 0, size, pts, 0)
                        ex.advance()
                    }
                }
            }
            val outIndex = dec.dequeueOutputBuffer(info, 10_000L)
            if (outIndex >= 0) {
                tryAgainAfterInputDone = 0
                val endOfStream = info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val buffer = dec.getOutputBuffer(outIndex)
                if (buffer != null && info.size > 0) {
                    val floats =
                        AudioFormatDecodeHelper.decodePcmBytesToFloats(
                            buffer,
                            info.offset,
                            info.size,
                            activePcmEncoding,
                        )
                    val frames = floats.size / srcCh
                    val stereo = OfflineAudioResampler.toStereo(floats, srcCh, frames)
                    // SEEK_TO_PREVIOUS_SYNC starts at the prior keyframe: drop lead-in.
                    val skip = SeekLeadInTrimmer.framesToSkip(info.presentationTimeUs, startUs, srcRate, frames)
                    for (i in skip * 2 until stereo.size) collected.add(stereo[i])
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (endOfStream) outputDone = true
            } else if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                tryAgainAfterInputDone = 0
                val fmt = dec.outputFormat
                srcRate =
                    AudioFormatDecodeHelper.intOrDefault(fmt, android.media.MediaFormat.KEY_SAMPLE_RATE, srcRate)
                srcCh =
                    AudioFormatDecodeHelper
                        .intOrDefault(fmt, android.media.MediaFormat.KEY_CHANNEL_COUNT, srcCh)
                        .coerceAtLeast(1)
                activeSourceRate = srcRate
                activeSourceChannels = srcCh
                activePcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(fmt)
            } else if (outIndex == android.media.MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                // Bounded EOS drain: a stalled codec must never hang the render.
                if (++tryAgainAfterInputDone >= REVERSED_EOS_TRY_AGAIN) break
            }
        }
        val stereo = collected.toFloatArray()
        val resampled = if (srcRate == 48_000) stereo else OfflineAudioResampler.resample(stereo, srcRate, 2, 48_000)
        if (endUs > startUs) {
            // Cap end-PTS overshoot (AAC padding / overlap) to the exact chunk span.
            val expectedFloats = ((endUs - startUs) * 48_000L / 1_000_000L).toInt() * 2
            if (resampled.size > expectedFloats) return resampled.copyOf(expectedFloats)
        }
        return resampled
    }

    /** Drops a broken codec + extractor once so [ensureDecoder] can reopen fresh. */
    private fun releaseCodecAndExtractor() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor?.release() }
        extractor = null
        // AFD strictly after the extractor that owns its fd.
        runCatching { activeAfd?.close() }
        activeAfd = null
        decoderStateInternal = ClipDecoderState.NOT_ATTEMPTED
        decoderFailureInternal = null
        inputEosQueued = false
        outputEosSeen = false
    }

    private fun ensureDecoder(): Boolean {
        if (codec != null && extractor != null) return true
        // Cached terminal outcomes: never re-probe per block. NO_AUDIO_TRACK is
        // legitimate silence; OPEN_FAILED is retried only after a seek.
        if (
            decoderStateInternal == ClipDecoderState.NO_AUDIO_TRACK ||
            decoderStateInternal == ClipDecoderState.OPEN_FAILED
        ) {
            return false
        }
        var ex: android.media.MediaExtractor? = null
        var dec: android.media.MediaCodec? = null
        var afd: android.content.res.AssetFileDescriptor? = null
        var adopted = false
        return try {
            val newEx = android.media.MediaExtractor()
            ex = newEx
            afd = setExtractorDataSourceSaf(newEx, entry.sourcePath, context)
            var trackIdx = -1
            var format: android.media.MediaFormat? = null
            for (i in 0 until newEx.trackCount) {
                val c = newEx.getTrackFormat(i)
                if (c.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    trackIdx = i
                    format = c
                    break
                }
            }
            if (trackIdx < 0 || format == null) {
                probeHasAudioTrackInternal = false
                probeAudioMimeInternal = null
                decoderStateInternal = ClipDecoderState.NO_AUDIO_TRACK
                // Logging is best-effort so a host-JVM stub can never mask the outcome.
                runCatching {
                    Log.d(MEDIA_CLIP_BLOCK_READER_TAG, "no audio track clip=${entry.clipId} path=${entry.sourcePath}")
                }
                return false
            }
            // Cache the probe before select/configure so probeHasAudioTrack
            // stays true even if codec creation then fails (OPEN_FAILED):
            // the track exists regardless of the decoder outcome.
            probeHasAudioTrackInternal = true
            probeAudioMimeInternal =
                runCatching { format.getString(android.media.MediaFormat.KEY_MIME) }.getOrNull()
            newEx.selectTrack(trackIdx)
            activeSourceRate =
                seedSourceSampleRate(
                    AudioFormatDecodeHelper.intOrDefault(format, android.media.MediaFormat.KEY_SAMPLE_RATE, 48_000),
                )
            activeSourceChannels =
                AudioFormatDecodeHelper
                    .intOrDefault(format, android.media.MediaFormat.KEY_CHANNEL_COUNT, 2)
                    .coerceAtLeast(1)
            activePcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(format)
            val mime =
                format.getString(android.media.MediaFormat.KEY_MIME)
                    ?: throw IllegalStateException("audio track has no mime for ${entry.sourcePath}")
            // No DecoderPool lease here by design (see class doc): this
            // software AAC decoder must not consume a hardware video slot.
            val newDec = android.media.MediaCodec.createDecoderByType(mime)
            dec = newDec
            newDec.configure(format, null, null, 0)
            newDec.start()
            newEx.seekTo(pendingPosUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // Only adopt the locals once every fallible step above succeeded.
            extractor = newEx
            codec = newDec
            activeAfd = afd
            adopted = true
            decoderStateInternal = ClipDecoderState.OPEN
            decoderFailureInternal = null
            true
        } catch (throwable: Throwable) {
            decoderStateInternal = ClipDecoderState.OPEN_FAILED
            decoderFailureInternal = throwable
            runCatching {
                Log.w(
                    MEDIA_CLIP_BLOCK_READER_TAG,
                    "audio decoder open failed clip=${entry.clipId} path=${entry.sourcePath}",
                    throwable,
                )
            }
            false
        } finally {
            if (!adopted) {
                runCatching { dec?.stop() }
                runCatching { dec?.release() }
                runCatching { ex?.release() }
                // AFD strictly after the extractor that owns its fd.
                runCatching { afd?.close() }
            }
        }
    }

    private fun safeRestartDecoder(dec: android.media.MediaCodec) {
        // NEW-01: stop() leaves the codec Uninitialized, so a following start()
        // throws and wedges it. flush() returns Executing -> Flushed -> Executing.
        runCatching { dec.flush() }
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor?.release() }
        codec = null
        extractor = null
        // AFD strictly after the extractor that owns its fd.
        runCatching { activeAfd?.close() }
        activeAfd = null
        timeRemapResampler = null
        exhausted = true
    }

    companion object {
        private const val REVERSED_CHUNK_US = 250_000L
        private const val FORWARD_READ_ITERATIONS = 16

        /** Bounded decode rounds per reversed chunk (10 ms dequeue timeout each). */
        private const val REVERSED_DECODE_ITERATIONS = 512

        /** Consecutive INFO_TRY_AGAIN_LATER rounds after input EOS before giving up (~0.5 s). */
        private const val REVERSED_EOS_TRY_AGAIN = 50

        /** ~100 output-dequeue rounds at 10 ms ≈ 1 s (≤2 s with input waits). */
        private const val FIRST_FRAME_WAIT_ITERATIONS = 100
    }
}

/** Decode a bounded source range to 48 kHz stereo floats (used for reversed chunks + WAV paths). */
fun decodeRangeToStereo48k(
    sourcePath: String,
    startUs: Long,
    durationUs: Long,
    context: android.content.Context? = null,
    outState: ((ClipDecoderState) -> Unit)? = null,
): FloatArray? {
    val file = File(sourcePath)
    if (sourcePath.endsWith(".wav", ignoreCase = true) && file.isFile) {
        WavFileReader.readRange(file, startUs, durationUs)?.let { return it }
    }
    var extractorRef: android.media.MediaExtractor? = null
    var decoder: android.media.MediaCodec? = null
    var afd: android.content.res.AssetFileDescriptor? = null
    return try {
        val extractor = android.media.MediaExtractor()
        extractorRef = extractor
        afd = setExtractorDataSourceSaf(extractor, sourcePath, context)
        var trackIdx = -1
        var format: android.media.MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val c = extractor.getTrackFormat(i)
            if (c.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                trackIdx = i
                format = c
                break
            }
        }
        if (trackIdx < 0 || format == null) {
            outState?.invoke(ClipDecoderState.NO_AUDIO_TRACK)
            return null
        }
        extractor.selectTrack(trackIdx)
        val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: return null
        var srcRate =
            AudioFormatDecodeHelper
                .intOrDefault(format, android.media.MediaFormat.KEY_SAMPLE_RATE, 48_000)
                .coerceAtLeast(1)
        var srcCh =
            AudioFormatDecodeHelper
                .intOrDefault(format, android.media.MediaFormat.KEY_CHANNEL_COUNT, 2)
                .coerceAtLeast(1)
        var pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(format)
        val dec = android.media.MediaCodec.createDecoderByType(mime)
        decoder = dec
        dec.configure(format, null, null, 0)
        dec.start()
        extractor.seekTo(startUs.coerceAtLeast(0L), android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val collected = ArrayList<Float>()
        val info = android.media.MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        val endUs = startUs + durationUs
        var guard = 0
        while (!outputDone && guard++ < 512) {
            if (!inputDone) {
                val inIndex = dec.dequeueInputBuffer(10_000L)
                if (inIndex >= 0) {
                    val buf = dec.getInputBuffer(inIndex)
                    val size = if (buf != null) extractor.readSampleData(buf, 0) else 0
                    val action = StreamingMixerInputPolicy.decideInputBufferAction(buf != null, size)
                    if (action == InputAction.RECLAIM_EMPTY) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, 0)
                    } else if (action == InputAction.QUEUE_EOS || (durationUs > 0 && extractor.sampleTime >= endUs)) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = dec.dequeueOutputBuffer(info, 10_000L)
            if (outIndex >= 0) {
                val buffer = dec.getOutputBuffer(outIndex)
                if (buffer != null && info.size > 0) {
                    val floats =
                        AudioFormatDecodeHelper.decodePcmBytesToFloats(
                            buffer,
                            info.offset,
                            info.size,
                            pcmEncoding,
                        )
                    val frames = floats.size / srcCh
                    val stereo = OfflineAudioResampler.toStereo(floats, srcCh, frames)
                    // SEEK_TO_PREVIOUS_SYNC starts at the prior keyframe: drop lead-in.
                    val skip =
                        SeekLeadInTrimmer.framesToSkip(
                            info.presentationTimeUs,
                            startUs.coerceAtLeast(0L),
                            srcRate,
                            frames,
                        )
                    for (i in skip * 2 until stereo.size) collected.add(stereo[i])
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            } else if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val fmt = dec.outputFormat
                srcRate =
                    AudioFormatDecodeHelper
                        .intOrDefault(fmt, android.media.MediaFormat.KEY_SAMPLE_RATE, srcRate)
                        .coerceAtLeast(1)
                srcCh =
                    AudioFormatDecodeHelper
                        .intOrDefault(fmt, android.media.MediaFormat.KEY_CHANNEL_COUNT, srcCh)
                        .coerceAtLeast(1)
                pcmEncoding = AudioFormatDecodeHelper.resolvePcmEncoding(fmt)
            }
        }
        val stereo = collected.toFloatArray()
        val resampled = if (srcRate == 48_000) stereo else OfflineAudioResampler.resample(stereo, srcRate, 2, 48_000)
        if (durationUs > 0L) {
            // Cap end-PTS overshoot (AAC encoder padding / overlap) to the
            // exact requested span; durationUs <= 0 keeps decode-to-EOF.
            val expectedFloats = ((endUs - startUs).coerceAtLeast(0L) * 48_000L / 1_000_000L).toInt() * 2
            if (resampled.size > expectedFloats) return resampled.copyOf(expectedFloats)
        }
        return resampled
    } catch (throwable: Throwable) {
        outState?.invoke(ClipDecoderState.OPEN_FAILED)
        runCatching {
            Log.w(MEDIA_CLIP_BLOCK_READER_TAG, "decodeRange failed path=$sourcePath startUs=$startUs", throwable)
        }
        null
    } finally {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        runCatching { extractorRef?.release() }
        runCatching { afd?.close() }
    }
}

/** RIFF/WAVE subchunk-aware 16-bit PCM range reader (TASK-009A extracted stems feed A* tracks). */
object WavFileReader {
    fun readRange(
        file: File,
        startUs: Long,
        durationUs: Long,
    ): FloatArray? {
        val fis = file.inputStream()
        return fis.use { input ->
            val riff = ByteArray(12)
            if (!readFully(input, riff, 12)) return null
            if (ascii(riff, 0) != "RIFF" || ascii(riff, 8) != "WAVE") return null
            var channels = 0
            var rate = 0
            var fmtSeen = false
            var dataChunkSize = -1L
            val chunkHeader = ByteArray(8)
            while (dataChunkSize < 0L) {
                if (!readFully(input, chunkHeader, 8)) return null
                val chunkId = ascii(chunkHeader, 0)
                val chunkSize = u32(chunkHeader, 4)
                val paddedSize = chunkSize + (chunkSize and 1L)
                when (chunkId) {
                    "fmt " -> {
                        if (chunkSize < 16L) return null
                        val fmt = ByteArray(16)
                        if (!readFully(input, fmt, 16)) return null
                        val audioFormat = u16(fmt, 0)
                        channels = u16(fmt, 2)
                        val rateLong = u32(fmt, 4)
                        val bitsPerSample = u16(fmt, 14)
                        if (audioFormat != 1 || bitsPerSample != 16 || channels !in 1..8 || rateLong !in 1L..384_000L) {
                            return null
                        }
                        rate = rateLong.toInt()
                        if (chunkSize > 16L && !skipFully(input, paddedSize - 16L)) return null
                        fmtSeen = true
                    }
                    "data" -> {
                        if (!fmtSeen) return null
                        dataChunkSize = chunkSize
                    }
                    else -> if (!skipFully(input, paddedSize)) return null
                }
            }
            if (!fmtSeen || dataChunkSize < 0L) return null
            val bytesPerFrame = channels.toLong() * 2L
            val totalDataFrames = dataChunkSize / bytesPerFrame
            val clampedStartUs = startUs.coerceAtLeast(0L)
            if (clampedStartUs > Long.MAX_VALUE / rate.toLong()) return FloatArray(0)
            val skipFrames =
                (clampedStartUs / 1_000_000L) * rate.toLong() +
                    ((clampedStartUs % 1_000_000L) * rate.toLong()) / 1_000_000L
            if (skipFrames >= totalDataFrames) return FloatArray(0)
            val toSkip = skipFrames * bytesPerFrame
            if (!skipFully(input, toSkip)) return FloatArray(0)
            val remainingBytes = (dataChunkSize - toSkip).coerceAtLeast(0L)
            val clampedDurationUs = durationUs.coerceAtMost(2_000_000L)
            val wantFrames =
                if (durationUs > 0L) {
                    (clampedDurationUs * rate.toLong() / 1_000_000L)
                        .coerceIn(1L, rate.toLong() * 2L)
                } else {
                    rate.toLong()
                }
            val wantBytes =
                minOf(wantFrames * bytesPerFrame, remainingBytes)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            if (wantBytes < bytesPerFrame) return FloatArray(0)
            val raw = ByteArray(wantBytes)
            val read = readUpTo(input, raw, wantBytes)
            if (read < bytesPerFrame) return FloatArray(0)
            val totalShorts = read / 2
            val floats =
                FloatArray(totalShorts) { i ->
                    val lo = raw[i * 2].toInt() and 0xFF
                    val hi = raw[i * 2 + 1].toInt()
                    ((hi shl 8) or lo).toShort() / 32768f
                }
            val srcFrames = totalShorts / channels
            val stereo = OfflineAudioResampler.toStereo(floats, channels, srcFrames)
            if (rate == 48_000) stereo else OfflineAudioResampler.resample(stereo, rate, 2, 48_000)
        }
    }

    private fun ascii(
        bytes: ByteArray,
        offset: Int,
    ): String = String(bytes, offset, 4, Charsets.US_ASCII)

    private fun u16(
        bytes: ByteArray,
        offset: Int,
    ): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32(
        bytes: ByteArray,
        offset: Int,
    ): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun readFully(
        input: java.io.InputStream,
        buffer: ByteArray,
        length: Int,
    ): Boolean {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun readUpTo(
        input: java.io.InputStream,
        buffer: ByteArray,
        length: Int,
    ): Int {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) break
            read += n
        }
        return read
    }

    private fun skipFully(
        input: java.io.InputStream,
        bytes: Long,
    ): Boolean {
        var remaining = bytes
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else if (input.read() < 0) {
                return false
            } else {
                remaining -= 1L
            }
        }
        return true
    }
}

/**
 * Pure-Kotlin policy for a dequeued codec input buffer slot (TASK-033 §2.1).
 * Kept free of android.* static initializers so it is testable on a plain JVM.
 */
object StreamingMixerInputPolicy {
    enum class InputBufferAction { QUEUE_SAMPLE, QUEUE_EOS, RECLAIM_EMPTY }

    fun decideInputBufferAction(
        hasBuffer: Boolean,
        sampleSize: Int,
    ): InputBufferAction =
        when {
            !hasBuffer -> InputBufferAction.RECLAIM_EMPTY
            sampleSize < 0 -> InputBufferAction.QUEUE_EOS
            else -> InputBufferAction.QUEUE_SAMPLE
        }
}

private typealias InputAction = StreamingMixerInputPolicy.InputBufferAction
