/*
 * Kinetix3D Studio — core-model
 * Pure-JVM Text2D authoring: deterministic TextSource <-> kinetix.text2d node
 * inputs serialization, non-overlapping text-clip creation on an overlay video
 * track, and atomic TextSource + node-input synchronization.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import java.util.Base64

object TextClipHelper {
    const val TEXT_SOURCE_INPUT_KEY: String = "textSource"
    const val TEXT_INPUT_KEY: String = "text"
    const val TEXT2D_SCHEMA_ID: String = "kinetix.text2d"

    private fun Color4f.isFinite(): Boolean = r.isFinite() && g.isFinite() && b.isFinite() && a.isFinite()

    private fun Vec2.isFinite(): Boolean = x.isFinite() && y.isFinite()

    private fun b64(raw: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))

    private fun unb64(raw: String): String =
        try {
            String(Base64.getUrlDecoder().decode(raw), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }

    private fun colorCsv(c: Color4f): String = "${c.r},${c.g},${c.b},${c.a}"

    fun encodeTextSourceToInputs(source: TextSource): Map<String, NodeInput.Literal> {
        val encoded =
            listOf(
                "v1",
                b64(source.text),
                b64(source.fontAssetId.orEmpty()),
                source.alignment.name,
                source.fontSizeSp.toString(),
                b64(source.fontFamily),
                if (source.bold) "1" else "0",
                if (source.italic) "1" else "0",
                source.letterSpacingEm.toString(),
                source.lineHeightMultiplier.toString(),
                colorCsv(source.fillColor),
                colorCsv(source.strokeColor),
                source.strokeWidthPx.toString(),
                colorCsv(source.shadowColor),
                "${source.shadowOffset.x},${source.shadowOffset.y}",
                source.shadowBlurPx.toString(),
                source.backgroundColor?.let { colorCsv(it) } ?: "",
                source.backgroundPaddingPx.toString(),
                source.backgroundCornerRadiusPx.toString(),
                source.rangeMode.name,
                source.rangeStart.toString(),
                source.rangeEnd.toString(),
            ).joinToString("|")
        return mapOf(
            TEXT_INPUT_KEY to NodeInput.Literal(source.text),
            TEXT_SOURCE_INPUT_KEY to NodeInput.Literal(encoded),
        )
    }

    fun decodeTextSourceFromInputs(inputs: Map<String, NodeInput>): TextSource {
        val literalText = (inputs[TEXT_INPUT_KEY] as? NodeInput.Literal)?.value
        val encoded = (inputs[TEXT_SOURCE_INPUT_KEY] as? NodeInput.Literal)?.value
        if (encoded.isNullOrBlank()) {
            return TextSource(text = literalText.orEmpty())
        }
        val parts = encoded.split("|")

        fun at(i: Int): String = parts.getOrNull(i).orEmpty()

        fun f(i: Int): Float = at(i).toFloatOrNull() ?: Float.NaN

        fun color(i: Int): Color4f? {
            val c = at(i).split(",").mapNotNull { it.toFloatOrNull() }
            if (c.size != 4) return null
            return Color4f(c[0], c[1], c[2], c[3])
        }
        val text = unb64(at(1)).ifEmpty { literalText.orEmpty() }
        val fontAssetId = unb64(at(2)).ifEmpty { null }
        val alignment =
            try {
                TextAlignment.valueOf(at(3))
            } catch (e: Exception) {
                TextAlignment.CENTER
            }
        val rawFontSizeSp = f(4)
        val fontFamily = unb64(at(5)).ifEmpty { "sans-serif" }
        val rawLetterSpacing = f(8)
        val rawLineHeight = f(9)
        val rawStrokeWidth = f(12)
        val rawShadowBlur = f(15)
        val rawBgPadding = f(17)
        val rawBgRadius = f(18)
        val rangeMode =
            try {
                TextRangeMode.valueOf(at(19))
            } catch (e: Exception) {
                TextRangeMode.CHARACTER
            }
        val safeStart = f(20).takeIf { it.isFinite() } ?: 0f
        val safeEnd = f(21).takeIf { it.isFinite() } ?: 1f
        val start = safeStart.coerceIn(0f, 1f)
        val end = safeEnd.coerceIn(start, 1f)
        val shadowOffsetParts = at(14).split(",").mapNotNull { it.toFloatOrNull() }
        val shadowOffset =
            if (shadowOffsetParts.size == 2) {
                Vec2(shadowOffsetParts[0], shadowOffsetParts[1])
            } else {
                Vec2.ZERO
            }
        return TextSource(
            text = text,
            fontAssetId = fontAssetId,
            alignment = alignment,
            fontSizeSp = rawFontSizeSp.takeIf { it.isFinite() && it > 0f } ?: 48f,
            fontFamily = fontFamily,
            bold = at(6) == "1",
            italic = at(7) == "1",
            letterSpacingEm = rawLetterSpacing.takeIf { it.isFinite() } ?: 0f,
            lineHeightMultiplier = rawLineHeight.takeIf { it.isFinite() && it > 0f } ?: 1.2f,
            fillColor = color(10)?.takeIf { it.isFinite() } ?: Color4f.WHITE,
            strokeColor = color(11)?.takeIf { it.isFinite() } ?: Color4f.BLACK,
            strokeWidthPx = rawStrokeWidth.takeIf { it.isFinite() && it >= 0f } ?: 0f,
            shadowColor = color(13)?.takeIf { it.isFinite() } ?: Color4f(0f, 0f, 0f, 0.65f),
            shadowOffset = shadowOffset.takeIf { it.isFinite() } ?: Vec2.ZERO,
            shadowBlurPx = rawShadowBlur.takeIf { it.isFinite() && it >= 0f } ?: 0f,
            backgroundColor = color(16)?.takeIf { it.isFinite() },
            backgroundPaddingPx = rawBgPadding.takeIf { it.isFinite() && it >= 0f } ?: 12f,
            backgroundCornerRadiusPx = rawBgRadius.takeIf { it.isFinite() && it >= 0f } ?: 8f,
            rangeMode = rangeMode,
            rangeStart = start,
            rangeEnd = end,
        )
    }

    fun createTextClip(
        state: ProjectState,
        playheadUs: Long,
        text: String = "Title",
        durationUs: Long = 3_000_000L,
    ): Pair<ProjectState, String> {
        val startUs = playheadUs.coerceAtLeast(0L)
        val safeDur = durationUs.coerceAtLeast(1L)
        val endUs = startUs + safeDur
        val comp0 = state.activeComposition()

        fun overlaps(
            trackId: String,
            comp: CompositionGraph,
        ): Boolean =
            comp.clips.values.any { clip ->
                clip.trackId == trackId && clip.timelineInUs < endUs && clip.timelineOutUs > startUs
            }
        // NLE stacking puts upper VIDEO tracks before V1 ([V3, V2, V1]): pick the
        // nearest free one above V1 (V2 before V3), falling back to all VIDEO tracks.
        val v1Index = comp0.tracks.indexOfFirst { it.trackId == "V1" }
        val upperTracks =
            when {
                v1Index > 0 -> comp0.tracks.take(v1Index).filter { it.type == TrackType.VIDEO && !it.isLocked }
                v1Index == 0 -> emptyList()
                else -> comp0.tracks.filter { it.type == TrackType.VIDEO && !it.isLocked }
            }
        val freeUpper = upperTracks.lastOrNull { !overlaps(it.trackId, comp0) }
        val withTrack =
            if (freeUpper != null) {
                state
            } else {
                ProjectEditor.addTrack(state, TrackType.VIDEO)
            }
        val comp = withTrack.activeComposition()
        val chosenTrackId =
            freeUpper?.trackId
                ?: comp.tracks.firstOrNull { it.type == TrackType.VIDEO && !it.isLocked }?.trackId
                ?: comp0.tracks.firstOrNull { it.type == TrackType.VIDEO && !it.isLocked }?.trackId
                ?: "V1"
        val initialSource =
            TextSource(
                text = text,
                alignment = TextAlignment.CENTER,
                fontSizeSp = 64f,
                rangeMode = TextRangeMode.CHARACTER,
            )
        val textInputs: MutableMap<String, NodeInput> =
            encodeTextSourceToInputs(initialSource).toMutableMap()
        textInputs["clipSource"] = NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT, "clipSource")
        val density = NodeGraphTopologyHelper.DEFAULT_WORLD_DENSITY_PX
        val textGraph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        NodeSchemaIds.GROUP_INPUT to
                            GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
                        "text2d_0" to
                            GraphNode(
                                nodeId = "text2d_0",
                                schemaId = TEXT2D_SCHEMA_ID,
                                inputs = textInputs.toPersistentMap(),
                                canvasPosition = Vec2(x = 280f * density, y = 0f),
                            ),
                        NodeSchemaIds.GROUP_OUTPUT to
                            GraphNode(
                                nodeId = NodeSchemaIds.GROUP_OUTPUT,
                                schemaId = NodeSchemaIds.GROUP_OUTPUT,
                                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("text2d_0")),
                                canvasPosition = Vec2(x = 560f * density, y = 0f),
                            ),
                    ),
            )
        var clipId = "text-clip-${comp.clips.size + 1}"
        var suffix = 2
        while (clipId in comp.clips) {
            clipId = "text-clip-${comp.clips.size + 1}-$suffix"
            suffix++
        }
        val clip =
            ClipNode(
                clipId = clipId,
                trackId = chosenTrackId,
                timelineInUs = startUs,
                timelineOutUs = endUs,
                payload = TextClipPayload(initialSource),
                nodeGraph = textGraph,
            )
        val updatedComp =
            comp.copy(
                clips = comp.clips.putting(clipId, clip),
                tracks =
                    if (comp.tracks.any { it.trackId == chosenTrackId }) {
                        comp.tracks
                    } else {
                        ProjectEditor.insertTrackOrdered(comp.tracks, TrackNode(chosenTrackId, TrackType.VIDEO))
                    },
            )
        val updated = withTrack.copy(compositions = withTrack.compositions.putting(comp.compositionId, updatedComp))
        return updated to clipId
    }

    fun updateTextSource(
        state: ProjectState,
        clipId: String,
        transform: (TextSource) -> TextSource,
    ): ProjectState {
        val comp = state.activeComposition()
        val clip = comp.clips[clipId] ?: return state
        val payload = clip.payload as? TextClipPayload ?: return state
        val updatedSource = transform(payload.textSource)
        val encoded = encodeTextSourceToInputs(updatedSource)
        val textNode =
            clip.nodeGraph.nodes.values
                .firstOrNull { it.schemaId == TEXT2D_SCHEMA_ID }
        val updatedClip =
            if (textNode == null) {
                clip.copy(payload = TextClipPayload(updatedSource))
            } else {
                var inputs = textNode.inputs
                encoded.forEach { (key, literal) -> inputs = inputs.putting(key, literal) }
                val updatedNode = textNode.copy(inputs = inputs)
                val updatedGraph =
                    clip.nodeGraph.copy(nodes = clip.nodeGraph.nodes.putting(updatedNode.nodeId, updatedNode))
                clip.copy(payload = TextClipPayload(updatedSource), nodeGraph = updatedGraph)
            }
        val updatedComp = comp.copy(clips = comp.clips.putting(clipId, updatedClip))
        return state.copy(compositions = state.compositions.putting(comp.compositionId, updatedComp))
    }
}
