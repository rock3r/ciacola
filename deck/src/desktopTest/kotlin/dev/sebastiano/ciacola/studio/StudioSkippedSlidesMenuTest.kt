package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.SLIDE_SECTION_ID
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Edit ▸ Slide menu's `Skipped Slides` submenu lists every skipped slide, so a skipped slide with no
 * playing slide before it (the deck's first ones) can still be unskipped.
 */
class StudioSkippedSlidesMenuTest {

    private fun workspace(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    @Test
    fun skippedLeadingSlidesAreListedAndCanBeUnskipped() {
        val ws = workspace()
        val slides = ws.store.document.slides
        assertTrue(slides.size >= 3)
        assertTrue(ws.skippedSlideMenuItems().isEmpty())

        // Skip the first two slides: no playing slide comes before them, so no slide menu offers them.
        assertTrue(ws.setSlideSkipped(true, slides[0].id))
        assertTrue(ws.setSlideSkipped(true, slides[1].id))
        val items = ws.skippedSlideMenuItems()
        assertEquals(2, items.size)
        assertTrue(items[0].first.startsWith("1. "), items[0].first)
        assertTrue(items[1].first.startsWith("2. "), items[1].first)
        val playingFirst = ws.store.document.slides.first { !it.skipped }.id
        assertTrue(ws.slideMenuEntries(playingFirst).none { it is dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry.Action && it.label.startsWith("Unskip") })

        // Unskipping from the submenu is one undoable edit.
        items[0].second()
        assertFalse(ws.store.document.slides[0].skipped)
        assertEquals(1, ws.skippedSlideMenuItems().size)
        ws.store.undo()
        assertTrue(ws.store.document.slides[0].skipped)
    }

    @Test
    fun anUntitledSkippedSlideIsNamedByItsPlaceNeverByItsId() {
        val ws = workspace()
        val slides = ws.store.document.slides
        val untitled = slides[2].id
        assertTrue(ws.store.edit("Clear title") { doc -> doc.copy(slides = doc.slides.map { if (it.id == untitled) it.copy(title = null) else it }) })
        assertTrue(ws.setSlideSkipped(true, untitled))

        val unskip = ws.slideMenuEntries(slides[1].id)
            .filterIsInstance<dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry.Action>()
            .single { it.label.startsWith("Unskip") }
        assertEquals("Unskip slide 3", unskip.label)
        val item = ws.skippedSlideMenuItems().single().first
        assertEquals("3. Slide 3", item)
        assertFalse(untitled in unskip.label || untitled in item, "a raw slide id leaked: $untitled (#180)")
    }

    @Test
    fun renameSlideExpandsACollapsedSlideSectionBeforeFocusingTheTitle() {
        val ws = workspace()
        ws.inspectorSections.setExpanded(SLIDE_SECTION_ID, false)
        ws.renameSlide(ws.store.document.slides.first { !it.skipped }.id)
        assertTrue(ws.inspectorSections.isExpanded(SLIDE_SECTION_ID), "the Slide section must be open to show its Title field")
        assertTrue(ws.elementController.slideSectionRequests.focusTitle)
    }
}
