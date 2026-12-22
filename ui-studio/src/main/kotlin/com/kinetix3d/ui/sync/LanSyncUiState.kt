package com.kinetix3d.ui.sync

import androidx.compose.runtime.Immutable
import java.util.Locale

/**
 * TASK-062 WS-2: phases surfaced by the LAN Sync & Delta panel.
 * [label] is the only user-visible name; raw enum names are never rendered.
 */
enum class LanSyncUiPhase(
    val label: String,
) {
    IDLE("Idle"),
    PAIRING("Pairing"),
    OFFER_PENDING("Offer pending"),
    TRANSFERRING("Transferring"),
    COMPLETED("Completed"),
    ERROR("Error"),
}

/** One discovered LAN peer rendered as a radio-selectable chip. */
@Immutable
data class PeerSummary(
    val peerId: String,
    val displayName: String,
    val paired: Boolean,
    val transportLabel: String = "Loopback",
)

/** Compact view of the latest .kproj delta bundle produced by KprojDeltaBundleCodec. */
@Immutable
data class DeltaBundleSummary(
    val projectId: String,
    val baseHashHex: String,
    val targetHashHex: String,
    val fullProjectBytes: Int,
    val deltaWireBytes: Int,
    val changedEntityCount: Int,
    val isNoOp: Boolean,
)

/** Immutable snapshot rendered by LanSyncAndDeltaPanel. */
@Immutable
data class LanSyncUiState(
    val phase: LanSyncUiPhase = LanSyncUiPhase.IDLE,
    val localPeerName: String = "This Device",
    val pairingCode: String = "",
    val peers: List<PeerSummary> = emptyList(),
    val activePeerId: String? = null,
    val deltaSummary: DeltaBundleSummary? = null,
    val chunksCompleted: Int = 0,
    val totalChunks: Int = 0,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val manifestPermissionNote: String = "Transport runs in offline loopback mode until LAN permissions are approved.",
) {
    /** Completed fraction of the active chunked transfer, clamped to 0..1. */
    val transferFraction: Float
        get() =
            if (totalChunks <= 0) {
                0f
            } else {
                (chunksCompleted.toFloat() / totalChunks.toFloat()).coerceIn(0f, 1f)
            }

    /** Currently selected peer, or null when [activePeerId] is unset or stale. */
    val activePeer: PeerSummary?
        get() = peers.firstOrNull { it.peerId == activePeerId }

    /** True only when a paired peer is selected, a non no-op delta exists and no transfer is running. */
    val canSendDelta: Boolean
        get() =
            activePeer?.paired == true &&
                deltaSummary != null &&
                !deltaSummary.isNoOp &&
                phase != LanSyncUiPhase.TRANSFERRING
}

/** Lowercase short hash for dense rows; em dash when the source hash is blank. */
fun formatShortHash(
    hashHex: String,
    prefixChars: Int = 8,
): String {
    val trimmed = hashHex.trim()
    if (trimmed.isEmpty()) return "—"
    return trimmed.take(prefixChars.coerceAtLeast(0)).lowercase()
}

/** Deterministic binary byte size: "0 B", "N B", "X.X KB" or "X.X MB" (negatives clamp to 0 B). */
fun formatByteSize(bytes: Int): String {
    val clamped = bytes.coerceAtLeast(0)
    return when {
        clamped < 1024 -> "$clamped B"
        clamped < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", clamped / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", clamped / (1024.0 * 1024.0))
    }
}

/** Integer wire-size reduction, computed in Long math so huge projects never overflow Int32. */
fun deltaReductionPercent(
    fullBytes: Int,
    deltaBytes: Int,
): Int =
    if (fullBytes <= 0) {
        0
    } else {
        (((fullBytes.toLong() - deltaBytes.toLong()) * 100L) / fullBytes.toLong())
            .toInt()
            .coerceIn(0, 100)
    }

/** Keeps ASCII digits only and caps the pairing code at six characters. */
fun sanitizePairingCodeInput(raw: String): String = raw.filter { it in '0'..'9' }.take(6)
