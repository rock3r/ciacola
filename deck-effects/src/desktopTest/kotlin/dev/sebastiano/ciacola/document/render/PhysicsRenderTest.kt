package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPhysicsMapping
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.PhysicsCollisionEvent
import dev.sebastiano.ciacola.sim.RigidState
import dev.sebastiano.ciacola.sim.RigidWorld
import dev.sebastiano.ciacola.sim.SimTime
import kotlin.test.Test
import kotlin.test.assertEquals

/** Rigid bodies draw where the solver puts them, in their collision colours (#78, #79). */
@OptIn(ExperimentalTestApi::class)
class PhysicsRenderTest {
    private val red = 0xFFFF0000.toInt()
    private val green = 0xFF00FF00.toInt()

    private fun visuals(fadeMs: Int?, thenColor: Int? = null): Pair<RigidWorld, PhysicsVisuals> {
        val physics = ParticlePhysics(
            ground = "bottom",
            groundBounce = 0.0,
            bodies = listOf(
                PhysicsBodySpec(
                    id = "box",
                    w = 40.0,
                    h = 40.0,
                    bounce = 0.0,
                    at = dev.sebastiano.ciacola.document.Vec2(100.0, 20.0),
                    onCollision = PhysicsCollisionEvent(color = "green", fadeMs = fadeMs),
                ),
            ),
        )
        val mapping = ParticlesPhysicsMapping.map(physics, 1, 200f, 100f)
        val look = HitLook(intArrayOf(green), thenColor = thenColor, opacity = Float.NaN, fadeSteps = (fadeMs ?: 0) * SimTime.STEP_HZ / 1000f)
        val visuals = PhysicsVisuals(mapping, intArrayOf(red), arrayOfNulls(1), arrayOf(look))
        return RigidWorld(mapping.world) to visuals
    }

    private fun run(world: RigidWorld, seconds: Float): RigidState {
        val s = world.initialState()
        repeat((seconds * SimTime.STEP_HZ).toInt()) { world.step(s, SimTime.DT, 0f, 1500f) }
        return s
    }

    @Test
    fun `a body changes colour when it lands and fades back`() {
        val (world, kept) = visuals(fadeMs = null)
        assertEquals(red, kept.colorOf(0, world.initialState()))
        assertEquals(green, kept.colorOf(0, run(world, 2f)))
        val (fadingWorld, fading) = visuals(fadeMs = 200)
        assertEquals(red, fading.colorOf(0, run(fadingWorld, 2f)), "faded back long after landing")
        val (vanishingWorld, vanishing) = visuals(fadeMs = 200, thenColor = 0)
        assertEquals(0, vanishing.colorOf(0, run(vanishingWorld, 2f)), "a transparent thenColor fades the body out")
    }

    @Test
    fun `bodies are drawn at their simulated pose`() {
        val (world, visuals) = visuals(fadeMs = null)
        val state = run(world, 2f)
        var pixels: androidx.compose.ui.graphics.PixelMap? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Canvas(Modifier.size(200.dp, 100.dp).background(Color.Black).testTag("bodies")) {
                        drawPhysicsBodies(state, visuals, scale = 1f)
                    }
                }
            }
            pixels = onNodeWithTag("bodies").captureToImage().toPixelMap()
        }
        val p = pixels!!
        // The box rests on the floor: centred at (100, 80).
        assertEquals(green, p[100, 80].toArgb())
        assertEquals(Color.Black.toArgb(), p[100, 20].toArgb())
    }
}
