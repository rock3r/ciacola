package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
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
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.selectAllTracks
import dev.sebastiano.ciacola.timeline.selectRow
import dev.sebastiano.ciacola.timeline.selectTrackRange
import dev.sebastiano.ciacola.timeline.selectedTrackIds
import dev.sebastiano.ciacola.timeline.toggleTrackInSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Several elements are selected on the stage and the author picks one row in the timeline, or one link in
 * Animate. Only the element of that row stays selected, also when it was the primary one already.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineRowPickKeepsOneElementTest {

    private fun text(id: String, y: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 600.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Text $id")),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
    )

    private val specimens = deckSpecimens {
        specimen("demo.loops", label = "Loops") {
            loop(name = "open", label = "Open", periodMs = 2_000L)
            content {}
        }
    }

    private val document = DeckDocument(
        id = "row-pick",
        title = "Row pick",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("a", 100.0),
                    text("b", 300.0),
                    NodeSpec(id = "loops", frame = FrameSpec(100.0, 500.0, 200.0, 200.0), specimen = SpecimenPayload(ref = "demo.loops")),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("c", 100.0))),
        ),
    )

    private class Studio(val timeline: DocumentTimelineController, val element: DocumentElementInspectorController) {
        fun row(nodeId: String): String = timeline.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == nodeId }
            .trackId
    }

    /** Slide `s1` on the stage, with [ids] selected there and the first of them as the primary one. */
    private fun ComposeUiTest.studioWith(vararg ids: String): Studio {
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
        element.selectLocation("s1", 1)
        timeline.updatePresentedLocation(slideId = "s1", sceneIndex = 0, beatIndex = 1)
        setContent { StudioSelectionSyncEffect(workspace, "s1", 1) }
        waitForIdle()
        runOnIdle { element.selectNodes(ids.toSet(), ids.first()) }
        waitForIdle()
        val studio = Studio(timeline, element)
        // The stage made this selection: the timeline shows it and does not change it.
        assertEquals(ids.toList(), timeline.stageSelectionIds, "precondition: the timeline knows the stage selection")
        studio.assertSelected(*ids, primary = ids.first())
        return studio
    }

    private fun Studio.assertSelected(vararg ids: String, primary: String?) {
        assertEquals(ids.toSet(), element.selectedNodeIds)
        assertEquals(primary, element.selectedNodeId)
    }

    private fun ComposeUiTest.act(action: () -> Unit) {
        runOnIdle(action)
        waitForIdle()
    }

    @Test
    fun `the row of the primary element, selected already, leaves only that element`() = runComposeUiTest {
        val studio = studioWith("a", "b")
        assertEquals(listOf(studio.row("a")), studio.timeline.selectedTrackIds, "precondition: its row is the selected one")

        act { studio.timeline.selectRow(studio.row("a")) }

        studio.assertSelected("a", primary = "a")
        assertEquals(listOf("a"), studio.timeline.stageSelectionIds)
        assertEquals(listOf(studio.row("a")), studio.timeline.selectedTrackIds)
    }

    @Test
    fun `the link of the primary element in Animate leaves only that element`() = runComposeUiTest {
        val studio = studioWith("a", "b")

        // The link selects the track without one of its bars.
        act { studio.timeline.selectTrack(studio.row("a")) }

        studio.assertSelected("a", primary = "a")
    }

    @Test
    fun `the row of another selected element leaves only that element`() = runComposeUiTest {
        val studio = studioWith("a", "b")

        act { studio.timeline.selectRow(studio.row("b")) }

        studio.assertSelected("b", primary = "b")
    }

    @Test
    fun `the loop row of the primary element leaves only that element`() = runComposeUiTest {
        val studio = studioWith("loops", "a")

        act { studio.timeline.selectLoop("demo.loops/open") }

        studio.assertSelected("loops", primary = "loops")
        assertEquals(DocumentTimelineSelection.Loop("demo.loops/open"), studio.timeline.selection)
    }

    @Test
    fun `a row of another slide leaves no element selected on this one`() = runComposeUiTest {
        val studio = studioWith("a", "b")

        act { studio.timeline.selectRow(studio.row("c")) }

        studio.assertSelected(primary = null)
        assertEquals(listOf(studio.row("c")), studio.timeline.selectedTrackIds, "the picked row stays selected")
    }

    @Test
    fun `rows picked together keep their elements`() = runComposeUiTest {
        val studio = studioWith("a", "b")
        val rows = listOf(studio.row("a"), studio.row("b"))
        val picks = mapOf<String, () -> Unit>(
            "Command-click" to { studio.timeline.toggleTrackInSelection(rows[1], rows) },
            "Shift-click" to { studio.timeline.selectTrackRange(rows[1], rows) },
            "Command-A" to { assertTrue(studio.timeline.selectAllTracks(rows)) },
        )
        for ((name, pick) in picks) {
            act { studio.element.selectNodes(setOf("a", "b"), "a") }
            act { studio.timeline.selectRow(rows[0]) }
            act(pick)
            assertEquals(setOf("a", "b"), studio.element.selectedNodeIds, name)
            assertEquals(rows, studio.timeline.selectedTrackIds, name)
        }
    }

    @Test
    fun `a step or a transition header still clears the stage`() = runComposeUiTest {
        val studio = studioWith("a", "b")
        act { studio.timeline.selectBeatHeader("s1", 1) }
        studio.assertSelected(primary = null)

        act { studio.element.selectNodes(setOf("a", "b"), "a") }
        act { studio.timeline.selectTransitionHeader("s1", "s2") }
        studio.assertSelected(primary = null)
    }

    @Test
    fun `an edit that selects the row it made keeps the selected elements`() = runComposeUiTest {
        val studio = studioWith("a", "b")

        act { assertTrue(studio.timeline.addBuild("s1", "a", Build.Exit(beat = 2, effect = "dissolve", durationMs = 300))) }

        studio.assertSelected("a", "b", primary = "a")
    }
}
