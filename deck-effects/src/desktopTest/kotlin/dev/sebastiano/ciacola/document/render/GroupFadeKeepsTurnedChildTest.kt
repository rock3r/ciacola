package dev.sebastiano.ciacola.document.render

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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * An element that is turned or moved in a group can reach past the frame of the group. The group must fade
 * with all of it. Before, a translucent group cut everything at its frame, and the rest came back at once
 * when the fade was over.
 */
class GroupFadeKeepsTurnedChildTest {

    /** A 200 px square, turned by 45 degrees: its corners are 41 px past the square on each side. */
    private fun square(rotation: Double = 45.0, x: Double = 0.0, builds: List<Build> = emptyList()) = NodeSpec(
        id = "square",
        frame = FrameSpec(x, 0.0, 200.0, 200.0),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        builds = builds,
    )

    /** A group on x 200..600, y 100..300. The square in it is on x 200..400. */
    private fun group(child: NodeSpec = square(), opacity: Double = 1.0, builds: List<Build> = emptyList()) = NodeSpec(
        id = "group",
        frame = FrameSpec(200.0, 100.0, 400.0, 200.0),
        opacity = opacity,
        stack = ContainerPayload(children = listOf(child)),
        builds = builds,
    )

    private fun doc(node: NodeSpec, beats: Int = 2) = DeckDocument(
        id = "group-fade-turned-child",
        stage = compactStage(800, 400),
        slides = listOf(
            SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = List(beats) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun RenderedFrame.red(x: Int, y: Int): Int = pixelRgba(x, y)[0]

    /** The top, bottom and left corners of the turned square are outside the group. They fade like its middle. */
    private fun assertCornersFade(frame: RenderedFrame, label: String) {
        val middle = frame.red(300, 200)
        assertTrue(middle in 20..235, "$label: the square is half faded (red $middle)")
        for ((x, y) in listOf(300 to 80, 300 to 320, 180 to 200)) {
            assertEquals(middle.toDouble(), frame.red(x, y).toDouble(), 8.0, "$label: the corner at $x, $y fades like the middle")
        }
    }

    @Test
    fun `a translucent group keeps the corners of a turned child`() {
        DocumentStageHarness(doc(group(opacity = 0.5))).use { h -> assertCornersFade(h.settle(4), "opacity") }
    }

    @Test
    fun `a group that dissolves in keeps the corners of a turned child`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Linear)
        DocumentStageHarness(doc(group(builds = listOf(enter)))).use { h ->
            h.settle(4)
            assertCornersFade(h.seekSegment(h.valueStateIndex(0, 0), 0.5f), "dissolve")
        }
    }

    @Test
    fun `a group that a magic move fades out keeps the corners of a turned child`() {
        val slide = SlideSpec(
            id = "a",
            background = Fill.Solid("#000000"),
            nodes = listOf(group()),
            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
        )
        val deck = doc(group()).copy(slides = listOf(slide, SlideSpec(id = "b", background = Fill.Solid("#000000"))))
        DocumentStageHarness(deck).use { h ->
            h.settle(4)
            assertCornersFade(h.seekSegment(h.crossFromStateIndex(0), 0.25f), "magic move")
        }
    }

    @Test
    fun `a translucent group keeps a child that turns on a later step`() {
        val turn = Build.Change(beat = 1, set = JsonObject(mapOf("rotation" to JsonPrimitive(45))), durationMs = 400, curve = Curve.Linear)
        val node = group(child = square(rotation = 0.0, builds = listOf(turn)), opacity = 0.5)
        DocumentStageHarness(doc(node)).use { h ->
            h.settle(4)
            // Almost at the end of the turn, when the step before it is still the settled one.
            assertCornersFade(h.seekSegment(h.valueStateIndex(0, 0), 0.98f), "turn")
        }
    }

    @Test
    fun `a translucent group keeps a child that the author moved out of its frame`() {
        DocumentStageHarness(doc(group(child = square(rotation = 0.0, x = -100.0), opacity = 0.5))).use { h ->
            val frame = h.settle(4)
            val inside = frame.red(250, 200)
            assertTrue(inside in 100..160, "the part inside the group is half faded (red $inside)")
            assertEquals(inside.toDouble(), frame.red(150, 200).toDouble(), 8.0, "the part outside the group fades too")
        }
    }

    @Test
    fun `a child that stays inside its group adds nothing`() {
        assertTrue(NodeVisualOverflow.of(group(child = square(rotation = 0.0))).isNone, "a child on the edge of the group")
        assertTrue(NodeVisualOverflow.of(group(child = square(rotation = 180.0))).isNone, "a child turned by half a circle")
    }
}
