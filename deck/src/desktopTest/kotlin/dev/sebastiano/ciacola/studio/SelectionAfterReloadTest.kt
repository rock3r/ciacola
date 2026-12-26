package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.selectRow
import dev.sebastiano.ciacola.timeline.selectedTrackIds
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Another program changes the deck file. Elements that are gone leave the selection, and the others stay in it. */
@OptIn(ExperimentalTestApi::class)
class SelectionAfterReloadTest {

    /** The slide on stage, as Studio's root passes it to its sync effects. */
    private var slideOnStage by mutableStateOf("s1")

    private lateinit var store: DeckDocumentStore
    private lateinit var timeline: DocumentTimelineController
    private lateinit var element: DocumentElementInspectorController

    private fun text(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 600.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Text $id")),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
    )

    private fun slide(id: String, vararg nodes: String) = SlideSpec(
        id = id,
        beats = listOf(BeatSpec(), BeatSpec()),
        nodes = nodes.mapIndexed { index, node -> text(node, 100.0 + index * 200.0) },
    )

    // The slide on stage is not the first one: the first slide has none of its elements.
    private val slides = listOf(slide("s0", "z"), slide("s1", "a", "b", "c"), slide("s2", "d"))

    private fun ComposeUiTest.showStudio(vararg selected: String) {
        store = DeckDocumentStore(
            DeckDocument(
                id = "reload-selection",
                title = "Reload selection",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = slides,
            ),
            initialLoad = DeckLoadState.Loaded,
        )
        timeline = DocumentTimelineController(store)
        element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                StudioWorkspaceSyncEffects(workspace = workspace, activeSlideId = slideOnStage, activeBeatIndex = 1)
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = element, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        if (selected.isNotEmpty()) runOnIdle { element.selectNodes(selected.toSet(), selected.first()) }
        waitForIdle()
        assertSelected(*selected, primary = selected.firstOrNull())
    }

    /** Changes the slides as a reload of the deck file does, and waits until the timeline has planned them. */
    private fun ComposeUiTest.reload(slides: List<SlideSpec>) {
        runOnIdle { store.applyExternalChange(store.document.copy(slides = slides)) }
        waitForIdle()
        val expected = DocumentTimelineController(DeckDocumentStore(store.document, initialLoad = DeckLoadState.Loaded)).snapshot.snapshot
        waitUntil(timeoutMillis = 20_000) { timeline.snapshot.snapshot == expected }
        waitForIdle()
    }

    private fun assertSelected(vararg ids: String, primary: String?) {
        assertEquals(ids.toSet(), element.selectedNodeIds)
        assertEquals(primary, element.selectedNodeId)
        assertEquals(ids.toSet(), timeline.stageSelectionIds.toSet(), "the timeline has the same stage selection")
    }

    private fun row(nodeId: String): String = timeline.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .first { it.nodeId == nodeId }
        .trackId

    @Test
    fun `another selected element becomes the primary one when the primary is gone`() = runComposeUiTest {
        showStudio("a", "b")

        reload(listOf(slides[0], slide("s1", "b", "c"), slides[2]))

        assertSelected("b", primary = "b")
        assertEquals(listOf(row("b")), timeline.selectedTrackIds)
    }

    @Test
    fun `an element that is gone leaves the selection and the primary one stays`() = runComposeUiTest {
        showStudio("a", "b")

        reload(listOf(slides[0], slide("s1", "a", "c"), slides[2]))

        assertSelected("a", primary = "a")
        assertEquals(listOf(row("a")), timeline.selectedTrackIds)
    }

    @Test
    fun `nothing is selected when the only selected element is gone, also after it comes back`() = runComposeUiTest {
        showStudio("a")

        reload(listOf(slides[0], slide("s1", "b", "c"), slides[2]))
        assertSelected(primary = null)
        assertEquals(DocumentTimelineSelection.None, timeline.selection)

        reload(slides)
        assertSelected(primary = null)
        assertEquals(DocumentTimelineSelection.None, timeline.selection)
    }

    @Test
    fun `the timeline drops the row of an element that is gone from another slide`() = runComposeUiTest {
        showStudio()
        runOnIdle { timeline.selectRow(row("d")) }
        waitForIdle()
        assertTrue(timeline.selection is DocumentTimelineSelection.Track, "precondition: the row is selected")

        reload(listOf(slides[0], slides[1], slide("s2")))

        assertEquals(DocumentTimelineSelection.None, timeline.selection)
    }

    @Test
    fun `the selection stays when its elements are still there`() = runComposeUiTest {
        showStudio("a", "b")

        reload(listOf(slides[0], slide("s1", "b", "a"), slides[2]))

        assertSelected("a", "b", primary = "a")
        assertEquals(listOf(row("a")), timeline.selectedTrackIds)
    }

    @Test
    fun `the selection stays when the slide on stage moves`() = runComposeUiTest {
        showStudio("a", "b")

        reload(listOf(slides[1], slides[2], slides[0]))

        assertSelected("a", "b", primary = "a")
    }

    @Test
    fun `the selection stays when the slide on stage gets another id`() = runComposeUiTest {
        showStudio("a", "b")

        // The stage says which slide it shows only after the reload.
        reload(listOf(slides[0], slides[1].copy(id = "renamed"), slides[2]))
        assertSelected("a", "b", primary = "a")

        runOnIdle { slideOnStage = "renamed" }
        waitForIdle()
        assertSelected("a", "b", primary = "a")
    }

    @Test
    fun `nothing is selected when the slide on stage is gone`() = runComposeUiTest {
        showStudio("a", "b")

        reload(listOf(slides[0], slides[2]))
        runOnIdle { slideOnStage = "s2" }
        waitForIdle()

        assertSelected(primary = null)
    }

    @Test
    fun `an open text edit ends when its element is gone`() = runComposeUiTest {
        showStudio("a")
        runOnIdle { assertTrue(element.startInlineTextEdit("a")) }
        waitForIdle()
        assertEquals("a", element.inlineEditingNodeId, "precondition: the text is open")

        val after = listOf(slides[0], slide("s1", "b", "c"), slides[2])
        reload(after)

        assertNull(element.inlineEditingNodeId)
        assertSelected(primary = null)
        assertEquals(after, store.document.slides, "the edit writes nothing into the reloaded deck")
        assertEquals(1, store.undoHistoryLabels().size, "the reload is the only step in the history")
    }
}
