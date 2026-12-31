package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A particles system in a container simulates in its authored frame, also while a Magic Move takes
 * the container to a slide whose first step resizes the system. So its particles do not jump when
 * the move ends.
 */
class ParticlesInTravellingContainerFrameTest {

    /** Red particles that sit still in the centre of the authored 200 x 200 frame: the emitter has no place of its own. */
    private fun flames(builds: List<Build> = emptyList()) = NodeSpec(
        id = "flames",
        frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
        particles = ParticlesPayload(
            seed = 3,
            lifespanMs = 60_000,
            preRollMs = 500,
            emitters = listOf(ParticleEmitterSpec(id = "centre", rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000"))),
        ),
        builds = builds,
    )

    private fun group(x: Double, child: NodeSpec) =
        NodeSpec(id = "group", frame = FrameSpec(x, 0.0, 500.0, 200.0), stack = ContainerPayload(children = listOf(child)))

    /** The container moves 40 to the right, from slide a to slide b. */
    private fun doc(arriving: NodeSpec) = DeckDocument(
        id = "particles-travelling-container-frame",
        stage = compactStage(600, 200),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(group(0.0, flames())),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(group(40.0, arriving))),
        ),
    )

    private fun RenderedFrame.isRed(x: Int): Boolean {
        val p = pixelRgba(x, 100)
        return p[0] > 120 && p[1] < 60 && p[2] < 60
    }

    /** The particles are at x 140 at the end of the move and at rest on slide b, and not at x 240. */
    private fun assertNoJump(arriving: NodeSpec) {
        DocumentStageHarness(doc(arriving), purpose = RenderPurpose.Still).use { h ->
            val moving = h.seekSegment(h.crossFromStateIndex(0), 0.99f)
            val resting = h.jumpAndSettle(Storyboard.Index(1, 0))
            assertTrue(resting.isRed(140) && !resting.isRed(240), "at rest the particles are in the centre of the authored frame")
            assertTrue(moving.isRed(140), "at the end of the move the particles are where they rest")
            assertTrue(!moving.isRed(240), "at the end of the move the particles are not in the centre of the resized frame")
        }
    }

    @Test
    fun `particles in a moving container keep their place when the first step resizes them`() {
        val widen = Build.Change(beat = 0, set = buildJsonObject { putJsonObject("frame") { put("w", 400.0) } })
        assertNoJump(flames(builds = listOf(widen)))
    }

    @Test
    fun `particles in a moving container keep their place without a resize`() {
        assertNoJump(flames())
    }
}
