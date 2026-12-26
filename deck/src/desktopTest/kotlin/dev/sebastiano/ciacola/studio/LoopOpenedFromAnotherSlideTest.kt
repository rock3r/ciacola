package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A loop opened while an element of another slide is selected stays selected and open when the stage arrives. */
@OptIn(ExperimentalTestApi::class)
class LoopOpenedFromAnotherSlideTest {

    private val specimens = deckSpecimens {
        specimen("demo.loops", label = "Loops") {
            loop(name = "open", label = "Open", periodMs = 2_000L)
            content {}
        }
    }

    private val document = DeckDocument(
        id = "loop-slides",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "a", frame = FrameSpec(100.0, 100.0, 600.0, 100.0), text = TextPayload(value = RichTextValue.Plain("Text"))),
                ),
            ),
            SlideSpec(
                id = "s2",
                beats = listOf(BeatSpec()),
                nodes = listOf(NodeSpec(id = "loops", frame = FrameSpec(100.0, 500.0, 200.0, 200.0), specimen = SpecimenPayload(ref = "demo.loops"))),
            ),
        ),
    )

    @Test
    fun `the loop stays selected and typed text is saved`() = runComposeUiTest {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val timeline = DocumentTimelineController(store = store, specimens = specimens)
        val element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        // The slide on the stage. It follows the timeline, as in the main window.
        var onStage by mutableStateOf("s1")
        setContent {
            LaunchedEffect(onStage) { element.selectLocation(onStage, 0) }
            StudioSelectionSyncEffect(workspace, onStage, 0)
        }
        waitForIdle()
        timeline.onPlayheadChanged = { onStage = checkNotNull(timeline.currentPresentedSlideId) }
        runOnIdle {
            element.selectNode("a")
            assertTrue(element.startInlineTextEdit("a"))
            assertTrue(element.previewInlineTextEdits(listOf(TextRangeEdit(4, 0, " typed")), "Text typed"))
        }
        waitForIdle()

        runOnIdle { timeline.enterLoopSubComp("demo.loops/open") }
        waitForIdle()

        assertEquals("s2", element.activeSlideId, "the stage shows the loop's slide")
        assertEquals("demo.loops/open", timeline.activeSubCompLoopId)
        assertEquals(DocumentTimelineSelection.Loop("demo.loops/open"), timeline.selection)
        assertNull(element.selectedNodeId)
        assertNull(element.inlineEditingNodeId)
        assertEquals("Text typed", store.document.slides.first().nodes.first().text?.value?.plainText)
    }
}
