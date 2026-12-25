package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The inside of a glass lens shows the background of the slide, magnified around the anchor.
 *
 * The lens is always centred on (320, 160) at zoom 2, so a point `d` pixels from the centre shows
 * what the slide has `d / 2` pixels from it. Its glass is flat, so the rim changes no colours.
 */
class GlassLensSlideBackgroundTest {

    /** Red at the left edge to blue at the right edge: 90 degrees is left to right. */
    private val gradient = Fill.Gradient(
        GradientSpec(angle = 90.0, stops = listOf(GradientStop(0.0, "#FF0000"), GradientStop(1.0, "#0000FF"))),
    )

    private fun loupe(
        frame: FrameSpec = FrameSpec(0.0, 0.0, 640.0, 320.0),
        target: FrameSpec = FrameSpec(310.0, 150.0, 20.0, 20.0),
        lensFill: Fill? = null,
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = "lens",
        frame = frame,
        builds = builds,
        loupe = LoupePayload(
            mode = LoupeModes.GLASS,
            target = "target",
            zoom = 2.0,
            size = 240.0,
            thickness = 0.0,
            lensFill = lensFill,
            children = listOf(
                NodeSpec(
                    id = "target",
                    frame = target,
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                ),
            ),
        ),
    )

    private fun deck(vararg slides: SlideSpec) =
        DeckDocument(id = "lens-background", stage = compactStage(640, 320), slides = slides.toList())

    private fun slide(background: Fill, vararg nodes: NodeSpec) =
        SlideSpec(id = "s", background = background, nodes = nodes.toList())

    private fun render(slide: SlideSpec, assetsRoot: File? = null): RenderedFrame {
        val config = DocumentRenderConfig(baseDensity = 1f, assetsRootDir = assetsRoot?.absolutePath, fontsDir = bundledFontsDirPath())
        return DocumentStageHarness(deck(slide), initialConfig = config).use { it.settle(6) }
    }

    private fun assertNear(expected: IntArray, actual: IntArray, label: String, tolerance: Int = 3) = assertTrue(
        expected.indices.all { abs(expected[it] - actual[it]) <= tolerance },
        "$label: expected ${expected.toList()} but was ${actual.toList()}",
    )

    private fun assertWhite(frame: RenderedFrame, x: Int, y: Int, label: String) =
        assertTrue(frame.pixelRgba(x, y).all { it > 250 }, "$label: ${frame.pixelRgba(x, y).toList()}")

    @Test
    fun `a gradient background is magnified inside the lens`() {
        val plain = render(slide(gradient))
        val frame = render(slide(gradient, loupe()))
        assertWhite(frame, 335, 160, "the target is magnified")
        assertNear(plain.pixelRgba(370, 160), frame.pixelRgba(420, 160), "right of the target")
        assertNear(plain.pixelRgba(270, 160), frame.pixelRgba(220, 160), "left of the target")
    }

    @Test
    fun `the background stays aligned with the slide when the loupe is smaller than it`() {
        val plain = render(slide(gradient))
        val small = loupe(frame = FrameSpec(220.0, 60.0, 200.0, 200.0), target = FrameSpec(90.0, 90.0, 20.0, 20.0))
        val frame = render(slide(gradient, small))
        assertWhite(frame, 335, 160, "the target is magnified")
        assertNear(plain.pixelRgba(360, 160), frame.pixelRgba(400, 160), "right of the target")
    }

    @Test
    fun `the background stays aligned with the slide in a scaled container`() {
        val plain = render(slide(gradient))
        // Scaled about its centre, (320, 160): the lens has a radius of 60 on the slide.
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 640.0, 320.0),
            scale = ScaleValue.Uniform(0.5),
            stack = ContainerPayload(children = listOf(loupe())),
        )
        val frame = render(slide(gradient, group))
        assertNear(plain.pixelRgba(345, 160), frame.pixelRgba(370, 160), "right of the target")
        assertNear(plain.pixelRgba(295, 160), frame.pixelRgba(270, 160), "left of the target")
    }

    @Test
    fun `an image background is magnified inside the lens`() {
        val root = Files.createTempDirectory("lens-background").toFile()
        try {
            // Green up to x = 350, then blue.
            val image = BufferedImage(640, 320, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until 320) for (x in 0 until 640) image.setRGB(x, y, (if (x < 350) Color.GREEN else Color.BLUE).rgb)
            val assets = File(root, "lens-background.assets").apply { mkdirs() }
            ImageIO.write(image, "png", File(assets, "halves.png"))
            val background = Fill.Image(ImageFillSpec("halves.png", fit = "cover"))

            val plain = render(slide(background), root)
            assertNear(intArrayOf(0, 0, 255, 255), plain.pixelRgba(365, 160), "the slide at 365")
            val frame = render(slide(background, loupe()), root)
            assertNear(intArrayOf(0, 255, 0, 255), frame.pixelRgba(365, 160), "the lens at 365 shows 342")
            assertNear(intArrayOf(0, 0, 255, 255), frame.pixelRgba(420, 160), "the lens at 420 shows 370")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a lens that emerges shows the gradient from its first frames`() {
        val enter = Build.Enter(beat = 1, effect = "emerge", durationMs = 400, curve = Curve.Linear)
        val slide = slide(gradient, loupe(builds = listOf(enter))).copy(beats = listOf(BeatSpec(), BeatSpec()))
        val plain = render(slide(gradient))
        DocumentStageHarness(deck(slide)).use { h ->
            h.settle(6)
            val frame = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            assertWhite(frame, 333, 160, "the lens is there and magnifies the target")
            // Straight below the anchor the zoom does not change the column of the gradient.
            assertNear(plain.pixelRgba(320, 200), frame.pixelRgba(320, 200), "below the target")
        }
    }

    @Test
    fun `a lens shows the same mix of backgrounds as the slide during a magic move`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)
        fun halfway(vararg nodes: NodeSpec): RenderedFrame {
            val from = slide(gradient, *nodes).copy(id = "a", transition = move)
            val to = slide(Fill.Solid("#00FF00"), *nodes).copy(id = "b")
            return DocumentStageHarness(deck(from, to)).use { h ->
                h.settle(6)
                h.seekSegment(h.crossFromStateIndex(0), 0.5f)
            }
        }
        val plain = halfway().pixelRgba(320, 200)
        assertTrue(plain[0] in 30..100 && plain[1] in 60..200, "the backgrounds are mid-fade: ${plain.toList()}")
        val frame = halfway(loupe())
        assertWhite(frame, 335, 160, "the target is magnified")
        assertNear(plain, frame.pixelRgba(320, 200), "below the target")
    }

    @Test
    fun `a lens fades from one solid background to the other with the slide`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)
        val from = Fill.Solid("#FF0000")
        val to = Fill.Solid("#0000FF")
        val callout = loupe().let { node -> node.copy(loupe = node.loupe!!.copy(mode = LoupeModes.CALLOUT, align = "center")) }
        for ((mode, lens) in listOf("glass" to loupe(), "callout" to callout)) {
            val deck = deck(slide(from, lens).copy(id = "a", transition = move), slide(to, lens).copy(id = "b"))
            DocumentStageHarness(deck).use { h ->
                h.settle(6)
                for (progress in listOf(0.1f, 0.5f, 0.9f)) {
                    val frame = h.seekSegment(h.crossFromStateIndex(0), progress)
                    assertWhite(frame, 327, 160, "$mode at $progress: the target is magnified")
                    val slide = frame.pixelRgba(20, 20)
                    assertNear(slide, frame.pixelRgba(320, 225), "$mode at $progress: below the target")
                }
            }
        }
    }

    @Test
    fun `a callout near the edge of the slide fades with it all over`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)
        // The lens is wider than its loupe, which is 50 px from the right edge, so it sticks out to the left.
        val lens = loupe(frame = FrameSpec(590.0, 130.0, 50.0, 60.0), target = FrameSpec(5.0, 5.0, 4.0, 4.0)).let { node ->
            node.copy(loupe = node.loupe!!.copy(mode = LoupeModes.CALLOUT, diameter = 120.0))
        }
        val deck = deck(
            slide(Fill.Solid("#FF0000"), lens).copy(id = "a", transition = move),
            slide(Fill.Solid("#0000FF"), lens).copy(id = "b"),
        )
        DocumentStageHarness(deck).use { h ->
            h.settle(6)
            val frame = h.seekSegment(h.crossFromStateIndex(0), 0.1f)
            val slide = frame.pixelRgba(20, 20)
            // The lens is centred on (603, 160): these are inside it, away from the magnified target.
            for ((x, y) in listOf(570 to 185, 625 to 130, 625 to 185, 635 to 160)) {
                assertNear(slide, frame.pixelRgba(x, y), "in the lens at ($x, $y)")
            }
        }
    }

    @Test
    fun `a solid background fills the lens with its colour`() {
        val frame = render(slide(Fill.Solid("#204060"), loupe()))
        assertWhite(frame, 335, 160, "the target is magnified")
        for ((x, y) in listOf(420 to 160, 320 to 200, 220 to 160)) {
            assertNear(intArrayOf(0x20, 0x40, 0x60, 255), frame.pixelRgba(x, y), "at ($x, $y)", tolerance = 1)
        }
    }

    @Test
    fun `the fill of a lens covers the gradient`() {
        val frame = render(slide(gradient, loupe(lensFill = Fill.Solid("#00FF00"))))
        assertNear(intArrayOf(0, 255, 0, 255), frame.pixelRgba(420, 160), "inside the lens")
    }
}
