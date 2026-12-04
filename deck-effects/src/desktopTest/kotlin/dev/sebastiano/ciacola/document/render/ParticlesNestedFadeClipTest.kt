package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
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
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A particles system inside a container draws outside the container while the container fades:
 * through a Magic Move that takes the container out, and through the container's own enter and
 * exit builds. Text and shapes in the same container fade exactly as they did before.
 */
class ParticlesNestedFadeClipTest {

    /** The container's frame on the stage: x 300..700, y 150..350. */
    private val groupFrame = FrameSpec(300.0, 150.0, 400.0, 200.0)

    /**
     * Red particles that sit still at stage (100, 250) and (900, 250), outside the container, and
     * at (500, 180), inside it.
     */
    private val flames = NodeSpec(
        id = "flames",
        frame = FrameSpec(0.0, 0.0, 400.0, 200.0),
        particles = ParticlesPayload(
            seed = 3,
            lifespanMs = 60_000,
            preRollMs = 500,
            emitters = listOf(
                ParticleEmitterSpec(id = "left", at = Vec2(-200.0, 100.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
                ParticleEmitterSpec(id = "right", at = Vec2(600.0, 100.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
                ParticleEmitterSpec(id = "inside", at = Vec2(200.0, 30.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
            ),
        ),
    )

    /** A green box at stage x 320..420, y 260..340, and a white label at stage x 460..680, y 260..330. */
    private val box = NodeSpec(
        id = "box",
        frame = FrameSpec(20.0, 110.0, 100.0, 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22C55E")),
    )
    private val label = NodeSpec(
        id = "label",
        frame = FrameSpec(160.0, 110.0, 220.0, 70.0),
        text = TextPayload(value = RichTextValue.Plain("Fade me"), size = 40.0, color = "#FFFFFF"),
    )

    private fun group(withParticles: Boolean, builds: List<Build> = emptyList()) = NodeSpec(
        id = "group",
        frame = groupFrame,
        stack = ContainerPayload(children = listOfNotNull(flames.takeIf { withParticles }, box, label)),
        builds = builds,
    )

    private fun magicMoveDoc(withParticles: Boolean) = DeckDocument(
        id = "particles-nested-magic-move",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(group(withParticles)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000")),
        ),
    )

    private fun buildDoc(withParticles: Boolean, build: Build) = DeckDocument(
        id = "particles-nested-build",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(group(withParticles, listOf(build))),
            ),
        ),
    )

    private fun RenderedFrame.red(x: Int, y: Int): Int {
        val p = pixelRgba(x, y)
        return if (p[1] < 60 && p[2] < 60) p[0] else 0
    }

    /** Renders [doc] mid-fade: at a quarter of the Magic Move, or halfway through the beat 0 to 1 build. */
    private fun midFade(doc: DeckDocument, purpose: RenderPurpose, magicMove: Boolean, tag: String): RenderedFrame =
        DocumentStageHarness(doc, purpose = purpose).use { h ->
            h.settle(4)
            val from = if (magicMove) h.crossFromStateIndex(0) else h.valueStateIndex(0, 0)
            val frame = h.seekSegment(from, if (magicMove) 0.25f else 0.5f)
            System.getenv("CIACOLA_PARTICLES_CLIP_OUT")?.let { writePng(frame, File(it, "nested-$tag-${purpose.name.lowercase()}.png")) }
            frame
        }

    private fun assertParticlesUncut(frame: RenderedFrame, label: String) {
        val inside = frame.red(500, 180)
        assertTrue(inside in 21..234, "$label: particles inside the container fade (red $inside)")
        for (x in listOf(100, 900)) {
            val outside = frame.red(x, 250)
            assertTrue(outside > 20, "$label: particles outside the container still draw at x=$x (red $outside)")
            assertTrue(abs(outside - inside) <= 12, "$label: particles outside the container fade like those inside ($outside vs $inside)")
        }
    }

    /** The box and label pixels of [with] match those of [without], the same container without particles. */
    private fun assertSameContent(with: RenderedFrame, without: RenderedFrame, label: String) {
        var compared = 0
        var differing = 0
        for (y in 255 until 345) for (x in 315 until 690) {
            compared++
            val a = with.pixelRgba(x, y)
            val b = without.pixelRgba(x, y)
            if ((0 until 4).any { a[it] != b[it] }) differing++
        }
        assertTrue(without.pixelRgba(370, 300)[1] in 21..234, "$label: the box is mid-fade (${without.pixelRgba(370, 300).toList()})")
        assertEquals(0, differing, "$label: box and label pixels differ from the container without particles ($compared compared)")
    }

    @Test
    fun `particles in a container that a magic move fades out are not cut to the container`() {
        for (purpose in listOf(RenderPurpose.Present, RenderPurpose.Still)) {
            val frame = midFade(magicMoveDoc(withParticles = true), purpose, magicMove = true, tag = "magic-move")
            assertParticlesUncut(frame, "magic move $purpose")
        }
    }

    @Test
    fun `particles that leave a container matched by a magic move are not cut to their frame`() {
        // The container stays on both slides; only its particles child leaves and fades out.
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear, fadeUnmatched = true)
        val doc = DeckDocument(
            id = "particles-nested-unmatched-child",
            stage = compactStage(1000, 500),
            slides = listOf(
                SlideSpec(id = "a", background = Fill.Solid("#000000"), nodes = listOf(group(withParticles = true)), transition = transition),
                SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(group(withParticles = false))),
            ),
        )
        for (purpose in listOf(RenderPurpose.Present, RenderPurpose.Still)) {
            assertParticlesUncut(midFade(doc, purpose, magicMove = true, tag = "unmatched-child"), "unmatched child $purpose")
        }
    }

    @Test
    fun `particles in a container with an exit build are not cut to the container`() {
        val frame = midFade(buildDoc(true, Build.Exit(beat = 1, effect = "dissolve")), RenderPurpose.Present, magicMove = false, tag = "exit")
        assertParticlesUncut(frame, "exit build")
    }

    @Test
    fun `particles in a container with an enter build are not cut to the container`() {
        val frame = midFade(buildDoc(true, Build.Enter(beat = 1, effect = "dissolve")), RenderPurpose.Present, magicMove = false, tag = "enter")
        assertParticlesUncut(frame, "enter build")
    }

    @Test
    fun `text and shapes in a fading container look the same with particles beside them`() {
        val exit = Build.Exit(beat = 1, effect = "dissolve")
        assertSameContent(
            midFade(buildDoc(true, exit), RenderPurpose.Present, magicMove = false, tag = "exit"),
            midFade(buildDoc(false, exit), RenderPurpose.Present, magicMove = false, tag = "exit-no-particles"),
            "exit build",
        )
        assertSameContent(
            midFade(magicMoveDoc(true), RenderPurpose.Still, magicMove = true, tag = "magic-move"),
            midFade(magicMoveDoc(false), RenderPurpose.Still, magicMove = true, tag = "magic-move-no-particles"),
            "magic move",
        )
    }
}
