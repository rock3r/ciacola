package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming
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
    fun `ambient loops run live while the playhead rests and follow it while it moves`() {
        val c = controller()
        assertTrue(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = c), "resting")
        c.isPlaying = true
        assertFalse(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = c), "playing")
        c.previewLoopsLive = true
        assertTrue(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = c), "playing past the slide's end")
        c.previewLoopsLive = false
        c.isPlaying = false
        c.isScrubbingRuler = true
        assertFalse(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = c), "scrubbing")
        c.isScrubbingRuler = false
        c.isSweepingTimeline = true
        assertFalse(isLiveLoopPreviewActive(isStudioOpen = true, timelineController = c), "sweeping")
        c.isSweepingTimeline = false
        // Show mode never uses the Studio preview: its loops always run on the free clock.
        assertFalse(isLiveLoopPreviewActive(isStudioOpen = false, timelineController = c))
    }

    @Test
    fun `an explicit seek moves the playhead until the stage has applied it`() {
        val c = controller()
        // Home, End and header clicks call seekToMs; the stage sync marks the seek in flight.
        c.onPlayheadChanged = { c.isTimelineSeekInFlight = true }
        c.seekToMs(0)
        assertFalse(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c), "seek in flight")
        c.isTimelineSeekInFlight = false
        assertTrue(isTimelinePlayheadResting(isStudioOpen = true, timelineController = c))
    }

    @Test
    fun `a session seeks only while a controlled playhead moves`() {
        var playhead: Long? = 0L
        var resting = true
        val timing = PlayheadSlideTiming(slideMs = 250.0, segmentStartsMs = listOf(0.0), restEntriesMs = listOf(0.0))
        val session = RenderSession.forPresent(
            store = createLoadedTestDeckStore(doc),
            masterPlayheadMillis = { playhead },
            playheadResting = { resting },
            playheadSlideTiming = { slideId -> if (slideId == "a") timing else null },
        )
        assertTrue(session.isPlayheadControlled)
        assertFalse(session.isPlayheadSeeking, "a resting playhead runs simulations live")
        resting = false
        assertTrue(session.isPlayheadSeeking)
        assertEquals(timing, session.playheadSlideTiming("a"))
        assertNull(session.playheadSlideTiming("b"))
        // Show mode: no controlled playhead, no seeking and no playhead time.
        playhead = null
        assertFalse(session.isPlayheadSeeking)
        assertNull(session.playheadSlideTiming("a"))
    }

    @Test
    fun `an open loop timeline holds only its own loop and only in studio`() {
        val specimens = deckSpecimens {
            specimen("demo.loops", label = "Loops") {
                loop(name = "open", label = "Open", periodMs = 2_000L)
                loop(name = "other", label = "Other", periodMs = 2_000L)
                content {}
            }
        }
        val node = NodeSpec(id = "loops", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload(ref = "demo.loops"))
        val store = createLoadedTestDeckStore(doc.copy(slides = listOf(doc.slides.first().copy(nodes = listOf(node)))))
        val c = DocumentTimelineController(store = store, specimens = specimens)
        var studioOpen = true
        var clock = 700L
        // Wired as in the main window.
        val session = RenderSession.forPresent(
            store = store,
            freeClockMillis = { clock },
            masterPlayheadMillis = {
                if (!studioOpen || isLiveLoopPreviewActive(studioOpen, c)) null else c.playheadMs.toLong()
            },
            playheadResting = { isTimelinePlayheadResting(studioOpen, c) },
            subCompositionScrubMillis = { loopTimelineScrubMillis(studioOpen, c, it) },
            loopActivationOriginMillis = { _, _ -> 0L },
        )
        c.enterLoopSubComp("demo.loops/open")
        c.scrubLoopSubComp(300)
        assertEquals("demo.loops/open", c.activeSubCompLoopId, "precondition: the loop timeline is open")
        assertEquals(300L, session.loopMillis("demo.loops/open", 2_000L))
        assertEquals(700L, session.loopMillis("demo.loops/other", 2_000L), "another loop plays as usual")
        assertEquals(0L, session.heldRestMillis(DocSegment.Rest("a", 0)))
        clock = 900L
        assertEquals(200L, session.heldRestMillis(DocSegment.Rest("a", 0)), "repeating animations play")
        assertFalse(session.isPlayheadSeeking, "simulations run live")

        // Play in the loop timeline moves only the open loop.
        c.isPlaying = true
        assertEquals(300L, session.loopMillis("demo.loops/open", 2_000L))
        assertEquals(900L, session.loopMillis("demo.loops/other", 2_000L), "another loop plays while the open one plays")
        assertFalse(session.isPlayheadSeeking, "simulations run live while the open loop plays")
        c.isPlaying = false

        // Present and Review: the loop timeline is still open, but nobody sees it.
        studioOpen = false
        assertEquals(900L, session.loopMillis("demo.loops/open", 2_000L))
        assertEquals(200L, session.heldRestMillis(DocSegment.Rest("a", 0)), "repeating animations play too")
    }

    @Test
    fun `slide timing follows the timeline from the slide's first beat`() {
        val timeline = controller().snapshot
        val spans = timeline.snapshot.stateSpans
        val holdsA = spans.filter { it.isHold && it.sceneIndex == 0 }
        assertEquals(2, holdsA.size, "one hold per beat of slide a: $spans")
        val origin = timeline.beatHeader("a", 0)!!.startMs
        val step = spans.firstOrNull { !it.isHold && it.sceneIndex == 0 && it.frameIndex == 0 }

        val atHold1 = timeline.playheadSlideTiming("a", holdsA[1].startMs + 300)!!
        assertEquals((holdsA[1].startMs + 300 - origin).toDouble(), atHold1.slideMs)
        assertEquals(listOf((holdsA[0].startMs - origin).toDouble(), (holdsA[1].startMs - origin).toDouble()), atHold1.restEntriesMs)
        // Beat 1's builds fire where the step into it starts (or, with no step, where its hold starts).
        val beat1Start = (step?.startMs ?: holdsA[1].startMs) - origin
        assertEquals(listOf(0.0, beat1Start.toDouble()), atHold1.segmentStartsMs)

        // Slide b's time counts from its own first beat.
        val originB = timeline.beatHeader("b", 0)!!.startMs
        assertEquals(0.0, timeline.playheadSlideTiming("b", originB)!!.slideMs)
        assertNull(timeline.playheadSlideTiming("missing", 0))
    }
}
