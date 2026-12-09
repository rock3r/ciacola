package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * Clicking a transition block in the header band selects it and keeps the zoom. It scrolls only
 * when part of the transition is off screen. The transitions here are short, so at the opening
 * zoom each block is narrower than the old zoom-in threshold.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineTransitionClickZoomTest {

    private fun slide(id: String, steps: Int) = SlideSpec(
        id = id,
        title = id,
        beats = List(steps) { BeatSpec() },
        nodes = List(steps - 1) { i ->
            NodeSpec(
                id = "$id:n$i",
                frame = FrameSpec(100.0, 100.0 + i * 60.0, 600.0, 50.0),
                text = TextPayload(value = RichTextValue.Plain("Line $i"), style = "body"),
                builds = listOf(Build.Enter(beat = i + 1, effect = "dissolve", durationMs = 900)),
            )
        },
        transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 300),
    )

    private fun deck() = DeckDocument(
        id = "transition-click-zoom",
        title = "Transition click zoom",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(slide("one", steps = 6), slide("two", steps = 4), slide("three", steps = 6)),
    )

    private fun DocumentTimelineController.transitionRange(fromSlideId: String): Pair<Int, Int> {
        val header = snapshot.transitionHeaders.first { it.fromSlideId == fromSlideId }
        return header.startMs to header.startMs + header.segmentMs
    }

    private fun DocumentTimelineController.assertOnScreen(timeMs: Int, widthPx: Float, label: String) {
        val x = viewport.xForTime(timeMs.toFloat(), TimelineSurface.Docked)
        assertTrue(x in 0f..widthPx, "$label at ${timeMs}ms must be on screen, x=$x of $widthPx")
    }

    private fun clickTransitionKeepsZoom(mode: TimelineTrackFilterMode) = runComposeUiTest {
        val controller = DocumentTimelineController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        controller.setTrackFilter(mode)
        controller.syncPlayheadFromStage(0)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()
        // Start from the Fit zoom of the scope, like a user who just opened the Timeline or pressed Fit.
        runOnIdle { controller.fitCurrentScope(TimelineSurface.Docked) }
        waitForIdle()
        val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
        assertTrue(widthPx > 0f)
        val zoom = controller.viewport.dpPerMs
        val scroll = controller.viewport.scrollDp(TimelineSurface.Docked)
        val (start, end) = controller.transitionRange("one")
        val blockPx = (end - start) * controller.viewport.pxPerMs(TimelineSurface.Docked)
        assertTrue(blockPx < 96f, "The fixture needs a narrow transition block, got ${blockPx}px")
        controller.assertOnScreen(start, widthPx, "Transition start before the click")
        controller.assertOnScreen(end, widthPx, "Transition end before the click")

        onNodeWithTag("ciacola-header-transition-one-two", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("one", "two"), controller.selection)
        assertEquals(zoom, controller.viewport.dpPerMs, 1e-6f, "Clicking a transition changed the zoom in the $mode scope")
        assertEquals(
            scroll,
            controller.viewport.scrollDp(TimelineSurface.Docked),
            0.5f,
            "Clicking a fully visible transition scrolled the $mode scope",
        )
        controller.assertOnScreen(start, widthPx, "Transition start after the click")
        controller.assertOnScreen(end, widthPx, "Transition end after the click")
    }

    @Test
    fun clickingATransitionInTheSlideScopeKeepsTheZoom() = clickTransitionKeepsZoom(TimelineTrackFilterMode.CurrentSlide)

    @Test
    fun clickingATransitionInTheAllScopeKeepsTheZoom() = clickTransitionKeepsZoom(TimelineTrackFilterMode.AllSlides)

    @Test
    fun clickingAPartlyHiddenTransitionScrollsOnlyEnoughToShowIt() = runComposeUiTest {
        val controller = DocumentTimelineController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        controller.syncPlayheadFromStage(0)

        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        surface = TimelineSurface.Docked,
                        showInlineInspector = false,
                    )
                }
            }
        }
        waitForIdle()
        val surface = TimelineSurface.Docked
        val widthPx = controller.viewport.viewportWidthPx(surface)
        val (start, end) = controller.transitionRange("one")
        // Zoom in so the block is about 60 px wide, then hide its last 20 px past the right edge.
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.2f, anchorX = 0f, surface = surface)
            val blockPx = (end - start) * controller.viewport.pxPerMs(surface)
            val endX = controller.viewport.xForTime(end.toFloat(), surface)
            controller.viewport.scrollHorizontallyBy(endX - (widthPx + blockPx / 3f), surface)
        }
        waitForIdle()
        val zoom = controller.viewport.dpPerMs
        val scroll = controller.viewport.scrollX(surface)
        assertTrue(controller.viewport.xForTime(end.toFloat(), surface) > widthPx, "The fixture must hide the block's end")

        onNodeWithTag("ciacola-header-transition-one-two", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("one", "two"), controller.selection)
        assertEquals(zoom, controller.viewport.dpPerMs, 1e-6f, "Clicking a partly hidden transition changed the zoom")
        controller.assertOnScreen(start, widthPx, "Transition start after the click")
        controller.assertOnScreen(end, widthPx, "Transition end after the click")
        val scrolledPx = controller.viewport.scrollX(surface) - scroll
        assertTrue(scrolledPx in 0f..widthPx / 4f, "The click must scroll only a little to the right, scrolled ${scrolledPx}px")
    }
}
