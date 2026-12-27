package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** A soft gradient in a slide or an element shows no steps, and flat colours keep their exact value. */
class GradientBandingTest {

    /** Eight steps of one grey level over the width, so each step is 50 pixels wide on a 400 pixel stage. */
    private val darkRamp = gradient("#101010", "#181818")

    private fun gradient(from: String, to: String) =
        Fill.Gradient(GradientSpec(angle = 90.0, stops = listOf(GradientStop(0.0, from), GradientStop(1.0, to))))

    private fun shape(fill: Fill, geometry: ShapeGeometry = ShapeGeometry.Rect, frame: FrameSpec = FULL) =
        NodeSpec(id = "shape", frame = frame, shape = ShapePayload(geometry = geometry, fill = fill))

    private fun render(background: Fill, vararg nodes: NodeSpec): RenderedFrame {
        val slide = SlideSpec(id = "s", background = background, nodes = nodes.toList())
        val deck = DeckDocument(id = "gradient-banding", stage = compactStage(WIDTH, HEIGHT), slides = listOf(slide))
        return DocumentStageHarness(deck).use { it.settle(6) }
    }

    /** Draws on a transparent surface, without a slide. */
    private fun draw(content: DrawScope.() -> Unit): RenderedFrame = onComposeUiThread {
        val scene = ImageComposeScene(WIDTH, HEIGHT, Density(1f)) { Canvas(Modifier.fillMaxSize()) { content() } }
        try {
            scene.render(0L).use { readSkiaImageFrame(it) }
        } finally {
            scene.close()
        }
    }

    /**
     * The width of the widest band: the longest run of columns that all have one and the same colour,
     * read in the middle rows of the frame.
     */
    private fun widestBand(frame: RenderedFrame): Int {
        var widest = 0
        var run = 0
        var previous: List<Int>? = null
        for (x in 0 until frame.width) {
            val colours = ROWS.map { frame.pixelRgba(x, it).toList() }.distinct()
            val only = colours.singleOrNull()
            run = when (only) {
                null -> 0
                previous -> run + 1
                else -> 1
            }
            previous = only
            widest = maxOf(widest, run)
        }
        return widest
    }

    @Test
    fun `a dark gradient has no visible bands`() {
        val ramp = Brush.horizontalGradient(listOf(Color(0xFF101010), Color(0xFF181818)))
        val plain = widestBand(draw { drawRect(ramp) })
        assertTrue(plain >= 40, "a plain gradient shows its steps, but its widest band is $plain")

        val black = Fill.Solid("#000000")
        val surface = SurfaceSpec(fill = darkRamp, cornerRadius = 20.0)
        val frames = mapOf(
            "slide background" to render(darkRamp),
            "shape" to render(black, shape(darkRamp)),
            "group surface with round corners" to
                render(black, NodeSpec(id = "group", frame = FULL, stack = ContainerPayload(children = emptyList(), surface = surface))),
        )
        for ((label, frame) in frames) {
            val middle = frame.pixelRgba(WIDTH / 2, HEIGHT / 2)
            assertTrue(middle.take(3).all { it in 0x13..0x15 }, "$label is drawn: ${middle.toList()}")
            val widest = widestBand(frame)
            // Where the ramp passes a value that 8 bits can store, a few columns have one colour with dithering too.
            assertTrue(widest <= 8, "$label: the widest band is $widest pixels")
        }
    }

    @Test
    fun `flat colours keep their exact value`() {
        val frame = render(Fill.Solid("#131A27"), shape(Fill.Solid("#2B3347"), frame = FrameSpec(100.0, 60.0, 200.0, 120.0)))
        val background = listOf(0x13, 0x1A, 0x27, 0xFF)
        val shape = listOf(0x2B, 0x33, 0x47, 0xFF)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val expected = if (x in 100 until 300 && y in 60 until 180) shape else background
            assertTrue(frame.pixelRgba(x, y).toList() == expected, "($x, $y): ${frame.pixelRgba(x, y).toList()}, not $expected")
        }
        // A gradient between two equal colours is flat too.
        val flat = render(gradient("#131A27", "#131A27"))
        val changed = flat.countNonMatchingPixels(0x13, 0x1A, 0x27, tolerance = 0)
        assertTrue(changed == 0, "$changed pixels of the flat gradient changed")
    }

    @Test
    fun `a gradient gives the same pixels in every render`() {
        fun frame() = render(darkRamp, shape(gradient("#202028", "#101014"), ShapeGeometry.Ellipse, FrameSpec(100.0, 60.0, 200.0, 120.0)))
        val first = frame()
        assertContentEquals(first.rgba, frame().rgba, "two renders")

        val deck = DeckDocument(
            id = "gradient-time",
            stage = compactStage(WIDTH, HEIGHT),
            slides = listOf(SlideSpec(id = "s", background = darkRamp)),
        )
        DocumentStageHarness(deck).use { h ->
            assertContentEquals(h.settle(6).rgba, h.settle(30).rgba, "the same slide later")
        }
    }

    @Test
    fun `a gradient to transparent stays premultiplied`() {
        val fade = Brush.horizontalGradient(0f to Color.Transparent, 0.25f to Color.Transparent, 1f to Color(0x80103050))
        for (alpha in listOf(1f, 0.5f)) {
            val plain = draw { drawRect(fade, alpha = alpha) }
            val dithered = draw {
                drawDithered(fade, alpha) { canvas, paint -> canvas.drawRect(0f, 0f, size.width, size.height, paint) }
            }
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                val (r, g, b, a) = dithered.pixelRgba(x, y).toList()
                val at = "($x, $y) at alpha $alpha: ${listOf(r, g, b, a)}"
                // Skia may round the opacity itself differently on its other, more precise path.
                assertTrue(abs(a - plain.pixelRgba(x, y)[3]) <= 1, "the opacity changed at $at")
                assertTrue(maxOf(r, g, b) <= a, "a colour is above its opacity at $at")
                if (x < WIDTH / 4 - 1) assertTrue(a == 0 && r + g + b == 0, "not transparent at $at")
            }
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 240
        val FULL = FrameSpec(0.0, 0.0, 400.0, 240.0)

        /** Two repeats of Skia's 8 pixel pattern, away from the edges and the round corners. */
        val ROWS = 112 until 128
    }
}
