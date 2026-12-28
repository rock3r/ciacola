package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A loupe whose mode or target differs between two slides changes smoothly in the Magic Move.
 *
 * The callout has a blue lens with a radius of 100 around (876, 250). The glass has a flat red lens with a
 * radius of 50 around its target. The slide is green, and the targets are white squares 20 wide.
 */
class LoupeModeMagicMoveTest {

    private val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)

    private fun square(id: String, x: Double, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x - 10.0, y - 10.0, 20.0, 20.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
    )

    private fun stackedSquare(id: String, x: Double, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x - 10.0, y - 10.0, 20.0, 20.0),
        stack = ContainerPayload(children = listOf(square("$id-inside", 10.0, 10.0))),
    )

    private fun callout(target: String, vararg children: NodeSpec) = lens(
        LoupePayload(
            mode = LoupeModes.CALLOUT,
            target = target,
            zoom = 2.0,
            diameter = 200.0,
            align = "centerEnd",
            lensFill = Fill.Solid("#0000FF"),
            children = children.toList(),
        ),
    )

    private fun glass(target: String, vararg children: NodeSpec) = lens(
        LoupePayload(
            mode = LoupeModes.GLASS,
            target = target,
            zoom = 2.0,
            size = 100.0,
            thickness = 0.0,
            lensFill = Fill.Solid("#FF0000"),
            children = children.toList(),
        ),
    )

    private fun lens(payload: LoupePayload) = NodeSpec(id = "lens", frame = FrameSpec(0.0, 0.0, 1000.0, 500.0), loupe = payload)

    private fun group(child: NodeSpec) =
        NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 1000.0, 500.0), stack = ContainerPayload(children = listOf(child)))

    private fun slide(id: String, node: NodeSpec) =
        SlideSpec(id = id, background = Fill.Solid("#00FF00"), transition = move, nodes = listOf(node))

    private fun <T> onStage(from: NodeSpec, to: NodeSpec, block: DocumentStageHarness.() -> T): T {
        val doc = DeckDocument(id = "loupe-mode-move", stage = compactStage(1000, 500), slides = listOf(slide("a", from), slide("b", to)))
        return DocumentStageHarness(doc).use { harness ->
            harness.settle(6)
            harness.block()
        }
    }

    private fun DocumentStageHarness.duringMove(fraction: Float) = seekSegment(crossFromStateIndex(0), fraction)

    private fun assertRgb(frame: RenderedFrame, x: Int, y: Int, red: Int, green: Int, blue: Int, label: String) {
        val actual = frame.pixelRgba(x, y)
        val expected = listOf(red, green, blue)
        assertTrue(
            expected.indices.all { abs(expected[it] - actual[it]) <= 12 },
            "$label at ($x, $y): expected $expected but was ${actual.toList()}",
        )
    }

    /** Each change of mode, for a loupe directly on the slide and for one in a group. */
    private fun modeChanges(): Map<String, Pair<NodeSpec, NodeSpec>> {
        val callout = callout("t", square("t", 200.0, 250.0))
        val glass = glass("t", square("t", 200.0, 250.0))
        return mapOf(
            "callout to glass" to (callout to glass),
            "glass to callout" to (glass to callout),
            "callout to glass in a group" to (group(callout) to group(glass)),
            "glass to callout in a group" to (group(glass) to group(callout)),
        )
    }

    @Test
    fun `halfway through a change of mode both lenses are half there`() {
        for ((label, change) in modeChanges()) {
            onStage(change.first, change.second) {
                val frame = duringMove(0.5f)
                assertRgb(frame, 172, 225, 128, 128, 0, "$label, the glass")
                assertRgb(frame, 876, 190, 0, 128, 128, "$label, the callout")
            }
        }
    }

    @Test
    fun `the slide does not show through two solid lenses in one place`() {
        val target = square("t", 876.0, 250.0)
        onStage(callout("t", target), glass("t", target)) {
            for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
                val red = (255 * fraction).toInt()
                assertRgb(duringMove(fraction), 876, 215, red, 0, 255 - red, "at $fraction")
            }
        }
    }

    @Test
    fun `a change of mode starts and ends as the slides are at rest`() {
        for ((label, change) in modeChanges()) {
            onStage(change.first, change.second) {
                val before = jumpAndSettle(Storyboard.Index(0, 0))
                val after = jumpAndSettle(Storyboard.Index(1, 0))
                // Thin lines can differ by a rounding step in the layer that travels.
                assertFramesEqual(before, duringMove(0f), "$label, the first frame", tolerance = 3, maxDifferingPixels = 60)
                assertFramesEqual(before, duringMove(0.01f), "$label, just after the start", tolerance = 8, maxDifferingPixels = 60)
                assertFramesEqual(after, duringMove(0.99f), "$label, just before the end", tolerance = 8, maxDifferingPixels = 60)
                assertFramesEqual(after, duringMove(1f), "$label, the last frame", tolerance = 3, maxDifferingPixels = 60)
            }
        }
    }

    @Test
    fun `a change of mode plays the same forward and backward as when seeking`() {
        for ((label, change) in modeChanges()) {
            onStage(change.first, change.second) {
                for (direction in listOf(AdvanceDirection.Forward, AdvanceDirection.Backward)) {
                    jumpAndSettle(Storyboard.Index(if (direction == AdvanceDirection.Forward) 0 else 1, 0))
                    val shownAt = mutableMapOf<Float, Float>()
                    val (frames, _) = advanceAndCaptureMultiple(
                        direction, listOf(0.25f, 0.5f, 0.75f), onCapture = { target, fraction -> shownAt[target] = fraction },
                    )
                    for ((target, played) in frames) {
                        val fraction = shownAt.getValue(target)
                        val sought = duringMove(fraction)
                        assertFramesEqual(sought, played, "$label, $direction at $fraction", tolerance = 4, maxDifferingPixels = 60)
                        val shown = played.pixelRgba(172, 225)[0]
                        assertTrue(shown in 40..215, "$label, $direction at $fraction: the glass is partly there (red $shown)")
                    }
                }
            }
        }
    }

    /** A guard: this holds without the cross-fade too. */
    @Test
    fun `a loupe with the same mode and target on both slides looks the same all the way`() {
        val target = square("t", 200.0, 250.0)
        for ((label, node) in mapOf("callout" to callout("t", target), "glass" to glass("t", target), "group" to group(glass("t", target)))) {
            onStage(node, node) {
                val still = jumpAndSettle(Storyboard.Index(0, 0))
                for (fraction in listOf(0.01f, 0.5f, 0.99f)) {
                    assertFramesEqual(still, duringMove(fraction), "$label at $fraction", tolerance = 3, maxDifferingPixels = 60)
                }
            }
        }
    }

    @Test
    fun `a glass lens moves from its old target to the new one`() {
        val targets = arrayOf(square("top", 200.0, 100.0), square("bottom", 200.0, 400.0))
        val from = glass("top", *targets)
        val to = glass("bottom", *targets)
        for ((label, change) in mapOf("on the slide" to (from to to), "in a group" to (group(from) to group(to)))) {
            onStage(change.first, change.second) {
                val start = duringMove(0.01f)
                assertRgb(start, 170, 100, 255, 0, 0, "$label, the lens is still on the old target")
                assertRgb(start, 170, 400, 0, 255, 0, "$label, and not on the new one")
                val half = duringMove(0.5f)
                assertRgb(half, 170, 250, 255, 0, 0, "$label, halfway the lens is between them")
                assertRgb(half, 170, 100, 0, 255, 0, "$label, and has left the old one")
                assertRgb(half, 170, 400, 0, 255, 0, "$label, and is not on the new one yet")
                assertRgb(duringMove(0.99f), 170, 400, 255, 0, 0, "$label, at the end it is on the new one")
            }
        }
    }

    @Test
    fun `a callout moves from its old target to the new one`() {
        val targets = arrayOf(square("top", 200.0, 100.0), square("bottom", 200.0, 400.0))
        onStage(callout("top", *targets), callout("bottom", *targets)) {
            assertRgb(jumpAndSettle(Storyboard.Index(1, 0)), 876, 250, 255, 255, 255, "at rest the lens shows a target")
            val half = duringMove(0.5f)
            assertRgb(half, 876, 190, 0, 0, 255, "halfway the lens is there")
            assertRgb(half, 876, 250, 0, 255, 0, "halfway its middle shows the empty slide between them")
        }
    }

    @Test
    fun `lenses on two targets of different kinds cross-fade`() {
        val square = square("top", 200.0, 100.0)
        val stack = stackedSquare("bottom", 200.0, 400.0)
        val changes = mapOf(
            "two ids" to (glass("top", square, stack) to glass("bottom", square, stack)),
            // One id that names a shape on the first slide and a stack on the second.
            "one id" to (glass("t", square("t", 200.0, 100.0)) to glass("t", stackedSquare("t", 200.0, 400.0))),
        )
        for ((label, change) in changes) {
            onStage(change.first, change.second) {
                val half = duringMove(0.5f)
                assertRgb(half, 170, 100, 128, 128, 0, "$label, the lens on the old target")
                assertRgb(half, 170, 400, 128, 128, 0, "$label, the lens on the new target")
                assertRgb(half, 170, 250, 0, 255, 0, "$label, nothing between them")
            }
        }
    }
}
