package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Timeline gestures follow the CURRENT controller after a deck switch swaps it. */
@OptIn(ExperimentalTestApi::class)
class TimelineControllerSwapTest {

    @Test
    fun headerBandTapDrivesTheNewControllerAfterASwap() = runDesktopComposeUiTest(width = 1_200, height = 200) {
        val first = TimelineFixtures.controller()
        val second = TimelineFixtures.controller()
        var controller by mutableStateOf(first)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(1_100.dp).height(64.dp)) {
                    DocumentTimelineCollapsedBar(controller = controller, onToggleExpanded = {})
                }
            }
        }
        waitForIdle()
        val segments = { onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true) }
        // Start the gesture coroutine on the FIRST controller.
        segments().performMouseInput { click(Offset(6f, height / 2f)) }
        waitForIdle()
        assertTrue(first.selection is DocumentTimelineSelection.BeatHeader, "Tap selects on the first controller")
        runOnIdle { first.clearSelection() }
        controller = second
        waitForIdle()
        segments().performMouseInput { click(Offset(6f, height / 2f)) }
        waitForIdle()
        assertTrue(second.selection is DocumentTimelineSelection.BeatHeader, "Tap must select on the new controller (${second.selection})")
        assertEquals(DocumentTimelineSelection.None, first.selection, "The previous deck's controller must stay untouched")
    }

    @Test
    fun `a bar drag after a deck switch edits the open deck`() =
        dragAfterSwapEditsTheOpenDeck { "ciacola-doc-track-bar-${it.trackIdOf("card")}" }

    @Test
    fun `a phase bar drag after a deck switch edits the open deck`() =
        dragAfterSwapEditsTheOpenDeck { "ciacola-timeline-phase-bar-${it.trackIdOf("headline")}-enter" }

    @Test
    fun `a word bar drag after a deck switch edits the open deck`() =
        dragAfterSwapEditsTheOpenDeck { "ciacola-timeline-fragment-tick-$PLACED_WORD" }

    /**
     * Clicks a bar in one deck, opens a copy of that deck, and drags the same bar there. The tracks of
     * the two decks have the same IDs, so the timeline keeps the rows composed.
     */
    private fun dragAfterSwapEditsTheOpenDeck(barTag: (DocumentTimelineController) -> String) =
        runDesktopComposeUiTest(width = 1_300, height = 700) {
            val first = TimelineFixtures.controller(morphDeck())
            val second = TimelineFixtures.controller(morphDeck())
            val tag = barTag(first)
            assertEquals(tag, barTag(second), "The copy has the same track IDs")
            var controller by mutableStateOf(first)
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.width(1_280.dp).height(680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
                }
            }
            waitForIdle()
            // Starts the gesture coroutine of the bar's lane on the FIRST controller.
            onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { click(center) }
            waitForIdle()
            val firstDeck = first.store.document
            val secondDeck = second.store.document
            controller = second
            waitForIdle()
            onNodeWithTag(tag, useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press()
                repeat(5) { moveBy(Offset(28f, 0f)) }
                release()
            }
            waitForIdle()
            assertNotEquals(secondDeck, second.store.document, "The drag must edit the open deck")
            assertEquals(firstDeck, first.store.document, "The drag must not edit the deck that was open before")
        }

    @Test
    fun `the small timeline fits a deck of the same length after a switch`() =
        equalDeckIsZoomedAfterSwap(TimelineTrackFilterMode.AllSlides, zoom = { viewport.zoomToFit() }) {
            DocumentTimelineCollapsedBar(controller = it, onToggleExpanded = {})
        }

    @Test
    fun `the tracks frame the slide of a deck of the same length after a switch`() =
        equalDeckIsZoomedAfterSwap(
            TimelineTrackFilterMode.CurrentSlide,
            zoom = { frameActiveSlide(this, TimelineSurface.Docked, keepZoom = false, animate = false) },
        ) { DocumentTimelineStudioPanel(controller = it) }

    /**
     * Opens a copy of a deck. Nothing that the timeline measures changes, and the copy must still get the
     * zoom that [zoom] gives.
     */
    private fun equalDeckIsZoomedAfterSwap(
        filter: TimelineTrackFilterMode,
        zoom: DocumentTimelineController.() -> Unit,
        timeline: @Composable (DocumentTimelineController) -> Unit,
    ) = runDesktopComposeUiTest(width = 1_300, height = 700) {
        val first = TimelineFixtures.controller().apply { setTrackFilter(filter) }
        val second = TimelineFixtures.controller().apply { setTrackFilter(filter) }
        var controller by mutableStateOf(first)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(1_280.dp).height(680.dp)) { timeline(controller) }
            }
        }
        waitForIdle()
        controller = second
        waitForIdle()
        assertEquals(first.viewport.viewportWidthDp(), second.viewport.viewportWidthDp())
        val shown = second.viewport.captureZoom()
        runOnIdle { second.zoom() }
        assertEquals(second.viewport.captureZoom(), shown)
    }

    private fun DocumentTimelineController.trackIdOf(nodeId: String): String =
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == nodeId }
            .trackId

    /** One slide with a text morph that has a word placed by hand, and a card that enters. */
    private fun morphDeck() = DeckDocument(
        id = "swap-morph",
        title = "Swap",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(x = 120.0, y = 100.0, w = 900.0, h = 110.0),
                        text = TextPayload(value = RichTextValue.Plain("What is a shader?"), style = "title"),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                id = "headline-morph",
                                set = buildJsonObject { putJsonObject("text") { put("value", "A shader is a function") } },
                                morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(ms = 20, manual = mapOf(PLACED_WORD to 400))),
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 120.0, y = 300.0, w = 400.0, h = 180.0),
                        text = TextPayload(value = RichTextValue.Plain("Card"), style = "body"),
                        builds = listOf(Build.Enter(beat = 1, id = "enter-card", effect = "fadeMove", durationMs = 300)),
                    ),
                ),
            ),
        ),
    )

    private companion object {
        /** The address of a word that the morph brings in. */
        const val PLACED_WORD = "function#0"
    }
}
