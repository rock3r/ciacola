package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Where Paste and Duplicate put a copy, as the author sees it on the step on screen. */
class CopyPlaceTest {

    private fun shape(id: String, frame: FrameSpec?) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun moved(beat: Int, x: Double) = Build.Change(
        beat = beat,
        set = buildJsonObject { put("frame", buildJsonObject { put("x", JsonPrimitive(x)) }) },
    )

    private fun controller(node: NodeSpec, measured: Map<String, Rect> = emptyMap()): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "copy-place",
            title = "Copy place",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)),
                SlideSpec(id = "s2", beats = listOf(BeatSpec())),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 0)
            stageBoundsProvider = { measured[it] }
        }
    }

    private fun DocumentElementInspectorController.nodes(slideId: String) = store.document.slides.single { it.id == slideId }.nodes

    private fun DocumentElementInspectorController.copy(id: String) {
        selectNode(id)
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(this))
    }

    private fun DocumentElementInspectorController.duplicate(id: String) {
        selectNode(id)
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(this))
    }

    @Test
    fun `a paste at the pointer is centred on the step on screen`() {
        val c = controller(shape("box", FrameSpec(100.0, 100.0, 280.0, 180.0)).copy(builds = listOf(moved(beat = 1, x = 800.0))))
        c.selectLocation("s1", 1)
        c.copy("box")
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1500f, 500f)))
        val pasted = c.nodes("s1").last()
        assertEquals(FrameSpec(1360.0, 410.0, 280.0, 180.0), JsonMergePatch.resolveNodeAtBeat(pasted, 1).frame)
        assertEquals(FrameSpec(660.0, 410.0, 280.0, 180.0), pasted.frame, "it still moves as far as the original")
    }

    @Test
    fun `a paste onto a slide without the later step is centred too`() {
        val c = controller(shape("box", FrameSpec(100.0, 100.0, 280.0, 180.0)).copy(builds = listOf(moved(beat = 1, x = 800.0))))
        c.selectLocation("s1", 1)
        c.copy("box")
        c.selectLocation("s2", 0)
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1500f, 500f)))
        assertEquals(FrameSpec(1360.0, 410.0, 280.0, 180.0), JsonMergePatch.resolveNodeAtBeat(c.nodes("s2").single(), 0).frame)
    }

    @Test
    fun `a text box is centred on the pointer with its real height`() {
        val text = NodeSpec(
            id = "text",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 480.0),
            text = TextPayload(value = RichTextValue.Plain("Several lines"), layout = TextLayouts.BOX),
        )
        val c = controller(text, mapOf("text" to Rect(100f, 100f, 580f, 400f)))
        c.copy("text")
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1000f, 500f)))
        assertEquals(FrameSpec(x = 760.0, y = 350.0, w = 480.0), c.nodes("s1").last().frame)
    }

    @Test
    fun `a duplicate of an aligned element in a stack is next to it`() {
        for (scale in listOf(1.0, 2.0)) {
            val stack = NodeSpec(
                id = "stack",
                frame = FrameSpec(200.0, 100.0, 400.0, 200.0),
                scale = ScaleValue.Uniform(scale),
                origin = Vec2(0.0, 0.0),
                stack = ContainerPayload(children = listOf(shape("label", null).copy(align = "center"))),
            )
            // 100 x 40 in the middle of the stack, at (150, 80) in it.
            val drawn = Rect(
                (200 + 150 * scale).toFloat(),
                (100 + 80 * scale).toFloat(),
                (200 + 250 * scale).toFloat(),
                (100 + 120 * scale).toFloat(),
            )
            val c = controller(stack, mapOf("label" to drawn))
            c.duplicate("label")
            val (original, copy) = c.nodes("s1").single().children
            assertNull(original.frame)
            assertEquals(FrameSpec(x = 174.0, y = 104.0, w = 100.0, h = 40.0), copy.frame, "scale $scale")
        }
    }

    @Test
    fun `a copy of an element that a later step aligns elsewhere still moves there`() {
        fun set(key: String, value: JsonElement) = Build.Change(beat = 1, set = JsonObject(mapOf(key to value)))
        val moving = shape("title", null).copy(
            align = "topStart",
            builds = listOf(
                set("align", JsonPrimitive("bottomEnd")),
                set("offset", buildJsonObject { put("x", JsonPrimitive(-50)); put("y", JsonPrimitive(0)) }),
            ),
        )
        val measured = mapOf("title" to Rect(0f, 0f, 200f, 80f))
        val duplicated = controller(moving, measured)
        duplicated.duplicate("title")
        val pasted = controller(moving, measured)
        pasted.copy("title")
        assertTrue(DocumentElementArrangeOps.pasteNodes(pasted))
        for (copy in listOf(duplicated, pasted).map { it.nodes("s1").last() }) {
            assertNull(copy.frame, "a position would stop the move")
            assertEquals("topStart", copy.align)
            assertEquals(Vec2(24.0, 24.0), copy.offset)
            val later = JsonMergePatch.resolveNodeAtBeat(copy, 1)
            assertEquals("bottomEnd", later.align)
            assertEquals(Vec2(-26.0, 24.0), later.offset)
        }

        val atPointer = controller(moving, measured)
        atPointer.copy("title")
        assertTrue(DocumentElementArrangeOps.pasteNodes(atPointer, Offset(1000f, 500f)))
        assertEquals(Vec2(900.0, 460.0), atPointer.nodes("s1").last().offset, "its centre is at the pointer")
    }

    private fun change(key: String, value: JsonElement) = Build.Change(beat = 1, set = JsonObject(mapOf(key to value)))

    /** The centre of the last element of the slide on [step], for a 200 x 80 element that its `align` or `frame` places. */
    private fun DocumentElementInspectorController.centreOnStep(step: Int, corner: Offset): Offset {
        val node = JsonMergePatch.resolveNodeAtBeat(nodes("s1").last(), step)
        val place = node.frame.explicitPosition?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: corner
        return place + Offset(100f + (node.offset?.x ?: 0.0).toFloat(), 40f + (node.offset?.y ?: 0.0).toFloat())
    }

    @Test
    fun `an element copied on one step is centred on the pointer on another step with another alignment`() {
        val moving = shape("title", null).copy(align = "topStart", builds = listOf(change("align", JsonPrimitive("bottomEnd"))))
        val c = controller(moving, mapOf("title" to Rect(0f, 0f, 200f, 80f)))
        c.copy("title")
        c.selectLocation("s1", 1)
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1000f, 500f)))
        // The stage is 1920 x 1080, so the bottom end corner puts the element at (1720, 1000).
        assertEquals(Offset(1000f, 500f), c.centreOnStep(1, corner = Offset(1720f, 1000f)))
    }

    @Test
    fun `an element with an offset is centred on the pointer`() {
        val c = controller(shape("box", FrameSpec(100.0, 100.0, 200.0, 80.0)).copy(offset = Vec2(50.0, -30.0)))
        c.copy("box")
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1000f, 500f)))
        assertEquals(Offset(1000f, 500f), c.centreOnStep(0, corner = Offset.Zero))
    }

    @Test
    fun `an element copied out of a row is centred on the pointer`() {
        val row = NodeSpec(
            id = "row",
            frame = FrameSpec(200.0, 100.0, 400.0, 200.0),
            row = ContainerPayload(children = listOf(shape("item", null))),
        )
        val c = controller(row, mapOf("item" to Rect(200f, 100f, 400f, 180f)))
        c.copy("item")
        assertTrue(DocumentElementArrangeOps.pasteNodes(c, Offset(1000f, 500f)))
        assertEquals(Offset(1000f, 500f), c.centreOnStep(0, corner = Offset.Zero))
    }

    @Test
    fun `a copy stays next to its original on a step that takes the offset or the frame away`() {
        val aligned = shape("title", null).copy(align = "topStart", offset = Vec2(10.0, 10.0))
        val placed = shape("title", FrameSpec(100.0, 100.0, 200.0, 80.0))
        val cases = mapOf(
            "offset, with another alignment" to aligned.copy(builds = listOf(change("align", JsonPrimitive("topEnd")), change("offset", JsonNull))),
            "frame of an aligned element" to aligned.copy(builds = listOf(change("frame", JsonNull))),
            "frame of a placed element" to placed.copy(builds = listOf(change("frame", JsonNull))),
        )
        for ((name, node) in cases) {
            val c = controller(node, mapOf("title" to Rect(0f, 0f, 200f, 80f)))
            c.duplicate("title")
            val (original, copy) = c.nodes("s1").map { JsonMergePatch.resolveNodeAtBeat(it, 1) }
            assertEquals(original.frame, copy.frame, name)
            assertEquals(original.align, copy.align, name)
            assertEquals(Vec2((original.offset?.x ?: 0.0) + 24.0, (original.offset?.y ?: 0.0) + 24.0), copy.offset, name)
        }
    }

    @Test
    fun `a copy of an aligned element that changes its size later stays aligned`() {
        val label = NodeSpec(id = "title", align = "center", text = TextPayload(value = RichTextValue.Plain("Short")))
        val longer = buildJsonObject { put("value", JsonPrimitive("A much longer text")) }
        val cases = mapOf(
            "width" to shape("title", null).copy(
                align = "center",
                builds = listOf(change("frame", buildJsonObject { put("w", JsonPrimitive(400)) })),
            ),
            "text" to label.copy(builds = listOf(change("text", longer))),
        )
        for ((name, node) in cases) {
            val measured = mapOf("title" to Rect(860f, 500f, 1060f, 580f))
            val duplicated = controller(node, measured)
            duplicated.duplicate("title")
            val pasted = controller(node, measured)
            pasted.copy("title")
            assertTrue(DocumentElementArrangeOps.pasteNodes(pasted))
            for (c in listOf(duplicated, pasted)) {
                for (step in 0..1) {
                    val (original, copy) = c.nodes("s1").map { JsonMergePatch.resolveNodeAtBeat(it, step) }
                    // A position would keep the left edge in place, while the original grows from its centre.
                    assertEquals(original.frame, copy.frame, "$name on step $step")
                    assertEquals("center", copy.align, "$name on step $step")
                    assertEquals(Vec2(24.0, 24.0), copy.offset, "$name on step $step")
                }
            }
        }
    }

    @Test
    fun `a duplicate in a container that changes its size later stays aligned`() {
        val wider = change("frame", buildJsonObject { put("w", JsonPrimitive(800)) })
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(200.0, 100.0, 400.0, 200.0),
            stack = ContainerPayload(children = listOf(shape("label", null).copy(align = "center"))),
        )
        // The inner stack fills the room it gets, so it changes with the outer one.
        val outer = stack.copy(id = "outer", stack = ContainerPayload(children = listOf(stack.copy(frame = null))), builds = listOf(wider))
        for (root in listOf(stack.copy(builds = listOf(wider)), outer)) {
            val c = controller(root, mapOf("label" to Rect(350f, 180f, 450f, 220f)))
            c.duplicate("label")
            val top = c.nodes("s1").single()
            val (original, copy) = (if (top.id == "outer") top.children.single() else top).children
            assertEquals(original.frame, copy.frame, "a position would stay behind when ${top.id} grows")
            assertEquals("center", copy.align)
            assertEquals(Vec2(24.0, 24.0), copy.offset)
        }
    }

    @Test
    fun `a pasted column stays aligned, and gets its place and size when it was in a stack`() {
        val column = NodeSpec(id = "column", align = "bottomStart", column = ContainerPayload(children = listOf(shape("item", null))))
        val onSlide = controller(column, mapOf("column" to Rect(0f, 680f, 400f, 1080f)))
        onSlide.copy("column")
        assertTrue(DocumentElementArrangeOps.pasteNodes(onSlide))
        val aligned = onSlide.nodes("s1").last()
        assertNull(aligned.frame, "a position would leave less room below it")
        assertEquals(Vec2(24.0, 24.0), aligned.offset)

        val stack = NodeSpec(id = "stack", frame = FrameSpec(100.0, 100.0, 800.0, 600.0), stack = ContainerPayload(children = listOf(column)))
        val inStack = controller(stack, mapOf("stack" to Rect(100f, 100f, 900f, 700f), "column" to Rect(100f, 300f, 500f, 700f)))
        inStack.copy("column")
        assertTrue(DocumentElementArrangeOps.pasteNodes(inStack))
        val placed = inStack.nodes("s1").last()
        assertEquals(FrameSpec(124.0, 324.0, 400.0, 400.0), placed.frame)
        assertNull(placed.offset)
    }

    private fun DocumentElementInspectorController.pastePlace(): Vec2 {
        assertTrue(DocumentElementArrangeOps.pasteNodes(this))
        val frame = nodes(activeSlide()!!.id).last().frame!!
        return Vec2(frame.x!!, frame.y!!)
    }

    @Test
    fun `copies pasted in a row start again before they leave the slide`() {
        val c = controller(shape("box", FrameSpec(1700.0, 100.0, 200.0, 80.0)))
        c.copy("box")
        // At 1892 the copy still shows 28 units of its width. The next one would show 4.
        val cascade = (1..8).map { Vec2(1700.0 + it * 24, 100.0 + it * 24) }
        assertEquals(cascade + cascade.take(2), List(10) { c.pastePlace() })
        c.selectLocation("s2", 0)
        assertEquals(listOf(Vec2(1700.0, 100.0)) + cascade + Vec2(1700.0, 100.0), List(10) { c.pastePlace() }, "on another slide")
    }

    @Test
    fun `a paste after undo goes where the undone one was`() {
        val c = controller(shape("box", FrameSpec(100.0, 100.0, 200.0, 80.0)))
        c.copy("box")
        assertEquals(Vec2(124.0, 124.0), c.pastePlace())
        c.store.undo()
        assertEquals(Vec2(124.0, 124.0), c.pastePlace(), "on the slide of the copied element")
        assertEquals(Vec2(148.0, 148.0), c.pastePlace(), "the one after it")

        c.selectLocation("s2", 0)
        assertEquals(Vec2(100.0, 100.0), c.pastePlace())
        c.store.undo()
        assertEquals(Vec2(100.0, 100.0), c.pastePlace(), "on another slide")
        assertEquals(Vec2(124.0, 124.0), c.pastePlace())
        c.store.undo()
        c.store.undo()
        c.store.redo()
        assertEquals(Vec2(124.0, 124.0), c.pastePlace(), "the first copy is back, so the next one is beside it")
    }

    @Test
    fun `a copy of an element at an edge goes the other way there`() {
        val corner = FrameSpec(1890.0, 500.0, 200.0, 80.0)
        val c = controller(shape("box", corner))
        c.copy("box")
        assertEquals(listOf(Vec2(1866.0, 524.0), Vec2(1842.0, 548.0)), List(2) { c.pastePlace() })

        val cut = controller(shape("box", corner))
        cut.selectNode("box")
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(cut))
        assertEquals(Vec2(1890.0, 500.0), cut.pastePlace(), "a cut element goes back to its place")
    }

    /** Where the copies of [frames] land when they are copied together. An element without a height is 300 high. */
    private fun placesOfCopies(vararg frames: FrameSpec): List<Pair<Double?, Double?>> {
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
            stack = ContainerPayload(children = frames.mapIndexed { index, frame -> shape("box$index", frame) }),
        )
        val measured = frames.withIndex().associate { (index, f) ->
            "box$index" to Rect(Offset(f.x!!.toFloat(), f.y!!.toFloat()), Size(f.w!!.toFloat(), (f.h ?: 300.0).toFloat()))
        }
        val c = controller(stack, measured)
        c.selectNodes(measured.keys, primaryId = "box0")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(c))
        assertTrue(DocumentElementArrangeOps.pasteNodes(c))
        return c.nodes("s1").takeLast(frames.size).map { it.frame?.x to it.frame?.y }
    }

    @Test
    fun `copies of elements in the corners of the slide still show`() {
        val topRight = FrameSpec(1890.0, 0.0, 30.0, 20.0)
        val bottomLeft = FrameSpec(0.0, 1060.0, 30.0, 20.0)
        assertEquals(listOf<Pair<Double?, Double?>>(24.0 to 24.0), placesOfCopies(FrameSpec(0.0, 0.0, 30.0, 20.0)), "top left")
        assertEquals(listOf<Pair<Double?, Double?>>(1866.0 to 24.0), placesOfCopies(topRight), "top right")
        assertEquals(listOf<Pair<Double?, Double?>>(24.0 to 1036.0), placesOfCopies(bottomLeft), "bottom left")
        assertEquals(listOf<Pair<Double?, Double?>>(1866.0 to 1036.0), placesOfCopies(FrameSpec(1890.0, 1060.0, 30.0, 20.0)), "bottom right")
        assertEquals(listOf<Pair<Double?, Double?>>(24.0 to 1036.0), placesOfCopies(FrameSpec(0.0, 1060.0, 1920.0, 20.0)), "as wide as the slide")

        // Up or down, one of the two would be gone. To the right 6 units of the first one still show.
        assertEquals(listOf<Pair<Double?, Double?>>(1914.0 to 0.0, 24.0 to 1060.0), placesOfCopies(topRight, bottomLeft), "opposite corners")
        val tall = FrameSpec(x = 1890.0, y = 0.0, w = 30.0)
        assertEquals(listOf<Pair<Double?, Double?>>(1914.0 to -24.0, 24.0 to 1036.0), placesOfCopies(tall, bottomLeft), "with a measured height")
    }

    @Test
    fun `an element beside the slide does not stop the copies of the others`() {
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
            stack = ContainerPayload(children = listOf(shape("box", FrameSpec(100.0, 100.0, 200.0, 80.0)), shape("beside", FrameSpec(2000.0, 100.0, 200.0, 80.0)))),
        )
        val c = controller(stack, mapOf("box" to Rect(100f, 100f, 300f, 180f), "beside" to Rect(2000f, 100f, 2200f, 180f)))
        c.selectNodes(setOf("box", "beside"), primaryId = "box")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(c))
        repeat(2) { assertTrue(DocumentElementArrangeOps.pasteNodes(c)) }
        assertEquals(listOf(148.0, 2048.0), c.nodes("s1").takeLast(2).map { it.frame?.x })
    }

    @Test
    fun `a duplicate in a row is still placed by the row`() {
        val row = NodeSpec(
            id = "row",
            frame = FrameSpec(200.0, 100.0, 400.0, 200.0),
            row = ContainerPayload(
                children = listOf(shape("item", null).copy(builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("align", JsonPrimitive("end")) })))),
            ),
        )
        val c = controller(row, mapOf("item" to Rect(200f, 100f, 300f, 140f)))
        c.duplicate("item")
        assertEquals(listOf(null, null), c.nodes("s1").single().children.map { it.frame })
        assertEquals(listOf(null, null), c.nodes("s1").single().children.map { it.offset })
    }

    @Test
    fun `a copy of an aligned element of the slide is next to it, and stays aligned on another slide`() {
        val title = shape("title", null).copy(align = "center")
        val measured = mapOf("title" to Rect(860f, 500f, 1060f, 580f))
        val duplicated = controller(title, measured)
        duplicated.duplicate("title")
        assertEquals(FrameSpec(x = 884.0, y = 524.0, w = 200.0, h = 80.0), duplicated.nodes("s1").last().frame)

        val c = controller(title, measured)
        c.copy("title")
        assertTrue(DocumentElementArrangeOps.pasteNodes(c))
        assertEquals(FrameSpec(x = 884.0, y = 524.0, w = 200.0, h = 80.0), c.nodes("s1").last().frame)
        c.selectLocation("s2", 0)
        assertTrue(DocumentElementArrangeOps.pasteNodes(c))
        assertNull(c.nodes("s2").single().frame)
        assertEquals("center", c.nodes("s2").single().align)
    }
}
