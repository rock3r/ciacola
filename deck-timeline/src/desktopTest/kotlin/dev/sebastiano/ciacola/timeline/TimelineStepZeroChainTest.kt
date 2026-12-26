package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * An exit moved onto step 0 with "After previous" keeps its bar on its element's row, in the step-0
 * segment, starting where the bar it follows ends, with a lead mark that binds the two.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineStepZeroChainTest {

    /** The ⌘V shape: enter on step 0, exit on click, enter, exit. */
    private fun clickDeck() = DeckDocument(
        id = "step-zero",
        title = "Step zero",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(4) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "k",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("⌘V")),
                        builds = listOf(
                            Build.Enter(beat = 0, effect = "dissolve", durationMs = 400),
                            Build.Exit(beat = 1, effect = "dissolve", durationMs = 300),
                            Build.Enter(beat = 2, effect = "dissolve", durationMs = 400),
                            Build.Exit(beat = 3, effect = "dissolve", durationMs = 300),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun chainedDeck() = BuildStartEdits.setStart(clickDeck(), "s1", "k", 1, BuildStart.AfterPrevious, DeckSpecimenRegistry.Empty)

    private fun controller(doc: DeckDocument) = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))

    private fun DocumentTimelineController.rows() = groupTrackRowsByElement(
        rows = filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, activeSceneIndex = 0, query = ""),
        refs = snapshot.trackRefsByTrackId,
    ) { ref -> timelineElementName(store.document, specimens, ref) }

    private fun DocumentTimelineController.ref(beat: Int, kind: TrackKind) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.beatIndex == beat && it.trackPlan.kind == kind }

    @Test
    fun theChainedExitStaysOnItsElementRowAtTheEndOfTheEnter() {
        val c = controller(chainedDeck())
        val rows = c.rows()
        assertEquals(1, rows.size, "one row for the element: ${rows.map { it.label }}")
        val row = rows.single()
        assertEquals(4, row.blocks.size, "both lifecycles keep their bars on the row")
        val enter = c.ref(0, TrackKind.Enter)
        val exit = c.ref(0, TrackKind.Exit)
        val enterBar = row.blocks.single { it.trackId == enter.trackId }
        val exitBar = row.blocks.single { it.trackId == exit.trackId }
        assertEquals(enterBar.startMs + enterBar.durationMs, exitBar.startMs, "the exit starts when the enter ends")
        assertEquals(exitBar.startMs, exitBar.leadAnchorMs, "its lead mark sits on the end of the enter")
        assertTrue(exitBar.isChained)
        assertEquals(0, exitBar.triggerBeatInScene)
        assertNull(enterBar.leadAnchorMs, "the first build starts with the slide")
        // The unchained source deck plays the exit on its own step.
        assertEquals(1, controller(clickDeck()).ref(1, TrackKind.Exit).beatIndex)
    }

    @Test
    fun aDelayOnTheChainedExitDrawsALeadFromTheEnterEnd() {
        val c = controller(chainedDeck())
        val exit = c.ref(0, TrackKind.Exit)
        DocumentTimelineTrackEdits.dragTrackBarStart(c, exit, newRelativeStartMs = 650, useActiveGesture = false)
        val moved = c.ref(0, TrackKind.Exit)
        assertEquals(250, c.store.document.slides.single().nodes.single().builds[1].delayMs, "a drag writes the delay after the enter, as on later steps")
        val bar = c.rows().single().blocks.single { it.trackId == moved.trackId }
        assertEquals(moved.segmentStartMs + 400, bar.leadAnchorMs)
        assertEquals(moved.segmentStartMs + 650, bar.startMs)
    }

    @Test
    fun theLeadMarkJoinsTheEnterBarOnScreen() = runComposeUiTest {
        val c = controller(chainedDeck())
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = c) }
            }
        }
        waitForIdle()
        val enter = c.ref(0, TrackKind.Enter).trackId
        val exit = c.ref(0, TrackKind.Exit).trackId
        val enterBounds = onNodeWithTag("ciacola-doc-track-bar-$enter", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val exitBounds = onNodeWithTag("ciacola-doc-track-bar-$exit", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val lead = onNodeWithTag("ciacola-doc-track-lead-$exit", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(enterBounds.top, exitBounds.top, "same row")
        assertTrue(abs(enterBounds.right - exitBounds.left) <= 2f, "the exit bar starts at the enter's end: $enterBounds / $exitBounds")
        assertTrue(abs(lead.center.x - exitBounds.left) <= 3f, "the lead tick sits on the joint: $lead / $exitBounds")
    }
}
