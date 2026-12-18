package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
 * Dragging a bar edits the document on every pointer move, so the panel gets a new plan each time.
 * Only the row whose bars moved recomposes: every other row in view gets equal data and skips.
 * Before this, every row in view recomposed on every move.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineBarDragRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun rowCount(trackId: String): Int =
        counts["${StudioCompositionProbe.TimelineTrackRowContent}:$trackId"]?.get() ?: 0

    @Test
    fun `dragging a bar recomposes only the rows whose bars change`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val surface = TimelineSurface.Docked
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = surface) }
            }
        }
        waitForIdle()
        val aside = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "s1:aside" }
        // Zoomed in, so a small move is many pixels. Select the bar first, as the press does, so
        // only the moves are counted.
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = surface)
            controller.viewport.scrollHorizontallyTo(0f, surface)
            val bar = controller.snapshot.snapshot.tracks.first { it.trackId == aside.trackId }.blocks.first()
            controller.selectTrack(aside.trackId, bar.id)
        }
        waitForIdle()
        val rowsBefore = runOnIdle { controller.timelinePanelModel().rows.associateBy { it.trackId } }
        val shown = rowsBefore.keys.filter { rowCount(it) > 0 }
        assertTrue(shown.size >= 4, "the panel shows several rows: $shown")
        val before = shown.associateWith(::rowCount)

        // 80 ms to the right in small steps: the aside's Enter (200 ms) still ends before the
        // prose's (300 ms), so the build step and every later bar keep their times.
        val stepPx = runOnIdle { controller.viewport.pxPerMs(surface) * 10f }
        onNodeWithTag("ciacola-doc-track-bar-${aside.trackId}", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(DRAG_STEPS) { moveBy(Offset(stepPx, 0f)) }
            release()
        }
        waitForIdle()

        val rowsAfter = runOnIdle { controller.timelinePanelModel().rows.associateBy { it.trackId } }
        val recomposed = shown.associateWith { rowCount(it) - before.getValue(it) }
        println("Bar drag, $DRAG_STEPS moves, row recompositions: $recomposed")
        assertTrue(rowsAfter.getValue(aside.trackId) != rowsBefore.getValue(aside.trackId), "the drag moved the bar")
        for (id in shown - aside.trackId) {
            assertEquals(rowsBefore[id], rowsAfter[id], "the drag leaves row $id as it was")
            assertEquals(0, recomposed.getValue(id), "row $id shows nothing new, so it does not recompose")
        }
        // Once per move at most, plus the press and the release.
        assertTrue(recomposed.getValue(aside.trackId) in 1..DRAG_STEPS + 2, "the dragged row: $recomposed")
    }

    private companion object {
        const val DRAG_STEPS = 8
    }
}
