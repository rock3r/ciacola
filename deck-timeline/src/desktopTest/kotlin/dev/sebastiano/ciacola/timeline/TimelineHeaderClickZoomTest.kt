package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * Clicking a beat tick or a slide clip in the header band keeps the zoom, in both the `Slide` and
 * the `All` scope. It scrolls only when part of the clicked block is off screen, and only as far as
 * needed. Each clicked block here is narrower than 96 px, the width under which the old click
 * handler zoomed the Timeline in.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineHeaderClickZoomTest {

    private val surface = TimelineSurface.Docked

    private fun slide(id: String, steps: Int) = SlideSpec(
        id = id,
        title = id,
        beats = List(steps) { BeatSpec() },
        nodes = List(steps - 1) { i ->
            NodeSpec(
                id = "$id:n$i",
                frame = FrameSpec(100.0, 100.0 + i * 40.0, 600.0, 36.0),
                text = TextPayload(value = RichTextValue.Plain("Line $i"), style = "body"),
                builds = listOf(Build.Enter(beat = i + 1, effect = "dissolve", durationMs = 500)),
            )
        },
        transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 300),
    )

    private fun deck() = DeckDocument(
        id = "header-click-zoom",
        title = "Header click zoom",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(slide("long", steps = 16), slide("short", steps = 1), slide("tail", steps = 8)),
    )

    private fun ComposeUiTest.openPanel(mode: TimelineTrackFilterMode): DocumentTimelineController {
        val controller = DocumentTimelineController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        controller.setTrackFilter(mode)
        controller.syncPlayheadFromStage(0)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, surface = surface, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        assertTrue(controller.viewport.viewportWidthPx(surface) > 0f)
        return controller
    }

    private fun DocumentTimelineController.slideClip(slideId: String): HeaderBandEntry.Slide =
        buildHeaderBandEntries(snapshot).filterIsInstance<HeaderBandEntry.Slide>().first { it.slideId == slideId }

    private fun DocumentTimelineController.beat(slideId: String, beatIndex: Int): DocumentBeatHeaderInfo =
        requireNotNull(snapshot.beatHeader(slideId, beatIndex))

    private fun DocumentTimelineController.widthPx(startMs: Int, endMs: Int): Float =
        (endMs - startMs) * viewport.pxPerMs(surface)

    private fun DocumentTimelineController.assertOnScreen(timeMs: Int, label: String) {
        val widthPx = viewport.viewportWidthPx(surface)
        val x = viewport.xForTime(timeMs.toFloat(), surface)
        assertTrue(x in 0f..widthPx, "$label at ${timeMs}ms must be on screen, x=$x of $widthPx")
    }

    /** Scrolls so the middle of `[startMs, endMs]` sits in the middle of the viewport. */
    private fun DocumentTimelineController.centerOn(startMs: Int, endMs: Int) {
        val midX = viewport.xForTime((startMs + endMs) / 2f, surface)
        viewport.scrollHorizontallyBy(midX - viewport.viewportWidthPx(surface) / 2f, surface)
    }

    private fun ComposeUiTest.assertClickKeepsZoomAndScroll(
        controller: DocumentTimelineController,
        startMs: Int,
        endMs: Int,
        what: String,
        click: () -> Unit,
    ) {
        val blockPx = controller.widthPx(startMs, endMs)
        assertTrue(blockPx < 96f, "The fixture needs a narrow $what, got ${blockPx}px")
        controller.assertOnScreen(startMs, "$what start before the click")
        controller.assertOnScreen(endMs, "$what end before the click")
        val zoom = controller.viewport.dpPerMs
        val scroll = controller.viewport.scrollDp(surface)

        click()
        waitForIdle()

        val mode = controller.trackFilterMode
        assertEquals(zoom, controller.viewport.dpPerMs, 1e-6f, "Clicking a $what changed the zoom in the $mode scope")
        assertEquals(scroll, controller.viewport.scrollDp(surface), 0.5f, "Clicking a fully visible $what scrolled the $mode scope")
        controller.assertOnScreen(startMs, "$what start after the click")
        controller.assertOnScreen(endMs, "$what end after the click")
    }

    private fun clickBeatKeepsZoom(mode: TimelineTrackFilterMode) = runComposeUiTest {
        val controller = openPanel(mode)
        // Start from the Fit zoom of the scope, like a user who just opened the Timeline or pressed Fit.
        runOnIdle { controller.fitCurrentScope(surface) }
        waitForIdle()
        val beat = controller.beat("long", 7)

        assertClickKeepsZoomAndScroll(controller, beat.startMs, beat.startMs + beat.segmentMs, "beat tick") {
            onNodeWithTag("ciacola-header-beat-long-7", useUnmergedTree = true).performClick()
        }
        assertEquals(DocumentTimelineSelection.BeatHeader("long", 7), controller.selection)
        assertEquals(beat.startMs, controller.playheadMs)
    }

    @Test
    fun clickingABeatTickInTheSlideScopeKeepsTheZoom() = clickBeatKeepsZoom(TimelineTrackFilterMode.CurrentSlide)

    @Test
    fun clickingABeatTickInTheAllScopeKeepsTheZoom() = clickBeatKeepsZoom(TimelineTrackFilterMode.AllSlides)

    private fun clickSlideClipKeepsZoom(mode: TimelineTrackFilterMode) = runComposeUiTest {
        // Open on the long slide, so the active slide's `+` button never covers the short clip.
        val controller = openPanel(mode)
        val clip = controller.slideClip("short")
        // Zoom out until the short slide is about 70 px wide, then centre it.
        runOnIdle {
            controller.viewport.setZoomDpPerMs(70f / (clip.endMs - clip.startMs), anchorX = 0f, surface = surface)
            controller.centerOn(clip.startMs, clip.endMs)
        }
        waitForIdle()
        val midX = controller.viewport.xForTime((clip.startMs + clip.endMs) / 2f, surface)
        val tickX = controller.viewport.xForTime(clip.startMs.toFloat(), surface)
        assertTrue(abs(midX - tickX) > 16f, "The click must land on the clip, away from the beat tick")

        assertClickKeepsZoomAndScroll(controller, clip.startMs, clip.endMs, "slide clip") {
            onNodeWithTag("ciacola-timeline-header-segments", useUnmergedTree = true).performMouseInput {
                click(Offset(midX, height / 2f))
            }
        }
        assertEquals(DocumentTimelineSelection.BeatHeader("short", 0), controller.selection)
        assertEquals(clip.startMs, controller.playheadMs)
        assertEquals(clip.sceneIndex, controller.currentPresentedSceneIndex)
    }

    @Test
    fun clickingASlideClipInTheSlideScopeKeepsTheZoom() = clickSlideClipKeepsZoom(TimelineTrackFilterMode.CurrentSlide)

    @Test
    fun clickingASlideClipInTheAllScopeKeepsTheZoom() = clickSlideClipKeepsZoom(TimelineTrackFilterMode.AllSlides)

    @Test
    fun clickingAPartlyHiddenBeatTickScrollsOnlyEnoughToShowIt() = runComposeUiTest {
        val controller = openPanel(TimelineTrackFilterMode.AllSlides)
        val beat = controller.beat("long", 7)
        val start = beat.startMs
        val end = beat.startMs + beat.segmentMs
        val widthPx = controller.viewport.viewportWidthPx(surface)
        // Zoom so the beat is about 80 px wide, then hide its last third past the right edge.
        runOnIdle {
            controller.viewport.setZoomDpPerMs(80f / beat.segmentMs, anchorX = 0f, surface = surface)
            val blockPx = controller.widthPx(start, end)
            val endX = controller.viewport.xForTime(end.toFloat(), surface)
            controller.viewport.scrollHorizontallyBy(endX - (widthPx + blockPx / 3f), surface)
        }
        waitForIdle()
        assertTrue(controller.widthPx(start, end) < 96f, "The fixture needs a narrow beat tick")
        assertTrue(controller.viewport.xForTime(end.toFloat(), surface) > widthPx, "The fixture must hide the beat's end")
        val zoom = controller.viewport.dpPerMs
        val scroll = controller.viewport.scrollX(surface)

        onNodeWithTag("ciacola-header-beat-long-7", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(DocumentTimelineSelection.BeatHeader("long", 7), controller.selection)
        assertEquals(zoom, controller.viewport.dpPerMs, 1e-6f, "Clicking a partly hidden beat tick changed the zoom")
        controller.assertOnScreen(start, "Beat start after the click")
        controller.assertOnScreen(end, "Beat end after the click")
        val scrolledPx = controller.viewport.scrollX(surface) - scroll
        assertTrue(scrolledPx in 0f..widthPx / 4f, "The click must scroll only a little to the right, scrolled ${scrolledPx}px")
    }
}
