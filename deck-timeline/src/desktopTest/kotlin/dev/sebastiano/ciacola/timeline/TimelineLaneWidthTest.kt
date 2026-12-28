package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a zoomed-in Timeline shows when something is wider than its lane, or when the lane gets narrower.
 *
 * A bar or a transition can be wider than the lane. It was only as wide as the lane, so its later
 * part was empty: no bar, no resize handle and no hit area. And a wider layer column makes the lane
 * narrower. The view kept the old width, so the end of the deck was out of reach.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineLaneWidthTest {

    private fun slide(id: String, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        title = id,
        beats = listOf(BeatSpec(), BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id:text",
                frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 100.0),
                text = TextPayload(value = RichTextValue.Plain("Slow text"), style = "body"),
                builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = LONG_MS)),
            ),
        ),
        transition = transition,
    )

    private fun deck() = DeckDocument(
        id = "wide-bars",
        title = "Wide bars",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            slide("one", TransitionSpec(type = TransitionType.Dissolve, durationMs = LONG_MS)),
            slide("two"),
        ),
    )

    /** Shows the panel at 1 dp for each ms, so [LONG_MS] is several times wider than the lane. */
    private fun ComposeUiTest.showZoomedIn(controller: DocumentTimelineController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = SURFACE) }
            }
        }
        waitForIdle()
        runOnIdle { controller.viewport.setZoomDpPerMs(1f, anchorX = 0f, surface = SURFACE) }
        waitForIdle()
        val laneMs = controller.viewport.viewportWidthDp(SURFACE)
        assertTrue(laneMs * 2 < LONG_MS, "a bar of $LONG_MS ms is much wider than the lane ($laneMs dp)")
    }

    /** Scrolls until [timeMs] is in the middle of the lane. */
    private fun ComposeUiTest.scrollTo(controller: DocumentTimelineController, timeMs: Int) {
        val viewport = controller.viewport
        runOnIdle {
            val x = viewport.xForTime(timeMs.toFloat(), SURFACE) + viewport.scrollX(SURFACE)
            viewport.scrollHorizontallyTo(x - viewport.viewportWidthPx(SURFACE) / 2f, SURFACE)
        }
        waitForIdle()
    }

    @Test
    fun `the later part of a bar that is wider than the lane is there after scrolling to it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deck())
        showZoomedIn(controller)
        val bar = controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { block ->
            (controller.snapshot.trackRefsByTrackId[block.trackId] as? DocumentTimelineTrackRef.SlideBuildTrack)?.nodeId == "one:text"
        }
        val barTag = "ciacola-doc-track-bar-${bar.trackId}"

        // Near the end of the bar, but the end itself is still out of view: the bar fills the lane.
        scrollTo(controller, bar.startMs + bar.durationMs - controller.viewport.viewportWidthDp(SURFACE).toInt())
        val shown = onNodeWithTag(barTag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(controller.viewport.viewportWidthPx(SURFACE), shown.width, 8f, "the bar fills the lane")

        scrollTo(controller, bar.startMs + bar.durationMs)
        onNodeWithTag("ciacola-doc-track-resize-${bar.trackId}", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a click on the later part of a transition that is wider than the header selects it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deck())
        showZoomedIn(controller)
        val transition = checkNotNull(controller.snapshot.transitionHeader("one", "two"))
        val lateMs = transition.startMs + transition.segmentMs - 100
        scrollTo(controller, lateMs)

        val x = controller.viewport.xForTime(lateMs.toFloat(), SURFACE)
        onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).performMouseInput { click(Offset(x, height / 4f)) }
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("one", "two"), controller.selection)
    }

    @Test
    fun `a wider layer column keeps the end of the deck in view`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = SURFACE) }
            }
        }
        waitForIdle()
        val viewport = controller.viewport
        val columnBefore = viewport.layerColumnWidthDp
        val band = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)

        onNodeWithTag("ciacola-layer-column-splitter", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(4) { moveBy(Offset(40f, 0f)) }
            release()
        }
        waitForIdle()

        assertTrue(viewport.layerColumnWidthDp > columnBefore + 100f, "the splitter made the column wider")
        val laneWidth = band.fetchSemanticsNode().size.width.toFloat()
        assertEquals(laneWidth, viewport.viewportWidthPx(SURFACE), "the view knows how wide the lane is now")
        val endX = viewport.xForTime(controller.snapshot.snapshot.totalDurationMs.toFloat(), SURFACE)
        assertTrue(endX <= laneWidth, "the end of the deck ($endX) is in the lane ($laneWidth)")
    }

    private companion object {
        val SURFACE = TimelineSurface.Docked
        const val LONG_MS = 2_400
    }
}
