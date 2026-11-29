package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import dev.sebastiano.ciacola.document.ParticleLook
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.sim.EmitterConfig
import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SimSchedule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The batched particle renderer draws every look kind where the simulation puts particles (#76). */
@OptIn(ExperimentalTestApi::class)
class ParticlesRenderTest {

    private fun look(kind: String) = ResolvedParticleLook(
        look = ParticleLook(kind = kind, glyphs = "★✦", path = "M0 0 L10 0 L5 10 Z"),
        colorLut = null,
        opacityLut = null,
        scaleLut = null,
        rotationLut = null,
        additive = false,
    )

    /** Renders 3 particles, frozen in place, at known positions and returns the pixels. */
    private fun render(kind: String): androidx.compose.ui.graphics.PixelMap {
        val config = SimConfig(
            maxParticles = 10,
            lifespanSec = 10f,
            emitters = listOf(
                EmitterConfig(EmitterShape.Points(floatArrayOf(50f, 50f)), activeAtStart = false, speed = 0f, size = 20f, colors = intArrayOf(0xFFFF0000.toInt())),
                EmitterConfig(EmitterShape.Points(floatArrayOf(150f, 50f)), activeAtStart = false, speed = 0f, size = 20f, colors = intArrayOf(0xFF00FF00.toInt())),
            ),
        )
        val sim = ParticleSimulation(config, SimSchedule(listOf(SimEvent.Burst(0, 0, 1), SimEvent.Burst(0, 1, 1))))
        var pixels: androidx.compose.ui.graphics.PixelMap? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    val cache = remember { ParticleDrawCache() }
                    Canvas(Modifier.size(200.dp, 100.dp).background(Color.Black).testTag("particles")) {
                        drawParticleBatch(sim.stateAt(10), look(kind), scale = 1f, cache = cache, fontResolverHandle = null)
                    }
                }
            }
            pixels = onNodeWithTag("particles").captureToImage().toPixelMap()
        }
        return pixels!!
    }

    @Test
    fun `dots and squares are drawn at their particles in their colours`() {
        for (kind in listOf(ParticleLookKinds.DOT, ParticleLookKinds.SQUARE)) {
            val px = render(kind)
            val red = px[50, 50]
            val green = px[150, 50]
            assertTrue(red.red > 0.9f && red.green < 0.1f, "$kind red particle: $red")
            assertTrue(green.green > 0.9f && green.red < 0.1f, "$kind green particle: $green")
            // Background between them stays black.
            assertTrue(px[100, 50].red < 0.05f && px[100, 50].green < 0.05f, "$kind gap: ${px[100, 50]}")
            // A dot is round: its bounding-box corner stays empty, a square's is filled.
            val corner = px[50 - 9, 50 - 9]
            if (kind == ParticleLookKinds.DOT) assertTrue(corner.red < 0.3f, "dot corner $corner")
            else assertTrue(corner.red > 0.8f, "square corner $corner")
        }
    }

    @Test
    fun `glyph and shape looks draw something at each particle`() {
        for (kind in listOf(ParticleLookKinds.GLYPH, ParticleLookKinds.SHAPE)) {
            val px = render(kind)
            var lit = 0
            for (y in 40..60) for (x in 40..60) if (px[x, y].red > 0.5f) lit++
            assertTrue(lit > 20, "$kind lit pixels $lit")
        }
    }

    @Test
    fun `rendering is deterministic`() {
        val a = render(ParticleLookKinds.DOT)
        val b = render(ParticleLookKinds.DOT)
        for (y in 0 until a.height) for (x in 0 until a.width) assertEquals(a[x, y], b[x, y], "pixel $x,$y")
    }
}
