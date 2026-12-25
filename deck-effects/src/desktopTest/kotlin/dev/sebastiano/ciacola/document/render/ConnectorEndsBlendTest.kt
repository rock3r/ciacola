package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The ends of a connector travel to their new places while an animation changes them. */
class ConnectorEndsBlendTest {

    private val black = Fill.Solid("#000000")
    private val registry = StageInspectionRegistry()

    private fun box(id: String, x: Double, y: Double, match: String? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, y, 40.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = black),
        builds = builds,
    )

    private fun link(from: String, to: String, style: String = "line", builds: List<Build> = emptyList()) = NodeSpec(
        id = "link",
        connector = ConnectorPayload(
            from = from,
            to = to,
            fromAnchor = "right",
            toAnchor = "left",
            style = style,
            stroke = StrokeSpec(color = "#FFFFFF", width = 4.0),
        ),
        builds = builds,
    )

    private fun change(field: String, value: String) = Build.Change(
        beat = 1,
        durationMs = 1000,
        curve = Curve.Linear,
        set = buildJsonObject { putJsonObject("connector") { put(field, value) } },
    )

    private fun stepHarness(nodes: List<NodeSpec>) = DocumentStageHarness(
        DeckDocument(
            id = "connector-ends",
            stage = compactStage(640, 320),
            slides = listOf(SlideSpec(id = "s", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
        ),
        inspectionRegistry = registry,
    )

    private fun isOnLine(x: Float, y: Float): Boolean =
        checkNotNull(registry.drawnLineOf("link")) { "the line is not drawn" }.touches(Rect(Offset(x, y), radius = 1f))

    private fun crossing(range: IntRange, isLine: (Int) -> Boolean): Float =
        range.filter(isLine).also { assertTrue(it.isNotEmpty(), "the line does not cross this part of the slide") }.average().toFloat()

    private fun assertNear(expected: Float, actual: Float, label: String) =
        assertTrue(abs(expected - actual) <= 5f, "$label: expected about $expected, was $actual")

    /** The line goes from (80, 160) to the left side of `b` at (300, 60), and then to `c` at (300, 260). */
    private fun retargeted(bBuilds: List<Build> = emptyList(), cBuilds: List<Build> = emptyList()) = listOf(
        box("a", 40.0, 140.0),
        box("b", 300.0, 40.0, builds = bBuilds),
        box("c", 300.0, 240.0, builds = cBuilds),
        link("a", "b", builds = listOf(change("to", "c"))),
    )

    private fun DocumentStageHarness.assertEndTravels() {
        val from = valueStateIndex(0, 0)
        // Forward, over the middle of the step, and back again.
        for (t in listOf(0.25f, 0.49f, 0.51f, 0.75f, 0.51f, 0.49f, 0.25f)) {
            seekSegment(from, t)
            assertNear(60f + 200f * t, crossing(20..300) { isOnLine(298f, it.toFloat()) }, "height of the end at $t")
        }
    }

    @Test
    fun `the end travels to a new target`() {
        stepHarness(retargeted()).use { it.assertEndTravels() }
    }

    @Test
    fun `the end travels from a target that leaves to one that arrives`() {
        val nodes = retargeted(
            bBuilds = listOf(Build.Exit(beat = 1, effect = "dissolve", durationMs = 1000)),
            cBuilds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 1000)),
        )
        stepHarness(nodes).use { it.assertEndTravels() }
    }

    @Test
    fun `the line is on its targets before and after the step`() {
        stepHarness(retargeted()).use { h ->
            for ((beat, y) in listOf(0 to 60f, 1 to 260f)) {
                h.seekSegment(h.valueStateIndex(0, 0), beat.toFloat())
                assertNear(y, crossing(20..300) { isOnLine(298f, it.toFloat()) }, "height of the end")
            }
        }
    }

    @Test
    fun `an orthogonal line does not jump when its end moves to another side`() {
        // From (80, 160) by x 190 to (300, 220), and then by one corner at (320, 160) to (320, 200).
        val nodes = listOf(
            box("a", 40.0, 140.0),
            box("b", 300.0, 200.0),
            link("a", "b", style = "orthogonal", builds = listOf(change("toAnchor", "top"))),
        )
        stepHarness(nodes).use { h ->
            val from = h.valueStateIndex(0, 0)
            val (before, after) = listOf(0.49f, 0.51f).map { t ->
                h.seekSegment(from, t)
                crossing(100..400) { isOnLine(it.toFloat(), 180f) }
            }
            assertNear(before, after, "the upright part of the line over the middle of the step")
        }
    }

    @Test
    fun `the end travels inside a turned group`() {
        // In the group the end goes from (160, 20) to (160, 180), so at a quarter it is at (160, 60).
        // The quarter turn draws a point (x, y) of the group at (400 - y, 60 + x) on the slide.
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(200.0, 60.0, 200.0, 200.0),
            rotation = 90.0,
            stack = ContainerPayload(
                children = listOf(
                    box("a", 0.0, 80.0),
                    box("b", 160.0, 0.0),
                    box("c", 160.0, 160.0),
                    link("a", "b", builds = listOf(change("to", "c"))),
                ),
            ),
        )
        stepHarness(listOf(group)).use { h ->
            for (t in listOf(0.25f, 0.49f, 0.51f, 0.75f)) {
                h.seekSegment(h.valueStateIndex(0, 0), t)
                val end = 400f - (20f + 160f * t)
                assertNear(end, crossing(200..400) { isOnLine(it.toFloat(), 218f) }, "place of the end at $t")
            }
        }
    }

    /** Both slides hold the three boxes in one group. The line goes to the upper right box, and then to the lower one. */
    private fun moveDoc(newIds: Triple<String, String, String>): DeckDocument {
        fun slide(id: String, ids: Triple<String, String, String>, to: String) = SlideSpec(
            id = id,
            background = black,
            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
            nodes = listOf(
                NodeSpec(
                    id = "group",
                    frame = FrameSpec(0.0, 0.0, 400.0, 240.0),
                    stack = ContainerPayload(
                        children = listOf(
                            box(ids.first, 20.0, 100.0, match = "left"),
                            box(ids.second, 340.0, 20.0, match = "upper"),
                            box(ids.third, 340.0, 180.0, match = "lower"),
                            link(ids.first, to),
                        ),
                    ),
                ),
            ),
        )
        return DeckDocument(
            id = "connector-ends-move",
            stage = compactStage(400, 240),
            slides = listOf(slide("one", Triple("a", "b", "c"), "b"), slide("two", newIds, newIds.third)),
        )
    }

    @Test
    fun `the end travels to a new target in a Magic Move`() {
        for (ids in listOf(Triple("a", "b", "c"), Triple("d", "e", "f"))) {
            DocumentStageHarness(moveDoc(ids)).use { h ->
                for (t in listOf(0.25f, 0.49f, 0.51f, 0.75f)) {
                    val frame = h.seekSegment(h.crossFromStateIndex(0), t)
                    // From (60, 120) to (340, 40 + 160 t), read near the end.
                    val expected = 120f + (160f * t - 80f) * 276f / 280f
                    val y = crossing(0 until 240) { y -> frame.pixelColor(336, y).let { it.red + it.green + it.blue } > 1.5f }
                    assertNear(expected, y, "height of the end at $t with the ids $ids")
                }
            }
        }
    }

    @Test
    fun `a line whose ends stay is where it was`() {
        val nodes = listOf(box("a", 40.0, 140.0), box("b", 300.0, 140.0), link("a", "b", builds = listOf(change("style", "arrow"))))
        stepHarness(nodes).use { h ->
            for (t in listOf(0f, 0.4f, 0.6f, 1f)) {
                h.seekSegment(h.valueStateIndex(0, 0), t)
                assertEquals(listOf(true, true, false), listOf(82f to 160f, 200f to 160f, 200f to 168f).map { (x, y) -> isOnLine(x, y) }, "at $t")
            }
        }
    }
}
