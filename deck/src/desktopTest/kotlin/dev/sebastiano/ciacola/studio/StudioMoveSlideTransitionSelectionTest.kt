package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Moving a slide changes which slide comes after it. The Animate pane must not stay on a transition
 * that no longer plays: its edits would go to the new transition of the first slide.
 */
class StudioMoveSlideTransitionSelectionTest {

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "order",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf("a", "b", "c", "d").map { SlideSpec(id = it) },
        ),
        initialLoad = DeckLoadState.Loaded,
    )
    private val timeline = DocumentTimelineController(store).also { it.refreshSnapshot() }
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = timeline,
        elementController = DocumentElementInspectorController(store),
        themeController = DocumentThemeInspectorController(store),
        lintController = DocumentDeckLintController(store),
    )

    private fun order() = store.document.slides.joinToString("") { it.id }

    @Test
    fun `moving the first slide of the selected transition clears the selection`() {
        timeline.selectTransitionHeader("a", "b")
        assertTrue(workspace.moveSlide(1, "a"))
        assertEquals("bacd", order())
        assertEquals(DocumentTimelineSelection.None, timeline.selection)
    }

    @Test
    fun `moving the second slide of the selected transition clears the selection`() {
        timeline.selectTransitionHeader("a", "b")
        assertTrue(workspace.moveSlide(1, "b"))
        assertEquals("acbd", order())
        assertEquals(DocumentTimelineSelection.None, timeline.selection)
    }

    @Test
    fun `dragging a slide of the selected transition in the Overview clears the selection`() {
        timeline.selectTransitionHeader("a", "b")
        assertTrue(workspace.moveSlideInOverview(from = 0, to = 3))
        assertEquals("bcda", order())
        assertEquals(DocumentTimelineSelection.None, timeline.selection)
    }
}
