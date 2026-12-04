package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.mutableLongStateOf
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SimAction
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A reprise of a slide with particles, while the Studio Timeline playhead moves: the reprise shows
 * its hub's simulation settled on the hub's last beat, on the reprise's own Timeline time.
 */
class ParticlesReprisePlayheadRenderTest {

    // The hub's emitter stops on its last beat (2), so the settled state differs from a fresh one.
    private val hub = SlideSpec(
        id = "hub",
        background = Fill.Solid("#000000"),
        beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "fountain",
                frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
                particles = ParticlesPayload(
                    seed = 5,
                    lifespanMs = 2_000,
                    emitters = listOf(
                        ParticleEmitterSpec(
                            id = "e",
                            at = Vec2(200.0, 200.0),
                            rate = 80.0,
                            speed = 150.0,
                            direction = -90.0,
                            spread = 40.0,
                            size = 8.0,
                            colors = listOf("#FF0000"),
                        ),
                    ),
                ),
                builds = listOf(Build.Sim(beat = 2, action = SimAction.Stop, target = "e")),
            ),
        ),
    )

    private val doc = DeckDocument(
        id = "particles-reprise-playhead",
        stage = compactStage(400, 240),
        slides = listOf(hub, SlideSpec(id = "hub-2", reprise = "hub")),
    )

    /** Playhead time on the hub, whose beats start every 2000 ms (the particles' canonical beat). */
    private val hubMs = mutableLongStateOf(0L)

    /** Playhead time on the reprise, since its single beat began. */
    private val repriseMs = mutableLongStateOf(0L)

    private fun harness() = DocumentStageHarness(
        doc,
        existingSession = RenderSession.forPresent(
            documentProvider = { doc },
            masterPlayheadMillis = { 0L },
            playheadResting = { false },
            playheadSlideTiming = { slideId ->
                when (slideId) {
                    "hub" -> PlayheadSlideTiming(hubMs.longValue.toDouble(), listOf(0.0, 2000.0, 4000.0), listOf(0.0, 2000.0, 4000.0))
                    "hub-2" -> PlayheadSlideTiming(repriseMs.longValue.toDouble(), listOf(0.0), listOf(0.0))
                    else -> null
                }
            },
        ),
    )

    private fun differ(a: RenderedFrame, b: RenderedFrame) = diffFrames(a, b).differingPixels > 0

    @Test
    fun `a scrubbed reprise shows its hub settled on the last beat`() {
        val outDir = System.getenv("CIACOLA_PARTICLES_REPRISE_OUT")
        harness().use { h ->
            // 300 ms into the hub's last beat, after its emitter stopped.
            h.onUiThread { hubMs.longValue = 4_300L }
            val hubFrame = h.jumpAndSettle(Storyboard.Index(0, 2))

            // 300 ms into the reprise: the same moment of the settled hub.
            h.onUiThread { repriseMs.longValue = 300L }
            val repriseFrame = h.jumpAndSettle(Storyboard.Index(1, 0))
            assertFramesEqual(hubFrame, repriseFrame, "the reprise 300 ms in and the hub 300 ms into its last beat")
            if (outDir != null) {
                writePng(hubFrame, File(outDir, "hub-beat2-300ms.png"))
                writePng(repriseFrame, File(outDir, "reprise-300ms.png"))
            }
        }
    }

    @Test
    fun `scrubbing the reprise shows one deterministic frame per playhead time`() {
        harness().use { h ->
            h.onUiThread { repriseMs.longValue = 300L }
            val early = h.jumpAndSettle(Storyboard.Index(1, 0))
            // Frame time alone does not move a scrubbed system.
            assertFramesEqual(early, h.settle(30, stepNanos = 16_000_000L), "a parked scrub playhead shows one frame")

            h.onUiThread { repriseMs.longValue = 1_200L }
            val late = h.settle(2)
            assertTrue(differ(early, late), "two playhead times on the reprise show different particles")

            // Seeking back lands on the same frame.
            h.onUiThread { repriseMs.longValue = 300L }
            assertFramesEqual(early, h.settle(2), "seeking back to the same playhead time")
        }
    }
}
