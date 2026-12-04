package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * In Studio the Timeline playhead drives the stage. Simulations run live while it rests and show
 * the playhead's own deterministic frame while it moves.
 */
class TimelinePlayheadRestingTest {

    private val doc = DeckDocument(
        id = "playhead-resting",
        stage = StageSize(width = 640, height = 360),
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec())),
            SlideSpec(id = "b"),
        ),
    )

    private fun controller() = DocumentTimelineController(store = createLoadedTestDeckStore(doc))

    @Test
    fun `the playhead rests only in studio and while nothing moves it`() {
        val c = controller()
        assertTrue(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c))
        assertFalse(isTimelinePlayheadResting(isStudioOpen = false, timelineController = c))
        c.isPlaying = true
        assertFalse(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c), "playing")
        c.isPlaying = false
        c.isScrubbingRuler = true
        assertFalse(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c), "scrubbing")
        c.isScrubbingRuler = false
        c.isSweepingTimeline = true
        assertFalse(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c), "sweeping")
        c.isSweepingTimeline = false
        assertTrue(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c))
    }

    @Test
    fun `a session seeks only while a controlled playhead moves`() {
        var playhead: Long? = 0L
        var resting = true
        val session = RenderSession.forPresent(
            store = createLoadedTestDeckStore(doc),
            masterPlayheadMillis = { playhead },
            playheadResting = { resting },
            playheadHoldMillis = { 250L },
        )
        assertTrue(session.isPlayheadControlled)
        assertFalse(session.isPlayheadSeeking, "a resting playhead runs simulations live")
        resting = false
        assertTrue(session.isPlayheadSeeking)
        assertEquals(250L, session.playheadHoldMillis())
        // Show mode: no controlled playhead, no seeking and no playhead time.
        playhead = null
        assertFalse(session.isPlayheadSeeking)
        assertNull(session.playheadHoldMillis())
    }

    @Test
    fun `hold time counts from the start of the beat the playhead rests on`() {
        val snapshot = controller().snapshot.snapshot
        val holds = snapshot.stateSpans.filter { it.isHold }
        assertEquals(3, holds.size, "one hold per beat: ${snapshot.stateSpans}")
        for (hold in holds) {
            assertEquals(0, snapshot.holdElapsedMs(hold.startMs))
            assertEquals(300, snapshot.holdElapsedMs(hold.startMs + 300))
        }
        // In the transition after a hold, the time keeps counting from that hold.
        val last = holds[1]
        assertEquals(last.durationMs + 100, snapshot.holdElapsedMs(last.startMs + last.durationMs + 100))
    }
}
