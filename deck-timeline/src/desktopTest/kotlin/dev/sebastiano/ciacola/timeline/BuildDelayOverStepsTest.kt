package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A chart that builds in over several steps has a bar on each step, and one delay for all of them. A
 * drag of a bar to an earlier time shortens that delay. The bars that are not dragged must stay.
 */
class BuildDelayOverStepsTest {

    private fun text(id: String, delayMs: Int?) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", delayMs = delayMs, durationMs = 300)),
    )

    /** `title` opens step 1. `chart` and `note` enter with it, 300 ms later. The chart goes on in steps 2 and 3. */
    private fun controller(secondStep: BeatSpec = BeatSpec()): DocumentTimelineController {
        val chart = NodeSpec(
            id = "chart",
            frame = FrameSpec(x = 0.0, y = 200.0, w = 800.0, h = 450.0),
            chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, delayMs = 300, durationMs = 300)),
        )
        val deck = DeckDocument(
            id = "chart-steps",
            title = "Chart steps",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec(), secondStep, BeatSpec()),
                    nodes = listOf(text("title", delayMs = null), chart, text("note", delayMs = 300)),
                ),
            ),
        )
        return DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
    }

    /** The bars of [nodeId], in step order. */
    private fun DocumentTimelineController.bars(nodeId: String): List<DocumentTimelineTrackRef.SlideBuildTrack> =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .filter { it.nodeId == nodeId }.sortedBy { it.beatIndex }

    private fun DocumentTimelineController.starts(nodeId: String): List<Int> = bars(nodeId).map { it.trackPlan.startMs }

    @Test
    fun `a drag of one bar of a chart leaves its bars on the other steps`() {
        val c = controller()
        val before = c.store.document
        assertEquals(listOf(300, 300, 300), c.starts("chart"))

        assertTrue(c.beginGesture("Move"))
        for (startMs in listOf(200, 0, 100)) {
            assertTrue(c.dragTrackBarStart(c.bars("chart").first(), startMs, useActiveGesture = true))
            assertEquals(listOf(startMs, 300, 300), c.starts("chart"))
        }
        c.commitActiveGesture()

        assertEquals(listOf(100, 300, 300), c.starts("chart"))
        c.store.undo()
        assertEquals(before, c.store.document, "the drag is one undo step")
    }

    @Test
    fun `a group move with one bar of a chart leaves its bars on the other steps`() {
        val c = controller()
        val grabbed = c.bars("note").single().trackId
        assertTrue(c.selectAllTracks(listOf(c.bars("chart").first().trackId, grabbed)))

        assertTrue(assertNotNull(c.groupBarEditFor(grabbed, TimelineBarEdge.Move)).apply(c, -200))

        assertEquals(listOf(100), c.starts("note"))
        assertEquals(listOf(100, 300, 300), c.starts("chart"))
    }

    @Test
    fun `a group move with every bar of a chart moves each by the same time`() {
        val c = controller(secondStep = BeatSpec(stagger = Stagger(manual = mapOf("chart" to 200))))
        assertEquals(listOf(300, 500, 300), c.starts("chart"))
        val grabbed = c.bars("note").single().trackId
        assertTrue(c.selectAllTracks(c.bars("chart").map { it.trackId } + grabbed))

        assertTrue(assertNotNull(c.groupBarEditFor(grabbed, TimelineBarEdge.Move)).apply(c, -200))

        assertEquals(listOf(100), c.starts("note"))
        assertEquals(listOf(100, 300, 100), c.starts("chart"))
    }
}
