package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * Esc while a timeline drag is still held down. Esc cancels the drag: the document goes back to how
 * it was at the press, and the rest of the drag, up to the release, changes nothing and adds no undo
 * step. Before the fix the pointer loops kept writing after Esc, and with no gesture open each move
 * became an undo step of its own.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineDragEscapeTest {

    private fun deck(): DeckDocument = DeckDocument(
        id = "timeline-drag-escape",
        title = "Timeline drag escape",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "One step",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(x = 120.0, y = 100.0, w = 900.0, h = 110.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("What is a shader?"),
                            style = "title",
                            morph = TextMorphSpec(by = MorphBy.Word),
                        ),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                id = "headline-morph",
                                set = buildJsonObject { putJsonObject("text") { put("value", "A shader is a function") } },
                                morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 20)),
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 120.0, y = 300.0, w = 400.0, h = 180.0),
                        text = TextPayload(value = RichTextValue.Plain("Card"), style = "body"),
                        builds = listOf(Build.Enter(beat = 1, id = "card-in", effect = "fadeMove", durationMs = 300)),
                    ),
                ),
            ),
        ),
    )

    private class Fixture(val store: DeckDocumentStore, val controller: DocumentTimelineController, val initial: DeckDocument)

    private fun ComposeUiTest.launch(): Fixture {
        val store = DeckDocumentStore()
        store.loadInitial(deck())
        val controller = DocumentTimelineController(store = store, specimens = deckSpecimens { })
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) {
                    DocumentTimelineStudioPanel(controller = controller)
                }
            }
        }
        waitForIdle()
        return Fixture(store, controller, store.document)
    }

    private fun DocumentTimelineController.trackId(nodeId: String, morph: Boolean = false): String =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == nodeId && it.isTextMorph == morph }
            .trackId

    /**
     * Drags the node tagged [tag] from [grab], presses Esc in the timeline while the pointer is still
     * down, then drags on and releases. Checks that the drag edited before Esc and that nothing of it
     * is left after.
     */
    private fun ComposeUiTest.dragWithEscape(f: Fixture, tag: String, grab: TouchInjectionScope.() -> Offset) {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        node.performTouchInput {
            down(grab())
            repeat(5) { moveBy(Offset(30f, 0f), delayMillis = 16L) }
        }
        waitForIdle()
        assertTrue(f.controller.hasActiveGesture, "the drag is open before Esc")
        assertNotEquals(f.initial, f.store.document, "the drag edits before Esc")

        runOnIdle {
            assertTrue(f.controller.cancelInnermost())
        }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "Esc puts the document back as it was at the press")

        node.performTouchInput { repeat(6) { moveBy(Offset(25f, 0f), delayMillis = 16L) } }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "the drag after Esc edits nothing while the pointer is still down")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the drag after Esc saves no edits")
        node.performTouchInput { up() }
        waitForIdle()

        assertFalse(f.store.hasOpenTransaction, "no transaction stays open")
        assertFalse(f.controller.hasActiveGesture, "no gesture stays open")
        assertEquals(f.initial, f.store.document, "the rest of the drag changes nothing")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the cancelled drag adds no undo step")
    }

    @Test
    fun escCancelsABarMove() = runComposeUiTest {
        val f = launch()
        val trackId = f.controller.trackId("card")
        dragWithEscape(f, "ciacola-doc-track-bar-$trackId") { center }
    }

    @Test
    fun escCancelsABarResize() = runComposeUiTest {
        val f = launch()
        val trackId = f.controller.trackId("card")
        dragWithEscape(f, "ciacola-doc-track-resize-$trackId") { center }
    }

    @Test
    fun escCancelsATextMorphPhaseDrag() = runComposeUiTest {
        val f = launch()
        val trackId = f.controller.trackId("headline", morph = true)
        dragWithEscape(f, "ciacola-timeline-phase-bar-$trackId-move") { center }
    }

    @Test
    fun escCancelsAFragmentTickDrag() = runComposeUiTest {
        val f = launch()
        val trackId = f.controller.trackId("headline", morph = true)
        runOnIdle { f.controller.toggleExpandTextTrack(trackId) }
        waitForIdle()
        dragWithEscape(f, "ciacola-timeline-fragment-tick-function#0") { center }
    }

    @Test
    fun aDragWithoutEscStillCommitsOneUndoStep() = runComposeUiTest {
        val f = launch()
        val trackId = f.controller.trackId("card")
        onNodeWithTag("ciacola-doc-track-bar-$trackId", useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(30f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertFalse(f.store.hasOpenTransaction)
        assertNotEquals(f.initial, f.store.document)
        assertEquals(1, f.store.undoHistoryLabels().size, "one drag is one undo step")
    }

    /** Drags the node tagged [tag] to the right and back to the exact press position, then releases. */
    private fun ComposeUiTest.dragThereAndBack(f: Fixture, tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(30f, 0f), delayMillis = 16L) }
            repeat(5) { moveBy(Offset(-30f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertFalse(f.store.hasOpenTransaction, "no transaction stays open")
        assertEquals(f.initial, f.store.document, "a drag that ends where it began changes nothing")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "a drag that ends where it began adds no undo step")
    }

    @Test
    fun aBarDraggedBackToItsStartChangesNothing() = runComposeUiTest {
        val f = launch()
        dragThereAndBack(f, "ciacola-doc-track-bar-${f.controller.trackId("card")}")
    }

    @Test
    fun aTextMorphPhaseDraggedBackToItsStartChangesNothing() = runComposeUiTest {
        val f = launch()
        dragThereAndBack(f, "ciacola-timeline-phase-bar-${f.controller.trackId("headline", morph = true)}-move")
    }

    @Test
    fun aFragmentTickDraggedBackToItsStartChangesNothing() = runComposeUiTest {
        val f = launch()
        runOnIdle { f.controller.toggleExpandTextTrack(f.controller.trackId("headline", morph = true)) }
        waitForIdle()
        dragThereAndBack(f, "ciacola-timeline-fragment-tick-function#0")
    }
}
