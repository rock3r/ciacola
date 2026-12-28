package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/** A stroke or a fill taken away on one build stays as it was on a later build that sets a part of it. */
class LaterFillAndStrokeTest {

    private val red = StrokeSpec(color = "#FF0000", width = 8.0, dash = listOf(8.0, 4.0), cap = "butt")
    private val gradient = GradientSpec(angle = 0.0, stops = listOf(GradientStop(0.0, "#FF0000"), GradientStop(1.0, "#0000FF")))

    private fun change(vararg path: String, value: JsonPrimitive) = Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(path.toList(), value))

    private fun setup(node: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = listOf(node))
        val store = DeckDocumentStore(DeckDocument(id = "later", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("n")
        return store to c
    }

    private fun DeckDocumentStore.at(beat: Int) = JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.single(), beat)

    @Test
    fun `a stroke cleared on the first build keeps its width where a later build picked a colour`() {
        val node = NodeSpec(id = "n", shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent"), stroke = red))
        val (store, c) = setup(node)
        c.selectLocation("s1", 1)
        c.selectNode("n")
        c.editAllBuilds = false
        c.setShapeStrokeColor("#0000FF", c.nodeEditTarget(listOf("n")))
        c.selectLocation("s1", 0)
        c.selectNode("n")
        c.clearShapeStroke("Edit stroke", c.nodeEditTarget(listOf("n")))
        val blue = red.copy(color = "#0000FF")
        assertEquals(listOf(null, blue, blue), (0..2).map { store.at(it).shape?.stroke })
        store.undo()
        assertEquals(listOf(red, blue, blue), (0..2).map { store.at(it).shape?.stroke }, "one undo step")
    }

    private val turned = Fill.Gradient(gradient.copy(angle = 90.0))

    private fun gradientShape() = NodeSpec(
        id = "n",
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Gradient(gradient)),
        builds = listOf(change("shape", "fill", "gradient", "angle", value = JsonPrimitive(90.0))),
    )

    @Test
    fun `a colour picked for a gradient is accepted when a later build turns the gradient`() {
        val (store, c) = setup(gradientShape())
        c.setShapeFill("#00FF00")
        assertEquals(emptyList(), store.lastRejectedEditErrors)
        assertEquals(listOf(Fill.Solid("#00FF00"), turned, turned), (0..2).map { store.at(it).shape?.fill })
    }

    @Test
    fun `a gradient is reset when a later build turns it`() {
        val (store, c) = setup(gradientShape())
        c.resetValues("Reset fill", mapOf("n" to listOf("shape", "fill")))
        assertEquals(emptyList(), store.lastRejectedEditErrors)
        assertEquals(listOf(null, turned, turned), (0..2).map { store.at(it).shape?.fill })
    }

    @Test
    fun `a new colour in the gradient still reaches a later build that turns it`() {
        val (store, c) = setup(gradientShape())
        val stops = listOf(GradientStop(0.0, "#00FF00"), GradientStop(1.0, "#0000FF"))
        val patch = JsonMergePatch.nestedPatch(
            listOf("shape", "fill", "gradient", "stops"),
            Json.encodeToJsonElement(ListSerializer(GradientStop.serializer()), stops),
        )
        c.applyPatchesToNodes("Edit gradient", mapOf("n" to patch))
        assertEquals(emptyList(), store.lastRejectedEditErrors)
        val recoloured = Fill.Gradient(gradient.copy(stops = stops))
        val recolouredAndTurned = Fill.Gradient(gradient.copy(stops = stops, angle = 90.0))
        assertEquals(listOf(recoloured, recolouredAndTurned, recolouredAndTurned), (0..2).map { store.at(it).shape?.fill })
    }

    @Test
    fun `the gradient of a surface behaves the same`() {
        val node = NodeSpec(
            id = "n",
            text = TextPayload(value = RichTextValue.Plain("Hi"), surface = SurfaceSpec(fill = Fill.Gradient(gradient))),
            builds = listOf(change("text", "surface", "fill", "gradient", "angle", value = JsonPrimitive(90.0))),
        )
        val (store, c) = setup(node)
        c.setSurfaceFill("#00FF00")
        assertEquals(emptyList(), store.lastRejectedEditErrors)
        assertEquals(listOf(Fill.Solid("#00FF00"), turned, turned), (0..2).map { store.at(it).text?.surface?.fill })
    }
}
