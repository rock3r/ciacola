package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/** Stepping across slides in the `Slide` scope keeps the zoom and only scrolls. Adding a slide elsewhere keeps it too. */
@OptIn(ExperimentalTestApi::class)
class TimelineStableSlideZoomTest {

    private fun slide(id: String, steps: Int, buildMs: Int) = SlideSpec(
        id = id,
        title = id,
        beats = List(steps) { BeatSpec() },
        nodes = List(steps - 1) { i ->
            NodeSpec(
                id = "$id:n$i",
                frame = FrameSpec(100.0, 100.0 + i * 60.0, 600.0, 50.0),
                text = TextPayload(value = RichTextValue.Plain("Line $i"), style = "body"),
                builds = listOf(Build.Enter(beat = i + 1, effect = "dissolve", durationMs = buildMs)),
            )
        },
        transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 300),
    )

    /** A long slide, a short one, and another long one, so a fit would differ on each. */
    private fun deck() = DeckDocument(
        id = "stable-zoom",
        title = "Stable zoom",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(slide("long-a", steps = 6, buildMs = 900), slide("short", steps = 2, buildMs = 150), slide("long-b", steps = 6, buildMs = 900)),
    )

    /** The first step of [scene], after its incoming transition, where Next Build Step lands. */
    private fun DocumentTimelineController.slideStart(scene: Int): Int {
        val bar = snapshot.snapshot.slides[scene]
        return bar.startMs + bar.overlapInMs
    }

    /** The last moment of [scene]'s own steps, where Previous Build Step lands. */
    private fun DocumentTimelineController.slideLastStep(scene: Int): Int {
        val bar = snapshot.snapshot.slides[scene]
        return bar.endMs - bar.overlapOutMs - 1
    }

    private fun DocumentTimelineController.assertVisible(timeMs: Int, widthPx: Float, label: String) {
        val x = viewport.xForTime(timeMs.toFloat(), TimelineSurface.Docked)
        assertTrue(x in 0f..widthPx, "$label at ${timeMs}ms must be on screen, x=$x of $widthPx")
    }

    @Test
    fun revealRangeKeepingZoomScrollsAFittingRangeIntoViewWithoutZooming() {
        val vp = TimelineViewportState()
        vp.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 1_000f, surfaceDensity = 1f)
        vp.contentDurationMs = 20_000
        vp.zoomToRange(0, 3_000, surface = TimelineSurface.Docked)
        val zoom = vp.dpPerMs

        vp.revealRangeKeepingZoom(5_000f, 6_000f, focusMs = 5_000f, surface = TimelineSurface.Docked)

        assertEquals(zoom, vp.dpPerMs, "Revealing a range must not zoom")
        assertTrue(vp.xForTime(5_000f, TimelineSurface.Docked) >= 0f, "Range start must be on screen")
        assertTrue(vp.xForTime(6_000f, TimelineSurface.Docked) <= 1_000f, "Range end must be on screen")
    }

    @Test
    fun revealRangeKeepingZoomShowsTheFocusWhenTheRangeIsWiderThanTheViewport() {
        val vp = TimelineViewportState()
        vp.updateSurfaceMetrics(TimelineSurface.Docked, widthPx = 1_000f, surfaceDensity = 1f)
        vp.contentDurationMs = 30_000
        vp.zoomToRange(0, 1_000, surface = TimelineSurface.Docked)
        val zoom = vp.dpPerMs

        vp.revealRangeKeepingZoom(8_000f, 20_000f, focusMs = 19_500f, surface = TimelineSurface.Docked)

        assertEquals(zoom, vp.dpPerMs, "Revealing a wide range must not zoom")
        val focusX = vp.xForTime(19_500f, TimelineSurface.Docked)
        assertTrue(focusX in 0f..1_000f, "The focus must be on screen, x=$focusX")
        assertTrue(vp.xForTime(20_000f, TimelineSurface.Docked) >= 1_000f - 32f - 0.5f, "The view must stay inside the range")
    }

    @Test
    fun addingTheThirteenthSlideKeepsTheZoom() = runComposeUiTest {
        val slides = List(13) { slide("s$it", steps = 4, buildMs = 600) }
        val store = DeckDocumentStore(deck().copy(slides = slides.dropLast(1)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        setKeymapContent {
            IntUiTheme {
                Box(Modifier.size(1_100.dp, 420.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, surface = TimelineSurface.Docked, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        val openedZoom = controller.viewport.dpPerMs
        runOnIdle { controller.viewport.zoomBy(2f, anchorX = 0f, surface = TimelineSurface.Docked) }
        waitForIdle()
        val zoom = controller.viewport.dpPerMs
        assertTrue(zoom > openedZoom * 1.5f, "The test must start zoomed in ($zoom vs $openedZoom)")

        // The deck file changes on disk: a slide is added at the end, and the shown slide stays.
        runOnIdle {
            store.applyExternalChange(store.document.copy(slides = slides))
            controller.refreshSnapshot(force = true)
        }
        waitForIdle()

        assertEquals(13, controller.snapshot.snapshot.slides.size)
        assertEquals(0, controller.currentPresentedSceneIndex)
        assertEquals(zoom, controller.viewport.dpPerMs, 1e-6f, "Adding a slide elsewhere changed the zoom")
    }

    @Test
    fun steppingAcrossSlidesInTheSlideScopeKeepsTheZoomAndRevealsTheNewSlide() = runComposeUiTest {
        val controller = DocumentTimelineController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        controller.syncPlayheadFromStage(controller.slideLastStep(0))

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
        val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
        assertTrue(widthPx > 0f)

        // Opening the timeline still fits the active slide.
        val openedZoom = controller.viewport.dpPerMs
        val (s0, e0) = controller.activeSlideTimeRange()!!
        controller.assertVisible(s0, widthPx, "Slide 1 start")
        controller.assertVisible(e0, widthPx, "Slide 1 end")

        // Next Build Step: onto the short slide. The zoom stays, the slide comes into view.
        runOnIdle { controller.syncPlayheadFromStage(controller.slideStart(1)) }
        waitForIdle()
        assertEquals(1, controller.currentPresentedSceneIndex)
        assertEquals(openedZoom, controller.viewport.dpPerMs, 1e-6f, "Stepping forward across a slide boundary changed the zoom")
        val (s1, e1) = controller.activeSlideTimeRange()!!
        controller.assertVisible(s1, widthPx, "Slide 2 start")
        controller.assertVisible(e1, widthPx, "Slide 2 end")
        controller.assertVisible(controller.playheadMs, widthPx, "Playhead")

        // Previous Build Step: back onto the long slide's last step.
        runOnIdle { controller.syncPlayheadFromStage(controller.slideLastStep(0)) }
        waitForIdle()
        assertEquals(0, controller.currentPresentedSceneIndex)
        assertEquals(openedZoom, controller.viewport.dpPerMs, 1e-6f, "Stepping back across a slide boundary changed the zoom")
        controller.assertVisible(controller.playheadMs, widthPx, "Playhead")

        // Fit still fits the active slide: on the short slide it zooms in well past the long one's fit.
        runOnIdle { controller.syncPlayheadFromStage(controller.slideStart(1)) }
        waitForIdle()
        runOnIdle { controller.fitCurrentScope(TimelineSurface.Docked) }
        waitForIdle()
        val shortFit = controller.viewport.dpPerMs
        assertTrue(shortFit > openedZoom * 1.5f, "Fit on the short slide must zoom in ($shortFit vs $openedZoom)")

        // From that close zoom, the long slide does not fit: the zoom stays and the playhead shows.
        runOnIdle { controller.syncPlayheadFromStage(controller.slideLastStep(2)) }
        waitForIdle()
        assertEquals(2, controller.currentPresentedSceneIndex)
        assertEquals(shortFit, controller.viewport.dpPerMs, 1e-6f, "Jumping to a wide slide changed the zoom")
        controller.assertVisible(controller.playheadMs, widthPx, "Playhead")
    }
}
