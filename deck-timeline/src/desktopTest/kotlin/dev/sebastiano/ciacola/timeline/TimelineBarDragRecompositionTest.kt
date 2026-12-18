package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.ExperimentalTestApi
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
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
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

    /**
     * The common case on a real slide: the bar of an early build is dragged later, so the builds of
     * every later step start later too. Their rows show the same labels, colours and selection, and
     * their bars move in the layout phase only, so they do not recompose. They still end up where
     * the new plan puts them.
     */
    @Test
    fun `dragging a bar that shifts later builds recomposes no other row`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(stepsDeck())
        val surface = TimelineSurface.Docked
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = surface) }
            }
        }
        waitForIdle()
        val first = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "first" }
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.15f, anchorX = 0f, surface = surface)
            controller.viewport.scrollHorizontallyTo(0f, surface)
            val bar = controller.snapshot.snapshot.tracks.first { it.trackId == first.trackId }.blocks.first()
            controller.selectTrack(first.trackId, bar.id)
        }
        waitForIdle()
        val rowsBefore = runOnIdle { controller.timelinePanelModel().rows.associateBy { it.trackId } }
        val shown = rowsBefore.keys.filter { rowCount(it) > 0 }
        val others = shown - first.trackId
        assertTrue(others.size >= 2, "the panel shows the later builds' rows: $shown")
        val barLeftBefore = others.associateWith { barLeft(it) }
        val before = shown.associateWith(::rowCount)
        val itemsBefore = counts[StudioCompositionProbe.TimelineTrackListItem]?.get() ?: 0

        val stepPx = runOnIdle { controller.viewport.pxPerMs(surface) * 25f }
        onNodeWithTag("ciacola-doc-track-bar-${first.trackId}", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(DRAG_STEPS) { moveBy(Offset(stepPx, 0f)) }
            release()
        }
        waitForIdle()

        val rowsAfter = runOnIdle { controller.timelinePanelModel().rows.associateBy { it.trackId } }
        val recomposed = shown.associateWith { rowCount(it) - before.getValue(it) }
        val items = (counts[StudioCompositionProbe.TimelineTrackListItem]?.get() ?: 0) - itemsBefore
        println("Shifting bar drag, $DRAG_STEPS moves, row recompositions: $recomposed, list items: $items")
        val pxPerMs = runOnIdle { controller.viewport.pxPerMs(surface) }
        for (id in others) {
            val startBefore = rowsBefore.getValue(id).blocks.first().startMs
            val startAfter = rowsAfter.getValue(id).blocks.first().startMs
            assertTrue(startAfter > startBefore, "the drag moves the later build $id ($startBefore -> $startAfter ms)")
            val moved = barLeft(id) - barLeftBefore.getValue(id)
            val expected = (startAfter - startBefore) * pxPerMs
            assertTrue(abs(moved - expected) <= 1.5f, "bar $id moved $moved px on screen, the plan says $expected px")
            assertEquals(0, recomposed.getValue(id), "row $id only moves its bar, so it does not recompose")
        }
        assertTrue(items < DRAG_STEPS, "the list items do not recompose on each move: $items")
    }

    /**
     * The same drag also moves the later build steps, so the header band draws their ticks at new
     * places, and the deck gets longer. The panel root, the header band and the transport bar read
     * those times only when they lay out, draw or handle an event, so they do not recompose on each
     * move. The ticks still end up where the new plan puts them.
     */
    @Test
    fun `dragging a bar that shifts later build steps does not recompose the panel chrome`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(stepsDeck())
        val surface = TimelineSurface.Docked
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, surface = surface) }
            }
        }
        waitForIdle()
        val first = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "first" }
        runOnIdle {
            controller.viewport.setZoomDpPerMs(0.08f, anchorX = 0f, surface = surface)
            controller.viewport.scrollHorizontallyTo(0f, surface)
            val bar = controller.snapshot.snapshot.tracks.first { it.trackId == first.trackId }.blocks.first()
            controller.selectTrack(first.trackId, bar.id)
        }
        waitForIdle()
        fun beatStart(beatIndex: Int): Int =
            controller.snapshot.beatHeaders.first { it.slideId == "steps" && it.beatIndex == beatIndex }.startMs
        val laterBeats = listOf(2, 3)
        println("DEBUG tags: " + onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.TestTag), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] }.filter { "header" in it })
        println("DEBUG beats: " + controller.snapshot.beatHeaders.map { "${it.slideId}:${it.beatIndex}@${it.startMs}" })
        val startsBefore = runOnIdle { laterBeats.associateWith(::beatStart) }
        val totalBefore = runOnIdle { controller.snapshot.snapshot.totalDurationMs }
        val tickLeftBefore = laterBeats.associateWith { tickLeft(it) }
        val chrome = listOf(
            StudioCompositionProbe.TimelinePanelRoot,
            StudioCompositionProbe.TimelineHeaderBand,
            StudioCompositionProbe.TimelineTransportBar,
        )
        val stepPx = runOnIdle { controller.viewport.pxPerMs(surface) * 50f }
        val bar = onNodeWithTag("ciacola-doc-track-bar-${first.trackId}", useUnmergedTree = true)
        // The press focuses the panel, and the first move starts the drag (the drag cursor, the
        // gesture flag, the step's first hand-placed delay): those may recompose once each. Only the
        // moves after that are counted.
        bar.performMouseInput {
            moveTo(center)
            press()
            moveBy(Offset(stepPx, 0f))
        }
        waitForIdle()
        val before = chrome.associateWith { counts[it]?.get() ?: 0 }
        repeat(DRAG_STEPS) {
            bar.performMouseInput { moveBy(Offset(stepPx, 0f)) }
            waitForIdle()
        }
        val recomposed = chrome.associateWith { (counts[it]?.get() ?: 0) - before.getValue(it) }
        bar.performMouseInput { release() }
        waitForIdle()
        println("Shifting bar drag, $DRAG_STEPS moves, chrome recompositions: $recomposed")
        assertTrue(runOnIdle { controller.snapshot.snapshot.totalDurationMs } > totalBefore, "the drag makes the deck longer")
        val pxPerMs = runOnIdle { controller.viewport.pxPerMs(surface) }
        for (beat in laterBeats) {
            val startBefore = startsBefore.getValue(beat)
            val startAfter = runOnIdle { beatStart(beat) }
            assertTrue(startAfter > startBefore, "the drag moves build step $beat ($startBefore -> $startAfter ms)")
            val moved = tickLeft(beat) - tickLeftBefore.getValue(beat)
            val expected = (startAfter - startBefore) * pxPerMs
            assertTrue(abs(moved - expected) <= 1.5f, "tick $beat moved $moved px on screen, the plan says $expected px")
        }
        for (scope in chrome) {
            assertEquals(0, recomposed.getValue(scope), "$scope does not recompose on each move: $recomposed")
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.tickLeft(beatIndex: Int): Float =
        onNodeWithTag("ciacola-header-beat-steps-$beatIndex", useUnmergedTree = true).fetchSemanticsNode()
            .layoutInfo.coordinates.positionInRoot().x

    private fun androidx.compose.ui.test.ComposeUiTest.barLeft(trackId: String): Float =
        onNodeWithTag("ciacola-doc-track-bar-$trackId", useUnmergedTree = true).fetchSemanticsNode()
            .layoutInfo.coordinates.positionInRoot().x

    private companion object {
        const val DRAG_STEPS = 8

        private fun text(id: String, y: Double, beat: Int) = NodeSpec(
            id = id,
            frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 100.0),
            text = TextPayload(value = RichTextValue.Plain("Line $id"), style = "body"),
            builds = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)),
        )

        /** One slide whose three builds each open their own step, one after the other. */
        fun stepsDeck(): DeckDocument = DeckDocument(
            id = "timeline-steps",
            title = "Steps",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "steps",
                    title = "Steps",
                    beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(), BeatSpec()),
                    nodes = listOf(text("first", 100.0, beat = 1), text("second", 300.0, beat = 2), text("third", 500.0, beat = 3)),
                ),
            ),
        )
    }
}
