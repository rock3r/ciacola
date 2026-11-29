package dev.sebastiano.ciacola.effects

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.document.ParticleLook
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPhysicsMapping
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.render.ParticleDrawCache
import dev.sebastiano.ciacola.document.render.PhysicsVisuals
import dev.sebastiano.ciacola.document.render.ResolvedParticleLook
import dev.sebastiano.ciacola.document.render.drawParticleBatch
import dev.sebastiano.ciacola.document.render.drawPhysicsBodies
import dev.sebastiano.ciacola.sim.EmitterConfig
import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimTime
import dev.sebastiano.ciacola.sim.TurbulenceField
import dev.sebastiano.ciacola.sim.VortexField
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for particle systems at 1920×1080: each frame advances the simulation by one
 * 60 fps frame (four 240 Hz steps) and draws it, as show mode does. The documented budget is
 * 10,000 particles at 60 fps with the costliest field (turbulence); the physics case adds a pile of
 * 150 bodies that particles bounce off. Gated against 16.67 ms p95 on a hardware GPU, reported
 * on the CPU raster backend as a software reference.
 */
class ParticlesFrameBudgetBenchmarkTest {

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

    private class Scenario(val name: String, val config: () -> SimConfig, val visuals: PhysicsVisuals? = null)

    private val frames = 240

    private fun dots(): ResolvedParticleLook = ResolvedParticleLook(
        look = ParticleLook(kind = ParticleLookKinds.DOT, blend = "add"),
        colorLut = null,
        opacityLut = null,
        scaleLut = null,
        rotationLut = null,
        additive = true,
    )

    /** 10k live particles: a wide source, a long life so the cap is reached early, turbulence and a vortex. */
    private fun budgetConfig() = SimConfig(
        seed = 3,
        maxParticles = 10_000,
        lifespanSec = 8f,
        emitters = listOf(
            EmitterConfig(EmitterShape.Rect(960f, 540f, 1800f, 1000f), rate = 20_000f, speed = 60f, spreadDeg = 360f, size = 6f, colors = intArrayOf(0xFFFFB347.toInt(), 0xFF7DD3FC.toInt())),
        ),
        forces = listOf(TurbulenceField(scale = 220f, force = 300f), VortexField(960f, 540f, 900f, 300f, 0f, 0f, true)),
    )

    private fun physicsScenario(): Scenario {
        val physics = ParticlePhysics(
            ground = "edges",
            particlesCollide = true,
            bodies = (0 until 150).map { i ->
                PhysicsBodySpec(id = "b$i", w = 36.0, h = 48.0, at = Vec2(300.0 + (i % 30) * 44.0, 100.0 + (i / 30) * 60.0), fill = "accent", spinVariance = 90.0)
            },
        )
        val mapping = ParticlesPhysicsMapping.map(physics, 5, 1920f, 1080f)
        val visuals = PhysicsVisuals(mapping, IntArray(mapping.world.bodies.size) { 0xFFE2E8F0.toInt() }, arrayOfNulls(mapping.world.bodies.size))
        val config = {
            SimConfig(
                seed = 5,
                maxParticles = 4000,
                lifespanSec = 3f,
                gravityY = 1200f,
                emitters = listOf(EmitterConfig(EmitterShape.Line(200f, 0f, 1720f, 0f), rate = 1500f, speed = 50f, directionDeg = 90f, size = 6f)),
                rigid = mapping.world,
                particlesCollide = true,
            )
        }
        return Scenario("4k + 150 bodies", config, visuals)
    }

    @Test
    fun tenThousandParticlesWithTurbulence() = benchmark(Scenario("10k turbulence", ::budgetConfig))

    @Test
    fun particlesBouncingOffAPileOfBodies() = benchmark(physicsScenario())

    private fun benchmark(scenario: Scenario) {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== particles '${scenario.name}' frame budget (1920x1080, $frames frames) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val (total, sim) = if (gpu == null) measure(scenario, null) else gpu.withDirectContext { measure(scenario, it) }
            for ((label, t) in listOf("sim + draw" to total, "sim only" to sim)) {
                report.append(
                    String.format(Locale.US, "  [%-6s] %-12s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, label, t.p50Ms, t.p95Ms, t.maxMs),
                )
            }
            if (gpu != null && total.p95Ms >= 16.67) {
                failures += "${scenario.name} ($backendName) p95=%.3f ms over 16.67 ms".format(Locale.US, total.p95Ms)
            }
        }
        println(report)
        assertTrue(failures.isEmpty(), failures.joinToString("\n") + report)
    }

    private fun measure(scenario: Scenario, gpuContext: DirectContext?): Pair<FrameTimes, FrameTimes> {
        val surface = if (gpuContext != null) {
            Surface.makeRenderTarget(gpuContext, false, ImageInfo.makeN32Premul(1920, 1080)) ?: error("Failed to create a GPU render target")
        } else {
            Surface.makeRasterN32Premul(1920, 1080)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val drawScope = CanvasDrawScope()
        val cache = ParticleDrawCache()
        val look = dots()
        val sim = ParticleSimulation(scenario.config())
        val ticksPerFrame = SimTime.STEP_HZ / 60L
        val total = LongArray(frames)
        val simOnly = LongArray(frames)
        try {
            // Warm up to the steady state (the cap reached, the pile settling) before measuring.
            var tick = SimTime.STEP_HZ * 3L
            sim.stateAt(tick)
            for (f in 0 until frames) {
                tick += ticksPerFrame
                val t0 = System.nanoTime()
                val state = sim.stateAt(tick)
                val t1 = System.nanoTime()
                surface.canvas.clear(0xFF0E1117.toInt())
                drawScope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(1920f, 1080f)) {
                    val bodies = state.bodies
                    if (bodies != null && scenario.visuals != null) drawPhysicsBodies(bodies, scenario.visuals, 1f)
                    drawParticleBatch(state, look, 1f, cache, null)
                }
                gpuContext?.flushAndSubmit(surface, syncCpu = true)
                total[f] = System.nanoTime() - t0
                simOnly[f] = t1 - t0
            }
        } finally {
            cache.dispose()
            surface.close()
        }
        return times(total) to times(simOnly)
    }

    private fun times(ns: LongArray): FrameTimes {
        val sorted = ns.map { it / 1_000_000.0 }.sorted()
        return FrameTimes(sorted[sorted.size / 2], sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)], sorted.last())
    }
}
