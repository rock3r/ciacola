package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.BackwardNavigation
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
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

    /** The slide with a second step, and its particles changed by [change]. */
    private fun twoSteps(change: (NodeSpec) -> NodeSpec): DeckDocument {
        val slide = doc.slides.first()
        return doc.copy(slides = listOf(slide.copy(beats = listOf(BeatSpec(), BeatSpec()), nodes = slide.nodes.map(change))))
    }

    /** How long the particles have run since they appeared. */
    private fun DocumentStageHarness.localMs(): Double = onUiThread {
        val runtime = assertNotNull(session.retainedOrNull<ParticleRuntimeHolder>(particleRuntimeKey("a", "fountain"))?.runtime)
        runtime.appearance.localMs(runtime.clock, runtime.clock.simMs)
    }

    private val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)

    private fun assertRunsAgainOnTheStep(document: DeckDocument, navigation: BackwardNavigation) {
        DocumentStageHarness(document, backwardNavigation = navigation).use { h ->
            h.advanceToRest(AdvanceDirection.Forward)
            h.settle(20)
            val firstTime = h.localMs()
            assertTrue(firstTime > 300.0, "$navigation: the particles run on the step: $firstTime ms")
            h.settle(200, stepNanos = 16_000_000L)
            h.advanceToRest(AdvanceDirection.Backward)
            h.settle(10)
            h.advanceToRest(AdvanceDirection.Forward)
            h.settle(20)
            assertEquals(firstTime, h.localMs(), 100.0, "$navigation: the second time is like the first")
        }
    }

    @Test
    fun `particles that enter on a step run again after stepping back`() {
        for (navigation in BackwardNavigation.entries) assertRunsAgainOnTheStep(twoSteps { it.copy(builds = listOf(enter)) }, navigation)
    }

    @Test
    fun `particles in a stack that enters on a step run again after stepping back`() {
        val document = twoSteps { NodeSpec(id = "stack", frame = it.frame, stack = ContainerPayload(children = listOf(it)), builds = listOf(enter)) }
        for (navigation in BackwardNavigation.entries) assertRunsAgainOnTheStep(document, navigation)
    }

    @Test
    fun `stepping back to before an exit starts the beat over`() {
        val document = twoSteps { it.copy(builds = listOf(Build.Exit(beat = 1, effect = "dissolve", durationMs = 400))) }
        DocumentStageHarness(document, backwardNavigation = BackwardNavigation.Instant).use { h ->
            h.restForASecond()
            h.advanceToRest(AdvanceDirection.Forward)
            h.settle(4)
            h.advanceToRest(AdvanceDirection.Backward)
            assertTrue(h.simMs() < 300.0, "back before the exit, the particles are at ${h.simMs()} ms")
        }
    }
}
