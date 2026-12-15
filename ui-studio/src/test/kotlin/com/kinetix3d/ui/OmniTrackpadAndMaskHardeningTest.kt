package com.kinetix3d.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.ClipNode
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.NodeInput
import com.kinetix3d.model.NodeSchemaIds
import com.kinetix3d.model.OverrideKey
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.PolygonShape
import com.kinetix3d.model.PolygonVertex
import com.kinetix3d.model.ProjectState
import com.kinetix3d.model.TransformBlock
import com.kinetix3d.model.TransientOverrideMap
import com.kinetix3d.render.ClipTransformMath
import com.kinetix3d.render.TransformCurveKeys
import com.kinetix3d.ui.state.StudioStateHolder
import com.kinetix3d.ui.state.TimelineEditCoordinator
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// ---------------------------------------------------------------------------
// Shared fixtures
// ---------------------------------------------------------------------------

private fun polygonNode(
    nodeId: String = "mask-p1",
    targetPolygonId: String = "p1",
    upstream: String = NodeSchemaIds.GROUP_INPUT,
    params: PersistentMap<String, ParamChannel> = persistentMapOf(),
): GraphNode =
    GraphNode(
        nodeId = nodeId,
        schemaId = "kinetix.polygon",
        inputs =
            persistentMapOf(
                "clipSource" to NodeInput.FromNode(upstream),
                "targetPolygonId" to NodeInput.Literal(targetPolygonId),
            ),
        params = params,
    )

private fun graphOf(
    vararg nodes: GraphNode,
    outputSource: String = NodeSchemaIds.GROUP_INPUT,
): NodeGraph {
    var map: PersistentMap<String, GraphNode> =
        persistentMapOf(
            NodeSchemaIds.GROUP_INPUT to GraphNode(NodeSchemaIds.GROUP_INPUT, NodeSchemaIds.GROUP_INPUT),
            NodeSchemaIds.GROUP_OUTPUT to
                GraphNode(
                    NodeSchemaIds.GROUP_OUTPUT,
                    NodeSchemaIds.GROUP_OUTPUT,
                    inputs = persistentMapOf("clipSource" to NodeInput.FromNode(outputSource)),
                ),
        )
    nodes.forEach { map = map.putting(it.nodeId, it) }
    return NodeGraph(nodes = map)
}

private fun ProjectState.withClipGraph(
    graph: NodeGraph,
    polygons: PersistentMap<String, PolygonShape> = persistentMapOf(),
    clipId: String = "Title",
): ProjectState {
    val comp = activeComposition()
    val clip = comp.clips.getValue(clipId).copy(nodeGraph = graph)
    return copy(
        compositions =
            compositions.putting(
                comp.compositionId,
                comp.copy(clips = comp.clips.putting(clipId, clip), polygons = polygons),
            ),
    )
}

private fun triangle(): PolygonShape =
    PolygonShape(
        polygonId = "p1",
        vertices =
            listOf(
                PolygonVertex(0.2f, 0.2f),
                PolygonVertex(0.6f, 0.2f),
                PolygonVertex(0.6f, 0.6f),
            ),
    )

// ---------------------------------------------------------------------------
// Pure-JVM lane: viewport seeding, drum math, coordinator hardening
// ---------------------------------------------------------------------------

class OmniTrackpadAndMaskHardeningTest {
    @Test
    fun `viewport pen seeding resolves null for clip B when only clip A owns a polygon`() {
        val shape = triangle()
        val polygons = persistentMapOf("p1" to shape)
        val clipA =
            ClipNode(
                clipId = "a",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                nodeGraph = graphOf(polygonNode(targetPolygonId = "p1"), outputSource = "mask-p1"),
            )
        val clipB =
            ClipNode(
                clipId = "b",
                trackId = "V1",
                timelineInUs = 0L,
                timelineOutUs = 1_000_000L,
                nodeGraph = NodeGraph.passthrough(),
            )
        assertEquals(shape, resolvePenSeedShape(clipA, polygons))
        assertNull(resolvePenSeedShape(clipB, polygons))
        assertNull(resolvePenSeedShape(null, polygons))
    }

    @Test
    fun `drum tick scroll is signed and wraps into the detent spacing`() {
        val draggedUp = VernierDragState().apply { onMoveDelta(-10f) }
        val draggedDown = VernierDragState().apply { onMoveDelta(10f) }
        assertTrue(draggedUp.scrollDp < 0f)
        assertTrue(draggedDown.scrollDp > 0f)

        val density = 2.625f
        val spacing = VERNIER_DETENT_DP * density
        listOf(-97f, -10f, -0.5f, 0f, 0.5f, 10f, 97f).forEach { scrollDp ->
            val wrapped = tickScrollOffset(scrollDp, density, spacing)
            assertTrue(wrapped >= 0f, "wrapped=$wrapped for $scrollDp")
            assertTrue(wrapped < spacing, "wrapped=$wrapped for $scrollDp")
        }
    }

    @Test
    fun `clearClipMask keeps downstream blur rewired to the polygon upstream`() {
        val polygon = polygonNode()
        val blur =
            GraphNode(
                "b1",
                "kinetix.blur",
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("mask-p1")),
            )
        val coordinator =
            TimelineEditCoordinator(
                demoProjectState().withClipGraph(
                    graphOf(polygon, blur, outputSource = "b1"),
                    persistentMapOf("p1" to triangle()),
                ),
            )
        coordinator.clearClipMask("Title")
        val comp = coordinator.demoState.activeComposition()
        val clip = comp.clips.getValue("Title")
        assertNull(clip.nodeGraph.nodes["mask-p1"])
        assertEquals(
            NodeInput.FromNode(NodeSchemaIds.GROUP_INPUT),
            clip.nodeGraph.nodes
                .getValue("b1")
                .inputs["clipSource"],
        )
        assertEquals(
            NodeInput.FromNode("b1"),
            clip.nodeGraph.nodes
                .getValue(NodeSchemaIds.GROUP_OUTPUT)
                .inputs["clipSource"],
        )
        assertTrue(comp.polygons.isEmpty())
    }

    @Test
    fun `commitPolygonInternal keeps downstream blur wired to the output`() {
        val polygon = polygonNode()
        val blur =
            GraphNode(
                "b1",
                "kinetix.blur",
                inputs = persistentMapOf("clipSource" to NodeInput.FromNode("mask-p1")),
            )
        val coordinator =
            TimelineEditCoordinator(
                demoProjectState().withClipGraph(
                    graphOf(polygon, blur, outputSource = "b1"),
                ),
            )
        assertTrue(coordinator.commitPolygonContour("Title", triangle()))
        val clip =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Title")
        assertEquals(
            NodeInput.FromNode("mask-p1"),
            clip.nodeGraph.nodes
                .getValue("b1")
                .inputs["clipSource"],
        )
        assertEquals(
            NodeInput.FromNode("b1"),
            clip.nodeGraph.nodes
                .getValue(NodeSchemaIds.GROUP_OUTPUT)
                .inputs["clipSource"],
        )
    }

    @Test
    fun `commitPolygonInternal preserves feather invert and strokeWidth automation`() {
        val featherCurve = KeyframeCurve(listOf(Keyframe(0L, 0.02f), Keyframe(1_000_000L, 0.04f)))
        val strokeCurve = KeyframeCurve(listOf(Keyframe(0L, 0.05f), Keyframe(1_000_000L, 0.06f)))
        val polygon =
            polygonNode(
                params =
                    persistentMapOf(
                        "feather" to ParamChannel(value = 0.02f, curve = featherCurve),
                        "invert" to ParamChannel(expression = "sin(t)"),
                        "strokeWidth" to ParamChannel(value = 0.05f, curve = strokeCurve),
                    ),
            )
        val coordinator =
            TimelineEditCoordinator(
                demoProjectState().withClipGraph(graphOf(polygon, outputSource = "mask-p1")),
            )
        assertTrue(coordinator.commitPolygonContour("Title", triangle().copy(feather = 0.08f)))
        val params =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Title")
                .nodeGraph.nodes
                .getValue("mask-p1")
                .params
        assertEquals(0.08f, params.getValue("feather").value)
        assertEquals(featherCurve, params.getValue("feather").curve)
        assertEquals("sin(t)", params.getValue("invert").expression)
        assertEquals(0.05f, params.getValue("strokeWidth").value)
        assertEquals(strokeCurve, params.getValue("strokeWidth").curve)
    }

    @Test
    fun `updateClipNodeGraph with an identical graph pushes no undo entry`() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        var persists = 0
        coordinator.onPersist = { _, _ -> persists++ }
        val graph =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Title")
                .nodeGraph
        coordinator.updateClipNodeGraph("Title", graph, "no-op")
        assertEquals(0, coordinator.undoStackDepth)
        assertEquals(0, persists)

        val changed = graph.copy(nodes = graph.nodes.putting("extra", GraphNode("extra", "kinetix.blur")))
        coordinator.updateClipNodeGraph("Title", changed, "changed")
        assertEquals(1, coordinator.undoStackDepth)
        assertEquals(1, persists)
    }

    @Test
    fun `toggleTransformKeyframe on a half-second clip stays inside the clip duration`() {
        val coordinator = TimelineEditCoordinator(demoProjectState())
        coordinator.toggleTransformKeyframe(
            "Title",
            TransformCurveKeys.POS_X,
            250_000L,
            0.5f,
            clipDurationUs = 500_000L,
        )
        val curve =
            coordinator.demoState
                .activeComposition()
                .clips
                .getValue("Title")
                .transform.curves
                .getValue(TransformCurveKeys.POS_X)
        assertTrue(curve.keyframes.all { it.timeUs in 0L..500_000L })
        assertEquals(500_000L, curve.endTimeUs)
    }
}

// ---------------------------------------------------------------------------
// Compose lane (Robolectric): deck, pad, pen overlay and drum gestures
// ---------------------------------------------------------------------------

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class OmniTrackpadComposeHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `mask ownership keeps clip B from inheriting clip A's polygon in the deck host`() {
        val base = demoProjectState()
        val comp = base.activeComposition()
        val polygonGraph =
            graphOf(polygonNode(targetPolygonId = "poly-a"), outputSource = "mask-p1")
        val project =
            base.copy(
                compositions =
                    base.compositions.putting(
                        comp.compositionId,
                        comp.copy(
                            clips =
                                comp.clips
                                    .putting(
                                        "Winter Olympics",
                                        comp.clips.getValue("Winter Olympics").copy(nodeGraph = polygonGraph),
                                    ).putting(
                                        "Title",
                                        comp.clips.getValue("Title").copy(nodeGraph = NodeGraph.passthrough()),
                                    ),
                            polygons = persistentMapOf("poly-a" to triangle()),
                        ),
                    ),
            )
        val holder = StudioStateHolder(project)
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeckHost(
                    modifier = Modifier.fillMaxSize(),
                    holder = holder,
                    effectiveNodeGraph = NodeGraph(),
                    activeClipProvider = { null },
                )
            }
        }
        composeRule.runOnIdle { holder.selectedClipIdState.value = "Title" }
        composeRule.onNodeWithText("PEN").performClick()
        composeRule.onNodeWithText("Open Mask to nudge pen vertices").assertExists()

        composeRule.runOnIdle { holder.selectedClipIdState.value = "Winter Olympics" }
        composeRule.onNodeWithText("Open Mask to nudge pen vertices").assertDoesNotExist()
    }

    @Test
    fun `pen drag on the planar pad emits cumulative nudges and commits exactly once`() {
        val previews = mutableListOf<Pair<Float, Float>>()
        var commits = 0
        var committedDx = 0f
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    hasActivePolygon = true,
                    onPenVertexNudge = { dx, dy, _, commit ->
                        if (commit) {
                            commits++
                            committedDx = dx
                        } else {
                            previews += dx to dy
                        }
                    },
                )
            }
        }
        composeRule.onNodeWithText("PEN").performClick()
        composeRule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            moveBy(Offset(60f, 0f))
            moveBy(Offset(60f, 0f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(2, previews.size)
        assertTrue(previews[1].first > previews[0].first)
        assertEquals(1, commits)
        assertEquals(previews.last().first, committedDx, 1e-3f)
    }

    @Test
    fun `initial pen feather seeds the pen mode instead of resetting to zero`() {
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(modifier = Modifier.fillMaxSize(), initialPenFeather = 0.05f)
            }
        }
        composeRule.onNodeWithText("PEN").performClick()
        // Exact "0.05" is the Z pill: penFeather feeds the drum readout ("Fth 0.05").
        assertTrue(composeRule.onAllNodesWithText("0.05").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `planar pad gesture end fires on release even with an empty target id`() {
        var ends = 0
        composeRule.setContent {
            KinetixTheme {
                OmniPlanarPad(
                    x = 0f,
                    y = 0f,
                    modifier = Modifier.fillMaxSize(),
                    onGestureEnd = { ends++ },
                )
            }
        }
        composeRule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, ends)
    }

    @Test
    fun `polygon pen re-seeds its vertices when the seed key changes`() {
        var seed by mutableStateOf("clip-a:1")
        var initial by mutableStateOf(listOf(PenVertex(Offset(50f, 50f))))
        val emitted = mutableListOf<List<PenVertex>>()
        composeRule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize().testTag("pen_overlay"),
                    seedKey = seed,
                    initialVertices = initial,
                    onContourChanged = { vertices, _ -> emitted += vertices },
                )
            }
        }
        composeRule.runOnIdle {
            seed = "clip-b:2"
            initial = listOf(PenVertex(Offset(200f, 200f)))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pen_overlay").performTouchInput {
            down(Offset(200f, 200f))
            moveTo(Offset(230f, 220f))
            up()
        }
        composeRule.waitForIdle()
        val last = emitted.last()
        assertEquals(1, last.size)
        assertEquals(230f, last[0].position.x, 1f)
        assertEquals(220f, last[0].position.y, 1f)
    }

    @Test
    fun `unpressed hover move never activates the pen loupe or mutates vertices`() {
        val pointerEvents = mutableListOf<Boolean>()
        val emissions = mutableListOf<List<PenVertex>>()
        composeRule.setContent {
            KinetixTheme {
                PolygonPenOverlay(
                    modifier = Modifier.fillMaxSize().testTag("pen_overlay"),
                    initialVertices = listOf(PenVertex(Offset(100f, 100f))),
                    onPointerPositionChanged = { active, _ -> pointerEvents += active },
                    onContourChanged = { vertices, _ -> emissions += vertices },
                )
            }
        }
        composeRule.onNodeWithTag("pen_overlay").performMouseInput { moveTo(Offset(120f, 120f)) }
        composeRule.waitForIdle()
        assertTrue(pointerEvents.none { it })
        assertTrue(emissions.isEmpty())
    }

    @Test
    fun `opacity slider follows external transform changes`() {
        var opacity by mutableStateOf(0.5f)
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    initialTransform = TransformBlock(opacity = opacity),
                )
            }
        }
        assertTrue(composeRule.onAllNodesWithText("50%").fetchSemanticsNodes().isNotEmpty())
        composeRule.runOnIdle { opacity = 0.8f }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("80%").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `op pill commits opacity and clears transient overrides`() {
        val activeChanges = mutableListOf<Boolean>()
        val transientChanges = mutableListOf<TransientOverrideMap>()
        var committed: TransientOverrideMap? = null
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    onCommitOverrides = { committed = it },
                    onTransientOverridesChanged = { transientChanges += it },
                    onTextInputOrModalActiveChange = { activeChanges += it },
                )
            }
        }
        composeRule.onNodeWithText("Op").performClick()
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("50")
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertNotNull(committed)
        assertEquals(
            0.5f,
            committed!!.asMap().getValue(OverrideKey("clip-a", ClipTransformMath.PROP_OPACITY)),
            1e-3f,
        )
        assertTrue(activeChanges.first())
        assertEquals(false, activeChanges.last())
        assertTrue(transientChanges.last().isEmpty)
    }

    @Test
    fun `camera fov change re-seeds the third axis in camera mode`() {
        var fov by mutableStateOf(60f)
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    stage3DNodeId = "stage-1",
                    cameraFov = fov,
                )
            }
        }
        composeRule.onNodeWithText("CAM").performClick()
        assertTrue(composeRule.onAllNodesWithText("60.00").fetchSemanticsNodes().isNotEmpty())
        composeRule.runOnIdle { fov = 90f }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithText("90.00").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `fill action commits the aspect fill scale and recenters`() {
        var committed: TransientOverrideMap? = null
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    fillScale = 1.777f,
                    onCommitOverrides = { committed = it },
                )
            }
        }
        composeRule.onNodeWithText("Fill").performClick()
        val map = assertNotNull(committed).asMap()
        assertEquals(1.777f, map.getValue(OverrideKey("clip-a", ClipTransformMath.PROP_SCALE_X)), 1e-3f)
        assertEquals(1.777f, map.getValue(OverrideKey("clip-a", ClipTransformMath.PROP_SCALE_Y)), 1e-3f)
        assertEquals(0f, map.getValue(OverrideKey("clip-a", ClipTransformMath.PROP_POS_X)))
        assertEquals(0f, map.getValue(OverrideKey("clip-a", ClipTransformMath.PROP_POS_Y)))
    }

    @Test
    fun `row 7 pills track live readouts commit enabled input and stay inert when disabled`() {
        var committed: TransientOverrideMap? = null
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    targetId = "clip-a",
                    onCommitOverrides = { committed = it },
                )
            }
        }
        val zerosBefore = composeRule.onAllNodesWithText("0.00").fetchSemanticsNodes().size
        composeRule.onNodeWithTag("omni_planar_pad").performTouchInput {
            down(center)
            moveBy(Offset(80f, 0f))
            up()
        }
        composeRule.waitForIdle()
        val zerosAfter = composeRule.onAllNodesWithText("0.00").fetchSemanticsNodes().size
        assertTrue(zerosAfter < zerosBefore)

        composeRule.onNodeWithText("X").performClick()
        composeRule.onNode(hasSetTextAction()).performTextClearance()
        composeRule.onNode(hasSetTextAction()).performTextInput("2.5")
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertEquals(
            2.5f,
            assertNotNull(committed).asMap().getValue(OverrideKey("clip-a", "transform.pos.x")),
            1e-3f,
        )

        composeRule.onNodeWithText("PEN").performClick()
        composeRule.onNodeWithText("X").assertIsNotEnabled()
        composeRule.onNodeWithText("X").performTouchInput {
            down(center)
            up()
        }
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun `keyframe strip targets the active mode's primary channel`() {
        val toggled = mutableListOf<String>()
        composeRule.setContent {
            KinetixTheme {
                OmniTrackpadDeck(
                    modifier = Modifier.fillMaxSize(),
                    onToggleTransformKeyframe = { channel, _, _ -> toggled += channel },
                )
            }
        }
        composeRule.onNodeWithText("SCALE").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").performClick()
        composeRule.onNodeWithText("ROT").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").performClick()
        composeRule.onNodeWithText("PIVOT").performClick()
        composeRule.onNodeWithTag("trackpad_strip_keyframe").performClick()
        assertEquals(
            listOf(TransformCurveKeys.SCALE_X, TransformCurveKeys.ROTATION_DEG, TransformCurveKeys.ANCHOR_X),
            toggled,
        )
    }

    @Test
    fun `lifting one finger of a two-finger drum drag re-anchors without a value jump`() {
        val values = mutableListOf<Float>()
        composeRule.setContent {
            KinetixTheme {
                VernierDrumRoller(
                    value = 0f,
                    onValueChange = { values += it },
                    modifier = Modifier.size(240.dp, 120.dp),
                    hapticsAndInput = NoopHapticsAndInputApiManager,
                )
            }
        }
        composeRule.onNodeWithTag("vernier_drum").performTouchInput {
            down(0, Offset(100f, 60f))
            down(1, Offset(200f, 60f))
            moveBy(1, Offset(0f, 40f))
            up(0)
            moveBy(1, Offset(0f, 1f))
        }
        composeRule.waitForIdle()
        assertEquals(2, values.size)
        assertTrue(abs(values[1] - values[0]) < 0.5f, "value jumped: ${values[0]} -> ${values[1]}")
    }

    @Test
    fun `unpressed drum hover is neither consumed nor applied`() {
        val changes = mutableListOf<Float>()
        val consumed = mutableListOf<Boolean>()
        composeRule.setContent {
            KinetixTheme {
                Box(
                    modifier =
                        Modifier.size(240.dp).pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                    event.changes.forEach { consumed += it.isConsumed }
                                }
                            }
                        },
                ) {
                    VernierDrumRoller(
                        value = 0f,
                        onValueChange = { changes += it },
                        modifier = Modifier.fillMaxSize(),
                        hapticsAndInput = NoopHapticsAndInputApiManager,
                    )
                }
            }
        }
        composeRule.onNodeWithTag("vernier_drum").performMouseInput { moveTo(Offset(50f, 50f)) }
        composeRule.waitForIdle()
        assertTrue(changes.isEmpty())
        assertTrue(consumed.isNotEmpty())
        assertTrue(consumed.none { it })
    }

    @Test
    fun `a drum tap without drag never commits`() {
        val commits = mutableListOf<Float>()
        composeRule.setContent {
            KinetixTheme {
                VernierDrumRoller(
                    value = 3f,
                    onValueChange = {},
                    onCommit = { commits += it },
                    modifier = Modifier.size(240.dp, 120.dp),
                    hapticsAndInput = NoopHapticsAndInputApiManager,
                )
            }
        }
        composeRule.onNodeWithTag("vernier_drum").performTouchInput {
            down(center)
            up()
        }
        composeRule.waitForIdle()
        assertTrue(commits.isEmpty())

        composeRule.onNodeWithTag("vernier_drum").performTouchInput {
            down(center)
            moveBy(Offset(0f, 40f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, commits.size)
    }
}
