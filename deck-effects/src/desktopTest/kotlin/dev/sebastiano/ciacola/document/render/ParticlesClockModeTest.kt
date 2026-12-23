package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.sim.SimClockMode
import kotlin.test.Test
import kotlin.test.assertEquals

/** How [particlesClockMode] runs a particles system in each render situation. */
class ParticlesClockModeTest {

    private fun mode(
        purpose: RenderPurpose = RenderPurpose.Present,
        reducedMotion: Boolean = false,
        animatedMount: Boolean = true,
        playheadSeeking: Boolean = false,
        ambientLoopsPaused: Boolean = false,
    ) = particlesClockMode(purpose, reducedMotion, animatedMount, playheadSeeking, ambientLoopsPaused)

    @Test
    fun `show mode and studio with the playhead at rest run live`() {
        // Show mode, and Studio Edit with the playhead resting, look the same: the session reports
        // no seeking playhead in both.
        assertEquals(SimClockMode.Live, mode())
    }

    @Test
    fun `a moving playhead shows the deterministic frame for the playhead time`() {
        assertEquals(SimClockMode.Playhead, mode(playheadSeeking = true))
        // Paused ambient loops do not stop scrubbing from moving the particles.
        assertEquals(SimClockMode.Playhead, mode(playheadSeeking = true, ambientLoopsPaused = true))
    }

    @Test
    fun `paused ambient loops pause a resting playhead`() {
        assertEquals(SimClockMode.Paused, mode(ambientLoopsPaused = true))
    }

    @Test
    fun `stills, reduced motion and still mounts keep the canonical still point`() {
        assertEquals(SimClockMode.Canonical, mode(purpose = RenderPurpose.Still))
        assertEquals(SimClockMode.Canonical, mode(purpose = RenderPurpose.Still, playheadSeeking = true))
        assertEquals(SimClockMode.Canonical, mode(reducedMotion = true, playheadSeeking = true))
        assertEquals(SimClockMode.Canonical, mode(animatedMount = false, playheadSeeking = true))
    }

    @Test
    fun `video export runs live on its frame clock`() {
        assertEquals(SimClockMode.Live, mode(purpose = RenderPurpose.Video, ambientLoopsPaused = true))
    }

    @Test
    fun `a capture of single timeline moments shows the frame for each moment`() {
        assertEquals(SimClockMode.Playhead, mode(purpose = RenderPurpose.Video, playheadSeeking = true))
    }
}
