package com.kinetix3d.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.kinetix3d.ui.theme.KinetixTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** TASK-043 WS-2: particle count estimation and slider readouts are non-finite safe. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class Task043Particles3DPhysicsPanelNaNTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `estimated live particles sanitizes non finite rate and lifetime`() {
        assertEquals(0, estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.NaN)))
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = 0f, lifetimeSec = Float.POSITIVE_INFINITY)),
        )
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = Float.MAX_VALUE, lifetimeSec = 2f)),
        )
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = 1e10f, lifetimeSec = 1e10f)),
        )
        assertEquals(
            0,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = -120f, lifetimeSec = 2.5f)),
        )
        assertEquals(
            300,
            estimatedLiveParticles(Particles3DPhysicsState(emitterRate = 120f, lifetimeSec = 2.5f)),
        )
    }

    @Test
    fun `panel with all non finite state renders zero live and default slider values`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(
                        initial =
                            Particles3DPhysicsState(
                                emitterRate = Float.NaN,
                                velocity = Float.POSITIVE_INFINITY,
                                lifetimeSec = Float.POSITIVE_INFINITY,
                                gravity = Float.NaN,
                                turbulence = Float.POSITIVE_INFINITY,
                            ),
                    )
                }
            }
        }
        composeRule.onNodeWithText("0 live").assertExists()
        composeRule.onNodeWithContentDescription("Rate: 120/s").assertExists()
        composeRule.onNodeWithContentDescription("Velocity: 1.50").assertExists()
        composeRule.onNodeWithContentDescription("Lifetime: 2.5s").assertExists()
        composeRule.onNodeWithContentDescription("Gravity: -9.8").assertExists()
        composeRule.onNodeWithContentDescription("Turbulence: 0.25").assertExists()
    }

    @Test
    fun `panel renders finite state unchanged`() {
        composeRule.setContent {
            KinetixTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Particles3DPhysicsPanel(
                        initial = Particles3DPhysicsState(emitterRate = 240f, lifetimeSec = 1f),
                    )
                }
            }
        }
        composeRule.onNodeWithText("240 live").assertExists()
        composeRule.onNodeWithContentDescription("Rate: 240/s").assertExists()
    }
}
