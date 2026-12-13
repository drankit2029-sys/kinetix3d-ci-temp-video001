/*
 * Kinetix3D Studio — :engine-media
 * Unified block-streaming multi-track mixer (TASK-P0D §1.1/§1.4): the single
 * 48 kHz stereo engine shared by real-time preview and offline export.
 * 2048-frame blocks, primitive scratch buffers only (< 2 MB total), zero
 * boxed collections in the render loop.
 */

package com.kinetix3d.media

import android.util.Log
import com.kinetix3d.model.AudioBusSpec
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TimeRemapSpec
import com.kinetix3d.model.TrackType
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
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
            val gain = if (bus.volumeDb <= -96f) 0f else 10f.pow(bus.volumeDb.coerceAtMost(12f) / 20f)
            return MasterDspConfig(
                masterGain = gain,
                lowDb = bus.eqLowDb.coerceIn(-12f, 12f),
                midDb = bus.eqMidDb.coerceIn(-12f, 12f),
                highDb = bus.eqHighDb.coerceIn(-12f, 12f),
                highPassEnabled = bus.highPassEnabled,
                compThresholdDb = if (bus.compressorEnabled) bus.compressorThresholdDb.coerceIn(-60f, 0f) else 0f,
                compRatio = if (bus.compressorEnabled) bus.compressorRatio.coerceIn(1f, 20f) else 1f,
            )
        }
    }
}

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
                                val speed = (clip.timeRemap as? TimeRemapSpec.ConstantRate)?.rate ?: 1f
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
                                    speed = speed.coerceAtLeast(0.01f),
                                    volumeDb = clip.volumeDb,
                                    pan = clip.pan,
                                    fadeInUs = clip.fadeInUs,
                                    fadeOutUs = clip.fadeOutUs,
                                    muted = clip.isMuted,
                                    fadeCurve = duck?.fadeCurve ?: FadeCurveType.RAISED_COSINE,
                                    duckingRole = duck?.duckingRole ?: AudioDuckingRole.NONE,
                                    duckGainDb = (duck?.duckGainDb ?: -12f).coerceIn(-36f, 0f),
                                )
                            }
                    TrackMixEntry(track.trackId, track.name.ifBlank { track.trackId }, track.audioBus, clips)
                }
            return TimelineAudioMixPlan(entries, MasterDspConfig.fromBus(comp.masterAudio))
        }

        /** dB -> linear (<= -96 dB is silence; capped at +12 dB). */
        fun dbToGain(db: Float): Float = if (db <= -96f) 0f else 10f.pow(db.coerceAtMost(12f) / 20f)

        /** Equal-power pan gains for pan in [-1, 1]. */
        fun panGains(pan: Float): Pair<Float, Float> {
            val angle = ((pan.coerceIn(-1f, 1f) + 1f) * 0.25f * PI.toFloat())
            return cos(angle) to sin(angle)
        }
    }
}

/**
 * Decoder-open outcome for one clip, reported by [ClipBlockReader] so the mixer
 * can distinguish legitimate silence (no audio track / end-of-stream) from a
 * decoder that failed to open. [OPEN_FAILED] is a sticky terminal state for the
 * current seek: the real reader caches it until the next seek, instead of
 * re-probing (and leaking a fresh extractor/codec) on every block.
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
     * True once the reader knows no more frames will ever arrive (source EOF /
     * codec EOS fully drained). Defaults to false for readers that cannot
     * report it; the real [MediaClipBlockReader] reports its exhausted flag.
     * The offline fail-loud starvation check uses this to avoid firing at
     * legitimate end-of-stream.
     */
    val isAtEndOfStream: Boolean
        get() = false

    /**
     * Cached extractor probe result for this clip's source: true when the
     * probe found an audio track, false when it found none, null when the
     * reader never probed (legacy/custom readers). Distinct from
     * [decoderState]: the offline zero-PCM guard compares the two so a
     * NO_AUDIO_TRACK classification that contradicts a positive probe (a
     * misclassification) can be told apart from legitimate no-track silence.
     */
    val diagProbeHasAudioTrack: Boolean?
        get() = null

    /** Cached extractor audio-track MIME from the probe, when a track was found. */
    val diagProbeAudioMime: String?
        get() = null
}

/** Live VU snapshot (lock-free reads for the Audio Mixer UI). */
data class AudioVuSnapshot(
    val trackPeaks: FloatArray,
    val masterPeak: Float,
    val masterRms: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioVuSnapshot) return false
        return masterPeak == other.masterPeak && masterRms == other.masterRms &&
            trackPeaks.contentEquals(other.trackPeaks)
    }

    override fun hashCode(): Int {
        var r = trackPeaks.contentHashCode()
        r = 31 * r + masterPeak.hashCode()
        r = 31 * r + masterRms.hashCode()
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
     * Serializes reader lifecycle ([closeReaders]) against [renderBlock] and
     * [seekToUs]. A plan change is only published via [pendingPlan] from any
     * thread; the next [renderBlock] call applies it — closing readers on the
     * rendering thread itself — so a UI-thread [updateMixPlan] can never
     * release a codec the audio thread is inside dequeue on.
     */
    private val readerLock = Object()
    private val pendingPlan = AtomicReference<TimelineAudioMixPlan?>()

    private val trackEqStates = HashMap<String, FloatArray>()
    private val readers = HashMap<String, ClipBlockReader>()
    private val readerRing = HashMap<String, FloatRingBuffer>()
    private val zeroFrameStreaks = HashMap<String, Int>()
    private val clipDiags = HashMap<String, ClipDiag>()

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

    private val trackPeaks = FloatArray(plan.tracks.size.coerceAtLeast(1))

    @Volatile
    var masterPeak: Float = 0f
        private set

    @Volatile
    var masterRms: Float = 0f
        private set

    /** Estimated resident bytes of all scratch/ring buffers (< 2 MB by design). */
    fun estimatedRamBytes(): Long {
        var bytes = (mixScratch.size + trackScratch.size + clipScratch.size).toLong() * 4L
        bytes += pcm16Scratch.size * 2L + pcmBytesScratch.size
        bytes += (masterEqState.size + compState.size) * 4L
        bytes += trackEqStates.values.sumOf { it.size.toLong() * 4L }
        bytes += readers.size.toLong() * RING_BYTES_ESTIMATE
        return bytes
    }

    fun vuSnapshot(): AudioVuSnapshot =
        AudioVuSnapshot(trackPeaks.copyOf(minOf(trackPeaks.size, plan.tracks.size)), masterPeak, masterRms)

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
            trackPeaks.fill(0f)
            masterPeak = 0f
            masterRms = 0f
            for ((_, reader) in readers) {
                runCatching { reader.seekSourceUs(positionUs) }
            }
        }
    }

    /**
     * Publish a new mix plan. Safe from any thread: this only records the
     * pending plan; [renderBlock] applies it (and closes the old readers) on
     * the rendering thread before the next block. An unchanged plan (deep
     * data-class equality) is a no-op so node-graph-only commits never churn
     * readers/codecs.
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
     * Third silent-path guard (offline only; belt-and-braces on top of the
     * OPEN_FAILED and starved-reader guards, and of the 01338d7 cold-start
     * restore-race fix already in HEAD). Fires when a clip is known to have
     * an audio track yet its rendered output is digital silence:
     *
     *  - probe-vs-state mismatch: the reader's cached extractor probe found
     *    an audio track but the reader classified the clip NO_AUDIO_TRACK.
     *    Deterministic the moment that first zero block is seen, so this
     *    branch also fires immediately from the zero-frame path.
     *  - zero-PCM: an OPEN reader reported decoded frames
     *    ([ClipDiag.framesRead] > 0 and reader frames > 0) but the peak
     *    across every block rendered for the clip is exactly 0.0 — both the
     *    mixed per-clip peak and the reader's own peak are zero. Judged
     *    only at clip end / mixer close, i.e. over the full export window
     *    for the clip, never mid-clip, so legitimate leading silence or a
     *    fade-in cannot false-fail while later signal is still coming.
     *
     * Threshold choice / false-fail trade-off: a truly silent source clip
     * that nevertheless carries an audio track (its decoder emits real
     * zero samples) will fail loud offline under the zero-PCM branch. That
     * is the mandated trade-off: such a stream is indistinguishable from a
     * decode/mapping path that silently produced zeros, whereas silence
     * is still representable legitimately as NO_AUDIO_TRACK (probe found
     * no track, framesRead stays 0) and as an intentionally muted clip
     * (reader peak non-zero, mixed peak zeroed by clip gain — the
     * reader-peak conjunct below keeps that case silent). Preview
     * ([failOnDecoderOpenFailure] = false) never throws here.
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
        val peaks = FloatArray(plan.tracks.size)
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
            // real clip-end evaluation point). No-op when no reader was
            // ever opened for the clip.
            readers[clip.clipId]?.let { reader ->
                clipDiags[clip.clipId]?.let { diag ->
                    diag.lastState = reader.decoderState
                    checkZeroPcmGuard(clip.clipId, clip.sourcePath, reader, diag)
                }
            }
            return
        }
        if (clip.timelineInUs >= blockEndUs) return
        renderClipIntoTrack(clip, blockStartUs, frames)
    }

    /** Applies per-track bus EQ + gain/pan and accumulates into [target]; returns peak. */
    private fun applyTrackBus(
        track: TrackMixEntry,
        frames: Int,
        eqKey: String,
        target: FloatArray,
    ): Float {
        // Per-track bus EQ (native applyEq when present; harmless no-op on host JVM).
        val bus = track.audioBus
        if (bus.eqLowDb != 0f || bus.eqMidDb != 0f || bus.eqHighDb != 0f) {
            val state = trackEqStates.getOrPut(eqKey) { FloatArray(12) }
            val view = trackScratch.copyOf(frames * 2)
            runCatching {
                KinetixAudioNative.applyEq(
                    samples = view,
                    lowDb = bus.eqLowDb.coerceIn(-12f, 12f),
                    midDb = bus.eqMidDb.coerceIn(-12f, 12f),
                    highDb = bus.eqHighDb.coerceIn(-12f, 12f),
                    sampleRate = SAMPLE_RATE_HZ.toFloat(),
                    channels = 2,
                    state = state,
                )
                System.arraycopy(view, 0, trackScratch, 0, view.size)
            }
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
            if (readers.size >= MAX_CONCURRENT_AUDIO_CLIPS) return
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
            runCatching { reader.seekSourceUs(sourcePosUsAt(clip, maxOf(blockStartUs, clip.timelineInUs))) }
        }
        if (reader == null) return
        if (blockStartUs >= clip.timelineOutUs) {
            clipDiags[clip.clipId]?.let { diag ->
                diag.lastState = reader.decoderState
                // Clip rendered in full: judge the zero-PCM guard over its
                // whole window before closing the reader (see guard doc).
                checkZeroPcmGuard(clip.clipId, clip.sourcePath, reader, diag)
                logClipDiag(diag, reader)
            }
            runCatching { reader.close() }
            readers.remove(clip.clipId)
            readerRing.remove(clip.clipId)
            zeroFrameStreaks.remove(clip.clipId)
            return
        }
        val wantFrames = frames
        val ring = readerRing.getOrPut(clip.clipId) { FloatRingBuffer() }
        readClipFrames(clip, reader, ring, wantFrames)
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
            // Fail loud only on a known decoder-open failure. OPEN_FAILED is a
            // sticky cached state in MediaClipBlockReader (cleared on seek), so a
            // streak threshold of 1 cannot false-fail on transient short reads
            // or EOF from an OPEN reader, nor on legitimate NO_AUDIO_TRACK
            // silence. Preview (failOnDecoderOpenFailure=false) never throws.
            if (failOnDecoderOpenFailure && reader.decoderState == ClipDecoderState.OPEN_FAILED) {
                throw IllegalStateException(
                    "Audio decoder open failed for clip ${clip.clipId} path=${clip.sourcePath} " +
                        "zeroFrameStreak=$streak",
                    reader.decoderFailure,
                )
            }
            // Second silent path (post-f28ef08 device burst): decoder OPENED
            // but never yields frames (starved codec / EOS mishandling), so
            // the OPEN_FAILED check above never fires and the export mixes
            // digital silence. Fail loud after a bounded streak well under
            // one export window, unless the reader reports legitimate EOF.
            // OPEN implies a real audio track was found, so this cannot fire
            // on NO_AUDIO_TRACK silence; NOT_ATTEMPTED (legacy/custom readers
            // that never attempted an open) is likewise excluded.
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
    ) {
        var guard = 0
        while (ring.sizeFloats < wantFrames * 2 && guard < 8) {
            guard++
            val n = reader.readStereo48k(clipScratch, wantFrames)
            if (n <= 0) break
            ring.write(clipScratch, 0, n * 2)
        }
    }

    fun sourcePosUsAt(
        clip: ClipMixEntry,
        timelineUs: Long,
    ): Long {
        val offsetUs = (timelineUs - clip.timelineInUs).coerceAtLeast(0L)
        return if (clip.reversed) {
            (clip.sourceOutUs - offsetUs).coerceAtLeast(clip.sourceInUs)
        } else {
            clip.sourceInUs + (offsetUs * clip.speed).toLong()
        }.coerceAtLeast(0L)
    }

    companion object {
        const val BLOCK_FRAMES = 2_048
        const val SAMPLE_RATE_HZ = 48_000
        const val PREROLL_US = 250_000L
        const val MAX_CONCURRENT_AUDIO_CLIPS = 8

        /**
         * Consecutive zero-frame blocks from an OPEN, non-EOF reader that
         * fail an offline (fail-loud) render. 8 blocks = ~341 ms of timeline:
         * far beyond transient codec buffering (the reader's bounded
         * first-frame wait absorbs cold-start latency inside the first
         * block, and each later block already retries up to 16 dequeue
         * rounds), yet well under one 2 s export window (47 blocks) — the
         * window in which the silent burst export ran.
         */
        const val STARVED_ZERO_BLOCK_LIMIT = 8
        private const val RING_BYTES_ESTIMATE = 64 * 1024L
    }
}

private val ClipMixEntry.durationUs: Long get() = timelineOutUs - timelineInUs

/**
 * Seeds the preview/export resampler from MediaExtractor's KEY_SAMPLE_RATE before
 * the first decoded block; MediaCodec.INFO_OUTPUT_FORMAT_CHANGED still refreshes it.
 */
internal fun seedSourceSampleRate(extractorFormatRate: Int?): Int = extractorFormatRate?.takeIf { it > 0 } ?: 48_000

private const val MEDIA_CLIP_BLOCK_READER_TAG = "KinetixAudioReader"
private const val AUDIO_DIAG_TAG = "KinetixAudioDiag"

/**
 * Points [extractor] at [sourcePath], resolving SAF `content://` URIs through
 * [context] when available. Returns the opened [android.content.res.AssetFileDescriptor]
 * (caller closes it strictly after releasing the extractor) or null.
 * Pipe-backed providers report [android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH]
 * (< 0): setDataSource(fd) is used instead of an invalid (offset, length) range.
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
            if (afd.length >= 0L) {
                extractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            } else {
                extractor.setDataSource(afd.fileDescriptor)
            }
            return afd
        }
        extractor.setDataSource(context, uri, null)
        return null
    }
    extractor.setDataSource(sourcePath)
    return null
}

/**
 * Android [ClipBlockReader]: MediaExtractor/MediaCodec forward streaming, or bounded reversed chunks.
 *
 * Deliberately decoupled from the hardware video DecoderPool (DECISION-P0INT-
 * CLOSURE Q2): this reader's software AAC decoder must not consume hardware
 * video decoder slots. The video pool is sized for video alone (Tier-2 = 2
 * slots, Tier-3 = 1); leasing one slot to audio deterministically breaks
 * transitions/overlays that need every video slot at export start. Audio
 * decoders here are ungated — the leak-proof open/close cleanup and cached
 * NO_AUDIO_TRACK / OPEN_FAILED states below are unchanged by that.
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
    private var seededSourceRate: Int = 48_000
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
    private val chunkBuf = FloatArray(DECODED_CHUNK_FLOATS)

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

    override fun seekSourceUs(sourceUs: Long) {
        pendingPosUs = sourceUs.coerceAtLeast(0L)
        reversedCursorUs = sourceUs.coerceAtLeast(0L)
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

    private fun entrySourceRate(): Int = seededSourceRate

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
        val existing = resampler
        if (existing != null) {
            // finish() is a terminal latch (StreamingLinearResampler): only
            // latch it on true output EOS, never on a transient dequeue
            // timeout. Latching it on an empty timeout drain releases the
            // ceil-hold early and trims held frames as if the stream had
            // ended while the codec was merely slow to start.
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
        // Create the resampler only after the decoder exposes the extractor's
        // KEY_SAMPLE_RATE, so the very first block of a 44.1 kHz / 22.05 kHz clip
        // is resampled at the correct rate (never assumed 48 kHz).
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
        // One bounded extended wait for the first frame after a seek (offline
        // only): a cold-start HW codec under export-burst contention can
        // exceed the normal 16-round budget before its first output buffer.
        val useFirstFrameWait = boundedFirstFrameWait && !emittedAnyFrame && !firstFrameWaitConsumed
        if (useFirstFrameWait) firstFrameWaitConsumed = true
        val maxIterations = if (useFirstFrameWait) FIRST_FRAME_WAIT_ITERATIONS else FORWARD_READ_ITERATIONS
        var guard = 0
        while (guard < maxIterations && !outputEosSeen) {
            guard++
            // Persistent inputEosQueued: EOS is queued exactly once. After
            // that this loop only drains codec outputs (bounded by guard),
            // instead of re-feeding/re-queuing EOS on every subsequent call
            // while the codec still holds un-dequeued output buffers — a
            // sequence that can wedge output delivery on real codecs.
            if (!inputEosQueued) {
                val inIndex = dec.dequeueInputBuffer(10_000L)
                if (inIndex >= 0) {
                    val buf = dec.getInputBuffer(inIndex)
                    if (buf != null) {
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0L,
                                android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputEosQueued = true
                        } else {
                            dec.queueInputBuffer(inIndex, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
            }
            val outIndex = dec.dequeueOutputBuffer(info, 10_000L)
            if (outIndex >= 0) {
                val endOfStream = info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val buffer = dec.getOutputBuffer(outIndex)
                if (buffer != null && info.size > 0) {
                    val byteCount = (info.size / 2) * 2
                    val slice =
                        buffer
                            .duplicate()
                            .apply {
                                position(info.offset)
                                limit(info.offset + byteCount)
                            }.slice()
                            .order(java.nio.ByteOrder.nativeOrder())
                    val shorts = ShortArray(byteCount / 2)
                    slice.asShortBuffer().get(shorts)
                    val fmt = dec.outputFormat
                    val rate =
                        runCatching {
                            fmt.getInteger(
                                android.media.MediaFormat.KEY_SAMPLE_RATE,
                            )
                        }.getOrDefault(48_000)
                    val ch = runCatching { fmt.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)
                    if (rate > 0) rs.setSourceSampleRate(rate)
                    val floats = FloatArray(shorts.size) { shorts[it] / 32768f }
                    val stereo =
                        OfflineAudioResampler.toStereo(
                            floats,
                            ch.coerceAtLeast(1),
                            shorts.size / ch.coerceAtLeast(1),
                        )
                    rs.acceptStereo(stereo)
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (endOfStream) outputEosSeen = true
                drained = rs.drain(maxFrames)
                if (drained.isNotEmpty()) break
            } else if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val fmt = dec.outputFormat
                runCatching { rs.setSourceSampleRate(fmt.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)) }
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
        // Bounded ~250 ms chunks walking backward from sourceOutUs.
        val chunkEnd = reversedCursorUs
        if (chunkEnd <= entry.sourceInUs) return 0
        val chunkStart = maxOf(entry.sourceInUs, chunkEnd - REVERSED_CHUNK_US)
        val decoded =
            decodeRangeToStereo48k(entry.sourcePath, chunkStart, chunkEnd - chunkStart, context = context)
                ?: return 0.also { exhausted = true }
        // Reverse stereo frame pairs in place.
        val frames = decoded.size / 2
        for (f in 0 until frames / 2) {
            val a = f * 2
            val b = (frames - 1 - f) * 2
            val tl = decoded[a]
            val tr = decoded[a + 1]
            decoded[a] = decoded[b]
            decoded[a + 1] = decoded[b + 1]
            decoded[b] = tl
            decoded[b + 1] = tr
        }
        reversedCursorUs = chunkStart
        val take = minOf(maxFrames * 2, decoded.size)
        if (take > 0) System.arraycopy(decoded, 0, out, 0, take)
        return take / 2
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
            seededSourceRate =
                seedSourceSampleRate(
                    runCatching { format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) }.getOrNull(),
                )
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
        runCatching {
            dec.stop()
            dec.start()
        }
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
        exhausted = true
    }

    companion object {
        private const val REVERSED_CHUNK_US = 250_000L
        private const val DECODED_CHUNK_FLOATS = 48_000
        private const val FORWARD_READ_ITERATIONS = 16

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
): FloatArray? {
    val file = File(sourcePath)
    if (sourcePath.endsWith(".wav", ignoreCase = true) && file.isFile) {
        return WavFileReader.readRange(file, startUs, durationUs)
    }
    val extractor = android.media.MediaExtractor()
    var decoder: android.media.MediaCodec? = null
    var afd: android.content.res.AssetFileDescriptor? = null
    return try {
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
        if (trackIdx < 0 || format == null) return null
        extractor.selectTrack(trackIdx)
        val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: return null
        var srcRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
        var srcCh = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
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
                    val size = if (buf != null) extractor.readSampleData(buf, 0) else -1
                    if (size < 0 || (durationUs > 0 && extractor.sampleTime >= endUs)) {
                        dec.queueInputBuffer(inIndex, 0, 0, 0L, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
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
                    val byteCount = (info.size / 2) * 2
                    val slice =
                        buffer
                            .duplicate()
                            .apply {
                                position(info.offset)
                                limit(info.offset + byteCount)
                            }.slice()
                            .order(java.nio.ByteOrder.nativeOrder())
                    val shorts = ShortArray(byteCount / 2)
                    slice.asShortBuffer().get(shorts)
                    val floats = FloatArray(shorts.size) { shorts[it] / 32768f }
                    val stereo = OfflineAudioResampler.toStereo(floats, srcCh, shorts.size / srcCh)
                    for (v in stereo) collected.add(v)
                }
                dec.releaseOutputBuffer(outIndex, false)
                if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            } else if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val fmt = dec.outputFormat
                srcRate =
                    runCatching { fmt.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(srcRate)
                srcCh = runCatching { fmt.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(srcCh)
            }
        }
        val stereo = collected.toFloatArray()
        if (srcRate == 48_000) stereo else OfflineAudioResampler.resample(stereo, srcRate, 2, 48_000)
    } catch (throwable: Throwable) {
        runCatching {
            Log.w(MEDIA_CLIP_BLOCK_READER_TAG, "decodeRange failed path=$sourcePath startUs=$startUs", throwable)
        }
        null
    } finally {
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        runCatching { extractor.release() }
        runCatching { afd?.close() }
    }
}

/** Minimal 16-bit PCM WAV range reader (TASK-009A extracted stems feed A* tracks). */
object WavFileReader {
    fun readRange(
        file: File,
        startUs: Long,
        durationUs: Long,
    ): FloatArray? {
        val fis = file.inputStream()
        fis.use { input ->
            val header = ByteArray(44)
            if (input.read(header) < 44) return null
            val mark = String(header, 0, 4, Charsets.US_ASCII)
            if (mark != "RIFF") return null
            val channels = (header[22].toInt() and 0xFF) or ((header[23].toInt() and 0xFF) shl 8)
            val rate =
                (header[24].toInt() and 0xFF) or ((header[25].toInt() and 0xFF) shl 8) or
                    ((header[26].toInt() and 0xFF) shl 16) or ((header[27].toInt() and 0xFF) shl 24)
            if (channels <= 0 || rate <= 0) return null
            var skipFrames = (startUs * rate / 1_000_000L).coerceAtLeast(0L)
            var toSkip = skipFrames * channels * 2L
            while (toSkip > 0) {
                val skipped = input.skip(toSkip)
                if (skipped <= 0) break
                toSkip -= skipped
            }
            val wantFrames = if (durationUs > 0) (durationUs * 48_000L / 1_000_000L).toInt() else 48_000
            val raw = ByteArray(wantFrames.coerceAtMost(48_000 * 2) * channels * 2)
            var read = 0
            while (read < raw.size) {
                val n = input.read(raw, read, raw.size - read)
                if (n < 0) break
                read += n
            }
            if (read < 4) return FloatArray(0)
            val totalShorts = read / 2
            val floats =
                FloatArray(totalShorts) { i ->
                    val lo = raw[i * 2].toInt() and 0xFF
                    val hi = raw[i * 2 + 1].toInt()
                    ((hi shl 8) or lo).toShort() / 32768f
                }
            val srcFrames = totalShorts / channels
            val stereo = OfflineAudioResampler.toStereo(floats, channels, srcFrames)
            return if (rate == 48_000) stereo else OfflineAudioResampler.resample(stereo, rate, 2, 48_000)
        }
    }
}
