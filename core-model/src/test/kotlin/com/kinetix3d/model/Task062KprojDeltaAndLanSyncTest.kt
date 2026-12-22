// Kinetix3D Studio - core-model - TASK-062 WS-1: JUnit 5 tests for KprojDeltaBundleCodec and LanPeerSyncProtocol.

package com.kinetix3d.model

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task062KprojDeltaAndLanSyncTest {
    private val codec = KprojDeltaBundleCodec
    private val session = LanPeerSyncSession
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)
    private val nonceA = "00112233445566778899aabbccddeeff"
    private val nonceB = "ffeeddccbbaa99887766554433221100"
    private val pairingCode = "123456"
    private val sender = PeerIdentity("peerA", "Sender")
    private val receiver = PeerIdentity("peerB", "Receiver")
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun curve(vararg pairs: Pair<Long, Float>): KeyframeCurve<Float> =
        KeyframeCurve(keyframes = pairs.map { (timeUs, value) -> Keyframe(timeUs, value) })

    private fun clip(
        clipId: String,
        trackId: String = "V1",
        payload: ClipPayload = VideoClipPayload,
        transform: TransformBlock = TransformBlock(),
        nodeGraph: NodeGraph = NodeGraph(),
    ): ClipNode =
        ClipNode(
            clipId = clipId,
            trackId = trackId,
            timelineInUs = 0L,
            timelineOutUs = 1_000_000L,
            payload = payload,
            transform = transform,
            nodeGraph = nodeGraph,
        )

    private fun comp(
        compId: String,
        name: String = compId,
        clips: List<ClipNode> = emptyList(),
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        transitions: List<CutTransition> = emptyList(),
        polygons: List<PolygonShape> = emptyList(),
    ): CompositionGraph =
        CompositionGraph(
            compositionId = compId,
            name = name,
            settings = settings,
            clips = clips.associateBy { it.clipId }.toPersistentMap(),
            tracks = tracks.toPersistentList(),
            transitions = transitions.toPersistentList(),
            polygons = polygons.associateBy { it.polygonId }.toPersistentMap(),
        )

    private fun project(
        vararg comps: CompositionGraph,
        activeCompId: String = comps.first().compositionId,
        mediaPool: Map<String, MediaAssetDescriptor> = emptyMap(),
        markers: List<TimelineMarker> = emptyList(),
    ): ProjectState =
        ProjectState(
            projectId = "task062",
            settings = settings,
            compositions = comps.associateBy { it.compositionId }.toPersistentMap(),
            activeCompId = activeCompId,
            mediaPool = mediaPool.toPersistentMap(),
            markers = markers.toPersistentList(),
        )

    private fun mediaAsset(assetId: String): MediaAssetDescriptor =
        MediaAssetDescriptor(assetId, "file:///$assetId", "video/mp4", 10L, AssetKind.VIDEO)

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun crc32(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

    private fun assertDeltaCode(
        expected: DeltaDiagnosticCode,
        block: () -> Unit,
    ) {
        assertEquals(expected, assertFailsWith<DeltaException> { block() }.code)
    }

    private fun assertDeltaCode(
        expected: DeltaDiagnosticCode,
        result: Result<*>,
    ) {
        assertEquals(expected, assertIs<DeltaException>(result.exceptionOrNull()).code)
    }

    private fun roundTrip(
        base: ProjectState,
        target: ProjectState,
    ): ProjectState = codec.applyDelta(base, codec.diff(base, target)).getOrThrow()

    private fun headerInt(
        wire: ByteArray,
        offset: Int,
    ): Int = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)

    private fun buildWire(
        flags: Int,
        uncompressedLength: Int,
        payload: ByteArray,
    ): ByteArray {
        val header = ByteBuffer.allocate(codec.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        header.put(codec.MAGIC_BYTES)
        header.putInt(codec.CURRENT_VERSION)
        header.putInt(flags)
        header.putInt(uncompressedLength)
        header.putInt(payload.size)
        header.putInt(crc32(payload))
        return header.array() + payload
    }

    private fun payloadOf(wire: ByteArray): ByteArray = wire.copyOfRange(codec.HEADER_BYTES, wire.size)

    private fun orderedProject(reversed: Boolean): ProjectState {
        fun <V> map(vararg entries: Pair<String, V>): Map<String, V> =
            (if (reversed) entries.reversed() else entries.toList()).toMap(LinkedHashMap())

        fun <V> pMap(vararg entries: Pair<String, V>): PersistentMap<String, V> = map(*entries).toPersistentMap()

        val node =
            GraphNode(
                nodeId = "nodeA",
                schemaId = "schema.a",
                inputs = pMap("inA" to NodeInput.Literal("a"), "inB" to NodeInput.Literal("b")),
                params = pMap("pA" to ParamChannel(0.5f), "pB" to ParamChannel(1.5f)),
            )
        val clip =
            ClipNode(
                clipId = "clipA",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 1000L,
                transform = TransformBlock(curves = map("opacity" to curve(0L to 0.5f), "posX" to curve(0L to 1f))),
                nodeGraph = NodeGraph(nodes = pMap("nodeA" to node, "nodeB" to GraphNode("nodeB", "schema.b"))),
            )
        val comp =
            CompositionGraph(
                compositionId = "compA",
                name = "A",
                settings = settings,
                clips = pMap("clipA" to clip, "clipB" to ClipNode("clipB", "V1", 0L, 500L)),
                polygons = pMap("polyA" to PolygonShape("polyA"), "polyB" to PolygonShape("polyB")),
            )
        return ProjectState(
            projectId = "task062",
            settings = settings,
            compositions = pMap("compA" to comp, "compB" to CompositionGraph("compB", "B", settings)),
            activeCompId = "compA",
            mediaPool = pMap("assetA" to mediaAsset("assetA"), "assetB" to mediaAsset("assetB")),
            markers = listOf(TimelineMarker("markerA", 0L)).toPersistentList(),
        )
    }

    private fun runSync(
        base: ProjectState,
        target: ProjectState,
        transport: LoopbackPeerSyncTransport,
        senderCode: String = pairingCode,
        receiverCode: String = pairingCode,
        compress: Boolean = true,
    ): Pair<Result<LanSyncFrame.BundleAck>, Result<ByteArray>> =
        runBlocking {
            val delta = codec.diff(base, target)
            val wire = codec.encode(delta, compress = compress)
            val sendJob =
                async(Dispatchers.Default) {
                    session.sendDeltaBundle(
                        sender,
                        receiver,
                        senderCode,
                        nonceA,
                        delta.baseStateHashHex,
                        delta.targetStateHashHex,
                        wire,
                        transport,
                        "transfer-1",
                    )
                }
            val receiveJob =
                async(Dispatchers.Default) {
                    session.receiveDeltaBundle(receiver, receiverCode, delta.baseStateHashHex, transport) { nonceB }
                }
            sendJob.await() to receiveJob.await()
        }

    private fun applyReceived(
        base: ProjectState,
        wire: ByteArray,
    ): ProjectState = codec.applyDelta(base, codec.decode(wire).getOrThrow()).getOrThrow()

    private fun repetitiveBundle(): KprojDeltaBundle =
        KprojDeltaBundle(
            projectId = "task062",
            baseStateHashHex = hashA,
            targetStateHashHex = hashB,
            addedCompositions = listOf(comp("compA", name = "x".repeat(600))),
        )

    // ------------------------------------------------------------------ canonical hashing

    @Test
    fun canonicalHashIsOrderIndependentForNestedMaps() {
        val forward = orderedProject(reversed = false)
        val reversed = orderedProject(reversed = true)
        val hex = codec.canonicalProjectHashHex(forward)
        assertEquals(hex, codec.canonicalProjectHashHex(reversed))
        val graph =
            forward.compositions
                .getValue("compA")
                .clips
                .getValue("clipA")
                .nodeGraph
        val inputsBefore =
            graph.nodes
                .getValue("nodeA")
                .inputs.keys
                .toList()
        codec.canonicalProjectHashHex(forward)
        assertEquals(
            inputsBefore,
            graph.nodes
                .getValue("nodeA")
                .inputs.keys
                .toList(),
        )
    }

    @Test
    fun canonicalHashIsSensitiveAndHexFormatted() {
        val base = project(comp("compA", clips = listOf(clip("clipA"))))
        val hex = codec.canonicalProjectHashHex(base)
        assertEquals(64, hex.length)
        assertTrue(hex.all { it in "0123456789abcdef" })
        val changedClip = project(comp("compA", clips = listOf(clip("clipA", transform = TransformBlock(bend = 1f)))))
        val changedMarker =
            project(comp("compA", clips = listOf(clip("clipA"))), markers = listOf(TimelineMarker("m1", 10L)))
        assertNotEquals(hex, codec.canonicalProjectHashHex(changedClip))
        assertNotEquals(hex, codec.canonicalProjectHashHex(changedMarker))
        assertNotEquals(hex, codec.canonicalProjectHashHex(base.copy(settings = settings.copy(width = 1280))))
    }

    @Test
    fun negativeZeroHashesAndEncodesLikePositiveZero() {
        fun stateWith(zero: Float): ProjectState =
            project(
                comp(
                    "compA",
                    clips =
                        listOf(
                            clip(
                                "clipA",
                                transform =
                                    TransformBlock(
                                        bend = zero,
                                        opacity = zero,
                                        curves =
                                            mapOf("opacity" to curve(0L to zero)),
                                    ),
                            ),
                        ),
                    polygons = listOf(PolygonShape("polyA", feather = zero, opacity = zero)),
                ),
            )
        val positive = stateWith(0.0f)
        val negative = stateWith(-0.0f)
        assertEquals(codec.canonicalProjectHashHex(positive), codec.canonicalProjectHashHex(negative))
        assertEquals(positive, codec.canonicalizeNumeric(negative))
        val base = project(comp("compA"))
        assertContentEquals(codec.encode(codec.diff(base, positive)), codec.encode(codec.diff(base, negative)))
    }

    @Test
    fun nonFiniteNumericsAreRejectedByDiffApplyAndEncode() {
        val base = project(comp("compA"))
        val clean = codec.diff(base, project(comp("compA", polygons = listOf(PolygonShape("polyA")))))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val broken = project(comp("compA", polygons = listOf(PolygonShape("polyA", feather = bad))))
            assertDeltaCode(DeltaDiagnosticCode.INVALID_NUMERIC_VALUE) { codec.diff(base, broken) }
            val corrupted =
                clean.copy(
                    updatedCompositions =
                        listOf(
                            CompositionDelta("compA", upsertPolygons = listOf(PolygonShape("polyA", feather = bad))),
                        ),
                )
            assertDeltaCode(DeltaDiagnosticCode.INVALID_NUMERIC_VALUE, codec.applyDelta(base, corrupted))
            assertDeltaCode(DeltaDiagnosticCode.INVALID_NUMERIC_VALUE) { codec.encode(corrupted) }
        }
    }

    // ------------------------------------------------------------------ diff & lossless patch

    @Test
    fun noOpDiffProducesEmptyBundle() {
        val state = project(comp("compA", clips = listOf(clip("clipA"))))
        val delta = codec.diff(state, state)
        assertTrue(delta.isNoOp)
        assertEquals(0, delta.changedEntityCount)
        assertEquals(state, roundTrip(state, state))
    }

    @Test
    fun clipAddRemoveUpdateRoundTrips() {
        val base = project(comp("compA", clips = listOf(clip("clipA"), clip("clipB"))))
        val target =
            project(comp("compA", clips = listOf(clip("clipB", transform = TransformBlock(bend = 2f)), clip("clipC"))))
        val compDelta = codec.diff(base, target).updatedCompositions.single()
        assertEquals(listOf("clipB", "clipC"), compDelta.upsertClips.map { it.clipId })
        assertEquals(listOf("clipA"), compDelta.removedClipIds)
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun trackChangesPreserveOrder() {
        val tracks =
            listOf(TrackNode("V1", TrackType.VIDEO), TrackNode("V2", TrackType.VIDEO), TrackNode("A1", TrackType.AUDIO))
        val base = project(comp("compA", tracks = tracks))
        val reordered = listOf(tracks[2], tracks[0], TrackNode("V3", TrackType.VIDEO))
        val target = project(comp("compA", tracks = reordered))
        val compDelta = codec.diff(base, target).updatedCompositions.single()
        assertTrue(compDelta.tracksChanged)
        assertEquals(reordered.map { it.trackId }, compDelta.updatedTracks.map { it.trackId })
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun transitionChangesRoundTrip() {
        val clips = listOf(clip("clipA"), clip("clipB"), clip("clipC"))
        val t1 =
            CutTransition(transitionId = "t1", outgoingClipId = "clipA", incomingClipId = "clipB", durationUs = 1000L)
        val t2 =
            CutTransition(transitionId = "t2", outgoingClipId = "clipB", incomingClipId = "clipC", durationUs = 1000L)
        val base = project(comp("compA", clips = clips, transitions = listOf(t1)))
        val target = project(comp("compA", clips = clips, transitions = listOf(t1.copy(durationUs = 2000L), t2)))
        val compDelta = codec.diff(base, target).updatedCompositions.single()
        assertTrue(compDelta.transitionsChanged)
        assertEquals(listOf("t1", "t2"), compDelta.updatedTransitions.map { it.transitionId })
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun polygonChangesRoundTrip() {
        val base = project(comp("compA", polygons = listOf(PolygonShape("polyA"), PolygonShape("polyB"))))
        val target =
            project(comp("compA", polygons = listOf(PolygonShape("polyB", feather = 2f), PolygonShape("polyC"))))
        val compDelta = codec.diff(base, target).updatedCompositions.single()
        assertEquals(listOf("polyB", "polyC"), compDelta.upsertPolygons.map { it.polygonId })
        assertEquals(listOf("polyA"), compDelta.removedPolygonIds)
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun mediaPoolChangesRoundTrip() {
        val base =
            project(
                comp("compA"),
                mediaPool =
                    mapOf(
                        "assetA" to mediaAsset("assetA"),
                        "assetB" to mediaAsset("assetB"),
                    ),
            )
        val target =
            project(
                comp("compA"),
                mediaPool =
                    mapOf(
                        "assetB" to mediaAsset("assetB").copy(name = "renamed"),
                        "assetC" to mediaAsset("assetC"),
                    ),
            )
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun markerChangesPreserveOrder() {
        val base = project(comp("compA"), markers = listOf(TimelineMarker("m1", 0L), TimelineMarker("m2", 10L)))
        val target = project(comp("compA"), markers = listOf(TimelineMarker("m2", 10L), TimelineMarker("m1", 5L)))
        val delta = codec.diff(base, target)
        assertTrue(delta.markersChanged)
        assertEquals(target.markers, delta.updatedMarkers)
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun settingsAndActiveCompChangesRoundTrip() {
        val base = project(comp("compA"), comp("compB"))
        val target = base.copy(settings = settings.copy(fps = 24.0, bitDepth = 10), activeCompId = "compB")
        val delta = codec.diff(base, target)
        assertEquals(target.settings, delta.updatedSettings)
        assertEquals("compB", delta.updatedActiveCompId)
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun workAreaClearedToNullRoundTrips() {
        val base = project(comp("compA").copy(workAreaInUs = 0L, workAreaOutUs = 500L))
        val target = project(comp("compA"))
        val compDelta = codec.diff(base, target).updatedCompositions.single()
        assertTrue(compDelta.workAreaInUsChanged && compDelta.workAreaOutUsChanged)
        assertNull(compDelta.workAreaInUs)
        assertNull(compDelta.workAreaOutUs)
        assertEquals(target, roundTrip(base, target))
    }

    @Test
    fun multiCompositionChangesRoundTrip() {
        val base = project(comp("compA", clips = listOf(clip("clipA"))), comp("compB"), comp("compC"))
        val target =
            project(
                comp("compB", clips = listOf(clip("clipB"))),
                comp("compC", name = "renamed"),
                comp("compD"),
                activeCompId = "compD",
            )
        val delta = codec.diff(base, target)
        assertEquals(listOf("compD"), delta.addedCompositions.map { it.compositionId })
        assertEquals(listOf("compA"), delta.removedCompIds)
        assertEquals(listOf("compB", "compC"), delta.updatedCompositions.map { it.compositionId })
        assertEquals(target, roundTrip(base, target))
    }

    // ------------------------------------------------------------------ wire container & integrity

    @Test
    fun encodeCompressesRepetitivePayload() {
        val wire = codec.encode(repetitiveBundle())
        assertEquals(codec.FLAG_DEFLATE_COMPRESSED, headerInt(wire, 8))
        assertTrue(headerInt(wire, 16) < headerInt(wire, 12))
    }

    @Test
    fun smallPayloadStaysUncompressed() {
        val wire = codec.encode(KprojDeltaBundle(projectId = "p", baseStateHashHex = "", targetStateHashHex = ""))
        assertEquals(0, headerInt(wire, 8))
        assertEquals(headerInt(wire, 12), headerInt(wire, 16))
    }

    @Test
    fun encodeDecodeRoundTrips() {
        val base =
            project(
                comp("compA", clips = listOf(clip("clipA"))),
                mediaPool =
                    mapOf("assetA" to mediaAsset("assetA")),
            )
        val target =
            project(
                comp(
                    "compA",
                    clips = listOf(clip("clipA", transform = TransformBlock(bend = 1f))),
                    polygons = listOf(PolygonShape("polyA")),
                ),
                mediaPool = mapOf("assetB" to mediaAsset("assetB")),
                markers = listOf(TimelineMarker("m1", 10L)),
            )
        val delta = codec.diff(base, target)
        assertEquals(delta, codec.decode(codec.encode(delta)).getOrThrow())
        assertEquals(target, applyReceived(base, codec.encode(delta)))
    }

    @Test
    fun headerValidationRejectsBadMagicVersionAndFlags() {
        val wire = codec.encode(repetitiveBundle())
        assertDeltaCode(DeltaDiagnosticCode.INVALID_MAGIC, codec.decode(wire.copyOf().also { it[0] = 0 }))
        val badVersion = wire.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 99) }
        assertDeltaCode(DeltaDiagnosticCode.UNSUPPORTED_VERSION, codec.decode(badVersion))
        assertDeltaCode(
            DeltaDiagnosticCode.INVALID_FORMAT,
            codec.decode(buildWire(0x02, headerInt(wire, 12), payloadOf(wire))),
        )
    }

    @Test
    fun lengthValidationRejectsTruncatedAndMismatchedPayloads() {
        val wire = codec.encode(repetitiveBundle())
        assertDeltaCode(DeltaDiagnosticCode.TRUNCATED, codec.decode(wire.copyOf(10)))
        assertDeltaCode(DeltaDiagnosticCode.LENGTH_MISMATCH, codec.decode(wire + byteArrayOf(0)))
        assertDeltaCode(
            DeltaDiagnosticCode.LENGTH_MISMATCH,
            codec.decode(buildWire(0, headerInt(wire, 12) + 1, payloadOf(wire))),
        )
    }

    @Test
    fun crcMismatchDetectedOnCorruptedWire() {
        val wire = codec.encode(repetitiveBundle())
        val corrupted = wire.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertDeltaCode(DeltaDiagnosticCode.CRC_MISMATCH, codec.decode(corrupted))
    }

    @Test
    fun zipBombAndMalformedDeflateStreamsRejected() {
        val wire = codec.encode(repetitiveBundle())
        val payload = payloadOf(wire)
        val uncompressed = headerInt(wire, 12)

        fun codeOf(candidate: ByteArray): DeltaDiagnosticCode =
            (codec.decode(candidate).exceptionOrNull() as DeltaException).code
        val flag = codec.FLAG_DEFLATE_COMPRESSED
        assertEquals(DeltaDiagnosticCode.SIZE_LIMIT_EXCEEDED, codeOf(buildWire(flag, 16, payload)))
        assertEquals(
            DeltaDiagnosticCode.SIZE_LIMIT_EXCEEDED,
            codeOf(
                buildWire(
                    flag,
                    codec.MAX_UNCOMPRESSED_DELTA_BYTES + 1,
                    payload,
                ),
            ),
        )
        assertTrue(
            codeOf(buildWire(flag, uncompressed, payload.copyOf(payload.size / 2))) in
                setOf(DeltaDiagnosticCode.DECOMPRESS_FAILED, DeltaDiagnosticCode.LENGTH_MISMATCH),
        )
        val dictionary = byteArrayOf(0x78, 0xBB.toByte(), 0, 0, 0, 0) + payload
        assertTrue(
            codeOf(buildWire(flag, uncompressed, dictionary)) in
                setOf(DeltaDiagnosticCode.DECOMPRESS_FAILED, DeltaDiagnosticCode.LENGTH_MISMATCH),
        )
        assertEquals(DeltaDiagnosticCode.PROTO_DECODE_FAILED, codeOf(buildWire(0, 4, byteArrayOf(1, 2, 3, 4))))
        assertEquals(
            DeltaDiagnosticCode.INVALID_FORMAT,
            codeOf(codec.encode(repetitiveBundle().copy(baseStateHashHex = "not-a-hash"))),
        )
    }

    @Test
    fun stateGuardsRejectHashProjectIdKeyAndMarkerMismatches() {
        val base = project(comp("compA", clips = listOf(clip("clipA"))))
        val delta = codec.diff(base, project(comp("compA", clips = listOf(clip("clipA"), clip("clipB")))))
        val otherBase = base.copy(markers = listOf(TimelineMarker("m1", 0L)).toPersistentList())
        assertDeltaCode(DeltaDiagnosticCode.BASE_HASH_MISMATCH, codec.applyDelta(otherBase, delta))
        assertDeltaCode(DeltaDiagnosticCode.PROJECT_ID_MISMATCH) { codec.diff(base, base.copy(projectId = "other")) }
        assertDeltaCode(
            DeltaDiagnosticCode.INVALID_FORMAT,
            codec.applyDelta(base, delta.copy(baseStateHashHex = "xyz")),
        )
        val badPolygons =
            project(comp("compA").copy(polygons = mapOf("wrong" to PolygonShape("polyA")).toPersistentMap()))
        assertDeltaCode(DeltaDiagnosticCode.INTEGRITY_ERROR) { codec.diff(base, badPolygons) }
        assertDeltaCode(DeltaDiagnosticCode.INTEGRITY_ERROR) {
            codec.diff(
                base,
                project(
                    comp("compA"),
                    mediaPool =
                        mapOf("wrong" to mediaAsset("assetA")),
                ),
            )
        }
        val duplicateMarkers =
            project(comp("compA"), markers = listOf(TimelineMarker("m1", 0L), TimelineMarker("m1", 10L)))
        assertDeltaCode(DeltaDiagnosticCode.INTEGRITY_ERROR) { codec.diff(base, duplicateMarkers) }
        val dangling = codec.diff(base, project(comp("compA", clips = listOf(clip("clipA", trackId = "V9")))))
        assertDeltaCode(DeltaDiagnosticCode.INTEGRITY_ERROR, codec.applyDelta(base, dangling))
    }

    // ------------------------------------------------------------------ LAN pairing, framing & chunks

    @Test
    fun pairingCodeValidationAcceptsOnlySixDigits() {
        assertTrue(isValidPairingCode("042917"))
        assertFalse(isValidPairingCode("04291"))
        assertFalse(isValidPairingCode("0429178"))
        assertFalse(isValidPairingCode("04291a"))
        assertTrue(isValidNonceHex(nonceA))
        assertFalse(isValidNonceHex("ABC"))
        assertFalse(isValidNonceHex("00"))
    }

    @Test
    fun pairingProofVerifiesHappyPath() {
        val proof = computePairingProofHex(pairingCode, nonceA, nonceB, "peerA", "CHALLENGE")
        assertEquals(64, proof.length)
        assertTrue(verifyPairingProof(pairingCode, nonceA, nonceB, "peerA", "CHALLENGE", proof))
        assertEquals(48, randomNonceHex(24).length)
        assertTrue(isValidNonceHex(randomNonceHex()))
        assertFailsWith<IllegalArgumentException> { randomNonceHex(4) }
    }

    @Test
    fun pairingProofRejectsWrongInputsAndReflection() {
        val challengeProof = computePairingProofHex(pairingCode, nonceA, nonceB, "peerA", "CHALLENGE")
        assertFalse(verifyPairingProof("654321", nonceA, nonceB, "peerA", "CHALLENGE", challengeProof))
        assertFalse(verifyPairingProof(pairingCode, nonceB, nonceB, "peerA", "CHALLENGE", challengeProof))
        assertFalse(verifyPairingProof(pairingCode, nonceA, nonceB, "peerB", "CHALLENGE", challengeProof))
        assertFalse(verifyPairingProof(pairingCode, nonceA, nonceB, "peerA", "ACCEPT", challengeProof))
        assertFalse(verifyPairingProof(pairingCode, nonceA, nonceB, "peerA", "CHALLENGE", challengeProof.uppercase()))
    }

    @Test
    fun frameCodecRoundTripsAndRejectsCrcCorruption() {
        val request = LanSyncFrame.ChunkRequest("transfer-1", listOf(1, 3))
        val wire = encodeFrame(request)
        assertEquals(request, decodeFrame(wire).getOrThrow())
        val chunk = LanSyncFrame.BundleChunk("t1", 0, 1, crc32(byteArrayOf(1, 2)), byteArrayOf(1, 2))
        assertEquals(chunk, decodeFrame(encodeFrame(chunk)).getOrThrow())
        assertEquals(chunk.hashCode(), chunk.copy(data = byteArrayOf(1, 2)).hashCode())
        val corrupted = wire.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertTrue(decodeFrame(corrupted).isFailure)
        assertTrue(decodeFrame(wire.copyOf(7)).isFailure)
    }

    @Test
    fun splitIntoChunksHandlesExactMultiplePartialTailAndOversize() {
        val exact = splitIntoChunks("t1", ByteArray(64), chunkSizeBytes = 32)
        assertEquals(2, exact.size)
        assertTrue(exact.all { it.data.size == 32 })
        val partial = splitIntoChunks("t1", ByteArray(70), chunkSizeBytes = 32)
        assertEquals(3, partial.size)
        assertEquals(6, partial.last().data.size)
        assertEquals(2, partial.last().chunkIndex)
        assertEquals(3, partial.last().totalChunks)
        assertFailsWith<IllegalArgumentException> { splitIntoChunks("t1", ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> {
            splitIntoChunks(
                "t1",
                ByteArray(10),
                chunkSizeBytes =
                    MAX_CHUNK_BYTES + 1,
            )
        }
        assertFailsWith<IllegalArgumentException> { splitIntoChunks("", ByteArray(10)) }
        assertFailsWith<IllegalArgumentException> {
            splitIntoChunks(
                "t1",
                ByteArray(MAX_CHUNK_BYTES + 1),
                chunkSizeBytes = 1,
            )
        }
    }

    @Test
    fun chunkReassemblerHandlesOutOfOrderDuplicatesAndMissing() {
        val wire = ByteArray(100) { it.toByte() }
        val chunks = splitIntoChunks("t1", wire, chunkSizeBytes = 30)
        val reassembler = ChunkReassembler("t1", wire.size, chunks.size, sha256Hex(wire))
        assertEquals(listOf(0, 1, 2, 3), reassembler.missingChunkIndices())
        assertTrue(reassembler.ingest(chunks[2]))
        assertTrue(reassembler.ingest(chunks[0]))
        assertTrue(reassembler.ingest(chunks[0]))
        assertEquals(2, reassembler.receivedCount)
        assertEquals(listOf(1, 3), reassembler.missingChunkIndices())
        assertTrue(reassembler.assemble().isFailure)
        assertTrue(reassembler.ingest(chunks[3]))
        assertTrue(reassembler.ingest(chunks[1]))
        assertTrue(reassembler.isComplete)
        assertContentEquals(wire, reassembler.assemble().getOrThrow())
    }

    @Test
    fun chunkReassemblerRejectsBadCrcOversizeAndShaMismatch() {
        val wire = ByteArray(40) { it.toByte() }
        val chunks = splitIntoChunks("t1", wire, chunkSizeBytes = 20)
        val reassembler = ChunkReassembler("t1", wire.size, chunks.size, sha256Hex(wire))
        assertFalse(reassembler.ingest(chunks[0].copy(crc32 = chunks[0].crc32 + 1)))
        assertFalse(reassembler.ingest(chunks[0].copy(data = ByteArray(MAX_CHUNK_BYTES + 1))))
        assertTrue(reassembler.ingest(chunks[0]))
        val fatData = ByteArray(30)
        assertFalse(reassembler.ingest(chunks[1].copy(data = fatData, crc32 = crc32(fatData))))
        val wrongSha = ChunkReassembler("t1", wire.size, chunks.size, "0".repeat(64))
        chunks.forEach { assertTrue(wrongSha.ingest(it)) }
        assertTrue(wrongSha.assemble().isFailure)
        assertFailsWith<IllegalArgumentException> { ChunkReassembler("", 1, 1, sha256Hex(wire)) }
        assertFailsWith<IllegalArgumentException> { ChunkReassembler("t1", 0, 1, sha256Hex(wire)) }
        assertFailsWith<IllegalArgumentException> { ChunkReassembler("t1", 1, 1, "zz") }
    }

    @Test
    fun bundleOfferValidationRejectsInconsistentOffers() {
        val wire = ByteArray(100)
        val good = LanSyncFrame.BundleOffer("t1", "p1", hashA, hashB, wire.size, 32, 4, sha256Hex(wire))
        assertNull(session.validateBundleOffer(good, hashA))
        assertNotNull(session.validateBundleOffer(good.copy(baseStateHashHex = hashB), hashA))
        assertNotNull(session.validateBundleOffer(good.copy(totalChunks = 5), hashA))
        assertNotNull(session.validateBundleOffer(good.copy(chunkSizeBytes = 0), hashA))
        assertNotNull(session.validateBundleOffer(good.copy(targetStateHashHex = "zz"), hashA))
        assertNotNull(session.validateBundleOffer(good.copy(projectId = ""), hashA))
        assertNotNull(session.validateBundleOffer(good.copy(bundleSha256Hex = "short"), hashA))
    }

    @Test
    fun protocolVersionMismatchFailsHandshake() {
        val transport = LoopbackPeerSyncTransport()
        runBlocking {
            transport.send(
                sender.peerId,
                encodeFrame(LanSyncFrame.Hello(sender.copy(protocolVersion = 99), nonceA, hashA)),
            )
            assertTrue(session.receiveDeltaBundle(receiver, pairingCode, hashA, transport).isFailure)
        }
    }

    // ------------------------------------------------------------------ loopback end-to-end

    @Test
    fun loopbackCleanTransferAppliesDeltaEndToEnd() {
        val base = project(comp("compA", clips = listOf(clip("clipA"))))
        val target =
            project(
                comp("compA", clips = listOf(clip("clipA"), clip("clipB"))),
                markers = listOf(TimelineMarker("m1", 1L)),
            )
        val (sendResult, receiveResult) = runSync(base, target, LoopbackPeerSyncTransport())
        assertTrue(sendResult.isSuccess)
        assertTrue(receiveResult.isSuccess)
        assertEquals(target, applyReceived(base, receiveResult.getOrThrow()))
    }

    @Test
    fun loopbackDroppedChunksRecoveredByRetry() {
        val base = project(comp("compA"))
        val bigText = "x".repeat(40_000)
        val target =
            project(comp("compA", clips = listOf(clip("clipA", payload = TextClipPayload(TextSource(text = bigText))))))
        val transport = LoopbackPeerSyncTransport(LoopbackFaultConfig(dropEveryNth = 2))
        val (sendResult, receiveResult) = runSync(base, target, transport, compress = false)
        assertTrue(sendResult.isSuccess)
        assertTrue(receiveResult.isSuccess)
        assertEquals(target, applyReceived(base, receiveResult.getOrThrow()))
    }

    @Test
    fun loopbackReverseOrderAndDuplicatesStillComplete() {
        val base = project(comp("compA"))
        val target = project(comp("compA", clips = listOf(clip("clipA"), clip("clipB"))))
        val transport = LoopbackPeerSyncTransport(LoopbackFaultConfig(duplicateEveryNth = 1, reverseChunkOrder = true))
        val (sendResult, receiveResult) = runSync(base, target, transport)
        assertTrue(sendResult.isSuccess)
        assertTrue(receiveResult.isSuccess)
        assertEquals(target, applyReceived(base, receiveResult.getOrThrow()))
    }

    @Test
    fun wrongPairingCodeAbortsWithPairReject() {
        val base = project(comp("compA"))
        val target = project(comp("compA", clips = listOf(clip("clipA"))))
        val (sendResult, receiveResult) =
            runSync(
                base,
                target,
                LoopbackPeerSyncTransport(),
                senderCode = "111111",
                receiverCode = "222222",
            )
        assertTrue(sendResult.isFailure)
        assertTrue(receiveResult.isFailure)
    }
}
