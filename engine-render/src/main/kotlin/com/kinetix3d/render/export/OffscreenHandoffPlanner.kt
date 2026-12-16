/*
 * Kinetix3D Studio — engine-render
 * Pure-JVM dispatch planner for the offscreen (GIF / image-sequence) read path.
 * Decides between dual-slot compositing, sequential Tier-3 handoff and
 * fail-loud exhaustion instead of silently falling back to a single pass.
 */

@file:Suppress("ktlint:standard:filename")

package com.kinetix3d.render.export

/** Selected read path for one offscreen frame. */
internal enum class OffscreenReadPath {
    FBO_EXHAUSTED_FAIL,
    TIER3_ALPHA_OVERLAY_UNSUPPORTED,
    TIER3_TRANSITION_SEQUENTIAL,
    DUAL_SLOT_TRANSITION,
    TIER3_OVERLAY_SEQUENTIAL,
    DUAL_SLOT_OVERLAY,
    SINGLE_PASS,
}

/**
 * Plans how [OffscreenDagFrameReader] reads one frame.
 *
 * [hasAuxiliaryFbos] is false when the two compositing FBOs could not be
 * acquired; a transition or a Tier-3 overlay then fails loudly instead of
 * rendering a wrong single-pass frame. A non-opaque export with an overlay on
 * Tier-3 is rejected up front: [com.kinetix3d.render.CompositeKernel]'s 2D
 * fragment shader always writes alpha 1.0.
 */
internal fun planOffscreenReadPath(
    hasTransitionPair: Boolean,
    hasOverlay: Boolean,
    maxActiveDecoders: Int,
    hasAuxiliaryFbos: Boolean,
    isOpaqueExport: Boolean = true,
): OffscreenReadPath {
    if (!isOpaqueExport && !hasTransitionPair && hasOverlay && maxActiveDecoders <= 1) {
        return OffscreenReadPath.TIER3_ALPHA_OVERLAY_UNSUPPORTED
    }
    if ((hasTransitionPair || (hasOverlay && maxActiveDecoders <= 1)) && !hasAuxiliaryFbos) {
        return OffscreenReadPath.FBO_EXHAUSTED_FAIL
    }
    if (hasTransitionPair) {
        return if (maxActiveDecoders <= 1) {
            OffscreenReadPath.TIER3_TRANSITION_SEQUENTIAL
        } else {
            OffscreenReadPath.DUAL_SLOT_TRANSITION
        }
    }
    if (hasOverlay) {
        return if (maxActiveDecoders <= 1) {
            OffscreenReadPath.TIER3_OVERLAY_SEQUENTIAL
        } else {
            OffscreenReadPath.DUAL_SLOT_OVERLAY
        }
    }
    return OffscreenReadPath.SINGLE_PASS
}
