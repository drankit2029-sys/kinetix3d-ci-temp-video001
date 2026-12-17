package com.kinetix3d.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kinetix3d.model.GraphNode
import com.kinetix3d.model.Keyframe
import com.kinetix3d.model.KeyframeCurve
import com.kinetix3d.model.NodeGraph
import com.kinetix3d.model.ParamChannel
import com.kinetix3d.model.Stage3DAndSimSchemas
import com.kinetix3d.ui.theme.KinetixTheme
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TASK-038 WS-2: Vernier drum a11y/sanitizing, readout formatting, and
 * Stage3D camera keyframe NaN/range guards.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task038DrumDialogAndStage3DGuardTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun SemanticsNodeInteraction.invokeCustomAction(label: String): Boolean =
        fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == label }.action()

    private fun SemanticsNodeInteraction.stateDescription(): String =
        fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun drum(
        value: Float,
        step: Float = 1f,
        label: String = "",
        valueProvider: (() -> Float)? = null,
        onValueChange: (Float) -> Unit = {},
        onCommit: (Float) -> Unit = {},
    ) {
        composeRule.setContent {
            KinetixTheme {
                VernierDrumRoller(
                    value = value,
                    onValueChange = onValueChange,
                    onCommit = onCommit,
                    label = label,
                    step = step,
                    valueProvider = valueProvider,
                    modifier = Modifier.size(240.dp, 120.dp),
                    hapticsAndInput = NoopHapticsAndInputApiManager,
                )
            }
        }
    }

    private fun drag() {
        composeRule.onNodeWithTag("vernier_drum").performTouchInput {
            down(center)
            moveBy(Offset(0f, 40f))
            up()
        }
    }

    @Test
    fun `drum exposes labeled semantics and increment decrement actions`() {
        val changes = mutableListOf<Float>()
        val commits = mutableListOf<Float>()
        drum(
            value = 10f,
            step = 2f,
            label = "FOV",
            onValueChange = { changes += it },
            onCommit = { commits += it },
        )
        composeRule.onNodeWithContentDescription("FOV vernier drum").assertExists()
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals("10.00", node.stateDescription())
        assertEquals(
            listOf("Increment", "Decrement"),
            node.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )
        assertTrue(node.invokeCustomAction("Increment"))
        composeRule.waitForIdle()
        assertEquals(listOf(12f), changes)
        assertEquals(listOf(12f), commits)
        assertEquals("12.00", node.stateDescription())
        assertTrue(node.invokeCustomAction("Decrement"))
        composeRule.waitForIdle()
        assertEquals(listOf(12f, 10f), changes)
    }

    @Test
    fun `drum with NaN value and step exposes finite state and safe increments`() {
        val changes = mutableListOf<Float>()
        drum(value = Float.NaN, step = Float.NaN, onValueChange = { changes += it })
        composeRule.onNodeWithContentDescription("Vernier drum").assertExists()
        val node = composeRule.onNodeWithTag("vernier_drum")
        assertEquals("0.00", node.stateDescription())
        assertTrue(node.invokeCustomAction("Increment"))
        composeRule.waitForIdle()
        assertEquals(listOf(1f), changes)
        assertEquals("1.00", node.stateDescription())
    }

    @Test
    fun `drum press syncs the value provider before dragging`() {
        val changes = mutableListOf<Float>()
        drum(value = 1f, valueProvider = { 7f }, onValueChange = { changes += it })
        drag()
        composeRule.waitForIdle()
        assertTrue(changes.isNotEmpty())
        assertTrue(changes.first() < 7f, "drag must start from the provider value, got ${changes.first()}")
        assertTrue(changes.first() > 1f, "drag must not start from the stale value, got ${changes.first()}")
    }

    @Test
    fun `drum never propagates a non-finite value provider`() {
        val changes = mutableListOf<Float>()
        drum(value = 1f, valueProvider = { Float.NaN }, onValueChange = { changes += it })
        drag()
        composeRule.waitForIdle()
        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.isFinite() })
    }

    @Test
    fun `drum drag with a non-finite step is inert`() {
        val changes = mutableListOf<Float>()
        val commits = mutableListOf<Float>()
        drum(
            value = 0f,
            step = Float.NaN,
            onValueChange = { changes += it },
            onCommit = { commits += it },
        )
        drag()
        composeRule.waitForIdle()
        assertTrue(changes.isEmpty())
        assertTrue(commits.isEmpty())
    }

    @Test
    fun `formatReadout normalizes negative zero and non-finite values`() {
        assertEquals("0.00", formatReadout("", -0.0f))
        assertEquals("0.00", formatReadout("", Float.NaN))
        assertEquals("0.00", formatReadout("", Float.POSITIVE_INFINITY))
        assertEquals("0.00", formatReadout("", Float.NEGATIVE_INFINITY))
        assertEquals("2.50", formatReadout("", 2.5f))
        assertEquals("Speed 2.50", formatReadout("Speed", 2.5f))
    }

    @Test
    fun `formatReadout keeps a dot decimal separator under a comma locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.50", formatReadout("", 1.5f))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `addStage3DCameraKeyframe sanitizes non-finite values and clamps fov`() {
        val stage = GraphNode(nodeId = "stage-a", schemaId = Stage3DAndSimSchemas.STAGE3D_ID)
        val graph = NodeGraph(nodes = persistentMapOf(stage.nodeId to stage))
        val out =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                graph,
                ptsUs = 1_000L,
                orbitYawDeg = Float.NaN,
                orbitPitchDeg = Float.POSITIVE_INFINITY,
                dolly = Float.NaN,
                fovDeg = 500f,
            )
        val params = out.nodes.getValue("stage-a").params
        assertEquals(0f, params.getValue("orbitYaw").value)
        assertEquals(0f, params.getValue("orbitPitch").value)
        assertEquals(1f, params.getValue("dolly").value)
        assertEquals(179f, params.getValue("fov").value)
        assertEquals(
            179f,
            params
                .getValue("fov")
                .curve!!
                .keyframes
                .single()
                .value,
        )
        assertEquals(
            0f,
            params
                .getValue("orbitYaw")
                .curve!!
                .keyframes
                .single()
                .value,
        )

        val low =
            Stage3DAndParticlesGraphBinding.addStage3DCameraKeyframe(
                out,
                ptsUs = 2_000L,
                orbitYawDeg = 10f,
                orbitPitchDeg = -5f,
                dolly = 2f,
                fovDeg = -10f,
            )
        val lowFov =
            low.nodes
                .getValue("stage-a")
                .params
                .getValue("fov")
        // the existing static channel value is clamped in place (179 stays valid);
        // the new keyframe itself is clamped to the 1..179 range
        assertEquals(179f, lowFov.value)
        assertEquals(
            1f,
            lowFov.curve!!
                .keyframes
                .last()
                .value,
        )
    }

    @Test
    fun `putCameraKeyframe clamps existing and new values and keeps the curve sorted`() {
        val existingCurve =
            KeyframeCurve(
                keyframes =
                    listOf(
                        Keyframe(1_000L, 10f),
                        Keyframe(3_000L, 30f),
                    ),
            )
        val params =
            persistentMapOf(
                "fov" to ParamChannel.constant(Float.NaN),
                "orbitYaw" to ParamChannel(value = Float.NaN, curve = existingCurve),
            )

        val fov = Stage3DAndParticlesGraphBinding.putCameraKeyframe(params, "fov", 500L, 1_000f)
        // key-aware default fallback (45) sanitizes the stale channel value before the 1..179 clamp
        assertEquals(45f, fov.getValue("fov").value)
        assertEquals(
            179f,
            fov
                .getValue("fov")
                .curve!!
                .keyframes
                .single()
                .value,
        )

        val yaw = Stage3DAndParticlesGraphBinding.putCameraKeyframe(params, "orbitYaw", 2_000L, Float.NaN)
        val yawChannel = yaw.getValue("orbitYaw")
        assertEquals(0f, yawChannel.value)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), yawChannel.curve!!.keyframes.map { it.timeUs })
        assertEquals(0f, yawChannel.curve!!.keyframes[1].value)

        val dolly = Stage3DAndParticlesGraphBinding.putCameraKeyframe(params, "dolly", 0L, Float.NaN)
        assertEquals(1f, dolly.getValue("dolly").value)
        assertEquals(
            1f,
            dolly
                .getValue("dolly")
                .curve!!
                .keyframes
                .single()
                .value,
        )

        val explicit =
            Stage3DAndParticlesGraphBinding.putCameraKeyframe(
                persistentMapOf(),
                "orbitYaw",
                0L,
                Float.NaN,
                fallback = 5f,
                min = -10f,
                max = 10f,
            )
        assertEquals(5f, explicit.getValue("orbitYaw").value)
    }
}
