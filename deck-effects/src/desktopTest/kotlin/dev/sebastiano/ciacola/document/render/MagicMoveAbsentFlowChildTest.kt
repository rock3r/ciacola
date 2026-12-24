package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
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
 * A row or column keeps the place of a child that is not on the slide at this step. During a Magic Move
 * the overlay draws the row, and it must keep that place too, or the other children jump.
 */
class MagicMoveAbsentFlowChildTest {

    private fun box(id: String, color: String, weight: Double? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(w = if (weight == null) 200.0 else null, h = 100.0),
        weight = weight,
        builds = builds,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** Both slides have this small box, so there is something to move. */
    private fun shared(x: Double) = NodeSpec(
        id = "shared",
        frame = FrameSpec(x, 700.0, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
    )

    private fun container(isRow: Boolean, children: List<NodeSpec>): NodeSpec {
        val payload = ContainerPayload(children = children, gap = 20.0)
        return NodeSpec(
            id = "flow",
            frame = FrameSpec(100.0, 100.0, 600.0, 500.0),
            row = payload.takeIf { isRow },
            column = payload.takeIf { !isRow },
        )
    }

    private fun doc(leaving: List<NodeSpec>, arriving: List<NodeSpec>) = DeckDocument(
        id = "absent-flow-child",
        stage = compactStage(800, 800),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec()),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear, fadeUnmatched = true),
                nodes = listOf(shared(100.0)) + leaving,
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(shared(600.0)) + arriving),
        ),
    )

    /** Left and top of the red box, whose color can be faint while it fades. */
    private fun redCorner(frame: RenderedFrame, width: Int, height: Int): Pair<Int, Int> {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = frame.pixelRgba(x, y)
                if (p[0] > 60 && p[1] < 30 && p[2] < 30) {
                    left = minOf(left, x)
                    top = minOf(top, y)
                }
            }
        }
        return left to top
    }

    private fun assertRedStaysPut(document: DeckDocument, rest: Storyboard.Index, fraction: Float) {
        DocumentStageHarness(document).use { h ->
            val atRest = redCorner(h.jumpAndSettle(rest), h.width, h.height)
            val moving = redCorner(h.seekSegment(h.crossFromStateIndex(0), fraction), h.width, h.height)
            assertTrue(
                abs(atRest.first - moving.first) <= 2 && abs(atRest.second - moving.second) <= 2,
                "the red box is at $moving during the move, and at $atRest on its slide",
            )
        }
    }

    private val late = listOf(Build.Enter(beat = 1, effect = "dissolve"))

    @Test
    fun `an arriving row keeps the place of a child that enters on a later step`() {
        val flow = container(isRow = true, listOf(box("late", "#00FF00", builds = late), box("red", "#FF0000")))
        assertRedStaysPut(doc(emptyList(), listOf(flow)), Storyboard.Index(1, 0), 0.7f)
    }

    @Test
    fun `an arriving column keeps the place of a child that enters on a later step`() {
        val flow = container(isRow = false, listOf(box("late", "#00FF00", builds = late), box("red", "#FF0000")))
        assertRedStaysPut(doc(emptyList(), listOf(flow)), Storyboard.Index(1, 0), 0.7f)
    }

    @Test
    fun `an arriving row keeps the share of a weighted child that enters on a later step`() {
        val flow = container(isRow = true, listOf(box("late", "#00FF00", weight = 1.0, builds = late), box("red", "#FF0000", weight = 1.0)))
        assertRedStaysPut(doc(emptyList(), listOf(flow)), Storyboard.Index(1, 0), 0.7f)
    }

    @Test
    fun `a leaving row keeps the place of a child that is already gone`() {
        val gone = box("gone", "#00FF00", builds = listOf(Build.Exit(beat = 0, effect = "dissolve")))
        val flow = container(isRow = true, listOf(gone, box("red", "#FF0000")))
        assertRedStaysPut(doc(listOf(flow), emptyList()), Storyboard.Index(0, 0), 0.3f)
    }
}
