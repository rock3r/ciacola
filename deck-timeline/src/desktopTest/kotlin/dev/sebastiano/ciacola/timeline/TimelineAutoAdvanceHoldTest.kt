package dev.sebastiano.ciacola.timeline

import dev.bnorm.storyboard.Storyboard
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Timeline sizes each beat's hold from its `autoAdvanceMs`, the delay the deck waits when presenting. */
class TimelineAutoAdvanceHoldTest {

    private fun text(id: String, y: Double, beat: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain(id), style = "body"),
        builds = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)),
    )

    private fun deck(lastBeatAutoAdvanceMs: Int? = 0) = DeckDocument(
        id = "auto-advance",
        title = "Auto-advance",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "a",
                beats = listOf(
                    BeatSpec(autoAdvanceMs = 200),
                    BeatSpec(),
                    BeatSpec(autoAdvanceMs = lastBeatAutoAdvanceMs),
                ),
                nodes = listOf(text("a:one", 100.0, beat = 1), text("a:two", 300.0, beat = 2)),
                transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400),
            ),
            SlideSpec(
                id = "b",
                beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 200)),
                nodes = listOf(text("b:one", 100.0, beat = 1)),
            ),
        ),
    )

    private fun DeckTimelineSnapshot.hold(scene: Int, beat: Int): StateTimeSpan =
        stateSpans.single { it.isHold && it.sceneIndex == scene && it.frameIndex == beat }

    @Test
    fun autoAdvanceBeatHoldsForItsDelayAndClickBeatKeepsClickHold() {
        val doc = TimelineFixtures.controller(deck()).snapshot
        val snap = doc.snapshot

        val autoHold = snap.hold(scene = 0, beat = 0)
        assertEquals(200, autoHold.durationMs, "autoAdvanceMs = 200 rests for 200 ms")
        // Beat 1's step starts exactly when beat 0's auto-advance fires, not 1.5 s later.
        assertEquals(autoHold.startMs + 200, doc.beatHeader("a", 1)!!.startMs)

        assertEquals(CLICK_HOLD_MS, snap.hold(scene = 0, beat = 1).durationMs, "A beat without autoAdvanceMs keeps the click hold")
        assertEquals(1_500, CLICK_HOLD_MS)
    }

    @Test
    fun lastBeatAutoAdvanceSetsHoldBeforeSlideTransition() {
        val doc = TimelineFixtures.controller(deck(lastBeatAutoAdvanceMs = 250)).snapshot
        val lastHold = doc.snapshot.hold(scene = 0, beat = 2)
        assertEquals(250, lastHold.durationMs)
        assertEquals(lastHold.startMs + 250, doc.transitionHeader("a", "b")!!.startMs, "The slide transition starts when the auto-advance fires")
    }

    @Test
    fun deckEndBeatRestsLikeAClickBecauseThereIsNothingToAdvanceTo() {
        val snap = TimelineFixtures.controller(deck()).snapshot.snapshot
        assertEquals(CLICK_HOLD_MS, snap.hold(scene = 1, beat = 1).durationMs)
    }

    @Test
    fun zeroMsHoldStillScrubsAndResolvesTheBeatAtRest() {
        val doc = TimelineFixtures.controller(deck(lastBeatAutoAdvanceMs = 0)).snapshot
        val snap = doc.snapshot
        val hold = snap.hold(scene = 0, beat = 2)
        assertEquals(MIN_AUTO_ADVANCE_HOLD_MS, hold.durationMs, "A 0 ms hold keeps a one-millisecond resting point")
        assertEquals(hold.startMs + hold.durationMs, doc.transitionHeader("a", "b")!!.startMs)

        // The beat's own time lands on the beat at rest, in both directions of the mapping.
        assertEquals(hold.stateIndex to 0f, snap.stateFractionForTimeMs(hold.startMs))
        assertEquals(hold.startMs, snap.timeMsForStateFraction(hold.stateIndex, 0f))
        val location = timelinePlayheadLocation(
            snapshot = snap,
            timeMs = hold.startMs,
            activeSubLoopId = null,
            fallbackIndex = Storyboard.Index(0, 0),
            sceneBeatsCountProvider = { scene -> doc.beatHeaders.count { it.sceneIndex == scene } },
        )
        assertEquals(TimelinePlayheadLocation.Hold(scene = 0, beat = 2, beatCount = 3), location)

        // Scrubbing across the zero-length rest never divides by zero and moves forward monotonically.
        var previous = -1 to 0f
        for (t in (hold.startMs - 100)..(hold.startMs + 100)) {
            val (state, fraction) = snap.stateFractionForTimeMs(t)
            assertTrue(fraction.isFinite() && fraction in 0f..1f, "t=$t fraction=$fraction")
            assertTrue(state > previous.first || (state == previous.first && fraction >= previous.second), "t=$t went backwards")
            previous = state to fraction
        }
        // One millisecond later the slide transition is under way.
        val (afterState, _) = snap.stateFractionForTimeMs(hold.startMs + hold.durationMs)
        assertTrue(afterState > hold.stateIndex)
    }
}
