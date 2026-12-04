package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A particles system on a stage whose Timeline playhead is controlled (Studio): live while the
 * playhead rests, the playhead's own deterministic frame while it moves.
 */
class ParticlesPlayheadRenderTest {

    private val doc = DeckDocument(
        id = "particles-playhead",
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
                    ),
                ),
            ),
        ),
    )

    private val resting = mutableStateOf(true)
    /** Playhead time on slide `a`, whose single beat rests from the start. */
    private val slideMs = mutableLongStateOf(300L)

    private fun harness() = DocumentStageHarness(
        doc,
        existingSession = RenderSession.forPresent(
            documentProvider = { doc },
            masterPlayheadMillis = { 0L },
            playheadResting = { resting.value },
            playheadSlideTiming = { slideId ->
                if (slideId == "a") PlayheadSlideTiming(slideMs.longValue.toDouble(), listOf(0.0), listOf(0.0)) else null
            },
        ),
    )

    private fun differ(a: RenderedFrame, b: RenderedFrame) = diffFrames(a, b).differingPixels > 0

    @Test
    fun `particles run live while the studio playhead rests`() {
        harness().use { h ->
            val first = h.settle(4)
            val later = h.settle(30, stepNanos = 16_000_000L)
            assertTrue(differ(first, later), "a resting playhead keeps the particles moving")
        }
    }

    @Test
    fun `scrubbing shows the deterministic frame for each playhead time`() {
        val outDir = System.getenv("CIACOLA_PARTICLES_PLAYHEAD_OUT")
        harness().use { h ->
            h.onUiThread { resting.value = false; slideMs.longValue = 300L }
            val early = h.settle(2)
            // Frame time alone does not move a scrubbed system.
            val earlyLater = h.settle(30, stepNanos = 16_000_000L)
            assertFramesEqual(early, earlyLater, "a parked scrub playhead shows one frame")

            h.onUiThread { slideMs.longValue = 1_200L }
            val late = h.settle(2)
            assertTrue(differ(early, late), "two playhead times in one beat show different particles")

            // Seeking back lands on the same frame.
            h.onUiThread { slideMs.longValue = 300L }
            assertFramesEqual(early, h.settle(2), "seeking back to the same playhead time")
            if (outDir != null) {
                writePng(early, File(outDir, "scrub-hold-300ms.png"))
                writePng(late, File(outDir, "scrub-hold-1200ms.png"))
            }
        }
    }
}
