package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/** One timeline row per element: its builds and its Magic Move share the row, with phase bars inside. */
@OptIn(ExperimentalTestApi::class)
class TimelineElementRowsTest {

    /**
     * Slide 1: a title with a text Change on Build Step 2, and a card that enters on Build Step 2.
     * A Magic Move then morphs the title into slide 2 and moves the card out.
     */
    private fun deck() = DeckDocument(
        id = "rows",
        title = "Element rows",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("It is just alpha")),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "It is not alpha") }) },
                                durationMs = 600,
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 0.0, y = 300.0, w = 400.0, h = 200.0),
                        text = TextPayload(RichTextValue.Plain("Card")),
                        builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 300)),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
            ),
            SlideSpec(
                id = "s2",
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("It is a whole pipeline")),
                    ),
                ),
            ),
        ),
    )

    private fun controller(store: DeckDocumentStore = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)) =
        DocumentTimelineController(store = store)

    private fun DocumentTimelineController.slideRows(): List<TimelineTrackRow> = groupTrackRowsByElement(
        rows = filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, activeSceneIndex = 0, query = ""),
        refs = snapshot.trackRefsByTrackId,
    ) { ref -> timelineElementName(store.document, specimens, ref) }

    private fun DocumentTimelineController.changeRef() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == "title" && it.isTextMorph }

    private fun DocumentTimelineController.moveRef() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == "title" }

    @Test
    fun anElementsBuildsAndMagicMoveShareOneRow() {
        val controller = controller()
        val ungrouped = filterTracksForScope(controller.snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "")
        val rows = controller.slideRows()

        val titleRows = rows.filter { row -> row.blocks.any { it.trackId == controller.changeRef().trackId } }
        assertEquals(1, titleRows.size)
        val titleRow = titleRows.single()
        assertEquals("It is just alpha", titleRow.label, "A merged row is named after its element")
        assertEquals("It is just alpha", titleRow.name)
        assertEquals("Change · Magic Move", titleRow.kind, "The row lists the types of its tracks in order")
        assertEquals(
            setOf(controller.changeRef().trackId, controller.moveRef().trackId),
            titleRow.memberTrackIds().toSet(),
            "The Change and the Magic Move of the title are bars of one row",
        )
        assertTrue(titleRow.blocks.zipWithNext().all { (a, b) -> a.startMs <= b.startMs }, "Bars run in time order")

        // The card's entrance and its exit in the Magic Move also share a row.
        val cardRow = rows.single { row -> row.memberTrackIds().any { (controller.snapshot.trackRefsByTrackId[it]?.referencedNodeId()) == "card" } }
        assertEquals(2, cardRow.blocks.size)
        assertEquals("Card", cardRow.label)
        assertEquals("Enter · Exit", cardRow.kind)

        // Nothing was lost or listed twice.
        assertEquals(ungrouped.flatMap { it.blocks }.map { it.id }.toSet(), rows.flatMap { it.blocks }.map { it.id }.toSet())
        assertEquals(ungrouped.flatMap { it.blocks }.size, rows.flatMap { it.blocks }.size)
    }

    @Test
    fun aRowWithOneTrackKeepsItsOwnLabel() {
        val base = deck()
        val oneSlide = base.copy(slides = listOf(base.slides[0].copy(transition = null)))
        val controller = controller(DeckDocumentStore(oneSlide, initialLoad = DeckLoadState.Loaded))
        val ungrouped = filterTracksForScope(controller.snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "")
        assertEquals(ungrouped, controller.slideRows(), "Rows with a single build stay exactly as the planner made them")
    }

    @Test
    fun slideRowCountWithAChangeAndAMagicMove() = runComposeUiTest {
        val controller = controller()
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        waitForIdle()
        val rowTags = onAllNodes(SemanticsMatcher("track row") { node ->
            node.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("ciacola-doc-track-row-")
        }, useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        assertEquals(controller.slideRows().size, rowTags.size)
        assertEquals(2, rowTags.size, "One row for the title and one for the card: $rowTags")

        // The title's row holds both bars; the move has no row of its own.
        onNodeWithTag("ciacola-doc-track-row-${controller.changeRef().trackId}", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-track-row-${controller.moveRef().trackId}", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-track-bar-${controller.changeRef().trackId}", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-track-bar-${controller.moveRef().trackId}", useUnmergedTree = true).assertExists()
        // No word rows until a word is placed by hand.
        onNodeWithTag("ciacola-timeline-expanded-text-${controller.changeRef().trackId}", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun clickingAPhaseBarSelectsItHereAndInTheAnimatePane() = runComposeUiTest {
        val controller = controller()
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        waitForIdle()
        val change = controller.changeRef().trackId
        onNodeWithTag("ciacola-timeline-phase-bar-$change-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(change, (controller.selection as DocumentTimelineSelection.Track).trackId)
        assertEquals(change to SlotPhase.Exit, controller.selectedMorphPhase)
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        onNodeWithTag("ciacola-timeline-phase-bar-$change-exit", useUnmergedTree = true).assert(selected)
        onNode(hasTestTag("ciacola-text-morph-phase-exit-lane"), useUnmergedTree = true).assert(selected)

        // Clicking the Magic Move bar in the same row selects the move, not the row's first bar.
        val move = controller.moveRef().trackId
        onNodeWithTag("ciacola-doc-track-bar-$move", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(move, (controller.selection as DocumentTimelineSelection.Track).trackId)
    }

    @Test
    fun draggingPhaseBarsWritesOnlyThatPhasesField() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = controller(store)
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        waitForIdle()
        val change = controller.changeRef().trackId
        val moveBefore = controller.resolvedTextMorphPhases(controller.changeRef()).move.delayMs!!

        // Drag the Move bar to the right: only `phases.move.delayMs` is written.
        onNodeWithTag("ciacola-timeline-phase-bar-$change-move", useUnmergedTree = true).performTouchInput {
            down(Offset(width * 0.3f, height / 2f))
            repeat(6) { moveBy(Offset(12f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        val afterMove = (store.document.slides[0].nodes.first { it.id == "title" }.builds.single() as Build.Change).morph
        val move = assertNotNull(afterMove?.phases?.move)
        assertTrue(move.delayMs!! > moveBefore, "Move starts later (${move.delayMs} > $moveBefore)")
        assertNull(move.durationMs, "Moving a phase does not pin its length")
        assertNull(afterMove.phases?.exit)
        assertNull(afterMove.phases?.enter)
        assertTrue(!store.hasOpenTransaction, "The drag commits its edit")

        // Drag the Enter bar's right edge: only `phases.enter.durationMs` is written.
        val enterBefore = controller.resolvedTextMorphPhases(controller.changeRef()).enter.durationMs!!
        onNodeWithTag("ciacola-timeline-phase-bar-$change-enter", useUnmergedTree = true).performTouchInput {
            down(Offset(width - 2f, height / 2f))
            repeat(6) { moveBy(Offset(10f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        val afterResize = (store.document.slides[0].nodes.first { it.id == "title" }.builds.single() as Build.Change).morph
        val enter = assertNotNull(afterResize?.phases?.enter)
        assertTrue(enter.durationMs!! > enterBefore, "Enter lasts longer (${enter.durationMs} > $enterBefore)")
        assertNull(enter.delayMs, "Resizing a phase does not pin its start")
        assertEquals(move, afterResize.phases?.move, "The Move edit is untouched")
    }
}
