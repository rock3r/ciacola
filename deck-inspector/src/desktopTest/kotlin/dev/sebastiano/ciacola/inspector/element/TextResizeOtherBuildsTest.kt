package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A drag of a stage handle also makes the text fit on the steps that are not on screen. */
class TextResizeOtherBuildsTest {

    /** At size 40 the text is one line of 300 units, 40 tall. It wraps, and grows with its size. */
    private val measurer = DocumentTextHeightMeasurer { payload, width ->
        val size = payload.size ?: 40.0
        ceil(size * 7.5 / width) * size
    }

    private val home = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 40.0)

    /** Half as wide: two lines at size 40, and the handle makes the frame of the step on screen fit them. */
    private val narrow = home.copy(w = 200.0, h = 80.0)

    private fun text(vararg builds: Build, id: String = "t", frame: FrameSpec = home, size: Double? = null, rotation: Double = 0.0) = NodeSpec(
        id = id,
        frame = frame,
        rotation = rotation,
        text = TextPayload(value = RichTextValue.Plain("Some words"), size = size),
        builds = builds.toList(),
    )

    private fun height(h: Double) = buildJsonObject { put("frame", buildJsonObject { put("h", h) }) }

    private fun size(size: Double) = JsonMergePatch.nestedPatch(listOf("text", "size"), JsonPrimitive(size))

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0, allBuilds: Boolean = true): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "resize", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            textHeightMeasurer = measurer
            selectLocation("s1", beat)
            selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.frames(id: String = "t"): List<FrameSpec?> {
        val node = store.document.slides.single().nodes.single { it.id == id }
        return (0..2).map { JsonMergePatch.resolveNodeAtBeat(node, it).frame }
    }

    private fun DocumentElementInspectorController.heights(id: String = "t") = frames(id).map { it?.h }

    /** A drag of a handle through [steps], and its release. */
    private fun DocumentElementInspectorController.drag(vararg steps: FrameSpec) {
        assertTrue(beginResizeGesture("t", checkNotNull(frames()[activeBeat])))
        steps.forEach { assertTrue(updateResizeGesture("t", it)) }
        commitResizeGesture()
    }

    private fun assertOneUndoStepBackTo(before: DeckDocument, c: DocumentElementInspectorController) {
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step: ${c.store.undoHistoryLabels()}")
        c.store.undo()
        assertEquals(before, c.store.document)
    }

    @Test
    fun `a narrower text on the first step also fits on a later step with a height of its own`() {
        val c = controller(text(Build.Change(beat = 2, set = height(60.0))))
        val before = c.store.document

        c.drag(narrow)

        assertEquals(listOf<Double?>(80.0, 80.0, 80.0), c.heights())
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `a later step with a larger text and no height of its own grows too`() {
        val c = controller(text(Build.Change(beat = 2, set = size(80.0))))
        c.drag(narrow)
        assertEquals(listOf<Double?>(80.0, 80.0, 240.0), c.heights())
    }

    @Test
    fun `a later step that needs no more height keeps its frame`() {
        val tall = controller(text(Build.Change(beat = 2, set = height(300.0))))
        tall.drag(narrow)
        assertEquals(listOf<Double?>(80.0, 80.0, 300.0), tall.heights(), "it fits already")

        val small = controller(text(Build.Change(beat = 2, set = height(20.0))))
        small.drag(home.copy(w = 600.0))
        assertEquals(listOf<Double?>(40.0, 40.0, 20.0), small.heights(), "a wider text")

        val lower = controller(text(Build.Change(beat = 2, set = height(20.0))))
        lower.drag(home.copy(h = 90.0))
        assertEquals(listOf<Double?>(90.0, 90.0, 20.0), lower.heights(), "only the height changed")
    }

    @Test
    fun `with all builds on every other step fits, before and after the step on screen`() {
        val larger = Build.Change(beat = 2, set = JsonObject(size(80.0) + height(160.0)))
        val c = controller(text(Build.Change(beat = 1, set = height(50.0)), larger), beat = 1)
        val before = c.store.document

        c.drag(narrow)

        assertEquals(listOf<Double?>(80.0, 80.0, 240.0), c.heights())
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `an earlier step that grows does not change the height on screen`() {
        val c = controller(text(Build.Change(beat = 1, set = size(40.0)), size = 80.0, frame = home.copy(h = 160.0)), beat = 1)
        c.drag(narrow)
        assertEquals(listOf<Double?>(240.0, 80.0, 80.0), c.heights())
    }

    @Test
    fun `a drag for this build leaves the height of the other steps alone`() {
        val c = controller(text(Build.Change(beat = 2, set = height(60.0))), beat = 1, allBuilds = false)
        c.drag(narrow)
        assertEquals(listOf<Double?>(40.0, 80.0, 60.0), c.heights())
    }

    @Test
    fun `dragging back leaves the deck as it was`() {
        val c = controller(text(Build.Change(beat = 2, set = height(60.0))))
        val before = c.store.document
        c.drag(narrow, home)
        assertEquals(before, c.store.document)
    }

    @Test
    fun `a cancelled drag restores every step, and its release writes nothing`() {
        val c = controller(text(Build.Change(beat = 2, set = height(60.0))))
        val before = c.store.document
        assertTrue(c.beginResizeGesture("t", home))
        c.updateResizeGesture("t", narrow)
        c.cancelResizeGesture()
        c.commitResizeGesture()
        assertEquals(before, c.store.document)
        assertEquals(emptyList(), c.store.undoHistoryLabels())
    }

    @Test
    fun `a group keeps the height of the handles, also on a step that changes only the color`() {
        val short = home.copy(h = 20.0)
        val color = JsonMergePatch.nestedPatch(listOf("text", "color"), JsonPrimitive("#FF0000"))
        val c = controller(
            text(Build.Change(beat = 2, set = color), id = "a", frame = short),
            text(Build.Change(beat = 2, set = height(30.0)), id = "b", frame = short.copy(y = 200.0)),
        )
        val before = c.store.document
        val rects = mapOf("a" to Rect(100f, 100f, 500f, 120f), "b" to Rect(100f, 200f, 500f, 220f))
        assertTrue(c.beginGroupResizeGesture(2))
        c.updateGroupResizeGesture(Rect(100f, 100f, 500f, 220f), Rect(100f, 100f, 300f, 220f), rects)
        c.endGroupResizeGesture(commit = true)

        assertEquals(listOf<Double?>(200.0, 200.0), listOf("a", "b").map { c.frames(it).first()?.w })
        assertEquals(listOf<Double?>(20.0, 20.0, 20.0), c.heights("a"))
        assertEquals(listOf<Double?>(20.0, 20.0, 80.0), c.heights("b"), "this step has its own height")
        assertOneUndoStepBackTo(before, c)
    }

    @Test
    fun `turned text on a later step keeps its first line where the drag put it`() {
        val c = controller(text(Build.Change(beat = 2, set = height(60.0)), rotation = 90.0))
        c.drag(narrow)
        // Turned a quarter about its centre, a frame that is 20 taller must move by 10 on both axes.
        assertEquals(listOf<FrameSpec?>(narrow, narrow, narrow.copy(x = 90.0, y = 90.0)), c.frames())
    }

    @Test
    fun `a wider row still takes its height from its children`() {
        val row = NodeSpec(id = "t", frame = home.copy(h = null), row = ContainerPayload(children = listOf(text(id = "child", frame = FrameSpec(w = 100.0)))))
        val c = controller(row)
        assertTrue(c.beginResizeGesture("t", home))
        c.updateResizeGesture("t", home.copy(w = 600.0))
        c.commitResizeGesture()
        assertEquals(home.copy(w = 600.0, h = null), c.frames().first())
    }
}
