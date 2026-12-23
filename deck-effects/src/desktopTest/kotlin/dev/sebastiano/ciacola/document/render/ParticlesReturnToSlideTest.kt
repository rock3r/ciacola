package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.BackwardNavigation
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Coming back to a slide shows its particles as the audience first saw them on that beat. */
class ParticlesReturnToSlideTest {

    private val doc = DeckDocument(
        id = "particles-return",
        stage = compactStage(400, 240),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(
                    NodeSpec(
                        id = "fountain",
                        frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
                        particles = ParticlesPayload(
                            seed = 5,
                            emitters = listOf(
                                ParticleEmitterSpec(id = "e", at = Vec2(200.0, 200.0), rate = 80.0, colors = listOf("#FF0000")),
                            ),
                        ),
                    ),
                ),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000")),
        ),
    )

    private fun harness() = DocumentStageHarness(doc, backwardNavigation = BackwardNavigation.Instant)

    private fun DocumentStageHarness.simMs(): Double = onUiThread {
        assertNotNull(session.retainedOrNull<ParticleRuntimeHolder>(particleRuntimeKey("a", "fountain"))?.runtime).clock.simMs
    }

    private fun DocumentStageHarness.restForASecond() {
        settle(60, stepNanos = 16_000_000L)
        assertTrue(simMs() > 800.0, "the particles ran while the slide rested: ${simMs()} ms")
    }

    @Test
    fun `jumping away and back starts the beat over`() {
        harness().use { h ->
            h.restForASecond()
            h.jumpAndSettle(Storyboard.Index(1, 0))
            h.jumpAndSettle(Storyboard.Index(0, 0))
            assertTrue(h.simMs() < 300.0, "back on the slide, the particles are at ${h.simMs()} ms")
            // They run on from there.
            h.restForASecond()
        }
    }

    @Test
    fun `stepping back from the next slide starts the beat over`() {
        harness().use { h ->
            h.restForASecond()
            h.advanceToRest(AdvanceDirection.Forward)
            h.settle(4)
            h.advanceToRest(AdvanceDirection.Backward)
            assertTrue(h.simMs() < 300.0, "back on the slide, the particles are at ${h.simMs()} ms")
        }
    }
}
