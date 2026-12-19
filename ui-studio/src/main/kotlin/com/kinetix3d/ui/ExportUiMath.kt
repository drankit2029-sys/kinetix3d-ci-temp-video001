/*
 * Kinetix3D Studio — :ui-studio
 * Pure-JVM export UI math: file-size estimation, human formatting, ETA and
 * the Tier-3 (2 GB RAM) vs 8 GB safe resolution/FPS/bitrate recommender.
 *
 * Zero android.* imports so every function is unit-testable on the JVM.
 */

package com.kinetix3d.ui

import com.kinetix3d.ui.theme.studioTimecodeStyle
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Memory tier used to pick safe export caps. */
enum class ExportDeviceTier {
    /** ~2 GB RAM phone: half-res preview, 720p30 export ceiling. */
    TIER_3_2GB,

    /** 8 GB phone: full-resolution export ceiling. */
    TIER_1_8GB,
}

/** Safe export ceiling recommended for a device tier. */
data class ExportCap(
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
    val maxBitRate: Int,
)

/** Resolution preset shown by the export configurator. */
data class ExportResolutionPreset(
    val label: String,
    val width: Int,
    val height: Int,
)

/** 720p / 1080p / 4K segmented-bar presets. */
val ExportResolutionPresets: List<ExportResolutionPreset> =
    listOf(
        ExportResolutionPreset("720p", 1280, 720),
        ExportResolutionPreset("1080p", 1920, 1080),
        ExportResolutionPreset("4K", 3840, 2160),
    )

/** 24 / 30 / 60 fps segmented-bar presets. */
val ExportFpsPresets: List<Int> = listOf(24, 30, 60)

/** Tier-3 720p30 ceiling. */
const val TIER3_MAX_WIDTH = 1280

/** Tier-3 720p30 ceiling. */
const val TIER3_MAX_HEIGHT = 720

/** Tier-3 export fps ceiling. */
const val TIER3_MAX_FPS = 30

/** Tier-3 export bitrate ceiling (6 Mbps). */
const val TIER3_MAX_BIT_RATE = 6_000_000

/** 8 GB phone 4K60 ceiling. */
const val TIER1_MAX_WIDTH = 3840

/** 8 GB phone 4K60 ceiling. */
const val TIER1_MAX_HEIGHT = 2160

/** 8 GB phone export fps ceiling. */
const val TIER1_MAX_FPS = 60

/** 8 GB phone export bitrate ceiling (60 Mbps). */
const val TIER1_MAX_BIT_RATE = 60_000_000

/** GIF exporter is bounded to 720p / 24 fps regardless of device tier. */
const val GIF_MAX_WIDTH = 1280

/** GIF exporter is bounded to 720p / 24 fps regardless of device tier. */
const val GIF_MAX_HEIGHT = 720

/** GIF exporter frame-rate ceiling. */
const val GIF_MAX_FPS = 24

/** Assumed compressed PNG bytes per pixel (lossless, flat UI-ish frames). */
const val PNG_BYTES_PER_PIXEL = 0.5

/** Assumed compressed WebP bytes per pixel. */
const val WEBP_BYTES_PER_PIXEL = 0.15

/** Assumed GIF89a bytes per pixel (256-color palette). */
const val GIF_BYTES_PER_PIXEL = 0.08

/** Fallback WAV bitrate: 44.1 kHz / 16-bit / stereo, when the caller passes 0. */
const val DEFAULT_WAV_BIT_RATE = 1_411_200

/** WAV_STEM rate: 48 kHz / 16-bit / stereo = 48_000 * 2 * 16 bps (TASK-P0D §3.5). */
const val WAV_48K_STEREO_16BIT_RATE = 1_536_000L

/** Aspect-aware even-aligned 720p / 1080p / 4K presets (TASK-P0D §3.3). */
fun exportResolutionPresetsFor(aspect: CanvasAspectPreset): List<ExportResolutionPreset> =
    when (aspect) {
        CanvasAspectPreset.RATIO_16_9 -> {
            listOf(
                ExportResolutionPreset("720p", 1280, 720),
                ExportResolutionPreset("1080p", 1920, 1080),
                ExportResolutionPreset("4K", 3840, 2160),
            )
        }

        CanvasAspectPreset.RATIO_9_16 -> {
            listOf(
                ExportResolutionPreset("720p", 720, 1280),
                ExportResolutionPreset("1080p", 1080, 1920),
                ExportResolutionPreset("4K", 2160, 3840),
            )
        }

        CanvasAspectPreset.RATIO_1_1 -> {
            listOf(
                ExportResolutionPreset("720p", 720, 720),
                ExportResolutionPreset("1080p", 1080, 1080),
                ExportResolutionPreset("4K", 2160, 2160),
            )
        }

        CanvasAspectPreset.RATIO_4_5 -> {
            listOf(
                ExportResolutionPreset("720p", 720, 900),
                ExportResolutionPreset("1080p", 1080, 1350),
                ExportResolutionPreset("4K", 2160, 2700),
            )
        }
    }

/** StatFs-style free-space guard: estimate + 25% headroom + 50 MB floor (TASK-P0D §3.5). */
fun hasEnoughExportSpace(
    availableBytes: Long,
    estimatedBytes: Long,
): Boolean = availableBytes >= (estimatedBytes * 1.25).toLong() + 50_000_000L

/** True for container formats that carry a video track. */
val ExportFormat.isVideoFormat: Boolean
    get() = this == ExportFormat.MP4_H264 || this == ExportFormat.MP4_HEVC || this == ExportFormat.MP4_AV1

/** True for still-image sequence formats. */
val ExportFormat.isImageSequence: Boolean
    get() = this == ExportFormat.IMAGE_SEQUENCE_PNG || this == ExportFormat.IMAGE_SEQUENCE_WEBP

/** True for audio-only deliverables. */
val ExportFormat.isAudioOnly: Boolean
    get() = this == ExportFormat.WAV_STEM

/** True when the container can carry an audio stream. */
val ExportFormat.supportsAudio: Boolean
    get() = isVideoFormat || this == ExportFormat.WAV_STEM

/** Short Obsidian-style label for segmented bars. */
fun exportFormatLabel(format: ExportFormat): String =
    when (format) {
        ExportFormat.MP4_H264 -> "MP4 · H.264"
        ExportFormat.MP4_HEVC -> "MP4 · HEVC"
        ExportFormat.MP4_AV1 -> "MP4 · AV1"
        ExportFormat.IMAGE_SEQUENCE_PNG -> "PNG Seq"
        ExportFormat.IMAGE_SEQUENCE_WEBP -> "WebP Seq"
        ExportFormat.GIF -> "GIF"
        ExportFormat.WAV_STEM -> "WAV Stem"
    }

/** Default container/file extension (no dot). */
fun exportFormatExtension(format: ExportFormat): String =
    when (format) {
        ExportFormat.MP4_H264, ExportFormat.MP4_HEVC, ExportFormat.MP4_AV1 -> "mp4"
        ExportFormat.IMAGE_SEQUENCE_PNG -> "png"
        ExportFormat.IMAGE_SEQUENCE_WEBP -> "webp"
        ExportFormat.GIF -> "gif"
        ExportFormat.WAV_STEM -> "wav"
    }

/** Total frames for [durationUs] at [fps]. */
fun estimateFrameCount(
    durationUs: Long,
    fps: Double,
): Int {
    if (durationUs <= 0L || !fps.isFinite() || fps <= 0.0) return 0
    return ceil(durationUs / 1_000_000.0 * fps).toInt().coerceAtLeast(0)
}

/**
 * Estimated output size in bytes.
 *
 * - MP4 containers: `(videoBitRate + audioBitRate) * duration / 8`.
 * - PNG / WebP sequences and GIF: per-frame `width * height * bytesPerPixel`.
 * - WAV stem: uncompressed audio (44.1 kHz/16-bit stereo when [audioBitRate] <= 0).
 *
 * Non-positive duration, bitrate or dimensions clamp to a 0-byte floor.
 */
@Suppress("LongParameterList")
fun estimateFileSizeBytes(
    durationUs: Long,
    videoBitRate: Int,
    audioBitRate: Int,
    format: ExportFormat,
    width: Int,
    height: Int,
    fps: Double,
): Long {
    if (durationUs <= 0L) return 0L
    val safeWidth = width.coerceAtLeast(0)
    val safeHeight = height.coerceAtLeast(0)
    val pixels = safeWidth.toLong() * safeHeight.toLong()
    return when {
        format.isVideoFormat -> {
            val totalBitRate = videoBitRate.coerceAtLeast(0).toLong() + audioBitRate.coerceAtLeast(0).toLong()
            if (totalBitRate == 0L) 0L else totalBitRate * durationUs / 8_000_000L
        }

        format.isImageSequence -> {
            val bytesPerPixel =
                if (format ==
                    ExportFormat.IMAGE_SEQUENCE_PNG
                ) {
                    PNG_BYTES_PER_PIXEL
                } else {
                    WEBP_BYTES_PER_PIXEL
                }
            val frames = estimateFrameCount(durationUs, fps).coerceAtLeast(1)
            (pixels * frames * bytesPerPixel).roundToLong()
        }

        format == ExportFormat.GIF -> {
            val frames = estimateFrameCount(durationUs, fps).coerceAtLeast(1)
            (pixels * frames * GIF_BYTES_PER_PIXEL).roundToLong()
        }

        else -> {
            // WAV_STEM is always 48 kHz stereo 16-bit (TASK-P0D §3.5).
            WAV_48K_STEREO_16BIT_RATE * durationUs / 8_000_000L
        }
    }
}

/**
 * Human-readable byte count using binary units:
 * `512 B`, `1.5 KB`, `11.9 MB`, `1.25 GB`. Negative values clamp to `0 B`.
 */
fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

/**
 * `m:ss` / `h:mm:ss` ETA, or `--:--` when unknown/negative.
 * Rendered by [studioTimecodeStyle()] (tabular `tnum`).
 */
fun formatEta(etaSeconds: Int?): String {
    if (etaSeconds == null || etaSeconds < 0) return "--:--"
    val total = etaSeconds
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

/** Maps total RAM to the export tier (Tier-3 below 4 GB). */
fun exportDeviceTier(ramMb: Int): ExportDeviceTier =
    if (ramMb < 4_096) ExportDeviceTier.TIER_3_2GB else ExportDeviceTier.TIER_1_8GB

/**
 * Recommended safe export ceiling for [ramMb], clamped to the requested
 * resolution / FPS / bitrate. GIF stays 720p24 on every tier; audio-only
 * stems carry no video dimensions.
 */
@Suppress("LongParameterList")
fun recommendSafeExportCap(
    ramMb: Int,
    requestedWidth: Int = 1920,
    requestedHeight: Int = 1080,
    requestedFps: Int = 30,
    requestedBitRate: Int = 12_000_000,
    format: ExportFormat = ExportFormat.MP4_H264,
): ExportCap {
    val tier = exportDeviceTier(ramMb)
    val tierCap =
        if (tier == ExportDeviceTier.TIER_3_2GB) {
            ExportCap(TIER3_MAX_WIDTH, TIER3_MAX_HEIGHT, TIER3_MAX_FPS, TIER3_MAX_BIT_RATE)
        } else {
            ExportCap(TIER1_MAX_WIDTH, TIER1_MAX_HEIGHT, TIER1_MAX_FPS, TIER1_MAX_BIT_RATE)
        }
    if (format.isAudioOnly) {
        return ExportCap(0, 0, requestedFps.coerceAtLeast(1), requestedBitRate.coerceAtLeast(0))
    }
    val formatCap =
        if (format == ExportFormat.GIF) {
            ExportCap(
                minOf(tierCap.maxWidth, GIF_MAX_WIDTH),
                minOf(tierCap.maxHeight, GIF_MAX_HEIGHT),
                minOf(tierCap.maxFps, GIF_MAX_FPS),
                tierCap.maxBitRate,
            )
        } else {
            tierCap
        }
    val (width, height) =
        fitWithinBounds(
            requestedWidth.coerceAtLeast(2),
            requestedHeight.coerceAtLeast(2),
            formatCap.maxWidth,
            formatCap.maxHeight,
        )
    return ExportCap(
        maxWidth = width,
        maxHeight = height,
        maxFps = minOf(requestedFps.coerceAtLeast(1), formatCap.maxFps),
        maxBitRate = minOf(requestedBitRate.coerceAtLeast(0), formatCap.maxBitRate),
    )
}

/**
 * Fits [width] x [height] inside [maxWidth] x [maxHeight] preserving aspect
 * ratio, rounded to even dimensions (encoder alignment) and never below 2x2.
 */
fun fitWithinBounds(
    width: Int,
    height: Int,
    maxWidth: Int,
    maxHeight: Int,
): Pair<Int, Int> {
    val safeWidth = width.coerceAtLeast(2)
    val safeHeight = height.coerceAtLeast(2)
    val capWidth = maxWidth.coerceAtLeast(2)
    val capHeight = maxHeight.coerceAtLeast(2)
    if (safeWidth <= capWidth && safeHeight <= capHeight) {
        return evenDimension(safeWidth) to evenDimension(safeHeight)
    }
    val scale = minOf(capWidth.toDouble() / safeWidth, capHeight.toDouble() / safeHeight)
    val scaledWidth = evenDimension((safeWidth * scale).roundToInt())
    val scaledHeight = evenDimension((safeHeight * scale).roundToInt())
    return scaledWidth to scaledHeight
}

private fun evenDimension(value: Int): Int {
    val clamped = value.coerceIn(2, Int.MAX_VALUE - 1)
    return if (clamped % 2 == 0) clamped else clamped - 1
}

/**
 * TASK-048 §4.1: one-tap delivery preset for the Export Studio quick chips.
 * Indices line up with the sheet's segmented bars: category (Video),
 * sub-format (H.264/H.265), aspect-aware resolution, fps and rate control.
 */
enum class ExportDeliveryPreset(
    val label: String,
    val categoryIndex: Int,
    val subFormatIndex: Int,
    val resolutionIndex: Int,
    val fpsIndex: Int,
    val rateControlIndex: Int,
    val bitRateMbps: Float,
) {
    REELS_SHORTS("Reels / Shorts", 0, 0, 1, 1, 0, 12f),
    YOUTUBE_1080P60("1080p60", 0, 0, 1, 2, 0, 18f),
    MASTER_4K("4K Master", 0, 1, 2, 1, 0, 35f),
    COMPACT_SHARE("Compact", 0, 0, 0, 1, 1, 6f),
}

/** A delivery preset resolved against the current aspect ratio and device tier. */
data class ResolvedExportDeliveryPreset(
    val preset: ExportDeliveryPreset,
    val categoryIndex: Int,
    val subFormatIndex: Int,
    val resolutionIndex: Int,
    val fpsIndex: Int,
    val rateControlIndex: Int,
    val bitRateMbps: Float,
    val width: Int,
    val height: Int,
    val fps: Int,
)

/**
 * TASK-048 §4.1: resolves [preset] for [aspectPreset], clamping to the Tier-3
 * 720p30/6 Mbps ceiling ONLY when the device is Tier-3 AND low-RAM mode is on.
 * `isTier3` alone keeps the selected quality (the sheet already flags the risk).
 */
fun resolveExportDeliveryPreset(
    preset: ExportDeliveryPreset,
    aspectPreset: CanvasAspectPreset,
    isTier3: Boolean,
    lowRamMode: Boolean,
): ResolvedExportDeliveryPreset {
    val resolutions = exportResolutionPresetsFor(aspectPreset)
    var resolutionIndex = preset.resolutionIndex.coerceIn(0, resolutions.lastIndex)
    var fpsIndex = preset.fpsIndex.coerceIn(0, ExportFpsPresets.lastIndex)
    var bitRateMbps = preset.bitRateMbps
    if (isTier3 && lowRamMode) {
        val requested = resolutions[resolutionIndex]
        val cap =
            recommendSafeExportCap(
                ramMb = 2_048,
                requestedWidth = requested.width,
                requestedHeight = requested.height,
                requestedFps = ExportFpsPresets[fpsIndex],
                requestedBitRate = (bitRateMbps * 1_000_000f).roundToInt(),
            )
        // Largest preset that still fits the Tier-3 cap (720p), then fps and Mbps.
        resolutionIndex =
            resolutions.indexOfLast { it.width <= cap.maxWidth && it.height <= cap.maxHeight }.coerceAtLeast(0)
        fpsIndex = ExportFpsPresets.indexOfLast { it <= cap.maxFps }.coerceAtLeast(0)
        bitRateMbps = minOf(bitRateMbps, cap.maxBitRate / 1_000_000f)
    }
    val resolved = resolutions[resolutionIndex]
    return ResolvedExportDeliveryPreset(
        preset = preset,
        categoryIndex = preset.categoryIndex,
        subFormatIndex = preset.subFormatIndex,
        resolutionIndex = resolutionIndex,
        fpsIndex = fpsIndex,
        rateControlIndex = preset.rateControlIndex,
        bitRateMbps = bitRateMbps,
        width = resolved.width,
        height = resolved.height,
        fps = ExportFpsPresets[fpsIndex],
    )
}
