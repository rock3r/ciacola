package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The track rows and the header band read the scroll, the zoom and the hover springs in the layout
 * and draw phases, so scrolling, zooming and sweeping the pointer over them recompose nothing that
 * does not change what they show (#226).
 */
@OptIn(ExperimentalTestApi::class)
class TimelineLaneAndHeaderRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val scopes = listOf(
        StudioCompositionProbe.TimelinePanelRoot,
        StudioCompositionProbe.TimelineTrackListItem,
        StudioCompositionProbe.TimelineTrackRowContent,
        StudioCompositionProbe.TimelineHeaderBand,
    )

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun ComposeUiTest.recompositionsDuring(times: Int, step: (Int) -> Unit): Map<String, Int> {
        waitForIdle()
        val before = scopes.associateWith { counts[it]?.get() ?: 0 }
        repeat(times) { i ->
            step(i)
            waitForIdle()
        }
        return before.mapValues { (scope, start) -> (counts[scope]?.get() ?: 0) - start }
    }

    @Test
    fun `scrolling, zooming and hovering do not recompose the track rows or the header band`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val surface = TimelineSurface.Docked
        val viewport = controller.viewport
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = surface) }
            }
        }
        waitForIdle()
        // Zoomed in, so the deck is wider than the panel and there is room to scroll.
        runOnIdle { viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = surface) }
        waitForIdle()
        assertTrue(viewport.maxScrollX(surface) > SCROLL_STEPS * SCROLL_STEP_PX, "the zoomed fixture deck can scroll")
        val rows = counts[StudioCompositionProbe.TimelineTrackRowContent]?.get() ?: 0
        assertTrue(rows > 0, "the panel shows track rows")

        val scroll = recompositionsDuring(SCROLL_STEPS) {
            runOnIdle { viewport.userScrollHorizontallyBy(SCROLL_STEP_PX, surface) }
        }
        val zoom = recompositionsDuring(ZOOM_STEPS) { i ->
            runOnIdle { viewport.zoomBy(if (i % 2 == 0) 1.08f else 0.95f, anchorX = 300f, surface = surface) }
        }
        // Back to the start of the deck, so the sweeps cross the bars and the seams of the first slides.
        runOnIdle { viewport.scrollHorizontallyTo(0f, surface) }
        val list = onNodeWithTag("ciacola-doc-timeline-track-list")
        val listHeight = list.fetchSemanticsNode().size.height.toFloat()
        val laneX = with(density) { (viewport.layerColumnWidthDp.dp + 120.dp).toPx() }
        val rowHover = recompositionsDuring(HOVER_STEPS) { i ->
            list.performMouseInput { moveTo(Offset(laneX, listHeight * (i + 0.5f) / HOVER_STEPS)) }
        }
        list.performMouseInput { moveTo(Offset(laneX, -40f)) }
        // The whole deck in view, then the pointer onto each seam (its `+` or its pill springs open)
        // and off it again (the spring closes).
        runOnIdle { viewport.zoomToFit(surface) }
        val seams = listOf("ciacola-header-transition-s001-s002", "ciacola-header-transition-s002-s003")
        val band = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
        val headerHover = recompositionsDuring(HOVER_STEPS) { i ->
            if (i % 2 == 0) {
                onNodeWithTag(seams[(i / 2) % seams.size], useUnmergedTree = true).performMouseInput { moveTo(center) }
            } else {
                band.performMouseInput { moveTo(Offset(4f, height / 4f)) }
            }
        }

        println("#226 timeline lane and header recompositions:")
        println("  $SCROLL_STEPS scroll steps: $scroll")
        println("  $ZOOM_STEPS zoom steps: $zoom")
        println("  $HOVER_STEPS pointer steps down the track rows: $rowHover")
        println("  $HOVER_STEPS pointer steps on and off the header seams: $headerHover")

        for ((name, counts) in listOf("scroll" to scroll, "zoom" to zoom, "row hover" to rowHover, "seam hover" to headerHover)) {
            assertEquals(0, counts.getValue(StudioCompositionProbe.TimelinePanelRoot), "panel root, $name")
            assertEquals(0, counts.getValue(StudioCompositionProbe.TimelineTrackListItem), "track list items, $name")
            // Before #226 each step recomposed every row in view: 7 rows, so 140 for the scroll and the zoom.
            assertEquals(0, counts.getValue(StudioCompositionProbe.TimelineTrackRowContent), "track rows, $name")
        }
        assertEquals(0, rowHover.getValue(StudioCompositionProbe.TimelineHeaderBand), "header band, row hover")
        // The band recomposes only when a tick or a seam comes into view or leaves it, not on every
        // scroll or zoom step (TimelinePlaybackRecompositionTest counts those changes exactly).
        assertTrue(scroll.getValue(StudioCompositionProbe.TimelineHeaderBand) < SCROLL_STEPS, "header band, scroll")
        assertTrue(zoom.getValue(StudioCompositionProbe.TimelineHeaderBand) < ZOOM_STEPS, "header band, zoom")
        // Only the hovered seam changing recomposes the band, never a spring frame: it was 580 before #226.
        assertTrue(headerHover.getValue(StudioCompositionProbe.TimelineHeaderBand) <= HOVER_STEPS, "header band, seam hover")
    }

    private companion object {
        const val SCROLL_STEPS = 20
        const val SCROLL_STEP_PX = 12f
        const val ZOOM_STEPS = 20
        const val HOVER_STEPS = 40
    }
}
