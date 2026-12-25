package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** With All builds on, an edit reaches both of two changes that play one after the other on one build. */
class TwoChangesOnOneBuildTest {

    private fun change(vararg path: String, value: JsonObject) =
        Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(path.toList(), value))

    private fun stroke(color: String, width: Double) = buildJsonObject { put("color", color); put("width", width) }

    private val NodeSpec.afterEachChange: List<NodeSpec> get() = builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(this, it) }

    /** A controller on build 1 of a slide with [node], two boxes for a connector, and All builds on. */
    private fun controller(node: NodeSpec): DocumentElementInspectorController {
        fun box(id: String, x: Double) =
            NodeSpec(id = id, frame = FrameSpec(x, 100.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node, box("a", 100.0), box("b", 500.0)))
        val store = DeckDocumentStore(DeckDocument(id = "two-changes", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", 1)
            selectNode("n")
            editAllBuilds = true
        }
    }

    private val DocumentElementInspectorController.edited: List<NodeSpec>
        get() = store.document.slides.single().nodes.first().afterEachChange

    @Test
    fun `the width and heads of a connector`() {
        val red = StrokeSpec("#FF0000", 6.0)
        val strokes = listOf("#00FF00", "#0000FF").map { change("connector", "stroke", value = stroke(it, 9.0)) }
        val wide = controller(NodeSpec(id = "n", connector = ConnectorPayload(from = "a", to = "b", stroke = red), builds = strokes))
        wide.setConnectorWidths("Edit", mapOf("n" to 3.0))
        assertEquals(listOf(3.0, 3.0), wide.edited.map { it.connector?.stroke?.width })

        val heads = listOf("open", "filled").map { change("connector", "heads", value = buildJsonObject { put("start", it); put("end", it) }) }
        val c = controller(NodeSpec(id = "n", connector = ConnectorPayload(from = "a", to = "b"), builds = heads))
        c.setConnectorHead(start = true, HeadStyle.None, c.nodeEditTarget(listOf("n")))
        assertEquals(listOf(HeadStyle.None, HeadStyle.None), c.edited.map { it.connector?.heads?.start })
        assertEquals(listOf(HeadStyle.Open, HeadStyle.Filled), c.edited.map { it.connector?.heads?.end }, "the other end stays")
    }

    @Test
    fun `the width of a connector whose stroke is set by a change on the first step`() {
        for (allBuilds in listOf(false, true)) {
            val first = Build.Change(beat = 0, set = JsonMergePatch.nestedPatch(listOf("connector", "stroke"), stroke("#00FF00", 9.0)))
            val c = controller(NodeSpec(id = "n", connector = ConnectorPayload(from = "a", to = "b"), builds = listOf(first)))
            c.selectLocation("s1", 0)
            c.selectNode("n")
            c.editAllBuilds = allBuilds
            c.setConnectorWidths("Edit", mapOf("n" to 3.0))
            val node = c.store.document.slides.single().nodes.first()
            assertEquals(StrokeSpec("#00FF00", 3.0), JsonMergePatch.resolveNodeAtBeat(node, 0).connector?.stroke, "all builds $allBuilds")
        }
    }

    @Test
    fun `the colour of a connector`() {
        val strokes = listOf(stroke("#00FF00", 9.0), stroke("#0000FF", 7.0)).map { change("connector", "stroke", value = it) }
        val c = controller(NodeSpec(id = "n", connector = ConnectorPayload(from = "a", to = "b"), builds = strokes))
        c.setConnectorStrokeColor("#FF0000", c.nodeEditTarget(listOf("n")))
        assertEquals(listOf(StrokeSpec("#FF0000", 9.0), StrokeSpec("#FF0000", 7.0)), c.edited.map { it.connector?.stroke })
    }

    @Test
    fun `the colour of a connector whose stroke is set by a change on the first step`() {
        for (beat in listOf(0, 1)) {
            val first = Build.Change(beat = 0, set = JsonMergePatch.nestedPatch(listOf("connector", "stroke"), stroke("#00FF00", 9.0)))
            val c = controller(NodeSpec(id = "n", connector = ConnectorPayload(from = "a", to = "b"), builds = listOf(first)))
            c.selectLocation("s1", beat)
            c.selectNode("n")
            c.editAllBuilds = true
            c.setConnectorStrokeColor("#FF0000", c.nodeEditTarget(listOf("n")))
            val node = c.store.document.slides.single().nodes.first()
            assertEquals(StrokeSpec("#FF0000", 9.0), node.connector?.stroke, "the base, edited on build $beat")
            for (shown in 0..1) {
                assertEquals(StrokeSpec("#FF0000", 9.0), JsonMergePatch.resolveNodeAtBeat(node, shown).connector?.stroke, "build $shown, edited on build $beat")
            }
        }
    }

    @Test
    fun `the stroke width of a shape`() {
        val builds = listOf("#00FF00", "#0000FF").map { change("shape", "stroke", value = stroke(it, 9.0)) }
        val c = controller(NodeSpec(id = "n", shape = ShapePayload(ShapeGeometry.Rect, stroke = StrokeSpec("#FF0000", 6.0)), builds = builds))
        c.editShapeStrokes("Edit", mapOf("n" to { it.copy(width = 3.0) }))
        assertEquals(listOf(StrokeSpec("#00FF00", 3.0), StrokeSpec("#0000FF", 3.0)), c.edited.map { it.shape?.stroke })
    }

    @Test
    fun `a line that becomes a rectangle stays visible`() {
        // The first change removes the stroke, so the line draws its default one there.
        val none = Build.Change(beat = 1, set = buildJsonObject { put("shape", JsonObject(mapOf("stroke" to JsonNull))) })
        val builds = listOf(none, change("shape", "stroke", value = stroke("#0000FF", 9.0)))
        val line = NodeSpec(id = "n", shape = ShapePayload(ShapeGeometry.Line, stroke = StrokeSpec("#FF0000", 6.0)), builds = builds)
        val drawn = line.afterEachChange.map { it.shape?.effectiveStroke }
        val edited = withGeometryOnAllBuilds(line, ShapeGeometry.Rect, emptySet()).afterEachChange
        assertEquals(listOf(ShapeGeometry.Rect, ShapeGeometry.Rect), edited.map { it.shape?.geometry })
        assertEquals(drawn, edited.map { it.shape?.stroke })
    }

    @Test
    fun `the highlighted lines of code`() {
        val builds = listOf(1, 2).map {
            Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(listOf("code", "highlightLines"), highlightLinesJson(listOf(it))))
        }
        val node = NodeSpec(id = "n", code = CodePayload(value = "a\nb\nc", highlightLines = listOf(0)), builds = builds)
        val next = withCodeSource(node, "import x\na\nb\nc", onlyBeat = null, anchorBeats = emptySet())
        assertEquals(listOf(listOf(2), listOf(3)), next.afterEachChange.map { it.code?.highlightLines })
        assertEquals(setOf("import x\na\nb\nc"), next.afterEachChange.map { it.code?.value }.toSet())
    }

    @Test
    fun `the height of a frame that its text outgrows`() {
        val builds = listOf(30.0, 40.0).map { change("frame", value = JsonObject(mapOf("h" to JsonPrimitive(it)))) }
        val node = NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 400.0, 200.0), text = TextPayload(RichTextValue.Plain("Hi")), builds = builds)
        val doc = DeckDocument(id = "grow", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))))
        val grown = growFrameToFitText(doc, "s1", "n", beat = 1, allBuilds = true, DocumentTextHeightMeasurer { _, _ -> 88.0 })
        assertEquals(listOf(88.0, 88.0), grown.slides.single().nodes.single().afterEachChange.map { it.frame?.h })
    }
}
