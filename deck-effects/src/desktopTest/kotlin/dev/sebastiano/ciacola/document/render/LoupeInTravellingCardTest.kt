package dev.sebastiano.ciacola.document.render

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
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A loupe that only one slide has, in a card that travels in a Magic Move. Its lens has no fill of its own, so
 * it shows the background of the slide, also in a card with another colour. The move must not change that.
 */
class LoupeInTravellingCardTest {

    private val slideColor = intArrayOf(0x20, 0x40, 0x60)

    private fun box(id: String, frame: FrameSpec) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")))

    /** A loupe that fills the card. The centre of its lens is at (300, 140) in the card, and its radius is 80. */
    private fun loupe(mode: String) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 600.0, 280.0),
        loupe = LoupePayload(
            mode = mode,
            target = "target",
            zoom = 2.0,
            diameter = if (mode == LoupeModes.CALLOUT) 160.0 else null,
            align = if (mode == LoupeModes.CALLOUT) "center" else null,
            size = if (mode == LoupeModes.GLASS) 160.0 else null,
            thickness = if (mode == LoupeModes.GLASS) 0.0 else null,
            children = listOf(box("target", FrameSpec(290.0, 130.0, 20.0, 20.0))),
        ),
    )

    private fun group(child: NodeSpec) =
        NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 600.0, 280.0), stack = ContainerPayload(children = listOf(child)))

    /** The card with a dot that is on both slides, and with [extra] when it is not `null`. */
    private fun card(x: Double, fill: String?, extra: NodeSpec?) = NodeSpec(
        id = "card",
        frame = FrameSpec(x, 20.0, 600.0, 280.0),
        stack = ContainerPayload(
            children = listOfNotNull(box("dot", FrameSpec(10.0, 10.0, 20.0, 20.0)), extra),
            surface = fill?.let { SurfaceSpec(fill = Fill.Solid(it)) },
        ),
    )

    private fun deck(from: NodeSpec, to: NodeSpec): DeckDocument {
        val background = Fill.Solid("#204060")
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        return DeckDocument(
            id = "loupe-in-card",
            stage = compactStage(640, 320),
            slides = listOf(
                SlideSpec(id = "a", background = background, transition = move, nodes = listOf(from)),
                SlideSpec(id = "b", background = background, nodes = listOf(to)),
            ),
        )
    }

    private fun assertNear(expected: IntArray, actual: IntArray, label: String) = assertTrue(
        (0..2).all { abs(expected[it] - actual[it]) <= 4 },
        "$label: expected ${expected.toList()} but was ${actual.toList()}",
    )

    /** Each kind of lens, directly in the card and in a group, in a card without and with a fill. */
    private fun forEachCase(block: (label: String, fill: String?, extra: NodeSpec) -> Unit) {
        for (mode in listOf(LoupeModes.GLASS, LoupeModes.CALLOUT)) {
            for (fill in listOf(null, "#804020")) {
                block("$mode, card $fill", fill, loupe(mode))
                block("$mode in a group, card $fill", fill, group(loupe(mode)))
            }
        }
    }

    @Test
    fun `a lens that leaves in a travelling card starts with the colour it has at rest`() = forEachCase { label, fill, extra ->
        DocumentStageHarness(deck(card(10.0, fill, extra), card(30.0, fill, null))).use { h ->
            // In the lens, 50 below its centre and so below the magnified target.
            val rest = h.settle(6).pixelRgba(310, 210)
            assertNear(slideColor, rest, "$label, at rest")
            val move = h.seekSegment(h.crossFromStateIndex(0), 0.001f).pixelRgba(310, 210)
            assertNear(rest, move, "$label, as the move starts")
        }
    }

    @Test
    fun `a lens that arrives in a travelling card ends with the colour it has at rest`() = forEachCase { label, fill, extra ->
        DocumentStageHarness(deck(card(10.0, fill, null), card(30.0, fill, extra))).use { h ->
            h.settle(6)
            val move = h.seekSegment(h.crossFromStateIndex(0), 0.999f).pixelRgba(330, 210)
            val rest = h.jumpAndSettle(Storyboard.Index(1, 0)).pixelRgba(330, 210)
            assertNear(slideColor, rest, "$label, at rest")
            assertNear(rest, move, "$label, as the move ends")
        }
    }
}
