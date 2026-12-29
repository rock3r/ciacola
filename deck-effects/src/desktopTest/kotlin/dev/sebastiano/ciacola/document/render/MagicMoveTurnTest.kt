package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals

/** An element that turns in a Magic Move turns about its origin, the centre by default, and that point goes straight. */
class MagicMoveTurnTest {

    /** A red bar, 160 by 20, with its centre at [centreX], 120. */
    private fun bar(centreX: Double, rotation: Double) = NodeSpec(
        id = "bar",
        frame = FrameSpec(x = centreX - 80.0, y = 110.0, w = 160.0, h = 20.0),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
    )

    /** The pixels that are red at [fraction] of the move from [from] to [to]. */
    private fun redPixels(from: NodeSpec, to: NodeSpec, fraction: Float): List<Pair<Int, Int>> {
        val black = Fill.Solid("#000000")
        val doc = DeckDocument(
            id = "turn",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = black,
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                    nodes = listOf(from),
                ),
                SlideSpec(id = "b", background = black, nodes = listOf(to)),
            ),
        )
        val frame = DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), fraction)
        }
        return (0 until frame.height).flatMap { y -> (0 until frame.width).map { x -> x to y } }
            .filter { (x, y) -> frame.pixelRgba(x, y).let { it[0] > 128 && it[1] < 64 } }
    }

    /** The middle of what is red halfway from [from] to [to]. */
    private fun redCentreHalfway(from: NodeSpec, to: NodeSpec): Pair<Double, Double> {
        val red = redPixels(from, to, 0.5f)
        return red.map { it.first + 0.5 }.average() to red.map { it.second + 0.5 }.average()
    }

    private fun assertCentre(x: Double, y: Double, actual: Pair<Double, Double>) {
        assertEquals(x, actual.first, 1.5, "x of the centre")
        assertEquals(y, actual.second, 1.5, "y of the centre")
    }

    @Test
    fun `a bar that turns in place stays in place`() {
        assertCentre(200.0, 120.0, redCentreHalfway(bar(200.0, 0.0), bar(200.0, 90.0)))
        assertCentre(200.0, 120.0, redCentreHalfway(bar(200.0, 90.0), bar(200.0, 0.0)))
    }

    @Test
    fun `a bar that turns while it moves goes straight`() {
        assertCentre(200.0, 120.0, redCentreHalfway(bar(120.0, 0.0), bar(280.0, 90.0)))
    }

    @Test
    fun `a bar that turns about its left end keeps that end in place`() {
        fun hinged(rotation: Double) = bar(200.0, rotation).copy(origin = Vec2(0.0, 0.5))
        // The bar starts at 120, 120 and is 160 long, so at 45 degrees its centre is 80 along the diagonal.
        assertCentre(176.6, 176.6, redCentreHalfway(hinged(0.0), hinged(90.0)))
    }

    @Test
    fun `a bar that only one slide mirrors flips without a turn`() {
        val plain = bar(200.0, 0.0)
        val mirrored = plain.copy(scale = ScaleValue.NonUniform(-1.0, 1.0))
        for ((from, to) in listOf(mirrored to plain, plain to mirrored)) {
            // A quarter of the way the bar is half as wide, and still flat and 20 high.
            val red = redPixels(from, to, 0.25f)
            assertEquals(160.0, red.minOf { it.first }.toDouble(), 1.5, "left")
            assertEquals(239.0, red.maxOf { it.first }.toDouble(), 1.5, "right")
            assertEquals(110.0, red.minOf { it.second }.toDouble(), 1.5, "top")
            assertEquals(129.0, red.maxOf { it.second }.toDouble(), 1.5, "bottom")
        }
    }

    @Test
    fun `both ends of a turn stay exact when the size changes too`() {
        val from = DecomposedTransform(tx = 10.0, ty = 20.0, rotationDeg = 0.0, scaleX = 1.0, scaleY = 1.0)
        val to = DecomposedTransform(tx = 300.0, ty = 40.0, rotationDeg = 120.0, scaleX = 2.0, scaleY = 1.5)
        for ((p, expected) in listOf(0.0 to from, 1.0 to to)) {
            val actual = DecomposedTransform.lerpAboutPivot(from, to, p, fromPivot = Vec2(50.0, 20.0), toPivot = Vec2(100.0, 30.0))
            assertEquals(expected.tx, actual.tx, 1e-6)
            assertEquals(expected.ty, actual.ty, 1e-6)
            assertEquals(expected.rotationDeg, actual.rotationDeg, 1e-6)
        }
    }
}
