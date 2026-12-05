package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.SlideSectionBar
import dev.sebastiano.ciacola.timeline.StateTimeSpan
import dev.sebastiano.ciacola.timeline.TimelineBlockBar
import dev.sebastiano.ciacola.timeline.TimelineTrackRow
import dev.sebastiano.ciacola.timeline.TrackCategory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CaptureLoopOriginTest {

    /*
     * Three slides with one beat each. Slide 1 hold [0, 1500), change [1500, 1900), slide 2 hold
     * [1900, 3400), change [3400, 3800), slide 3 hold [3800, 5300). Loop "shared" appears on
     * slides 1 and 3 only, so its Timeline row has two separate bars.
     */
    private val snapshot = DeckTimelineSnapshot(
        totalDurationMs = 5_300,
        slides = listOf(
            SlideSectionBar(0, "s1", 0, 1_900, 0, 400, 1),
            SlideSectionBar(1, "s2", 1_500, 3_800, 400, 400, 1),
            SlideSectionBar(2, "s3", 3_400, 5_300, 400, 0, 1),
        ),
        eventBeats = emptyList(),
        tracks = listOf(
            TimelineTrackRow(
                trackId = "doc:loop:shared",
                label = "shared",
                category = TrackCategory.LoopSubComp,
                sceneIndex = null,
                blocks = listOf(loopBar(0, sceneIndex = 0, startMs = 0), loopBar(1, sceneIndex = 2, startMs = 3_400)),
            ),
        ),
        stateSpans = listOf(
            StateTimeSpan(0, 0, 0, 0, 1_500, isBoundary = false, isHold = true),
            StateTimeSpan(1, 1, -1, 1_500, 400, isBoundary = true),
            StateTimeSpan(2, 1, 0, 1_900, 1_500, isBoundary = false, isHold = true),
            StateTimeSpan(3, 2, -1, 3_400, 400, isBoundary = true),
            StateTimeSpan(4, 2, 0, 3_800, 1_500, isBoundary = false, isHold = true),
        ),
    )
    private val slides = listOf(SlideSpec(id = "s1"), SlideSpec(id = "s2"), SlideSpec(id = "s3"))
    private val timeline = CaptureTimeline(snapshot)
    private val planner = CapturePlanner(DeckDocument(id = "loops", slides = slides), slides, timeline)

    @Test
    fun `a long loop video keeps the origin of the slide on stage`() {
        val plan = planner.plan(
            CaptureRequest(
                deck = "loops",
                videos = listOf(VideoTarget(loopAt = SlideBeat("s1"), loopDurationMs = 8_000, fps = 10)),
            ),
        )
        val frames = plan.clips.single().frames
        // The loop clock runs well past the second bar, which starts at 3400 ms.
        assertTrue(frames.last().clockMs > 5_000)
        var previous = Long.MIN_VALUE
        for (frame in frames) {
            assertEquals("s1", frame.moment.slideId)
            val origin = timeline.loopOriginMs("shared", frame) ?: error("No origin")
            val elapsed = frame.clockMs - origin
            assertTrue(elapsed > previous, "Loop went from $previous ms to $elapsed ms at clock ${frame.clockMs}")
            previous = elapsed
        }
    }

    @Test
    fun `a large loop offset on a still keeps the origin of the slide on stage`() {
        val frame = planner.plan(
            CaptureRequest(deck = "loops", frames = listOf(FrameTarget(slide = "s1", loopMs = 5_000L))),
        ).stills.single().frame
        val origin = timeline.loopOriginMs("shared", frame)
        assertEquals(0L, origin)
        assertEquals(5_000L, frame.clockMs - origin!!)
        // The later slide still gets its own bar.
        assertEquals(3_400L, timeline.loopOriginMs("shared", 4_000L))
    }

    private fun loopBar(index: Int, sceneIndex: Int, startMs: Int) = TimelineBlockBar(
        id = "doc:loop:shared#$index",
        trackId = "doc:loop:shared",
        label = "shared",
        category = TrackCategory.LoopSubComp,
        sceneIndex = sceneIndex,
        triggerBeatInScene = 0,
        startMs = startMs,
        durationMs = 1_900,
    )
}
