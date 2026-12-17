/*
 * Kinetix3D Studio — engine-render
 * Phase 6B export codec selection. NewApi-Safe for minSdk = 26.
 *
 * Probes H.264 (`video/avc`), HEVC (`video/hevc`), and AV1 (string literal
 * `"video/av01"` — NEVER `MediaFormat.MIMETYPE_VIDEO_AV1`, which is API 29 and
 * trips Android Lint NewApi on minSdk 26). Bitrate/profile/rate-control ladder
 * (VBR / CBR / CRF) plus a Tier-3 (2 GB RAM) vs 8 GB phone resolution/FPS
 * ceiling. Pure policy is separated from Android probing so it is JVM-testable.
 */

package com.kinetix3d.render.export

import com.kinetix3d.model.DeviceCapabilityProfile
import com.kinetix3d.model.HardwareTier

/** Supported export video codecs. [mimeType] is the Android `video/...` MIME. */
enum class ExportVideoCodec(
    val mimeType: String,
) {
    /** H.264 / AVC baseline-compatible. Always present on minSdk 26. */
    H264("video/avc"),

    /** H.265 / HEVC. */
    HEVC("video/hevc"),

    /** AV1. String literal `"video/av01"` — NOT `MediaFormat.MIMETYPE_VIDEO_AV1`. */
    AV1("video/av01"),
    ;

    companion object {
        /** `video/av01` literal (API-29 constant deliberately avoided). */
        const val AV1_MIME: String = "video/av01"

        fun fromMime(mime: String): ExportVideoCodec? = entries.firstOrNull { it.mimeType == mime }
    }
}

/** Rate-control mode for the encoder. CRF maps to Android CQ when available. */
enum class RateControlMode {
    /** Variable bitrate. */
    VBR,

    /** Constant bitrate. */
    CBR,

    /** Constant quality / constant rate factor (CRF). */
    CRF,
    ;

    /** Android `MediaCodecInfo.EncoderCapabilities` bitrate-mode int, or -1. */
    val androidBitrateMode: Int
        get() =
            when (this) {
                VBR -> BITRATE_MODE_VBR
                CBR -> BITRATE_MODE_CBR
                CRF -> BITRATE_MODE_CQ
            }

    companion object {
        // Platform ints as literals: BITRATE_MODE_VBR/CBR are API 21, CQ is API 28.
        const val BITRATE_MODE_CQ: Int = 0
        const val BITRATE_MODE_VBR: Int = 1
        const val BITRATE_MODE_CBR: Int = 2
    }
}

/** One rung of the bitrate/profile/rate-control ladder. */
data class CodecProfileRung(
    val rateControl: RateControlMode,
    val profile: Int,
    val level: Int,
    val bitrateScale: Double,
    val label: String,
)

/** Requested export parameters. */
data class ExportCodecRequest(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val sourceFps: Double,
    val profile: DeviceCapabilityProfile,
    val targetBitrate: Int = 12_000_000,
    val preferredCodec: ExportVideoCodec? = null,
    val allowHevc: Boolean = true,
    val allowAv1: Boolean = true,
    val crfQuality: Int = DEFAULT_CRF_QUALITY,
) {
    companion object {
        const val DEFAULT_CRF_QUALITY: Int = 23
    }
}

/** A selected, device-supported codec configuration. */
data class ExportCodecChoice(
    val codec: ExportVideoCodec,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fps: Double,
    val bitrate: Int,
    val profile: Int,
    val level: Int,
    val rateControl: RateControlMode,
    val crfQuality: Int,
    val tier: HardwareTier,
    /** Human-readable ladder rung label. */
    val rungLabel: String,
    /** Original-source resolution preserved (never downscaled to a proxy). */
    val originalSourceResolution: Boolean,
)

/** Device encoder capability probe. Android impl uses `MediaCodecList`. */
fun interface EncoderProbe {
    fun isSupported(
        mimeType: String,
        width: Int,
        height: Int,
        fps: Double,
        bitrate: Int,
        profile: Int,
        rateControl: RateControlMode,
    ): Boolean
}

/** Resolution/FPS ceiling derived from hardware tier + RAM class. */
data class ResolutionCeiling(
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Double,
    val maxBitrate: Int,
)

object ExportCodecSelector {
    /** MediaCodec profile constants (literals; several are API 29+). */
    object Profiles {
        // H.264 (AVC)
        const val AVC_BASELINE: Int = 1
        const val AVC_MAIN: Int = 2
        const val AVC_HIGH: Int = 8

        // HEVC
        const val HEVC_MAIN: Int = 1
        const val HEVC_MAIN_10: Int = 2

        // AV1 (API 29 constants as literals)
        const val AV1_MAIN_8: Int = 1
        const val AV1_MAIN_10: Int = 2

        // Levels (conservative)
        const val LEVEL_UNSPECIFIED: Int = -1
    }

    /** Low-RAM threshold (MB); Tier-3 phones report 192. */
    const val LOW_RAM_MEMORY_CLASS_MB: Int = 192

    /** Tier-3 (2 GB RAM) conservative output ceiling. */
    const val TIER3_MAX_WIDTH: Int = 1280
    const val TIER3_MAX_HEIGHT: Int = 720
    const val TIER3_MAX_FPS: Double = 30.0
    const val TIER3_MAX_BITRATE: Int = 8_000_000

    /** 8 GB phone ceiling. */
    const val HIGH_RAM_MAX_WIDTH: Int = 3840
    const val HIGH_RAM_MAX_HEIGHT: Int = 2160
    const val HIGH_RAM_MAX_FPS: Double = 60.0
    const val HIGH_RAM_MAX_BITRATE: Int = 40_000_000

    /**
     * Resolution/FPS/bitrate ceiling. Tier-3 + low `largeMemoryClassMb`
     * (2 GB phones report ~192) is clamped hard; 8 GB phones get the full
     * ceiling. `profile.safeVramBudgetMb` also informs the bitrate cap.
     */
    fun resolutionCeiling(profile: DeviceCapabilityProfile): ResolutionCeiling {
        val lowRam = profile.largeMemoryClassMb in 1 until LOW_RAM_MEMORY_CLASS_MB
        val tier3 = profile.tier == HardwareTier.TIER_3
        return if (tier3 || lowRam) {
            ResolutionCeiling(
                maxWidth = TIER3_MAX_WIDTH,
                maxHeight = TIER3_MAX_HEIGHT,
                maxFps = TIER3_MAX_FPS,
                maxBitrate = TIER3_MAX_BITRATE,
            )
        } else {
            ResolutionCeiling(
                maxWidth = HIGH_RAM_MAX_WIDTH,
                maxHeight = HIGH_RAM_MAX_HEIGHT,
                maxFps = HIGH_RAM_MAX_FPS,
                maxBitrate = HIGH_RAM_MAX_BITRATE,
            )
        }
    }

    /**
     * Ordered bitrate/profile/rate-control ladder. Tries highest quality first;
     * [select] walks down until [EncoderProbe] accepts. CRF rung needs no fixed
     * bitrate. Bitrate scaling applies to [ExportCodecRequest.targetBitrate].
     */
    fun ladder(
        codec: ExportVideoCodec,
        crfQuality: Int = ExportCodecRequest.DEFAULT_CRF_QUALITY,
    ): List<CodecProfileRung> {
        val profiles =
            when (codec) {
                ExportVideoCodec.H264 -> listOf(Profiles.AVC_HIGH, Profiles.AVC_MAIN, Profiles.AVC_BASELINE)
                ExportVideoCodec.HEVC -> listOf(Profiles.HEVC_MAIN_10, Profiles.HEVC_MAIN)
                ExportVideoCodec.AV1 -> listOf(Profiles.AV1_MAIN_10, Profiles.AV1_MAIN_8)
            }
        val rungs = ArrayList<CodecProfileRung>()
        // CRF first (constant quality), then CBR, then VBR for each profile.
        profiles.forEach { profile ->
            rungs.add(CodecProfileRung(RateControlMode.CRF, profile, Profiles.LEVEL_UNSPECIFIED, 1.0, "crf/$profile"))
            rungs.add(CodecProfileRung(RateControlMode.CBR, profile, Profiles.LEVEL_UNSPECIFIED, 1.0, "cbr/$profile"))
            rungs.add(CodecProfileRung(RateControlMode.VBR, profile, Profiles.LEVEL_UNSPECIFIED, 1.0, "vbr/$profile"))
        }
        // Final safe VBR rung at reduced bitrate on the most-compatible profile.
        val safeProfile =
            when (codec) {
                ExportVideoCodec.H264 -> Profiles.AVC_BASELINE
                ExportVideoCodec.HEVC -> Profiles.HEVC_MAIN
                ExportVideoCodec.AV1 -> Profiles.AV1_MAIN_8
            }
        rungs.add(
            CodecProfileRung(
                RateControlMode.VBR,
                safeProfile,
                Profiles.LEVEL_UNSPECIFIED,
                0.5,
                "vbr-safe/$safeProfile",
            ),
        )
        return rungs
    }

    /** Codec preference order honoring [ExportCodecRequest]. */
    fun codecOrder(request: ExportCodecRequest): List<ExportVideoCodec> {
        request.preferredCodec?.let { return listOf(it) }
        val order = ArrayList<ExportVideoCodec>()
        // H.264 always first for maximum compatibility, then HEVC, then AV1.
        order.add(ExportVideoCodec.H264)
        if (request.allowHevc) order.add(ExportVideoCodec.HEVC)
        if (request.allowAv1) order.add(ExportVideoCodec.AV1)
        return order
    }

    /** Sanitizes a requested source FPS into `[1.0, maxFps]`, defaulting non-positive/non-finite to 30. */
    private fun sanitizeSourceFps(
        rawFps: Double,
        maxFps: Double,
    ): Double = (if (rawFps.isFinite() && rawFps > 0.0) rawFps else 30.0).coerceIn(1.0, maxFps.coerceAtLeast(1.0))

    /**
     * Pure selection. Returns the first device-supported (codec, profile,
     * rate-control, bitrate) tuple given [probe], clamped to [resolutionCeiling].
     * Falls back to H.264 VBR at reduced bitrate; never upscales source.
     */
    fun select(
        request: ExportCodecRequest,
        probe: EncoderProbe,
    ): ExportCodecChoice {
        val ceiling = resolutionCeiling(request.profile)
        val (width, height) = clampResolution(request.sourceWidth, request.sourceHeight, ceiling)
        val fps = sanitizeSourceFps(request.sourceFps, ceiling.maxFps)
        val originalRes =
            width == request.sourceWidth.coerceAtLeast(1) && height == request.sourceHeight.coerceAtLeast(1)

        val baseBitrate = request.targetBitrate.coerceAtLeast(1).coerceAtMost(ceiling.maxBitrate)

        for (codec in codecOrder(request)) {
            for (rung in ladder(codec, request.crfQuality)) {
                val bitrate =
                    (baseBitrate * rung.bitrateScale)
                        .toInt()
                        .coerceAtLeast(
                            1,
                        ).coerceAtMost(ceiling.maxBitrate)
                if (probe.isSupported(codec.mimeType, width, height, fps, bitrate, rung.profile, rung.rateControl)) {
                    return ExportCodecChoice(
                        codec = codec,
                        mimeType = codec.mimeType,
                        width = width,
                        height = height,
                        fps = fps,
                        bitrate = bitrate,
                        profile = rung.profile,
                        level = rung.level,
                        rateControl = rung.rateControl,
                        crfQuality = request.crfQuality,
                        tier = request.profile.tier,
                        rungLabel = rung.label,
                        originalSourceResolution = originalRes,
                    )
                }
            }
        }

        // Guaranteed fallback: H.264 baseline VBR at half bitrate (device-unverified).
        return ExportCodecChoice(
            codec = ExportVideoCodec.H264,
            mimeType = ExportVideoCodec.H264.mimeType,
            width = width,
            height = height,
            fps = fps,
            bitrate = (baseBitrate / 2).coerceAtLeast(1),
            profile = Profiles.AVC_BASELINE,
            level = Profiles.LEVEL_UNSPECIFIED,
            rateControl = RateControlMode.VBR,
            crfQuality = request.crfQuality,
            tier = request.profile.tier,
            rungLabel = "vbr-fallback/${Profiles.AVC_BASELINE}",
            originalSourceResolution = originalRes,
        )
    }

    /** Clamp [w]×[h] to [ceiling], preserving aspect ratio, aligned to even pixels; never upscale. */
    fun clampResolution(
        w: Int,
        h: Int,
        ceiling: ResolutionCeiling,
    ): Pair<Int, Int> {
        val srcW = w.coerceAtLeast(1)
        val srcH = h.coerceAtLeast(1)
        var outW = srcW
        var outH = srcH
        // Fit inside ceiling box preserving aspect.
        val scale = minOf(1.0, ceiling.maxWidth.toDouble() / srcW, ceiling.maxHeight.toDouble() / srcH)
        outW = (srcW * scale).toInt().coerceAtLeast(1)
        outH = (srcH * scale).toInt().coerceAtLeast(1)
        // Align to even for chroma subsampling.
        outW = (outW / 2 * 2).coerceAtLeast(2)
        outH = (outH / 2 * 2).coerceAtLeast(2)
        return outW to outH
    }
}
