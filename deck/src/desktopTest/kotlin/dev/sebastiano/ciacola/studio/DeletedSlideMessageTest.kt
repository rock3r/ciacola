package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertTrue

class DeletedSlideMessageTest {

    @Test
    fun theMessageNamesUntitledSlidesByTheirNumberInTheTimeline() {
        val store = createLoadedTestDeckStore(
            DeckDocument(
                id = "untitled",
                slides = listOf(
                    SlideSpec(id = "hidden", skipped = true),
                    SlideSpec(id = "a", transition = TransitionSpec(type = TransitionType.MagicMove)),
                    SlideSpec(id = "b"),
                    SlideSpec(id = "c"),
                ),
            ),
        )
        val specimens = AllDocumentDecks.foundation.specimens
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
        assertTrue(workspace.deleteSlide("b"))
        val message = workspace.notice?.message.orEmpty()
        assertTrue("Magic Move from slide 1 now morphs into slide 2" in message, message)
    }
}
