@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.kinetix3d.model

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val CHAIN_A_SCHEMA_ID = "test.021.chain-a"
private const val CHAIN_B_SCHEMA_ID = "test.021.chain-b"

private fun chainSchema(
    id: String,
    outSocket: String,
): KinetixOperatorSchema =
    KinetixOperatorSchema(
        id = id,
        displayName = id,
        category = OperatorCategory.FILTER,
        sockets =
            listOf(
                SocketSpec("clipSource", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec("mask", SocketDirection.INPUT, SocketDataType.IMAGE),
                SocketSpec(outSocket, SocketDirection.OUTPUT, SocketDataType.IMAGE),
            ),
        tiling = TilingCapability.PointExact,
    )

@KinetixPlugin(id = CHAIN_A_SCHEMA_ID, version = 1)
private class ChainAProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(chainSchema(CHAIN_A_SCHEMA_ID, "aOut"), builtIn = false)
}

@KinetixPlugin(id = CHAIN_B_SCHEMA_ID, version = 1)
private class ChainBProvider : KinetixPluginProvider {
    override fun provideDescriptor(): PluginOperatorDescriptor =
        PluginOperatorDescriptor(chainSchema(CHAIN_B_SCHEMA_ID, "bOut"), builtIn = false)
}

/** Wire-compatible twin of [NodeGraph] without its init-block key/nodeId validation. */
@Serializable
private data class ShadowNodeGraph(
    @Serializable(with = PersistentMapSerializer::class)
    val nodes: PersistentMap<String, GraphNode> = persistentMapOf(),
    val readsUnderlyingComposite: Boolean = false,
    val outputNodeId: String = NodeSchemaIds.GROUP_OUTPUT,
)

/** Wire-compatible twin of [PresetBundle] (same field order) used to forge invalid payloads. */
@Serializable
private data class ShadowPresetBundle(
    val kind: PresetKind,
    val schemaVersion: Int = PresetBundle.CURRENT_VERSION,
    val name: String,
    val graph: ShadowNodeGraph,
)

class Task021CoreModelHardeningTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    // ---- builders -------------------------------------------------------

    private fun clip(
        id: String,
        trackId: String = "V1",
        inUs: Long = 0L,
        outUs: Long = 2_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = outUs - inUs,
        assetId: String? = null,
        timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        reversed: Boolean = false,
        linkGroupId: String? = null,
        parentClipId: String? = null,
        matteSourceClipId: String? = null,
        matteMode: MatteMode = MatteMode.NONE,
    ): ClipNode =
        ClipNode(
            clipId = id,
            trackId = trackId,
            timelineInUs = inUs,
            timelineOutUs = outUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            assetId = assetId,
            payload = VideoClipPayload,
            timeRemap = timeRemap,
            reversed = reversed,
            linkGroupId = linkGroupId,
            parentClipId = parentClipId,
            matteSourceClipId = matteSourceClipId,
            matteMode = matteMode,
        )

    private fun videoAsset(
        id: String,
        durationUs: Long,
    ): MediaAssetDescriptor =
        MediaAssetDescriptor(
            assetId = id,
            uri = "/tmp/$id.mp4",
            mimeType = "video/mp4",
            sizeBytes = 1024L,
            kind = AssetKind.VIDEO,
            durationUs = durationUs,
        )

    private fun state(
        clips: List<ClipNode> = emptyList(),
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        transitions: List<CutTransition> = emptyList(),
        markers: List<TimelineMarker> = emptyList(),
        mediaPool: List<MediaAssetDescriptor> = emptyList(),
    ): ProjectState {
        val composition =
            CompositionGraph(
                compositionId = "main",
                name = "Main",
                settings = settings,
                clips = clips.associateBy { it.clipId }.toPersistentMap(),
                tracks = tracks.toPersistentList(),
                transitions = transitions.toPersistentList(),
            )
        return ProjectState(
            projectId = "task-021",
            settings = settings,
            compositions = persistentMapOf("main" to composition),
            activeCompId = "main",
            mediaPool = mediaPool.associateBy { it.assetId }.toPersistentMap(),
            markers = markers.toPersistentList(),
        )
    }

    private fun node(
        id: String,
        schema: String,
        vararg inputs: Pair<String, NodeInput>,
        pos: Vec2 = Vec2.ZERO,
    ): GraphNode =
        GraphNode(
            nodeId = id,
            schemaId = schema,
            inputs = persistentMapOf(*inputs),
            canvasPosition = pos,
        )

    // ---- 1. removeClip dangling cleanup --------------------------------

    @Test
    fun removeClipCleansDanglingReferencesAndKeepsLiveLinkGroups() {
        val target = clip("target", "V1", 0L, 1_000_000L, linkGroupId = "g-orphan")
        val child = clip("child", "V1", 1_000_000L, 2_000_000L, parentClipId = "target")
        val matted =
            clip(
                "matted",
                "V2",
                0L,
                2_000_000L,
                matteSourceClipId = "target",
                matteMode = MatteMode.LUMA,
            )
        val orphanPartner = clip("orphan-partner", "A1", 0L, 1_000_000L, linkGroupId = "g-orphan")
        val liveA = clip("live-a", "V2", 3_000_000L, 4_000_000L, linkGroupId = "g-live")
        val liveB = clip("live-b", "A1", 3_000_000L, 4_000_000L, linkGroupId = "g-live")
        val outTransition = CutTransition("t-out", "target", "child", 100_000L)
        val inTransition = CutTransition("t-in", "child", "target", 100_000L)
        val s =
            state(
                clips = listOf(target, child, matted, orphanPartner, liveA, liveB),
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("V2", TrackType.VIDEO),
                        TrackNode("A1", TrackType.AUDIO),
                    ),
                transitions = listOf(outTransition, inTransition),
            )

        val updated = ProjectEditor.removeClip(s, "target")
        val comp = updated.activeComposition()
        assertTrue("target" !in comp.clips)
        assertNull(comp.clips.getValue("child").parentClipId)
        assertNull(comp.clips.getValue("matted").matteSourceClipId)
        assertEquals(MatteMode.NONE, comp.clips.getValue("matted").matteMode)
        assertNull(comp.clips.getValue("orphan-partner").linkGroupId)
        assertEquals("g-live", comp.clips.getValue("live-a").linkGroupId)
        assertEquals("g-live", comp.clips.getValue("live-b").linkGroupId)
        assertTrue(comp.transitions.isEmpty())
        assertTrue(comp.validateIntegrity().isEmpty(), "integrity: ${comp.validateIntegrity()}")
    }

    @Test
    fun removeClipRefusesLockedTrackAndMissingClip() {
        val locked = clip("locked", "V1", 0L, 1_000_000L)
        val s =
            state(
                clips = listOf(locked),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)),
            )
        assertSame(s, ProjectEditor.removeClip(s, "locked"))
        assertSame(s, ProjectEditor.removeClip(s, "missing"))
    }

    // ---- 2. rippleDelete ------------------------------------------------

    @Test
    fun rippleDeleteCleansDanglingReferencesAndSkipsLockedTracks() {
        val target = clip("target", "V1", 2_000_000L, 3_000_000L, linkGroupId = "g1")
        val child = clip("child", "V1", 3_000_000L, 4_000_000L, parentClipId = "target")
        val partner = clip("partner", "A1", 0L, 1_000_000L, linkGroupId = "g1")
        val v2 = clip("v2", "V2", 5_000_000L, 6_000_000L)
        val locked = clip("locked-clip", "V3", 5_000_000L, 6_000_000L)
        val transition = CutTransition("t1", "target", "child", 100_000L)
        val s =
            state(
                clips = listOf(target, child, partner, v2, locked),
                tracks =
                    listOf(
                        TrackNode("V1", TrackType.VIDEO),
                        TrackNode("V2", TrackType.VIDEO),
                        TrackNode("V3", TrackType.VIDEO, isLocked = true),
                        TrackNode("A1", TrackType.AUDIO),
                    ),
                transitions = listOf(transition),
            )

        val updated = ProjectEditor.rippleDelete(s, "target", syncAllTracks = true)
        val comp = updated.activeComposition()
        assertTrue("target" !in comp.clips)
        assertTrue(comp.transitions.isEmpty())
        assertNull(comp.clips.getValue("partner").linkGroupId)
        // V1 downstream clip shifted left by target's 1s duration.
        assertEquals(2_000_000L, comp.clips.getValue("child").timelineInUs)
        assertEquals(3_000_000L, comp.clips.getValue("child").timelineOutUs)
        // Unlocked V2 shifted, locked V3 untouched.
        assertEquals(4_000_000L, comp.clips.getValue("v2").timelineInUs)
        assertEquals(5_000_000L, comp.clips.getValue("v2").timelineOutUs)
        assertEquals(5_000_000L, comp.clips.getValue("locked-clip").timelineInUs)
        assertEquals(6_000_000L, comp.clips.getValue("locked-clip").timelineOutUs)
        assertTrue(comp.validateIntegrity().isEmpty(), "integrity: ${comp.validateIntegrity()}")
    }

    @Test
    fun rippleDeleteRefusesLockedTargetTrack() {
        val locked = clip("locked", "V1", 0L, 1_000_000L)
        val s =
            state(
                clips = listOf(locked),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)),
            )
        assertSame(s, ProjectEditor.rippleDelete(s, "locked"))
        assertSame(s, ProjectEditor.rippleDelete(s, "locked", syncAllTracks = true))
    }

    // ---- 3. trimClip rate / media headroom ------------------------------

    @Test
    fun trimClipScalesSourceDeltasForTwoTimesClipAndHonorsMediaHeadroom() {
        val s =
            state(
                clips =
                    listOf(
                        clip(
                            "fast",
                            inUs = 0L,
                            outUs = 1_000_000L,
                            sourceInUs = 0L,
                            sourceOutUs = 2_000_000L,
                            assetId = "asset",
                            timeRemap = TimeRemapSpec.ConstantRate(2f),
                        ),
                    ),
                mediaPool = listOf(videoAsset("asset", 3_000_000L)),
            )

        // +500 ms of timeline at 2x consumes +1000 ms of source.
        val trimmedOut = ProjectEditor.trimClip(s, "fast", newInUs = 0L, newOutUs = 1_500_000L)
        val fastOut = trimmedOut.activeComposition().clips.getValue("fast")
        assertEquals(1_500_000L, fastOut.timelineOutUs)
        assertEquals(3_000_000L, fastOut.sourceOutUs)
        assertEquals(3_000_000L, fastOut.sourceOutUs - fastOut.sourceInUs)

        // Media duration is exhausted: a further extension is refused.
        assertSame(trimmedOut, ProjectEditor.trimClip(trimmedOut, "fast", 0L, 2_000_000L))

        // Left trim: +250 ms timeline -> +500 ms source.
        val trimmedIn = ProjectEditor.trimClip(s, "fast", newInUs = 250_000L, newOutUs = 1_000_000L)
        val fastIn = trimmedIn.activeComposition().clips.getValue("fast")
        assertEquals(250_000L, fastIn.timelineInUs)
        assertEquals(500_000L, fastIn.sourceInUs)
        assertEquals(2_000_000L, fastIn.sourceOutUs)
    }

    @Test
    fun trimClipScalesSourceDeltasForHalfSpeedClipAndClampsToMedia() {
        val s =
            state(
                clips =
                    listOf(
                        clip(
                            "half",
                            inUs = 0L,
                            outUs = 2_000_000L,
                            sourceInUs = 0L,
                            sourceOutUs = 1_000_000L,
                            assetId = "asset",
                            timeRemap = TimeRemapSpec.ConstantRate(0.5f),
                        ),
                    ),
                mediaPool = listOf(videoAsset("asset", 3_000_000L)),
            )

        // +500 ms of timeline at 0.5x consumes +250 ms of source.
        val trimmed = ProjectEditor.trimClip(s, "half", 0L, 2_500_000L)
        val half = trimmed.activeComposition().clips.getValue("half")
        assertEquals(1_250_000L, half.sourceOutUs)

        // Headroom is (3s - 1.25s) / 0.5 = 3.5s of timeline; the rest is clamped.
        val capped = ProjectEditor.trimClip(trimmed, "half", 0L, 10_000_000L)
        val cappedHalf = capped.activeComposition().clips.getValue("half")
        assertEquals(3_000_000L, cappedHalf.sourceOutUs)
        assertEquals(6_000_000L, cappedHalf.timelineOutUs)
    }

    // ---- 4. reversed trim mapping ---------------------------------------

    @Test
    fun trimClipOnReversedClipMovesSourceOutOnLeftEdgeAndSourceInOnRightEdge() {
        val s =
            state(
                clips =
                    listOf(
                        clip(
                            "rev",
                            inUs = 0L,
                            outUs = 4_000_000L,
                            sourceInUs = 1_000_000L,
                            sourceOutUs = 5_000_000L,
                            assetId = "asset",
                            reversed = true,
                        ),
                    ),
                mediaPool = listOf(videoAsset("asset", 5_000_000L)),
            )

        // Left edge +500 ms -> sourceOut shrinks (playback walks backwards).
        val left = ProjectEditor.trimClip(s, "rev", newInUs = 500_000L, newOutUs = 4_000_000L)
        val leftClip = left.activeComposition().clips.getValue("rev")
        assertEquals(1_000_000L, leftClip.sourceInUs)
        assertEquals(4_500_000L, leftClip.sourceOutUs)

        // Right edge -500 ms -> sourceIn grows.
        val right = ProjectEditor.trimClip(s, "rev", newInUs = 0L, newOutUs = 3_500_000L)
        val rightClip = right.activeComposition().clips.getValue("rev")
        assertEquals(1_500_000L, rightClip.sourceInUs)
        assertEquals(5_000_000L, rightClip.sourceOutUs)

        // Left extension beyond media duration is refused (sourceOut already at 5s).
        assertSame(s, ProjectEditor.trimClip(s, "rev", newInUs = -500_000L, newOutUs = 4_000_000L))

        // Right extension clamps at sourceIn's headroom (1s).
        val extended = ProjectEditor.trimClip(s, "rev", newInUs = 0L, newOutUs = 6_000_000L)
        val extendedClip = extended.activeComposition().clips.getValue("rev")
        assertEquals(0L, extendedClip.sourceInUs)
        assertEquals(5_000_000L, extendedClip.sourceOutUs)
        assertEquals(5_000_000L, extendedClip.timelineOutUs)
    }

    @Test
    fun rippleTrimOutOnReversedClipMovesSourceInAndRespectsBounds() {
        val s =
            state(
                clips =
                    listOf(
                        clip(
                            "rev",
                            inUs = 0L,
                            outUs = 4_000_000L,
                            sourceInUs = 1_000_000L,
                            sourceOutUs = 5_000_000L,
                            assetId = "asset",
                            reversed = true,
                        ),
                    ),
                mediaPool = listOf(videoAsset("asset", 5_000_000L)),
            )

        val shrunk = ProjectEditor.rippleTrimOut(s, "rev", 3_500_000L)
        val shrunkClip = shrunk.activeComposition().clips.getValue("rev")
        assertEquals(1_500_000L, shrunkClip.sourceInUs)
        assertEquals(5_000_000L, shrunkClip.sourceOutUs)

        // Extension is clamped at sourceIn's 1s of headroom -> sourceIn reaches 0.
        val extended = ProjectEditor.rippleTrimOut(s, "rev", 6_000_000L)
        val extendedClip = extended.activeComposition().clips.getValue("rev")
        assertEquals(0L, extendedClip.sourceInUs)
        assertEquals(5_000_000L, extendedClip.sourceOutUs)
        assertEquals(5_000_000L, extendedClip.timelineOutUs)
    }

    // ---- 5. locked-track refusals --------------------------------------

    @Test
    fun trimClipAndRippleTrimOutRefuseLockedTracks() {
        val s =
            state(
                clips = listOf(clip("c", "V1", 0L, 2_000_000L)),
                tracks = listOf(TrackNode("V1", TrackType.VIDEO, isLocked = true)),
            )
        assertSame(s, ProjectEditor.trimClip(s, "c", newInUs = 100_000L, newOutUs = 1_900_000L))
        assertSame(s, ProjectEditor.rippleTrimOut(s, "c", newOutUs = 1_500_000L))
    }

    // ---- 6. stack-safe cycle detection ---------------------------------

    private fun longChain(
        count: Int,
        cyclic: Boolean,
    ): NodeGraph {
        var nodes = persistentMapOf<String, GraphNode>()
        for (i in 0 until count) {
            val upstream =
                when {
                    i > 0 -> "n${i - 1}"
                    cyclic -> "n${count - 1}"
                    else -> null
                }
            nodes =
                nodes.putting(
                    "n$i",
                    GraphNode(
                        nodeId = "n$i",
                        schemaId = "kinetix.blur",
                        inputs =
                            if (upstream != null) {
                                persistentMapOf("clipSource" to NodeInput.FromNode(upstream))
                            } else {
                                persistentMapOf()
                            },
                    ),
                )
        }
        return NodeGraph(nodes = nodes)
    }

    @Test
    fun hasAnyCycleHandlesSixThousandNodeChainsWithoutStackOverflow() {
        assertFalse(NodeGraphTopologyHelper.hasAnyCycle(longChain(6_000, cyclic = false)))
        assertTrue(NodeGraphTopologyHelper.hasAnyCycle(longChain(6_000, cyclic = true)))
    }

    // ---- 7. reorder fan-out / socket correctness -----------------------

    private fun chainRegistry(): KinetixPluginRegistry =
        KinetixPluginRegistry
            .fromCatalog()
            .registerProvider(ChainAProvider())
            .registerProvider(ChainBProvider())

    private fun fanOutGraph(): NodeGraph =
        NodeGraph(
            nodes =
                persistentMapOf(
                    NodeSchemaIds.GROUP_INPUT to
                        node(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT, pos = Vec2(0f, 0f)),
                    "A" to
                        node(
                            "A",
                            CHAIN_A_SCHEMA_ID,
                            "clipSource" to NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
                            pos = Vec2(280f, 0f),
                        ),
                    "B" to
                        node(
                            "B",
                            CHAIN_B_SCHEMA_ID,
                            "clipSource" to NodeInput.FromNode("A"),
                            pos = Vec2(560f, 0f),
                        ),
                    "D1" to
                        node(
                            "D1",
                            "kinetix.blur",
                            "clipSource" to NodeInput.FromNode("B"),
                            "mask" to NodeInput.FromNode("B"),
                        ),
                    "D2" to
                        node("D2", "kinetix.blur", "clipSource" to NodeInput.FromNode("B")),
                    NodeSchemaIds.GROUP_OUTPUT to
                        node(
                            NodeSchemaIds.GROUP_OUTPUT,
                            NodeSchemaIds.GROUP_OUTPUT,
                            "clipSource" to NodeInput.FromNode("B"),
                        ),
                ),
        )

    @Test
    fun reorderEffectInChainUsesSecondOutputSocketAndRewiresEveryFanOutConsumer() {
        val registry = chainRegistry()
        val graph = fanOutGraph()
        val result = NodeGraphTopologyHelper.reorderEffectInChain(graph, "A", 1, registry)

        // first consumes second on SECOND's declared output socket.
        assertEquals(
            NodeInput.FromNode("B", "bOut"),
            result.nodes.getValue("A").inputs["clipSource"],
        )
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
            result.nodes.getValue("B").inputs["clipSource"],
        )
        // Every downstream consumer of second (all sockets, both nodes) now consumes first.
        val expectedDownstream = NodeInput.FromNode("A", "aOut")
        assertEquals(expectedDownstream, result.nodes.getValue("D1").inputs["clipSource"])
        assertEquals(expectedDownstream, result.nodes.getValue("D1").inputs["mask"])
        assertEquals(expectedDownstream, result.nodes.getValue("D2").inputs["clipSource"])
        assertEquals(expectedDownstream, result.nodes.getValue(NodeSchemaIds.GROUP_OUTPUT).inputs["clipSource"])
        assertFalse(NodeGraphTopologyHelper.hasAnyCycle(result))
    }

    @Test
    fun reorderEffectInChainRefusesWhenFirstIsFanOutHub() {
        val registry = chainRegistry()
        val base = fanOutGraph()
        val hub =
            base.copy(
                nodes =
                    base.nodes.putting(
                        "E",
                        node("E", "kinetix.blur", "clipSource" to NodeInput.FromNode("A")),
                    ),
            )
        assertSame(hub, NodeGraphTopologyHelper.reorderEffectInChain(hub, "A", 1, registry))
        assertSame(hub, NodeGraphTopologyHelper.reorderEffectInChain(hub, "B", -1, registry))
    }

    // ---- 8. preset codec validation ------------------------------------

    @Test
    fun presetBundleValidateRejectsVersionMismatchAndTamperedNodeKey() {
        val valid = PresetBundle(kind = PresetKind.RACK, name = "t", graph = NodeGraph.passthrough())
        // Envelope beyond CURRENT_VERSION.
        assertFailsWith<IllegalArgumentException> {
            PresetBundleCodec.validate(valid, envelopeVersion = PresetBundleCodec.CURRENT_VERSION + 1)
        }
        // Payload version outside 1..CURRENT_VERSION.
        assertFailsWith<IllegalArgumentException> {
            PresetBundleCodec.validate(valid.copy(schemaVersion = 0), envelopeVersion = 1)
        }
        // A tampered ProtoBuf payload whose node map key disagrees with node.nodeId can
        // never escape the codec: NodeGraph's own init rejects it during decode, and
        // PresetBundleCodec.validate keeps the same require as defense-in-depth.
        val mismatchedPayload =
            ProtoBuf.encodeToByteArray(
                ShadowPresetBundle.serializer(),
                ShadowPresetBundle(
                    kind = PresetKind.RACK,
                    name = "t",
                    graph =
                        ShadowNodeGraph(
                            nodes = persistentMapOf("map-key" to GraphNode("real-id", "kinetix.blur")),
                        ),
                ),
            )
        val envelope =
            ByteBuffer
                .allocate(PresetBundleCodec.HEADER_BYTES + mismatchedPayload.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put(PresetBundleCodec.MAGIC_BYTES)
                    putInt(PresetBundleCodec.CURRENT_VERSION)
                    putInt(mismatchedPayload.size)
                    putInt(CRC32().apply { update(mismatchedPayload) }.value.toInt())
                    put(mismatchedPayload)
                }
        assertTrue(PresetBundleCodec.decode(envelope.array()).isFailure)
    }

    // ---- 9. marker id collision ---------------------------------------

    @Test
    fun addMarkerNeverDuplicatesMarkerIdAfterAddRemoveAddAtSamePts() {
        var s = state()
        s = ProjectEditor.addMarker(s, 1_000L)
        s = ProjectEditor.addMarker(s, 2_000L)
        val firstId = s.markers.first().markerId
        s = ProjectEditor.removeMarker(s, firstId)
        s = ProjectEditor.addMarker(s, 2_000L)
        val markerIds = s.markers.map { it.markerId }
        assertEquals(2, s.markers.size)
        assertEquals(2, markerIds.distinct().size, "duplicate marker ids: $markerIds")
    }

    // ---- 10. DirtyRenderLock reuse ------------------------------------

    @Test
    fun dirtyRenderLockCrcIsStableAcrossOneThousandReusedCycles() {
        val dir: File = Files.createTempDirectory("k3d-021-render-lock").toFile()
        try {
            DirtyRenderLock(dir).use { lock ->
                repeat(1_000) { i ->
                    lock.beginFrame(generation = (i + 1).toLong(), nodeIdHash = i.toLong())
                    val active = lock.inspect()
                    assertEquals(DirtyRenderLock.State.ACTIVE_RECORD, active.state)
                    assertEquals((i + 1).toLong(), active.generation)
                    assertEquals(i.toLong(), active.nodeIdHash)
                    lock.clearAfterSwap()
                    assertEquals(DirtyRenderLock.State.CLEAN, lock.inspect().state)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
