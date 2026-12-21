/*
 * Kinetix3D Studio - core-model
 * TASK-061 WS-1: JUnit 5 tests for PreCompHelper.
 */

package com.kinetix3d.model

import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Task061PreCompHelperTest {
    private val settings = CompSettings(width = 1920, height = 1080, fps = 30.0)

    private fun curve(vararg keys: Pair<Long, Float>): KeyframeCurve<Float> =
        KeyframeCurve(keyframes = keys.map { (timeUs, value) -> Keyframe(timeUs, value) })

    private fun clip(
        clipId: String,
        trackId: String = "V1",
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 1_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = timelineOutUs - timelineInUs,
        payload: ClipPayload = VideoClipPayload,
        timeRemap: TimeRemapSpec = TimeRemapSpec.ConstantRate(1f),
        reversed: Boolean = false,
        parentClipId: String? = null,
        matteSourceClipId: String? = null,
        transform: TransformBlock = TransformBlock(),
        nodeGraph: NodeGraph = NodeGraph(),
        audio: ClipAudioSpec = ClipAudioSpec(),
    ): ClipNode =
        ClipNode(
            clipId = clipId,
            trackId = trackId,
            timelineInUs = timelineInUs,
            timelineOutUs = timelineOutUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            payload = payload,
            timeRemap = timeRemap,
            reversed = reversed,
            parentClipId = parentClipId,
            matteSourceClipId = matteSourceClipId,
            transform = transform,
            nodeGraph = nodeGraph,
            audio = audio,
        )

    private fun preCompClip(
        clipId: String,
        targetCompId: String,
        timelineInUs: Long = 0L,
        timelineOutUs: Long = 1_000_000L,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = timelineOutUs - timelineInUs,
        collapseTransformations: Boolean = false,
    ): ClipNode =
        clip(
            clipId = clipId,
            timelineInUs = timelineInUs,
            timelineOutUs = timelineOutUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            payload = PreCompClipPayload(targetCompId, collapseTransformations),
        )

    private fun maskGraph(
        targetPolygonId: String? = null,
        booleanOtherPolygonId: String? = null,
    ): NodeGraph =
        NodeGraph(
            nodes =
                persistentMapOf(
                    "mask" to
                        GraphNode(
                            nodeId = "mask",
                            schemaId = "kinetix.mask",
                            inputs =
                                buildMap<String, NodeInput> {
                                    targetPolygonId?.let { put("targetPolygonId", NodeInput.Literal(it)) }
                                    booleanOtherPolygonId?.let { put("booleanOtherPolygonId", NodeInput.Literal(it)) }
                                }.toPersistentMap(),
                        ),
                ),
        )

    private fun comp(
        compId: String,
        name: String = compId,
        tracks: List<TrackNode> = listOf(TrackNode("V1", TrackType.VIDEO)),
        clips: List<ClipNode> = emptyList(),
        transitions: List<CutTransition> = emptyList(),
        polygons: Map<String, PolygonShape> = emptyMap(),
    ): CompositionGraph =
        CompositionGraph(
            compositionId = compId,
            name = name,
            settings = settings,
            clips = clips.associateBy { it.clipId }.toPersistentMap(),
            tracks = tracks.toPersistentList(),
            transitions = transitions.toPersistentList(),
            polygons = polygons.toPersistentMap(),
        )

    private fun state(
        vararg comps: CompositionGraph,
        activeCompId: String = comps.first().compositionId,
    ): ProjectState =
        ProjectState(
            projectId = "task061",
            settings = settings,
            compositions = comps.associateBy { it.compositionId }.toPersistentMap(),
            activeCompId = activeCompId,
        )

    private fun codes(result: PreCompMutationResult): List<PreCompDiagnosticCode> = result.diagnostics.map { it.code }

    private fun graphCodes(result: PreCompValidationResult): List<PreCompDiagnosticCode> =
        result.diagnostics.map { it.code }

    private fun createResult(
        parent: CompositionGraph,
        clipIds: Set<String>,
        subCompId: String = "sub",
        children: List<CompositionGraph> = emptyList(),
    ): PreCompMutationResult {
        val comps = listOf(parent) + children
        return PreCompHelper.createPreCompFromClips(state(*comps.toTypedArray()), clipIds, subCompId, "Sub $subCompId")
    }

    private fun unpackTrimmed(
        child: ClipNode,
        preInUs: Long,
        preSourceInUs: Long,
        preOutUs: Long,
        preSourceOutUs: Long,
    ): ClipNode {
        val parentClip =
            preCompClip(
                clipId = "pc",
                targetCompId = "sub",
                timelineInUs = preInUs,
                timelineOutUs = preOutUs,
                sourceInUs = preSourceInUs,
                sourceOutUs = preSourceOutUs,
            )
        val s = state(comp("main", clips = listOf(parentClip)), comp("sub", clips = listOf(child)))
        val result = PreCompHelper.unPreComp(s, "pc", pruneOrphanSubComp = false)
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        return result.state
            .activeComposition()
            .clips
            .getValue(child.clipId)
    }

    private fun chainComps(
        prefix: String,
        length: Int,
    ): List<CompositionGraph> =
        (0 until length).map { index ->
            val id = "$prefix$index"
            val nextId = if (index + 1 < length) "$prefix${index + 1}" else null
            comp(id, clips = listOfNotNull(nextId?.let { preCompClip("${id}_pc", it) }))
        }

    @Test
    fun `createPreCompFromClips uses a tight window and normalizes offsets`() {
        val parent =
            comp(
                "main",
                tracks = listOf(TrackNode("V1", TrackType.VIDEO), TrackNode("V2", TrackType.VIDEO)),
                clips =
                    listOf(
                        clip("a", "V2", 1_000L, 3_000L, 100L, 900L),
                        clip("b", "V1", 2_000L, 5_000L, 50L, 1_050L),
                    ),
            )
        val result = createResult(parent, setOf("a", "b"))
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val parentAfter = result.state.activeComposition()
        val preComp = parentAfter.clips.getValue("precomp_sub")
        assertEquals(1_000L, preComp.timelineInUs)
        assertEquals(5_000L, preComp.timelineOutUs)
        assertEquals(0L, preComp.sourceInUs)
        assertEquals(4_000L, preComp.sourceOutUs)
        assertEquals("V1", preComp.trackId)
        val sub = result.state.compositions.getValue("sub")
        assertEquals(0L, sub.clips.getValue("a").timelineInUs)
        assertEquals(2_000L, sub.clips.getValue("a").timelineOutUs)
        assertEquals(1_000L, sub.clips.getValue("b").timelineInUs)
        assertEquals(4_000L, sub.clips.getValue("b").timelineOutUs)
        assertEquals(100L, sub.clips.getValue("a").sourceInUs)
        assertEquals("main", result.state.activeCompId)
    }

    @Test
    fun `createPreCompFromClips preserves referenced track types and parent order`() {
        val parent =
            comp(
                "main",
                tracks =
                    listOf(
                        TrackNode("A1", TrackType.AUDIO),
                        TrackNode("V2", TrackType.VIDEO),
                        TrackNode("V1", TrackType.VIDEO),
                    ),
                clips = listOf(clip("v", "V1"), clip("aud", "A1", payload = AudioClipPayload)),
            )
        val result = createResult(parent, setOf("v", "aud"))
        assertTrue(result.isSuccess)
        val sub = result.state.compositions.getValue("sub")
        assertEquals(listOf("A1", "V1"), sub.tracks.map { it.trackId })
        assertEquals(listOf(TrackType.AUDIO, TrackType.VIDEO), sub.tracks.map { it.type })
        assertEquals(
            "A1",
            result.state
                .activeComposition()
                .clips
                .getValue("precomp_sub")
                .trackId,
        )
    }

    @Test
    fun `createPreCompFromClips clears dangling references on moved clips`() {
        val parent =
            comp(
                "main",
                clips =
                    listOf(
                        clip("a", parentClipId = "b", matteSourceClipId = "outside"),
                        clip("b"),
                        clip("outside"),
                    ),
            )
        val result = createResult(parent, setOf("a", "b"))
        assertTrue(result.isSuccess)
        val sub = result.state.compositions.getValue("sub")
        assertEquals("b", sub.clips.getValue("a").parentClipId)
        assertNull(sub.clips.getValue("a").matteSourceClipId)
    }

    @Test
    fun `createPreCompFromClips clears references to moved clips on siblings`() {
        val parent =
            comp(
                "main",
                clips =
                    listOf(
                        clip("moved"),
                        clip("sibling", parentClipId = "moved", matteSourceClipId = "moved"),
                    ),
            )
        val result = createResult(parent, setOf("moved"))
        assertTrue(result.isSuccess)
        val sibling =
            result.state
                .activeComposition()
                .clips
                .getValue("sibling")
        assertNull(sibling.parentClipId)
        assertNull(sibling.matteSourceClipId)
    }

    @Test
    fun `createPreCompFromClips rejects invalid selections without mutating state`() {
        val base = comp("main", clips = listOf(clip("a")))
        val baseState = state(base)
        val empty = PreCompHelper.createPreCompFromClips(baseState, emptySet(), "sub", "Sub")
        assertEquals(listOf(PreCompDiagnosticCode.EMPTY_SELECTION), codes(empty))
        assertTrue(empty.state === baseState)
        val missing = createResult(base, setOf("ghost"))
        assertEquals(listOf(PreCompDiagnosticCode.MISSING_CLIP), codes(missing))
        val duplicate = createResult(base, setOf("a"), subCompId = "main")
        assertEquals(listOf(PreCompDiagnosticCode.DUPLICATE_SUBCOMP_ID), codes(duplicate))
        val collision = createResult(comp("main", clips = listOf(clip("a"), clip("precomp_sub"))), setOf("a"))
        assertEquals(listOf(PreCompDiagnosticCode.DUPLICATE_SUBCOMP_ID), codes(collision))
    }

    @Test
    fun `createPreCompFromClips rejects clips on unknown tracks`() {
        val parent = comp("main", clips = listOf(clip("a", trackId = "V9")))
        val result = createResult(parent, setOf("a"))
        assertEquals(listOf(PreCompDiagnosticCode.MISSING_TRACK), codes(result))
    }

    @Test
    fun `createPreCompFromClips migrates internal transitions and drops cross-boundary ones`() {
        val parent =
            comp(
                "main",
                clips = listOf(clip("a"), clip("b", timelineInUs = 1_000L), clip("c", timelineInUs = 2_000L)),
                transitions =
                    listOf(
                        CutTransition("t1", "a", "b", 100_000L),
                        CutTransition("t2", "b", "c", 100_000L),
                    ),
            )
        val result = createResult(parent, setOf("a", "b"))
        assertTrue(result.isSuccess)
        val sub = result.state.compositions.getValue("sub")
        assertEquals(listOf("t1"), sub.transitions.map { it.transitionId })
        assertEquals("a", sub.transitions.single().outgoingClipId)
        assertTrue(
            result.state
                .activeComposition()
                .transitions
                .isEmpty(),
        )
    }

    @Test
    fun `createPreCompFromClips migrates transitive polygons and prunes unreferenced ones`() {
        val parent =
            comp(
                "main",
                clips =
                    listOf(
                        clip(
                            "moved",
                            payload = PolygonClipPayload("p1"),
                            nodeGraph = maskGraph(targetPolygonId = "p3"),
                        ),
                        clip("stays", payload = PolygonClipPayload("p4")),
                    ),
                polygons =
                    mapOf(
                        "p1" to PolygonShape("p1", booleanOtherPolygonId = "p2"),
                        "p2" to PolygonShape("p2"),
                        "p3" to PolygonShape("p3"),
                        "p4" to PolygonShape("p4"),
                        "orphan" to PolygonShape("orphan"),
                    ),
            )
        val result = createResult(parent, setOf("moved"))
        assertTrue(result.isSuccess)
        val sub = result.state.compositions.getValue("sub")
        assertEquals(setOf("p1", "p2", "p3"), sub.polygons.keys)
        assertEquals(
            setOf("p4"),
            result.state
                .activeComposition()
                .polygons.keys,
        )
    }

    @Test
    fun `unPreComp shifts children by the pre-comp source offset`() {
        val parentClip =
            preCompClip(
                "pc",
                "sub",
                timelineInUs = 5_000L,
                timelineOutUs = 15_000L,
                sourceInUs = 2_000L,
                sourceOutUs = 12_000L,
            )
        val child = clip("c", timelineInUs = 1_000L, timelineOutUs = 11_000L, sourceOutUs = 10_000L)
        val s = state(comp("main", clips = listOf(parentClip)), comp("sub", clips = listOf(child)))
        val result = PreCompHelper.unPreComp(s, "pc")
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val unpacked =
            result.state
                .activeComposition()
                .clips
                .getValue("c")
        assertEquals(5_000L, unpacked.timelineInUs)
        assertEquals(14_000L, unpacked.timelineOutUs)
        assertEquals(1_000L, unpacked.sourceInUs)
        assertEquals(10_000L, unpacked.sourceOutUs)
        assertFalse("sub" in result.state.compositions)
    }

    @Test
    fun `unPreComp trims constant-rate children with exact parity`() {
        val twoX =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 0L,
                sourceOutUs = 20_000L,
                timeRemap = TimeRemapSpec.ConstantRate(2f),
            )
        val head2 = unpackTrimmed(twoX, 5_000L, 2_000L, 25_000L, 22_000L)
        assertEquals(2_000L, head2.sourceInUs)
        assertEquals(20_000L, head2.sourceOutUs)
        assertEquals(5_000L, head2.timelineInUs)
        assertEquals(14_000L, head2.timelineOutUs)
        val tail2 = unpackTrimmed(twoX, 0L, 0L, 10_000L, 10_000L)
        assertEquals(0L, tail2.sourceInUs)
        assertEquals(18_000L, tail2.sourceOutUs)
        val both2 = unpackTrimmed(twoX, 5_000L, 2_000L, 10_000L, 7_000L)
        assertEquals(2_000L, both2.sourceInUs)
        assertEquals(12_000L, both2.sourceOutUs)
    }

    @Test
    fun `unPreComp trims half-speed children with parity and one microsecond drift`() {
        val half =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 0L,
                sourceOutUs = 5_000L,
                timeRemap = TimeRemapSpec.ConstantRate(0.5f),
            )
        val head = unpackTrimmed(half, 5_000L, 2_000L, 25_000L, 22_000L)
        assertEquals(500L, head.sourceInUs)
        assertEquals(5_000L, head.sourceOutUs)
        val tail = unpackTrimmed(half, 0L, 0L, 10_000L, 10_000L)
        assertEquals(0L, tail.sourceInUs)
        assertEquals(4_500L, tail.sourceOutUs)
        val both = unpackTrimmed(half, 5_000L, 2_000L, 10_000L, 7_000L)
        assertEquals(500L, both.sourceInUs)
        assertEquals(3_000L, both.sourceOutUs)
        // Odd head trim (2001 us at 0.5x) truncates 1000.5 -> 1000: at most 1 us drift.
        val fractional = unpackTrimmed(half, 5_000L, 3_001L, 25_000L, 20_000L)
        assertEquals(1_000L, fractional.sourceInUs)
        assertTrue(abs(fractional.sourceInUs.toDouble() - 1_000.5) <= 1.0)
    }

    @Test
    fun `unPreComp trims reversed children on the correct source edge`() {
        val reversed =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 0L,
                sourceOutUs = 10_000L,
                reversed = true,
            )
        val head = unpackTrimmed(reversed, 5_000L, 2_000L, 25_000L, 22_000L)
        assertEquals(0L, head.sourceInUs)
        assertEquals(9_000L, head.sourceOutUs)
        val tail = unpackTrimmed(reversed, 0L, 0L, 10_000L, 10_000L)
        assertEquals(1_000L, tail.sourceInUs)
        assertEquals(10_000L, tail.sourceOutUs)
    }

    @Test
    fun `unPreComp drops children fully outside the window`() {
        val parentClip =
            preCompClip(
                "pc",
                "sub",
                timelineInUs = 5_000L,
                timelineOutUs = 10_000L,
                sourceInUs = 5_000L,
                sourceOutUs = 10_000L,
            )
        val before = clip("before", timelineInUs = 0L, timelineOutUs = 1_000L)
        val inside = clip("inside", timelineInUs = 9_000L, timelineOutUs = 11_000L)
        val s = state(comp("main", clips = listOf(parentClip)), comp("sub", clips = listOf(before, inside)))
        val result = PreCompHelper.unPreComp(s, "pc")
        assertTrue(result.isSuccess)
        val parent = result.state.activeComposition()
        assertNull(parent.clips["before"])
        assertEquals(9_000L, parent.clips.getValue("inside").timelineInUs)
        assertEquals(10_000L, parent.clips.getValue("inside").timelineOutUs)
    }

    @Test
    fun `unPreComp rejects remapped reversed and freeze-frame parents`() {
        fun unpack(parentClip: ClipNode): PreCompMutationResult {
            val sub = comp("sub", clips = listOf(clip("c")))
            return PreCompHelper.unPreComp(state(comp("main", clips = listOf(parentClip)), sub), parentClip.clipId)
        }
        val remapped = unpack(preCompClip("pc", "sub").copy(timeRemap = TimeRemapSpec.ConstantRate(2f)))
        assertEquals(listOf(PreCompDiagnosticCode.UNSUPPORTED_REMAP_UNPACK), codes(remapped))
        val reversed = unpack(preCompClip("pc", "sub").copy(reversed = true))
        assertEquals(listOf(PreCompDiagnosticCode.UNSUPPORTED_REMAP_UNPACK), codes(reversed))
        val freeze = unpack(preCompClip("pc", "sub", sourceInUs = 500L, sourceOutUs = 500L))
        assertEquals(listOf(PreCompDiagnosticCode.UNSUPPORTED_REMAP_UNPACK), codes(freeze))
    }

    @Test
    fun `unPreComp rejects partially trimmed velocity ramps but keeps contained ones`() {
        val curve = curve(0L to 1f, 1_000_000L to 4f)
        val ramped =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 0L,
                sourceOutUs = 10_000L,
                timeRemap = TimeRemapSpec.VelocityBezierCurve(curve),
            )
        val parentClip = preCompClip("pc", "sub", 5_000L, 25_000L, 2_000L, 22_000L)
        val s = state(comp("main", clips = listOf(parentClip)), comp("sub", clips = listOf(ramped)))
        val rejected = PreCompHelper.unPreComp(s, "pc")
        assertEquals(listOf(PreCompDiagnosticCode.UNSUPPORTED_CHILD_SPEED_RAMP_TRIM), codes(rejected))
        assertTrue(rejected.state === s)

        val fullParent = preCompClip("pc", "sub", 0L, 20_000L, 0L, 20_000L)
        val containedState = state(comp("main", clips = listOf(fullParent)), comp("sub", clips = listOf(ramped)))
        val contained = PreCompHelper.unPreComp(containedState, "pc")
        assertTrue(contained.isSuccess, contained.diagnostics.joinToString { it.message })
        val unpacked =
            contained.state
                .activeComposition()
                .clips
                .getValue("c")
        assertEquals(0L, unpacked.sourceInUs)
        assertEquals(10_000L, unpacked.sourceOutUs)
        assertEquals(ramped.timeRemap, unpacked.timeRemap)
    }

    @Test
    fun `unPreComp remaps colliding clip ids and clears dropped references`() {
        val parentClip = preCompClip("pc", "sub", 0L, 10_000L, 0L, 10_000L)
        val child =
            clip(
                "leaf",
                timelineInUs = 1_000L,
                timelineOutUs = 2_000L,
                sourceOutUs = 1_000L,
                parentClipId = "shared",
                matteSourceClipId = "gone",
            )
        val s =
            state(
                comp("main", clips = listOf(parentClip, clip("shared"))),
                comp(
                    "sub",
                    clips =
                        listOf(
                            clip("shared", timelineInUs = 1_000L, timelineOutUs = 2_000L, sourceOutUs = 1_000L),
                            child,
                            clip("gone", timelineInUs = 50_000L, timelineOutUs = 51_000L),
                        ),
                ),
            )
        val result = PreCompHelper.unPreComp(s, "pc")
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val parent = result.state.activeComposition()
        assertEquals("pc_shared", parent.clips.getValue("leaf").parentClipId)
        assertNull(parent.clips.getValue("leaf").matteSourceClipId)
        assertTrue("shared" in parent.clips)
        assertTrue("pc_shared" in parent.clips)
    }

    @Test
    fun `unPreComp remaps folder hierarchy and clears missing folders`() {
        val parentClip = preCompClip("pc", "sub", 0L, 10_000L, 0L, 10_000L)
        val s =
            state(
                comp(
                    "main",
                    tracks = listOf(TrackNode("V1", TrackType.AUDIO), TrackNode("F", TrackType.AUDIO)),
                    clips = listOf(parentClip),
                ),
                comp(
                    "sub",
                    tracks =
                        listOf(
                            TrackNode("V1", TrackType.VIDEO),
                            TrackNode("F", TrackType.FOLDER),
                            TrackNode("V2", TrackType.VIDEO, parentFolderId = "F"),
                            TrackNode("V3", TrackType.VIDEO, parentFolderId = "ghost"),
                        ),
                    clips =
                        listOf(
                            clip("onV2", "V2", 0L, 1_000L),
                            clip("onV3", "V3", 0L, 1_000L),
                        ),
                ),
            )
        val result = PreCompHelper.unPreComp(s, "pc")
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val parent = result.state.activeComposition()
        assertEquals("V2", parent.clips.getValue("onV2").trackId)
        assertEquals("pc_F", parent.tracks.first { it.trackId == "V2" }.parentFolderId)
        assertEquals(TrackType.FOLDER, parent.tracks.first { it.trackId == "pc_F" }.type)
        assertNull(parent.tracks.first { it.trackId == "V3" }.parentFolderId)
        assertTrue(parent.tracks.any { it.trackId == "pc_V1" && it.type == TrackType.VIDEO })
    }

    @Test
    fun `unPreComp migrates polygons and remaps colliding polygon ids`() {
        val parent =
            comp(
                "main",
                clips =
                    listOf(
                        clip(
                            "moved",
                            payload = PolygonClipPayload("p1"),
                            nodeGraph = maskGraph(targetPolygonId = "p1", booleanOtherPolygonId = "p2"),
                        ),
                    ),
                polygons =
                    mapOf(
                        "p1" to PolygonShape("p1", booleanOtherPolygonId = "p2"),
                        "p2" to PolygonShape("p2"),
                    ),
            )
        val created = createResult(parent, setOf("moved"))
        assertTrue(created.isSuccess)
        val withConflict =
            created.state
                .activeComposition()
                .copy(
                    polygons =
                        created.state.activeComposition().polygons.putting(
                            "p1",
                            PolygonShape("p1", name = "Conflict"),
                        ),
                )
        val conflicted =
            created.state.copy(compositions = created.state.compositions.putting("main", withConflict))
        val result = PreCompHelper.unPreComp(conflicted, "precomp_sub")
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val after = result.state.activeComposition()
        assertEquals("Conflict", after.polygons.getValue("p1").name)
        val moved = after.clips.getValue("moved")
        assertEquals(PolygonClipPayload("precomp_sub_p1"), moved.payload)
        assertEquals(
            NodeInput.Literal("precomp_sub_p1"),
            moved.nodeGraph.nodes
                .getValue("mask")
                .inputs
                .getValue("targetPolygonId"),
        )
        assertEquals(
            NodeInput.Literal("p2"),
            moved.nodeGraph.nodes
                .getValue("mask")
                .inputs
                .getValue("booleanOtherPolygonId"),
        )
        assertEquals("p2", after.polygons.getValue("precomp_sub_p1").booleanOtherPolygonId)
    }

    @Test
    fun `unPreComp shifts clip-local keyframes after a head trim`() {
        val transform =
            TransformBlock(curves = mapOf("opacity" to curve(500L to 0f, 2_000L to 1f)))
        val graph =
            NodeGraph(
                nodes =
                    persistentMapOf(
                        "gain" to
                            GraphNode(
                                nodeId = "gain",
                                schemaId = "kinetix.gain",
                                params = persistentMapOf("gain" to ParamChannel(curve = curve(700L to 0.5f))),
                            ),
                    ),
            )
        val audio =
            ClipAudioSpec(volumeCurve = curve(900L to 0f), panCurve = curve(1_100L to 1f))
        val child =
            clip(
                "c",
                timelineInUs = 1_000L,
                timelineOutUs = 11_000L,
                sourceInUs = 0L,
                sourceOutUs = 10_000L,
                transform = transform,
                nodeGraph = graph,
                audio = audio,
            )
        val parentClip = preCompClip("pc", "sub", 5_000L, 25_000L, 2_000L, 22_000L)
        val s = state(comp("main", clips = listOf(parentClip)), comp("sub", clips = listOf(child)))
        val result = PreCompHelper.unPreComp(s, "pc")
        assertTrue(result.isSuccess, result.diagnostics.joinToString { it.message })
        val unpacked =
            result.state
                .activeComposition()
                .clips
                .getValue("c")
        assertEquals(
            listOf(-500L, 1_000L),
            unpacked.transform.curves
                .getValue("opacity")
                .keyframes
                .map { it.timeUs },
        )
        assertEquals(
            listOf(-300L),
            unpacked.nodeGraph.nodes
                .getValue("gain")
                .params
                .getValue("gain")
                .curve
                ?.keyframes
                ?.map { it.timeUs },
        )
        assertEquals(
            listOf(-100L),
            unpacked.audio.volumeCurve
                ?.keyframes
                ?.map { it.timeUs },
        )
        assertEquals(
            listOf(100L),
            unpacked.audio.panCurve
                ?.keyframes
                ?.map { it.timeUs },
        )
    }

    @Test
    fun `unPreComp prunes orphans and keeps shared sub-compositions`() {
        val sub = comp("sub", clips = listOf(clip("c")))
        val single = state(comp("main", clips = listOf(preCompClip("pc", "sub"))), sub)
        val pruned = PreCompHelper.unPreComp(single, "pc")
        assertTrue(pruned.isSuccess)
        assertFalse("sub" in pruned.state.compositions)

        val shared =
            state(
                comp("main", clips = listOf(preCompClip("pc1", "sub"), preCompClip("pc2", "sub"))),
                sub,
            )
        val kept = PreCompHelper.unPreComp(shared, "pc1", pruneOrphanSubComp = false)
        assertTrue(kept.isSuccess)
        assertTrue("sub" in kept.state.compositions)
        val last = PreCompHelper.unPreComp(kept.state, "pc2")
        assertTrue(last.isSuccess)
        assertFalse("sub" in last.state.compositions)
    }

    @Test
    fun `unPreComp rejects non-pre-comp clips and missing targets`() {
        val plain = state(comp("main", clips = listOf(clip("plain"))))
        assertEquals(listOf(PreCompDiagnosticCode.NOT_A_PRECOMP_CLIP), codes(PreCompHelper.unPreComp(plain, "plain")))
        val dangling = state(comp("main", clips = listOf(preCompClip("pc", "ghost"))))
        assertEquals(listOf(PreCompDiagnosticCode.MISSING_TARGET_COMP), codes(PreCompHelper.unPreComp(dangling, "pc")))
    }

    @Test
    fun `toggleCollapseTransformations flips the flag and validates the clip`() {
        val base = state(comp("main", clips = listOf(preCompClip("pc", "sub"), clip("plain"))), comp("sub"))
        val on = PreCompHelper.toggleCollapseTransformations(base, "pc")
        assertTrue(on.isSuccess)
        val payload =
            on.state
                .activeComposition()
                .clips
                .getValue("pc")
                .payload as PreCompClipPayload
        assertTrue(payload.collapseTransformations)
        val off = PreCompHelper.toggleCollapseTransformations(on.state, "pc")
        assertFalse(
            (
                off.state
                    .activeComposition()
                    .clips
                    .getValue("pc")
                    .payload as PreCompClipPayload
            ).collapseTransformations,
        )
        assertEquals(
            listOf(PreCompDiagnosticCode.MISSING_CLIP),
            codes(PreCompHelper.toggleCollapseTransformations(base, "ghost")),
        )
        assertEquals(
            listOf(PreCompDiagnosticCode.NOT_A_PRECOMP_CLIP),
            codes(PreCompHelper.toggleCollapseTransformations(base, "plain")),
        )
    }

    @Test
    fun `setActiveComposition switches valid ids and rejects missing ones`() {
        val base = state(comp("main"), comp("sub"), activeCompId = "main")
        val switched = PreCompHelper.setActiveComposition(base, "sub")
        assertTrue(switched.isSuccess)
        assertEquals("sub", switched.state.activeCompId)
        val missing = PreCompHelper.setActiveComposition(base, "ghost")
        assertEquals(listOf(PreCompDiagnosticCode.MISSING_TARGET_COMP), codes(missing))
        assertEquals("main", missing.state.activeCompId)
    }

    @Test
    fun `validatePreCompGraph accepts a shared diamond dag`() {
        val s =
            state(
                comp("root", clips = listOf(preCompClip("r1", "a"), preCompClip("r2", "b"))),
                comp("a", clips = listOf(preCompClip("a1", "d"))),
                comp("b", clips = listOf(preCompClip("b1", "d"))),
                comp("d", clips = listOf(clip("leaf"))),
            )
        val result = PreCompHelper.validatePreCompGraph(s)
        assertTrue(result.isValid, result.diagnostics.joinToString { it.message })
        assertEquals(2, result.maxObservedDepth)
    }

    @Test
    fun `validatePreCompGraph reports depth through a memoized shared subgraph`() {
        val chain = chainComps("deep", 9)
        val extra =
            listOf(
                comp("mRoot", clips = listOf(preCompClip("m_pc", "nMid"))),
                comp("nMid", clips = listOf(preCompClip("n_pc", "deep0"))),
            )
        val s = state(*(chain + extra).toTypedArray())
        val result = PreCompHelper.validatePreCompGraph(s)
        assertTrue(PreCompDiagnosticCode.MAX_DEPTH_EXCEEDED in graphCodes(result))
        assertTrue(result.maxObservedDepth > PreCompHelper.DEFAULT_MAX_DEPTH)
    }

    @Test
    fun `validatePreCompGraph detects a self cycle`() {
        val s = state(comp("a", clips = listOf(preCompClip("self", "a"))))
        assertTrue(PreCompDiagnosticCode.CYCLE_DETECTED in graphCodes(PreCompHelper.validatePreCompGraph(s)))
    }

    @Test
    fun `validatePreCompGraph detects a two hop cycle`() {
        val s =
            state(
                comp("a", clips = listOf(preCompClip("a_pc", "b"))),
                comp("b", clips = listOf(preCompClip("b_pc", "a"))),
            )
        assertTrue(PreCompDiagnosticCode.CYCLE_DETECTED in graphCodes(PreCompHelper.validatePreCompGraph(s)))
    }

    @Test
    fun `validatePreCompGraph detects a three hop cycle`() {
        val s =
            state(
                comp("a", clips = listOf(preCompClip("a_pc", "b"))),
                comp("b", clips = listOf(preCompClip("b_pc", "c"))),
                comp("c", clips = listOf(preCompClip("c_pc", "a"))),
            )
        assertTrue(PreCompDiagnosticCode.CYCLE_DETECTED in graphCodes(PreCompHelper.validatePreCompGraph(s)))
    }

    @Test
    fun `validatePreCompGraph reports dangling targets`() {
        val s = state(comp("a", clips = listOf(preCompClip("a_pc", "ghost"))))
        assertEquals(
            listOf(PreCompDiagnosticCode.MISSING_TARGET_COMP),
            graphCodes(PreCompHelper.validatePreCompGraph(s)),
        )
    }

    @Test
    fun `validatePreCompGraph enforces the exact depth boundary`() {
        val atLimit = state(*chainComps("c", 9).toTypedArray())
        val valid = PreCompHelper.validatePreCompGraph(atLimit)
        assertTrue(valid.isValid, valid.diagnostics.joinToString { it.message })
        assertEquals(8, valid.maxObservedDepth)
        val overLimit = state(*chainComps("d", 10).toTypedArray())
        val invalid = PreCompHelper.validatePreCompGraph(overLimit)
        assertTrue(PreCompDiagnosticCode.MAX_DEPTH_EXCEEDED in graphCodes(invalid))
    }

    @Test
    fun `countPreCompReferences and computeMaxSubCompDepth surface shared nesting`() {
        val s =
            state(
                comp("root", clips = listOf(preCompClip("r1", "mid"), preCompClip("r2", "mid"))),
                comp("mid", clips = listOf(preCompClip("m1", "leaf"))),
                comp("leaf", clips = listOf(clip("leaf"))),
            )
        assertEquals(2, PreCompHelper.countPreCompReferences(s, "mid"))
        assertEquals(1, PreCompHelper.countPreCompReferences(s, "leaf"))
        assertEquals(2, PreCompHelper.computeMaxSubCompDepth(s, "root"))
        assertEquals(0, PreCompHelper.computeMaxSubCompDepth(s, "ghost"))
        val cyclic =
            state(
                comp("a", clips = listOf(preCompClip("a_pc", "b"))),
                comp("b", clips = listOf(preCompClip("b_pc", "a"))),
            )
        assertEquals(1, PreCompHelper.computeMaxSubCompDepth(cyclic, "a"))
    }
}
