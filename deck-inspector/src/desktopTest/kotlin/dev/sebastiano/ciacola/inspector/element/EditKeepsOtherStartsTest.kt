package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An edit in the inspector on one Build Step leaves the starts of the other animations there alone. */
class EditKeepsOtherStartsTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 50.0, 200.0, 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#112233")),
        builds = builds.toList(),
    )

    private fun enter(after: String? = null) = Build.Enter(beat = 1, effect = "dissolve", durationMs = 500, after = after)

    private val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200)

    private fun fill(color: String): JsonObject = JsonMergePatch.nestedPatch(listOf("shape", "fill"), JsonPrimitive(color))

    private fun store(vararg nodes: NodeSpec, titleStart: Int? = null): DeckDocumentStore {
        val step = BeatSpec(stagger = titleStart?.let { Stagger(manual = mapOf("title" to it)) })
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), step), nodes = nodes.toList())
        return DeckDocumentStore(DeckDocument(id = "starts", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
    }

    private fun DeckDocumentStore.editTitle(allBuilds: Boolean) = DocumentElementInspectorController(this).also {
        it.selectLocation("s", 1)
        it.selectNodes(setOf("title"), primaryId = "title")
        it.editAllBuilds = allBuilds
    }

    private fun DeckDocument.startOf(id: String) = SegmentPlanner.planSegment(this, "s", 1).tracks.first { it.nodeId == id }.startMs

    private fun DeckDocument.builds(id: String) = slides.single().nodes.first { it.id == id }.builds

    private val DeckDocument.stepStagger get() = slides.single().beats[1].stagger

    @Test
    fun `a new colour on a step does not delay the element that waits`() {
        val store = store(box("title", enter()), box("body", enter(after = "title")))
        val before = store.document
        assertEquals(500, before.startOf("body"))

        assertTrue(store.editTitle(allBuilds = false).applyPatchAtCurrentBeat("Edit fill", fill("#ff0000")))
        assertEquals(2, store.document.builds("title").size)
        assertEquals(500, store.document.startOf("body"))

        store.undo()
        assertEquals(before, store.document, "the edit is one undo step")
    }

    @Test
    fun `a second edit of the step changes no wait again`() {
        val store = store(box("title", enter()), box("body", enter(after = "title")))
        val controller = store.editTitle(allBuilds = false)
        controller.applyPatchAtCurrentBeat("Edit fill", fill("#ff0000"))
        controller.applyPatchAtCurrentBeat("Edit fill", fill("#00ff00"))
        assertEquals(listOf("b1", null), store.document.builds("title").map { it.id })
        assertEquals("title#b1", store.document.builds("body").single().after)
        assertEquals(500, store.document.startOf("body"))
    }

    @Test
    fun `picking the colour that the step shows changes nothing`() {
        val store = store(box("title", enter()), box("body", enter(after = "title")))
        val before = store.document
        store.editTitle(allBuilds = false).applyPatchAtCurrentBeat("Edit fill", fill("#112233"))
        assertEquals(before, store.document)
    }

    @Test
    fun `a colour for all builds takes the hand-set start of the emptied change away`() {
        val store = store(box("title", Build.Change(beat = 1, set = fill("#00ff00"), durationMs = 500)), titleStart = 400)
        assertEquals(400, store.document.startOf("title"))

        assertTrue(store.editTitle(allBuilds = true).applyPatchAtCurrentBeat("Edit fill", fill("#ff0000")))
        assertEquals(emptyList(), store.document.builds("title"))
        assertNull(store.document.stepStagger)
        assertEquals(0, DeckStructureEdits.addBuild(store.document, "s", "title", pulse).startOf("title"))
    }

    @Test
    fun `the hand-set start stays while its animation stays first`() {
        val change = Build.Change(beat = 1, set = fill("#00ff00"), durationMs = 500)
        for (builds in listOf(arrayOf<Build>(enter(), change), arrayOf<Build>(change, pulse))) {
            val store = store(box("title", *builds), titleStart = 400)
            assertTrue(store.editTitle(allBuilds = true).applyPatchAtCurrentBeat("Edit fill", fill("#ff0000")))
            assertEquals(mapOf("title" to 400), store.document.stepStagger?.manual)
            assertEquals(400, store.document.startOf("title"))
        }
    }

    @Test
    fun `a Reset that empties the change of a step takes its hand-set start away`() {
        val move = Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(listOf("frame", "x"), JsonPrimitive(300.0)), durationMs = 500)
        val store = store(box("title", move), titleStart = 400)
        assertTrue(store.editTitle(allBuilds = false).removeChangesOf("Reset X", mapOf("title" to listOf("frame", "x"))))
        assertEquals(emptyList(), store.document.builds("title"))
        assertNull(store.document.stepStagger)
    }
}
