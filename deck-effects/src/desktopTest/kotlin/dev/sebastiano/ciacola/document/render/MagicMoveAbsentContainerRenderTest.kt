package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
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
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a Magic Move draws of a container that is not on the slide during the transition. The planner
 * gives tracks to the same objects.
 */
class MagicMoveAbsentContainerRenderTest {

    private fun box(id: String, color: String, x: Double, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 60.0, 60.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    private val red = box("red", "#FF0000", 20.0, 20.0)

    private fun group(builds: List<Build>) =
        NodeSpec(id = "group", frame = FrameSpec(100.0, 100.0, 200.0, 100.0), stack = ContainerPayload(children = listOf(red)), builds = builds)

    private val enters = listOf(Build.Enter(beat = 1, effect = "dissolve"))
    private val exits = listOf(Build.Exit(beat = 1, effect = "dissolve"))

    private fun doc(leaving: List<NodeSpec>, arriving: List<NodeSpec>) = DeckDocument(
        id = "absent-container",
        stage = compactStage(400, 240),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear),
                nodes = listOf(box("shared", "#0000FF", 0.0, 0.0)) + leaving,
            ),
            SlideSpec(
                id = "b",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(box("shared", "#0000FF", 300.0, 0.0)) + arriving,
            ),
        ),
    )

    private fun drawsRed(document: DeckDocument, fraction: Float): Boolean = DocumentStageHarness(document).use { h ->
        h.settle(6)
        val frame = h.seekSegment(h.crossFromStateIndex(0), fraction)
        (0 until h.height).any { y ->
            (0 until h.width).any { x ->
                val p = frame.pixelRgba(x, y)
                p[0] > 40 && p[1] < 30 && p[2] < 30
            }
        }
    }

    @Test
    fun `an object in a container that is not on the slide is not drawn`() {
        for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
            assertFalse(drawsRed(doc(emptyList(), listOf(group(enters))), fraction), "enters later, at $fraction")
            assertFalse(drawsRed(doc(listOf(group(exits)), emptyList()), fraction), "has left, at $fraction")
        }
    }

    @Test
    fun `an object in a container that is on the slide is drawn`() {
        assertTrue(drawsRed(doc(emptyList(), listOf(group(exits))), 0.5f), "arriving")
        assertTrue(drawsRed(doc(listOf(group(enters)), emptyList()), 0.5f), "leaving")
    }

    @Test
    fun `an object under a loupe whose lens enters later is drawn`() {
        val loupe = NodeSpec(
            id = "lens",
            frame = FrameSpec(100.0, 100.0, 200.0, 100.0),
            loupe = LoupePayload(mode = LoupeModes.GLASS, target = "red", size = 40.0, children = listOf(red)),
            builds = enters,
        )
        assertTrue(drawsRed(doc(emptyList(), listOf(loupe)), 0.5f))
    }
}
