package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.BackwardNavigation
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ClipPlayhead
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A clip that only the next slide has fades in on its poster frame during a Magic Move, on the first
 * visit and on every later one.
 *
 * The clip is red until 100 ms, yellow until 300, red until 600 and blue until its end at 1000, at
 * its pixel (10, 20). Its poster is its first frame.
 */
class ClipArrivesAgainTest {
    private val assetsDir: File = Files.createTempDirectory("clip-again").toFile().also { dir ->
        val assets = File(dir, "$DECK.assets").apply { mkdirs() }
        File(assets, "clip.webp").writeBytes(
            checkNotNull(javaClass.getResourceAsStream("/animated-images/sample.webp")).use { it.readBytes() },
        )
    }

    @AfterTest
    fun cleanUp() {
        assetsDir.deleteRecursively()
    }

    private val full = FrameSpec(0.0, 0.0, 400.0, 240.0)
    private val clip = NodeSpec(id = "photo", frame = full, image = ImagePayload("clip.webp", fit = "fill"))

    private fun group(vararg children: NodeSpec) =
        NodeSpec(id = "group", frame = full, stack = ContainerPayload(children = children.toList()))

    private fun slide(id: String, vararg nodes: NodeSpec) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
        beats = listOf(BeatSpec()),
        nodes = nodes.toList(),
    )

    private fun checkBothVisits(first: SlideSpec, second: SlideSpec) {
        // Decoded first, so no measured frame waits for the background decode.
        checkNotNull(DocumentAssetLoader.loadAnimation(DECK, "clip.webp", assetsDir.absolutePath, null))
        val deck = DeckDocument(id = DECK, stage = compactStage(400, 240), slides = listOf(first, second))
        val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = assetsDir.absolutePath, fontsDir = bundledFontsDirPath())
        DocumentStageHarness(deck, initialConfig = config, backwardNavigation = BackwardNavigation.Instant).use { h ->
            h.assertArrivesOnPoster("first visit")
            h.settle(150)
            val head = h.session.getOrPutRetained<ClipPlayhead>("clip:b/photo/clip.webp") { error("the clip plays") }
            assertEquals(1000.0, head.positionMs, "the clip played to its end")

            h.advanceToRest(AdvanceDirection.Backward)
            assertEquals(0, h.animatic.currentIndex.sceneIndex)
            h.assertArrivesOnPoster("second visit")
            assertTrue(head.playing && head.positionMs < 300.0, "it starts again on arrival, at ${head.positionMs}")
        }
    }

    /** The clip is still fading in over black, so its colour counts and not its brightness. */
    private fun DocumentStageHarness.assertArrivesOnPoster(visit: String) {
        val cross = crossFromStateIndex(0)
        val (frame, _) = advanceAndCaptureAt(AdvanceDirection.Forward, 0.9f, matchSegment = { from, _ -> from == cross })
        val (r, g, b) = frame.pixelRgba(62, 100)
        assertTrue(r > 80 && g < 30 && b < 30, "$visit: expected the red poster, got RGB($r,$g,$b)")
    }

    @Test
    fun `a clip fades in on its poster when its slide is shown again`() =
        checkBothVisits(slide("a"), slide("b", clip))

    @Test
    fun `a clip in a group that moves fades in on its poster when its slide is shown again`() =
        checkBothVisits(slide("a", group()), slide("b", group(clip)))

    private companion object {
        const val DECK = "clip-again"
    }
}
