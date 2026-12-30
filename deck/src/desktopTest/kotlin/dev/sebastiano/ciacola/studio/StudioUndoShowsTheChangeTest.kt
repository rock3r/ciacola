package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.HistoryTarget
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Undo and Redo show what they change, as in Keynote: they go to the slide and Build Step of the
 * change and select the elements it touched that still exist. A deck-wide change (the theme) stays
 * on the slide on stage.
 */
class StudioUndoShowsTheChangeTest {

    private fun workspace(document: DeckDocument = loadFoundationTestDocument()): StudioWorkspaceController {
        val store = createLoadedTestDeckStore(document)
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    /** Puts the stage on [slideId] at [beat], as the stage-to-inspector sync does. */
    private fun StudioWorkspaceController.goTo(slideId: String, beat: Int = 0) {
        val scene = store.document.slides.filter { !it.skipped }.indexOfFirst { it.id == slideId }
        elementController.selectLocation(slideId, beat)
        timelineController.updatePresentedLocation(slideId, scene, beat)
    }

    private fun StudioWorkspaceController.exists(slideId: String, nodeId: String): Boolean =
        store.document.slides.first { it.id == slideId }.nodes.any { it.id == nodeId }

    @Test
    fun `undoing a delete on another slide goes to that slide and selects the element again`() {
        val ws = workspace()
        ws.goTo(BEATS)
        ws.elementController.selectNode(EYEBROW)
        assertTrue(DocumentElementArrangeOps.deleteSelectedNodes(ws.elementController))
        assertFalse(ws.exists(BEATS, EYEBROW))
        ws.goTo(OTHER)
        ws.elementController.selectNode(null)

        assertTrue(ws.undo())

        assertTrue(ws.exists(BEATS, EYEBROW))
        assertEquals(BEATS, ws.elementController.activeSlideId, "Undo goes to the slide it changed")
        assertEquals(BEATS, ws.timelineController.currentPresentedSlideId)
        assertEquals(setOf(EYEBROW), ws.elementController.selectedNodeIds, "Undo selects the element it brought back")
    }

    @Test
    fun `undoing a duplicate inside a group selects the original, not the group`() {
        fun text(id: String) = NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(id)))
        val group = NodeSpec(id = "grp", stack = ContainerPayload(children = listOf(text("one"), text("two"))))
        val ws = workspace(DeckDocument(id = "d", title = "d", slides = listOf(SlideSpec(id = "s1", nodes = listOf(group)))))
        ws.goTo("s1")
        ws.elementController.selectNode("one")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(ws.elementController))
        val copy = ws.elementController.selectedNodeId
        assertEquals(3, ws.store.document.slides.single().nodes.single().children.size, "the copy is in the group")
        assertTrue(copy != "one" && copy != "grp", "the copy is selected")

        assertTrue(ws.undo())

        assertEquals(group, ws.store.document.slides.single().nodes.single())
        assertEquals(setOf("one"), ws.elementController.selectedNodeIds)
    }

    @Test
    fun `redoing a delete goes back to its slide and leaves nothing selected`() {
        val ws = workspace()
        ws.goTo(BEATS)
        ws.elementController.selectNode(EYEBROW)
        DocumentElementArrangeOps.deleteSelectedNodes(ws.elementController)
        ws.undo()
        ws.goTo(OTHER)
        ws.elementController.selectNode(OTHER_EYEBROW)

        assertTrue(ws.redo())

        assertFalse(ws.exists(BEATS, EYEBROW))
        assertEquals(BEATS, ws.elementController.activeSlideId)
        assertEquals(emptySet(), ws.elementController.selectedNodeIds, "the deleted element cannot be selected")
    }

    @Test
    fun `undoing the delete of another slide shows the slide that came back, not the zoom card that pointed to it`() {
        val card = NodeSpec(id = "card", zoom = ZoomPayload(target = "deleted"))
        val ws = workspace(slides(SlideSpec(id = "stage"), SlideSpec(id = "recap", nodes = listOf(card)), SlideSpec(id = "deleted"), SlideSpec(id = "last")))
        ws.goTo("stage")
        assertTrue(ws.deleteSlide("deleted"))
        assertEquals("last", ws.store.document.slides[1].nodes.single().zoom?.target, "the delete changes the earlier slide too")
        ws.goTo("stage")

        assertTrue(ws.undo())

        assertEquals("deleted", ws.elementController.activeSlideId)
    }

    @Test
    fun `a slide that Undo or Redo brings back has nothing selected`() {
        val texts = listOf("a", "b").map { NodeSpec(id = it, text = TextPayload(value = RichTextValue.Plain(it))) }
        val ws = workspace(slides(SlideSpec(id = "stage"), SlideSpec(id = "texts", nodes = texts)))
        ws.goTo("texts")
        ws.elementController.selectNode("a")
        assertTrue(ws.deleteSlide("texts"))
        ws.goTo("stage")

        assertTrue(ws.undo())

        assertEquals("texts", ws.elementController.activeSlideId)
        assertEquals(emptySet(), ws.elementController.selectedNodeIds, "Undo of Delete Slide")

        ws.elementController.selectNode("a")
        val copy = assertNotNull(ws.duplicateSlide("texts"))
        assertTrue(ws.undo())
        assertTrue(ws.redo())

        assertEquals(copy, ws.elementController.activeSlideId)
        assertEquals(emptySet(), ws.elementController.selectedNodeIds, "Redo of Duplicate Slide")
    }

    @Test
    fun `undo of a change to many slides shows the first one that came back and plays`() {
        val all = slides(SlideSpec(id = "stage"), SlideSpec(id = "edited"), SlideSpec(id = "skipped", skipped = true), SlideSpec(id = "first"), SlideSpec(id = "second"))
        val ws = workspace(all)
        ws.goTo("stage")
        assertTrue(ws.store.edit("Reload") { it.copy(slides = listOf(it.slides[0], it.slides[1].copy(title = "New"))) })

        assertTrue(ws.undo())

        assertEquals(all.slides, ws.store.document.slides)
        assertEquals("first", ws.elementController.activeSlideId)
    }

    private fun slides(vararg slides: SlideSpec) = DeckDocument(id = "d", title = "d", slides = slides.toList())

    @Test
    fun `undo goes to the Build Step of the change and selects what it changed`() {
        val ws = workspace()
        ws.goTo(BEATS, beat = 2)
        ws.elementController.selectNode(PROSE)
        assertTrue(ws.elementController.nudgeSelectedNodes(10.0, 0.0))
        ws.goTo(OTHER)
        ws.elementController.selectNode(OTHER_EYEBROW)

        assertTrue(ws.undo())

        assertEquals(BEATS, ws.elementController.activeSlideId)
        assertEquals(2, ws.elementController.activeBeat, "Undo goes to the Build Step the edit was made on")
        assertEquals(setOf(PROSE), ws.elementController.selectedNodeIds)
    }

    @Test
    fun `a theme change is deck-wide, so Undo stays on the slide on stage`() {
        val ws = workspace()
        ws.goTo(BEATS)
        assertTrue(ws.themeController.setThemeColor("accent", "#FF0000"))
        ws.goTo(OTHER)
        ws.elementController.selectNode(OTHER_EYEBROW)

        assertTrue(ws.undo())

        assertEquals(OTHER, ws.elementController.activeSlideId)
        assertEquals(setOf(OTHER_EYEBROW), ws.elementController.selectedNodeIds)
    }

    @Test
    fun `each undo step records where it was made, by ids only`() {
        val ws = workspace()
        ws.goTo(BEATS, beat = 1)
        ws.elementController.selectNode(EYEBROW)
        DocumentElementArrangeOps.deleteSelectedNodes(ws.elementController)
        val made = HistoryTarget(slideId = BEATS, beat = 1, nodeIds = setOf(EYEBROW))
        assertEquals(made, ws.store.undoTarget)
        ws.undo()
        assertEquals(made, ws.store.redoTarget, "Redo keeps where the edit was made")
    }

    @Test
    fun `undoing a note saved on the step on stage keeps the selection`() {
        val ws = workspace()
        ws.goTo(BEATS, beat = 1)
        ws.elementController.selectNode(EYEBROW)
        assertTrue(saveSpeakerNote(ws.store, BEATS, 1, "A new note"))

        assertTrue(ws.undo())

        assertEquals(BEATS, ws.elementController.activeSlideId)
        assertEquals(1, ws.elementController.activeBeat)
        assertEquals(setOf(EYEBROW), ws.elementController.selectedNodeIds)
    }

    @Test
    fun `undoing a note saved for another slide selects nothing there`() {
        val ws = workspace()
        ws.goTo(OTHER)
        ws.elementController.selectNode(OTHER_EYEBROW)
        assertTrue(saveSpeakerNote(ws.store, BEATS, 2, "A new note"))
        assertEquals(HistoryTarget(slideId = BEATS, beat = 2, nodeIds = emptySet()), ws.store.undoTarget)

        assertTrue(ws.undo())

        assertEquals(BEATS, ws.elementController.activeSlideId)
        assertEquals(2, ws.elementController.activeBeat)
        assertEquals(emptySet(), ws.elementController.selectedNodeIds)
    }

    private companion object {
        const val BEATS = "beats"
        const val EYEBROW = "s1:eyebrow"
        const val PROSE = "s1:prose"
        const val OTHER = "highlighted-code"
        const val OTHER_EYEBROW = "s4:eyebrow"
    }
}
