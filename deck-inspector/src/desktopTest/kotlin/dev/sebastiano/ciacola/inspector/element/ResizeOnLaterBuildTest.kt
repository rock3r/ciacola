package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/** A resize on a later build with `This build` sets only what it changes, so base moves still reach the build. */
class ResizeOnLaterBuildTest {

    private fun shape(id: String, frame: FrameSpec) = NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private val a = FrameSpec(x = 100.0, y = 100.0, w = 100.0, h = 50.0)
    private val b = FrameSpec(x = 400.0, y = 150.0, w = 100.0, h = 50.0)

    private fun setup(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(shape("a", a), shape("b", b)))
        val store = DeckDocumentStore(DeckDocument(id = "resize", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        return store to c
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    /** The keys of the frame that build 1 sets on [id]. */
    private fun DeckDocumentStore.frameKeysOnBuild1(id: String): Set<String> =
        node(id).builds.filterIsInstance<Build.Change>().filter { it.beat == 1 }
            .flatMapTo(HashSet()) { (it.set["frame"] as? JsonObject)?.keys.orEmpty() }

    @Test
    fun draggingTheRightEdgeSetsOnlyTheWidth() {
        val (store, c) = setup()
        c.selectNode("a")
        c.editAllBuilds = false // A new selection starts with All builds.
        assertTrue(c.beginResizeGesture("a", a))
        assertTrue(c.updateResizeGesture("a", a.copy(w = 130.0)))
        assertTrue(c.updateResizeGesture("a", a.copy(w = 180.0)))
        c.commitResizeGesture()
        assertEquals(a, store.node("a").frame, "the base is unchanged")
        assertEquals(a.copy(w = 180.0), JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).frame)
        assertEquals(setOf("w"), store.frameKeysOnBuild1("a"))

        // A later move of the base still moves the element on build 1.
        c.selectLocation("s1", 0)
        c.selectNode("a")
        assertTrue(c.setFrame(y = 300.0))
        assertEquals(300.0, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).frame?.y)
    }

    @Test
    fun aDragThatReturnsToItsStartChangesNothing() {
        val (store, c) = setup()
        val before = store.document
        c.selectNode("a")
        c.editAllBuilds = false // A new selection starts with All builds.
        assertTrue(c.beginResizeGesture("a", a))
        assertTrue(c.updateResizeGesture("a", a.copy(x = 50.0, w = 150.0)))
        assertTrue(c.updateResizeGesture("a", a))
        c.commitResizeGesture()
        assertEquals(before, store.document)
    }

    @Test
    fun aGroupResizeInOneDirectionLeavesTheOtherToTheBase() {
        val (store, c) = setup()
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        c.editAllBuilds = false
        val rects = mapOf("a" to Rect(100f, 100f, 200f, 150f), "b" to Rect(400f, 150f, 500f, 200f))
        assertTrue(c.beginGroupResizeGesture(2))
        assertTrue(c.updateGroupResizeGesture(Rect(100f, 100f, 500f, 200f), Rect(100f, 100f, 900f, 200f), rects))
        c.endGroupResizeGesture(commit = true)
        assertEquals(a.copy(w = 200.0), JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).frame)
        assertEquals(b.copy(x = 700.0, w = 200.0), JsonMergePatch.resolveNodeAtBeat(store.node("b"), 1).frame)
        assertEquals(setOf("w"), store.frameKeysOnBuild1("a"))
        assertEquals(setOf("x", "w"), store.frameKeysOnBuild1("b"))
    }
}
