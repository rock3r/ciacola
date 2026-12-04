package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A particles system draws outside its frame unless it sets `clip`, on the slide and while a Magic
 * Move takes the slide out alike.
 */
class ParticlesTransitionClipTest {

    /** Red particles that sit still at stage (100, 250) and (900, 250), outside the node frame (300..700), and at (500, 180), inside it. */
    private fun flames(clip: Boolean) = NodeSpec(
        id = "flames",
        frame = FrameSpec(300.0, 150.0, 400.0, 200.0),
        particles = ParticlesPayload(
            seed = 3,
            lifespanMs = 60_000,
            preRollMs = 500,
            clip = clip,
            emitters = listOf(
                ParticleEmitterSpec(id = "left", at = Vec2(-200.0, 100.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
                ParticleEmitterSpec(id = "right", at = Vec2(600.0, 100.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
                ParticleEmitterSpec(id = "inside", at = Vec2(200.0, 30.0), rate = 200.0, speed = 0.0, size = 40.0, colors = listOf("#FF0000")),
            ),
        ),
    )

    private fun title(x: Double) = NodeSpec(
        id = "title",
        frame = FrameSpec(x, 220.0, 200.0, 60.0),
        text = TextPayload(value = RichTextValue.Plain("Title")),
    )

    private fun doc(clip: Boolean, particlesOnBothSlides: Boolean) = DeckDocument(
        id = "particles-transition-clip",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(flames(clip), title(400.0)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(
                id = "b",
                background = Fill.Solid("#000000"),
                nodes = if (particlesOnBothSlides) listOf(flames(clip), title(100.0)) else listOf(title(100.0)),
            ),
        ),
    )

    private fun RenderedFrame.isRed(x: Int, y: Int): Boolean {
        val p = pixelRgba(x, y)
        return p[0] > 120 && p[1] < 60 && p[2] < 60
    }

    private fun check(clip: Boolean, particlesOnBothSlides: Boolean, purpose: RenderPurpose, outDir: String? = System.getenv("CIACOLA_PARTICLES_CLIP_OUT")) {
        DocumentStageHarness(doc(clip, particlesOnBothSlides), purpose = purpose).use { h ->
            val rest = h.settle(4)
            val mid = h.seekSegment(h.crossFromStateIndex(0), 0.25f)
            val label = "clip=$clip both=$particlesOnBothSlides $purpose"
            if (outDir != null) {
                val tag = "clip-$clip-both-$particlesOnBothSlides-${purpose.name.lowercase()}"
                writePng(rest, File(outDir, "$tag-rest.png"))
                writePng(mid, File(outDir, "$tag-mid.png"))
            }
            // Inside the frame: drawn on the slide and mid-transition.
            assertTrue(rest.isRed(500, 180) && mid.isRed(500, 180), "$label: particles inside the frame")
            if (!particlesOnBothSlides) {
                // An unmatched system still fades out.
                val restRed = rest.pixelRgba(500, 180)[0]
                val midRed = mid.pixelRgba(500, 180)[0]
                assertTrue(midRed < restRed - 20, "$label: unmatched particles fade out (rest $restRed, mid $midRed)")
            }
            if (clip) {
                assertTrue(!rest.isRed(100, 250) && !rest.isRed(900, 250), "$label: clipped particles stay inside the frame on the slide")
                assertTrue(!mid.isRed(100, 250) && !mid.isRed(900, 250), "$label: clipped particles stay inside the frame mid-transition")
            } else {
                assertTrue(rest.isRed(100, 250) && rest.isRed(900, 250), "$label: particles outside the frame on the slide")
                assertTrue(mid.isRed(100, 250) && mid.isRed(900, 250), "$label: particles outside the frame mid-transition")
            }
        }
    }

    @Test
    fun `unclipped particles leaving with a magic move are not cut to their frame`() {
        for (purpose in listOf(RenderPurpose.Present, RenderPurpose.Still)) {
            check(clip = false, particlesOnBothSlides = false, purpose = purpose)
            check(clip = false, particlesOnBothSlides = true, purpose = purpose)
        }
    }

    @Test
    fun `clipped particles stay clipped to their own frame through a magic move`() {
        check(clip = true, particlesOnBothSlides = false, purpose = RenderPurpose.Present)
        check(clip = true, particlesOnBothSlides = true, purpose = RenderPurpose.Present)
    }
}

/** Writes [frame] as a PNG, for looking at a render by eye. */
internal fun writePng(frame: RenderedFrame, file: File) {
    val img = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until frame.height) for (x in 0 until frame.width) {
        val p = frame.pixelRgba(x, y)
        img.setRGB(x, y, (p[3] shl 24) or (p[0] shl 16) or (p[1] shl 8) or p[2])
    }
    file.parentFile?.mkdirs()
    ImageIO.write(img, "png", file)
}
