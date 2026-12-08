package dev.sebastiano.ciacola.timeline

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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A bar that starts later than its trigger shows a dotted line from the trigger (the click, the
 * slide's arrival, or the end of the animation it follows) to its start; a bar without a delay
 * shows none. The tooltip states the wait.
 */
class TimelineDelayLineTest {

    @Test
    fun theDotsRunEvenlyFromTheTriggerToTheBarStart() {
        val line = assertNotNull(timelineDelayLine(anchorPx = 100f, barLeftPx = 200f, dotRadiusPx = 2f, spacingPx = 8f))
        assertEquals(100f, line.startPx)
        assertEquals(200f, line.endPx)
        assertEquals(102f, line.dotCentersPx.first(), 0.01f)
        assertEquals(198f, line.dotCentersPx.last(), 0.01f)
        val steps = line.dotCentersPx.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { abs(it - steps.first()) < 0.01f && it >= 8f }, "evenly spaced, at least the spacing apart: $steps")
        // A joint dot at the trigger pushes the first dot right, the line still ends at the bar.
        val chained = assertNotNull(timelineDelayLine(100f, 200f, 2f, 8f, leadInPx = 6f))
        assertEquals(108f, chained.dotCentersPx.first(), 0.01f)
        assertEquals(198f, chained.dotCentersPx.last(), 0.01f)
    }

    @Test
    fun noDelayDrawsNoLine() {
        assertNull(timelineDelayLine(anchorPx = 100f, barLeftPx = 100f, dotRadiusPx = 2f, spacingPx = 8f))
        assertNull(timelineDelayLine(anchorPx = 100f, barLeftPx = 90f, dotRadiusPx = 2f, spacingPx = 8f))
    }

    /** Step 1 plays a (on click, 1.2 s delay), b (with previous, 500 ms) and c (after b, 300 ms); d starts with the click. */
    private fun deck() = DeckDocument(
        id = "delays",
        title = "Delays",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    node("a", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 1200)),
                    node("b", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 500, id = "in")),
                    node("c", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, delayMs = 300, after = "b#in")),
                    node("d", Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)),
                ),
            ),
        ),
    )

    private fun node(id: String, build: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = listOf(build),
    )

    private fun bars(): Map<String, TimelineBlockBar> {
        val c = DocumentTimelineController(store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        val refs = c.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        val blocks = c.snapshot.snapshot.tracks.flatMap { it.blocks }
        return refs.associate { ref -> ref.nodeId to blocks.single { it.trackId == ref.trackId } }
    }

    @Test
    fun eachStartTypeAnchorsItsLineAtItsTrigger() {
        val bars = bars()
        val click = bars.getValue("a")
        val stepStart = click.startMs - 1200
        assertEquals(stepStart, click.leadAnchorMs, "on click: from the click")
        assertEquals(TimelineStartTrigger.Click, click.startTrigger)
        assertEquals("Starts 1.2s after the click", click.startTrigger.describe(click.startMs - click.leadAnchorMs!!))

        val with = bars.getValue("b")
        assertEquals(stepStart, with.leadAnchorMs, "with previous: from the click it shares with the build before it")
        assertEquals(stepStart + 500, with.startMs)
        assertEquals("Starts 500ms after the click", with.startTrigger.describe(with.startMs - with.leadAnchorMs!!))

        val after = bars.getValue("c")
        assertEquals(with.startMs + with.durationMs, after.leadAnchorMs, "after previous: from the end of the bar it follows")
        assertEquals(after.leadAnchorMs!! + 300, after.startMs)
        assertEquals(TimelineStartTrigger.PreviousEnd, after.startTrigger)
        assertEquals("Starts 300ms after the animation before it ends", after.startTrigger.describe(300))

        val none = bars.getValue("d")
        assertNull(none.leadAnchorMs, "no delay, no line")
        assertEquals("Starts with the click", none.startTrigger.describe(0))
    }
}
