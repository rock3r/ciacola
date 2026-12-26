package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ClipPlayhead
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PlaybackAction
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * An image that changes to or from a clip switches at the midpoint, as two still images do.
 *
 * The clip is red until 100 ms, yellow until 300, red until 600 and blue until 1000 at its pixel
 * (10, 20). The still image is green.
 */
class ClipImageChangeTest {
    private val assetsDir: File = Files.createTempDirectory("clip-change").toFile().also { dir ->
        val assets = File(dir, "$DECK.assets").apply { mkdirs() }
        val clip = checkNotNull(javaClass.getResourceAsStream("/animated-images/sample.webp")).use { it.readBytes() }
        File(assets, "clip.webp").writeBytes(clip)
        File(assets, "other.webp").writeBytes(clip)
        val still = BufferedImage(64, 48, BufferedImage.TYPE_INT_ARGB)
        val g = still.createGraphics()
        g.color = java.awt.Color.GREEN
        g.fillRect(0, 0, 64, 48)
        g.dispose()
        ImageIO.write(still, "png", File(assets, "still.png"))
    }

    @AfterTest
    fun cleanUp() {
        assetsDir.deleteRecursively()
    }

    private val still = ImagePayload("still.png", fit = "fill")

    /** Holds the clip on its blue frame from the first beat. */
    private val pausedOnBlue = Build.Playback(beat = 0, action = PlaybackAction.Pause, atMs = 700)

    private fun node(image: ImagePayload, vararg builds: Build, frame: FrameSpec = FrameSpec(0.0, 0.0, 400.0, 240.0)) =
        NodeSpec(id = "photo", frame = frame, image = image, builds = builds.toList())

    private fun slide(id: String, node: NodeSpec, beats: Int = 1) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
        beats = List(beats) { BeatSpec() },
        nodes = listOf(node),
    )

    private fun change(set: JsonObject) =
        Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = buildJsonObject { put("image", set) })

    private fun withStage(vararg slides: SlideSpec, purpose: RenderPurpose = RenderPurpose.Present, block: (DocumentStageHarness) -> Unit) {
        // Decoded first, so no measured frame waits for the background decode.
        for (src in listOf("clip.webp", "other.webp")) {
            checkNotNull(DocumentAssetLoader.loadAnimation(DECK, src, assetsDir.absolutePath, null))
        }
        val deck = DeckDocument(id = DECK, stage = compactStage(400, 240), slides = slides.toList())
        val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = assetsDir.absolutePath, fontsDir = bundledFontsDirPath())
        DocumentStageHarness(deck, initialConfig = config, purpose = purpose).use(block)
    }

    /** Checks the clip's pixel (10, 20), or the pixel ([x], [y]), at [t] of the segment after [from]. */
    private fun DocumentStageHarness.assertAt(from: Int, t: Float, expected: IntArray, x: Int = 62, y: Int = 100) {
        seekSegment(from, t)
        assertColorNear(settle(3).pixelColor(x, y), expected[0], expected[1], expected[2], tolerance = 24, label = "at $t")
    }

    private fun DocumentStageHarness.head(slide: String, src: String): ClipPlayhead {
        val key = "clip:$slide/photo/$src"
        assertTrue(session.hasRetained(key), "$key plays")
        return session.getOrPutRetained<ClipPlayhead>(key) { error("present") }
    }

    @Test
    fun `a still image stays until the middle of a magic move to a clip`() =
        withStage(slide("a", node(still)), slide("b", node(ImagePayload("clip.webp", fit = "fill", posterMs = 700)))) { h ->
            h.assertAt(h.crossFromStateIndex(0), 0.25f, GREEN)
            h.assertAt(h.crossFromStateIndex(0), 0.75f, BLUE)
        }

    @Test
    fun `a clip leaves on the frame it is on in a magic move to a still image`() =
        withStage(slide("a", node(ImagePayload("clip.webp", fit = "fill"), pausedOnBlue)), slide("b", node(still))) { h ->
            h.assertAt(h.crossFromStateIndex(0), 0.25f, BLUE)
            h.assertAt(h.crossFromStateIndex(0), 0.75f, GREEN)
        }

    @Test
    fun `a clip leaves on its frame and another arrives on its poster in a magic move`() = withStage(
        slide("a", node(ImagePayload("clip.webp", fit = "fill"), pausedOnBlue)),
        slide("b", node(ImagePayload("other.webp", fit = "fill", posterMs = 200))),
    ) { h ->
        h.assertAt(h.crossFromStateIndex(0), 0.25f, BLUE)
        h.assertAt(h.crossFromStateIndex(0), 0.75f, YELLOW)
    }

    @Test
    fun `a clip keeps the fit of the slide it leaves until the middle of a magic move`() {
        // The clip is narrower than the frame: contain leaves black at the sides, cover does not.
        val frame = FrameSpec(100.0, 60.0, 200.0, 60.0)
        withStage(
            slide("a", node(ImagePayload("clip.webp", fit = "contain"), pausedOnBlue, frame = frame)),
            slide("b", node(ImagePayload("clip.webp", fit = "cover"), frame = frame)),
        ) { h ->
            h.assertAt(h.crossFromStateIndex(0), 0.25f, BLACK, x = 133, y = 79)
            h.assertAt(h.crossFromStateIndex(0), 0.75f, BLUE, x = 133, y = 79)
        }
    }

    @Test
    fun `a still image in a container stays until the middle of a magic move to a clip`() {
        fun group(image: ImagePayload) = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
            stack = ContainerPayload(children = listOf(node(image))),
        )
        withStage(slide("a", group(still)), slide("b", group(ImagePayload("clip.webp", fit = "fill", posterMs = 700)))) { h ->
            h.assertAt(h.crossFromStateIndex(0), 0.25f, GREEN)
            h.assertAt(h.crossFromStateIndex(0), 0.75f, BLUE)
        }
    }

    @Test
    fun `a clip gives way to a still image in the middle of a change`() {
        val toStill = change(buildJsonObject { put("src", "still.png") })
        withStage(slide("a", node(ImagePayload("clip.webp", fit = "fill"), pausedOnBlue, toStill), beats = 2)) { h ->
            h.assertAt(h.valueStateIndex(0, 0), 0.25f, BLUE)
            h.assertAt(h.valueStateIndex(0, 0), 0.75f, GREEN)
        }
    }

    @Test
    fun `a clip takes a new fit in the middle of a change`() {
        val toCover = change(buildJsonObject { put("fit", "cover") })
        val clip = node(ImagePayload("clip.webp", fit = "contain"), pausedOnBlue, toCover, frame = FrameSpec(100.0, 60.0, 200.0, 60.0))
        withStage(slide("a", clip, beats = 2)) { h ->
            h.assertAt(h.valueStateIndex(0, 0), 0.25f, BLACK, x = 133, y = 79)
            h.assertAt(h.valueStateIndex(0, 0), 0.75f, BLUE, x = 133, y = 79)
        }
    }

    @Test
    fun `a clip that a change brings in starts in the middle and plays on when the step ends`() {
        val toClip = change(buildJsonObject { put("src", "clip.webp") })
        withStage(slide("a", node(still, toClip), beats = 2)) { h ->
            h.advanceToRest(AdvanceDirection.Forward)
            val head = h.head("a", "clip.webp")
            assertTrue(head.playing)
            assertTrue(head.positionMs in 300.0..750.0, "it started half a second ago, at ${head.positionMs}")
            val arrived = head.positionMs
            h.settle(5)
            assertTrue(head.positionMs > arrived, "and plays on, at ${head.positionMs}")
        }
    }

    @Test
    fun `an export shows the still image until the middle of a magic move to a clip with a poster`() = withStage(
        slide("a", node(still)),
        slide("b", node(ImagePayload("clip.webp", fit = "fill", posterMs = 700))),
        purpose = RenderPurpose.Video,
    ) { h ->
        h.assertAt(h.crossFromStateIndex(0), 0.25f, GREEN)
        h.assertAt(h.crossFromStateIndex(0), 0.75f, BLUE)
    }

    // The tests below pass without the midpoint switch too: they pin what must not change.

    @Test
    fun `the same clip on both slides stays on its frame for the whole magic move`() {
        val clip = ImagePayload("clip.webp", fit = "fill")
        withStage(slide("a", node(clip, pausedOnBlue)), slide("b", node(clip))) { h ->
            h.assertAt(h.crossFromStateIndex(0), 0.25f, BLUE)
            h.assertAt(h.crossFromStateIndex(0), 0.75f, BLUE)
        }
    }

    @Test
    fun `a clip that arrives with a magic move starts from its first frame`() =
        withStage(slide("a", node(still)), slide("b", node(ImagePayload("clip.webp", fit = "fill")))) { h ->
            h.advanceToRest(AdvanceDirection.Forward)
            val head = h.head("b", "clip.webp")
            assertTrue(head.playing)
            assertTrue(head.positionMs < 200.0, "it starts on arrival, at ${head.positionMs}")
        }

    @Test
    fun `an export switches from a still image to a clip without a poster in the middle`() = withStage(
        slide("a", node(still)),
        slide("b", node(ImagePayload("clip.webp", fit = "fill"))),
        purpose = RenderPurpose.Video,
    ) { h ->
        h.assertAt(h.crossFromStateIndex(0), 0.25f, GREEN)
        h.assertAt(h.crossFromStateIndex(0), 0.75f, RED)
    }

    private companion object {
        const val DECK = "clip-change"
        val BLACK = intArrayOf(0, 0, 0)
        val RED = intArrayOf(255, 0, 0)
        val GREEN = intArrayOf(0, 255, 0)
        val YELLOW = intArrayOf(255, 255, 0)
        val BLUE = intArrayOf(0, 0, 255)
    }
}
