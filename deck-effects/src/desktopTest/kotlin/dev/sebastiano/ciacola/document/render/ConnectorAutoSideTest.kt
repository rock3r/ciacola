package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A connector with Auto sides does not jump from side to side while its elements move. In most cases
 * `b` moves from the right of `a` to below it, so the line starts at the right side of `a` before the
 * move, at (340, 240), and at the bottom after it, at (320, 260).
 */
class ConnectorAutoSideTest {

    private val black = Fill.Solid("#000000")
    private val registry = StageInspectionRegistry()

    // Forward, and back over the same instants.
    private val instants = listOf(0f, 0.25f, 0.49f, 0.51f, 0.75f, 1f, 0.51f, 0.25f, 0f)

    private fun box(id: String, x: Double? = null, y: Double? = null, w: Double = 40.0, match: String? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, y, w, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = black),
        builds = builds,
    )

    private fun link(from: String = "a", to: String = "b", style: String = "line") = NodeSpec(
        id = "link",
        connector = ConnectorPayload(from = from, to = to, style = style, stroke = StrokeSpec(color = "#FFFFFF", width = 4.0)),
    )

    private fun change(path: String? = null, set: JsonObjectBuilder.() -> Unit) =
        Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, path = path, set = buildJsonObject(set))

    private fun moveTo(x: Double, y: Double, path: String? = null) = change(path) { putJsonObject("frame") { put("x", x); put("y", y) } }

    private val a = box("a", 300.0, 220.0)
    private val movingB = box("b", 500.0, 220.0, builds = listOf(moveTo(300.0, 400.0)))

    private fun stepHarness(nodes: List<NodeSpec>) = DocumentStageHarness(
        DeckDocument(
            id = "connector-auto-side",
            stage = compactStage(640, 640),
            slides = listOf(SlideSpec(id = "s", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
        ),
        inspectionRegistry = registry,
    )

    private fun isOnLine(point: Offset): Boolean =
        checkNotNull(registry.drawnLineOf("link")) { "the line is not drawn" }.touches(Rect(point, radius = 1f))

    /** Where the line starts and ends when `b` is [t] of the way on the straight move. */
    private fun startAt(t: Float) = lerp(Offset(340f, 240f), Offset(320f, 260f), t)
    private fun endAt(t: Float) = lerp(Offset(500f - 200f * t, 240f + 180f * t), Offset(520f - 200f * t, 220f + 180f * t), t)

    private fun turned(point: Offset, degrees: Float): Offset {
        val angle = degrees * PI.toFloat() / 180f
        val from = point - Offset(320f, 320f)
        return Offset(320f + from.x * cos(angle) - from.y * sin(angle), 320f + from.x * sin(angle) + from.y * cos(angle))
    }

    private fun assertGlides(name: String, nodes: List<NodeSpec>, onStage: (Offset, Float) -> Offset = { point, _ -> point }) {
        stepHarness(nodes).use { h ->
            for (t in instants) {
                h.seekSegment(h.valueStateIndex(0, 0), t)
                assertEquals(listOf(true, true), listOf(startAt(t), endAt(t)).map { isOnLine(onStage(it, t)) }, "$name: start and end of the line at $t")
            }
        }
    }

    @Test
    fun `the line glides from one pair of sides to the other`() {
        assertGlides("on the slide", listOf(a, movingB, link()))
        val row = NodeSpec(id = "row", frame = FrameSpec(200.0, 220.0, 140.0, 40.0), row = ContainerPayload(children = listOf(box("pad", w = 100.0), box("a"))))
        assertGlides("from an element in a row that stays", listOf(row, movingB, link()))
        val stack = NodeSpec(id = "stack", frame = FrameSpec(480.0, 200.0, 80.0, 80.0), stack = ContainerPayload(children = listOf(box("b", 20.0, 20.0))), builds = listOf(moveTo(280.0, 380.0)))
        assertGlides("to an element in a stack that moves", listOf(a, stack, link()))
    }

    @Test
    fun `the sides are those of the group the line is in`() {
        fun group(rotation: Double, builds: List<Build> = emptyList()) = listOf(
            NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 640.0, 640.0), rotation = rotation, stack = ContainerPayload(children = listOf(a, movingB, link())), builds = builds),
        )
        assertGlides("in a turned group", group(90.0)) { point, _ -> turned(point, 90f) }
        assertGlides("in a group that turns", group(0.0, listOf(change { put("rotation", 90) }))) { point, t -> turned(point, 90f * t) }
    }

    @Test
    fun `the line keeps its sides when they are the same before and after`() {
        // The element swings below `a` on its way.
        val b = box("b", 500.0, 220.0, builds = listOf(moveTo(500.0, 300.0, path = "M0 0 C -150 250 -250 250 0 80")))
        stepHarness(listOf(a, b, link())).use { h ->
            for (t in instants) {
                h.seekSegment(h.valueStateIndex(0, 0), t)
                assertEquals(listOf(true, false), listOf(Offset(340f, 240f), Offset(320f, 260f)).map(::isOnLine), "right side and bottom at $t")
            }
        }
    }

    @Test
    fun `the line stays on its sides while the element is past its places`() {
        for ((path, t, start) in listOf(
            // Away to the right first, then to its new place.
            Triple("M0 0 L 100 0 L -200 180", 0.2f, Offset(340f, 240f)),
            // Past its new place, then back up.
            Triple("M0 0 L -200 300 L -200 180", 0.75f, Offset(320f, 260f)),
        )) {
            stepHarness(listOf(a, box("b", 500.0, 220.0, builds = listOf(moveTo(300.0, 400.0, path))), link())).use { h ->
                h.seekSegment(h.valueStateIndex(0, 0), t)
                assertEquals(true, isOnLine(start), "start of the line on $path")
            }
        }
    }

    @Test
    fun `an element that only grows keeps the line on its side`() {
        val b = box("b", 500.0, 220.0, builds = listOf(change { putJsonObject("frame") { put("x", 480); put("w", 80) } }))
        stepHarness(listOf(a, b, link())).use { h ->
            h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            assertEquals(listOf(true, true, false), listOf(Offset(341f, 240f), Offset(489f, 240f), Offset(495f, 240f)).map(::isOnLine))
        }
    }

    @Test
    fun `the step starts and ends on the lines of the slide at rest`() {
        for (style in listOf("orthogonal", "curvedArrow")) {
            stepHarness(listOf(a, movingB, link(style = style))).use { h ->
                for (beat in 0..1) {
                    val moving = h.seekSegment(h.valueStateIndex(0, 0), beat.toFloat())
                    val rest = h.jumpAndSettle(Storyboard.Index(0, beat))
                    assertContentEquals(rest.rgba, moving.rgba, "$style at step $beat")
                }
            }
        }
    }

    @Test
    fun `an edit in the middle of a step moves the line to its new sides`() {
        // The element first goes down on the right, and after the edit it goes below.
        val b = box("b", 500.0, 220.0, builds = listOf(moveTo(500.0, 300.0)))
        stepHarness(listOf(a, b, link())).use { h ->
            h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            h.onUiThread { h.store.edit("Move") { doc -> doc.copy(slides = doc.slides.map { it.copy(nodes = listOf(a, movingB, link())) }) } }
            h.settle()
            assertEquals(listOf(true, true), listOf(startAt(0.5f), endAt(0.5f)).map(::isOnLine))
        }
    }

    private fun moveHarness(from: List<NodeSpec>, to: List<NodeSpec>, elements: Map<String, MagicMoveElementSpec> = emptyMap()) = DocumentStageHarness(
        DeckDocument(
            id = "connector-auto-side-move",
            stage = compactStage(640, 640),
            slides = listOf("one" to from, "two" to to).map { (id, nodes) ->
                SlideSpec(
                    id = id,
                    background = black,
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear, elements = elements),
                    nodes = nodes,
                )
            },
        ),
    )

    private fun RenderedFrame.isLit(point: Offset): Boolean =
        (-1..1).any { dy -> (-1..1).any { dx -> pixelRgba(point.x.toInt() + dx, point.y.toInt() + dy)[0] > 128 } }

    @Test
    fun `the line glides in a Magic Move`() {
        fun row(vararg children: NodeSpec) = NodeSpec(id = "row", frame = FrameSpec(400.0, 220.0, 140.0, 40.0), row = ContainerPayload(children = children.toList()))
        fun group(id: String, x: Double, y: Double, vararg children: NodeSpec) =
            NodeSpec(id = id, frame = FrameSpec(x, y, 640.0, 640.0), stack = ContainerPayload(children = children.toList()))
        val b1 = box("b", 500.0, 220.0)
        val b2 = box("b", 300.0, 400.0)
        val cases = mapOf(
            "on the slide" to (listOf(a, b1, link()) to listOf(a, b2, link())),
            "from a row" to (listOf(a, row(box("pad", w = 100.0), box("b")), link()) to listOf(a, b2, link())),
            "under other ids" to (
                listOf(box("a", 300.0, 220.0, match = "one"), box("b", 500.0, 220.0, match = "two"), link()) to
                    listOf(box("c", 300.0, 220.0, match = "one"), box("d", 300.0, 400.0, match = "two"), link("c", "d"))
                ),
            "in a group" to (listOf(group("group", 0.0, 0.0, a, b1, link())) to listOf(group("group", 0.0, 0.0, a, b2, link()))),
        )
        for ((name, slides) in cases) {
            moveHarness(slides.first, slides.second).use { h ->
                for (t in instants) {
                    val frame = h.seekSegment(h.crossFromStateIndex(0), t)
                    // Between the boxes: a travelling box can be drawn over the end of the line.
                    val lit = listOf(0.15f, 0.5f, 0.85f).map { frame.isLit(lerp(startAt(t), endAt(t), it)) }
                    assertEquals(listOf(true, true, true), lit, "$name: the line near its start, in the middle and near its end at $t")
                }
            }
        }
    }

    @Test
    fun `the line keeps its sides on a curve in a Magic Move`() {
        val slides = listOf(box("b", 500.0, 220.0), box("b", 500.0, 300.0)).map { listOf(a, it, link()) }
        moveHarness(slides[0], slides[1], mapOf("b" to MagicMoveElementSpec(path = "M0 0 C -150 250 -250 250 0 80"))).use { h ->
            for (t in instants) {
                val frame = h.seekSegment(h.crossFromStateIndex(0), t)
                assertEquals(listOf(true, false), listOf(Offset(340f, 240f), Offset(320f, 261f)).map { frame.isLit(it) }, "right side and bottom at $t")
            }
        }
    }
}
