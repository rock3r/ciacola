package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.sim.EmitterConfig
import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimAppearance
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimTime
import dev.sebastiano.ciacola.sim.TurbulenceField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Live playback takes a system's pre-roll from a background thread instead of simulating it in one
 * frame, and still shows exactly the state the in-place simulation gives at the current time.
 */
class ParticlesPreRollTest {

    /** A pre-roll long and heavy enough that it never finishes within the first frame's short wait. */
    private fun config(seed: Int) = SimConfig(
        seed = seed,
        maxParticles = 4000,
        lifespanSec = 4f,
        preRollMs = 8000.0,
        emitters = listOf(EmitterConfig(EmitterShape.Rect(960f, 540f, 1800f, 1000f), rate = 1500f, speed = 60f, spreadDeg = 360f)),
        forces = listOf(TurbulenceField(scale = 200f, force = 300f)),
    )

    private fun runtime(config: SimConfig, key: Any? = null, systemId: String = "") = ParticleRuntime(
        configKey = "config",
        simulation = ParticleSimulation(config),
        clock = SimClock(beatMs = 1000.0, stillMs = 500.0),
        events = emptyList(),
        preRollMs = config.preRollMs,
        clockTimings = null to null,
        physics = null,
        appearance = SimAppearance.SLIDE_START,
        preRollKey = key,
        systemId = systemId,
    )

    private fun counts(systemId: String) = ParticlePreRollStats.snapshot()[systemId] ?: ParticlePreRollStats.Counts()

    @Test
    fun liveFramesWaitForTheBackgroundPreRollAndThenShowTheCurrentTime() {
        val config = config(seed = 21)
        val runtime = runtime(config, systemId = "test:background")
        var slideMs = 0.0
        var frames = 0
        var state = runtime.stateAtSlideMs(slideMs, deferPreRoll = true)
        while (state == null) {
            assertTrue(frames++ < 2_000, "the background pre-roll never finished")
            Thread.sleep(5)
            // The clock runs at 1x while the frames draw nothing.
            slideMs += 1000.0 / 120.0
            state = runtime.stateAtSlideMs(slideMs, deferPreRoll = true)
        }
        assertTrue(frames > 0, "the pre-roll finished within the first frame's wait; make it longer")
        val expected = ParticleSimulation(config).stateAtMs(slideMs).contentHash()
        assertEquals(expected, state.contentHash())
        // The UI thread only stepped from the end of the pre-roll to the current time.
        assertEquals(SimTime.ticksAt(slideMs + config.preRollMs) - runtime.simulation.preRollTick, runtime.simulation.stepsSimulated)
        // The diagnostics count the frames drawn without particles, and where the pre-roll came from.
        val counts = counts("test:background")
        assertEquals(1, counts.readyFrom(ParticlePreRollSource.Background))
        assertEquals(frames, counts.framesSkipped)
    }

    @Test
    fun otherModesComputeTheExactStateOnTheFirstFrame() {
        val config = config(seed = 22)
        val runtime = runtime(config)
        val state = assertNotNull(runtime.stateAtSlideMs(250.0, deferPreRoll = false))
        assertEquals(ParticleSimulation(config).stateAtMs(250.0).contentHash(), state.contentHash())
    }

    @Test
    fun runtimesWithTheSameKeyShareOneBackgroundPreRoll() {
        val config = config(seed = 23)
        val key = listOf("shared", 23)
        val first = runtime(config, key)
        first.startPreRoll()
        val task = assertNotNull(findParticlePreRoll(key, first.simulation.schedule, first.simulation.preRollTick))
        assertTrue(task.await(60_000))
        // A second session's runtime (a new config object built from the same inputs) adopts it at once.
        val second = runtime(config(seed = 23), key, systemId = "test:shared-second")
        val state = assertNotNull(second.stateAtSlideMs(100.0, deferPreRoll = true))
        assertSame(task, findParticlePreRoll(key, second.simulation.schedule, second.simulation.preRollTick))
        assertEquals(ParticleSimulation(config).stateAtMs(100.0).contentHash(), state.contentHash())
        assertEquals(SimTime.ticksAt(100.0 + config.preRollMs) - second.simulation.preRollTick, second.simulation.stepsSimulated)
        assertEquals(ParticlePreRollStats.Counts(mapOf(ParticlePreRollSource.Cache to 1)), counts("test:shared-second"))
    }

    @Test
    fun aPreRollSimulatedOnTheUiThreadServesLaterLiveArrivals() {
        val key = listOf("kept", 24)
        // A still (or the warm-up) simulates the pre-roll itself and keeps it.
        val still = runtime(config(seed = 24), key, systemId = "test:kept-still")
        assertNotNull(still.stateAtSlideMs(0.0, deferPreRoll = false))
        // A live arrival in another session then shows its first frame without any wait.
        val live = runtime(config(seed = 24), key, systemId = "test:kept-live")
        val state = assertNotNull(live.stateAtSlideMs(50.0, deferPreRoll = true))
        assertEquals(ParticleSimulation(config(seed = 24)).stateAtMs(50.0).contentHash(), state.contentHash())
        assertEquals(SimTime.ticksAt(50.0 + 8000.0) - live.simulation.preRollTick, live.simulation.stepsSimulated)
        assertEquals(1, counts("test:kept-still").readyFrom(ParticlePreRollSource.UiThread))
        assertEquals(ParticlePreRollStats.Counts(mapOf(ParticlePreRollSource.Cache to 1)), counts("test:kept-live"))
    }
}
