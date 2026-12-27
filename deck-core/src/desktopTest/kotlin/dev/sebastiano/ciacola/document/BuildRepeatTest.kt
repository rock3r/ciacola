package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.theme.REDUCED_MOTION_FADE_DURATION_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `repeat` and `autoReverse` on emphasis builds: JSON, validation, planning and pass folding. */
class BuildRepeatTest {

    private fun doc(vararg builds: Build, text: String = "one two three") = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "repeat-deck",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(0.0, 0.0, 800.0, 200.0),
                        text = TextPayload(value = RichTextValue.Plain(text)),
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    private fun pulse(
        repeat: BuildRepeat? = null,
        autoReverse: Boolean = false,
        by: DeliveryBy = DeliveryBy.Whole,
        stagger: Stagger? = null,
    ) = Build.Emphasis(
        beat = 1,
        effect = "pulse",
        durationMs = 600,
        by = by,
        stagger = stagger,
        repeat = repeat,
        autoReverse = autoReverse,
    )

    private fun track(build: Build, reducedMotion: Boolean = false): TrackPlan =
        SegmentPlanner.planSegment(doc(build), "s0", beat = 1, reducedMotion = reducedMotion).tracks.single { it.nodeId == "t" }

    @Test
    fun `repeat and autoReverse round-trip canonically and defaults are omitted`() {
        for (repeat in listOf(BuildRepeat.Count(3), BuildRepeat.Loop)) {
            val d = doc(pulse(repeat = repeat, autoReverse = true))
            val printed = CanonicalJson.print(d)
            assertTrue("\"autoReverse\": true" in printed, printed)
            val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed))
            assertEquals(d, decoded.document)
            assertEquals(printed, CanonicalJson.print(decoded.document))
        }
        assertTrue("\"repeat\": \"loop\"" in CanonicalJson.print(doc(pulse(repeat = BuildRepeat.Loop))))
        assertTrue("\"repeat\": 3" in CanonicalJson.print(doc(pulse(repeat = BuildRepeat.Count(3)))))
        val plain = CanonicalJson.print(doc(pulse()))
        assertTrue("\"repeat\":" !in plain && "\"autoReverse\"" !in plain, plain)
    }

    @Test
    fun `invalid repeat values fail to load or lint`() {
        val valid = CanonicalJson.print(doc(pulse(repeat = BuildRepeat.Count(2))))
        for (bad in listOf("\"forever\"", "1.5", "true")) {
            val broken = valid.replace("\"repeat\": 2", "\"repeat\": $bad")
            assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(broken), bad)
        }
        // Only emphasis builds take the fields.
        val onEnter = valid.replace("\"kind\": \"emphasis\"", "\"kind\": \"enter\"")
        assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(onEnter))

        for (times in listOf(0, -2)) {
            val issues = DeckDocumentCodec.validate(doc(pulse(repeat = BuildRepeat.Count(times))))
            assertTrue(issues.any { it.code == "BUILD_REPEAT_INVALID" && it.severity == IssueSeverity.LintError }, "$issues")
        }
        assertTrue(DeckDocumentCodec.validate(doc(pulse(repeat = BuildRepeat.Count(4), autoReverse = true))).none { it.code.startsWith("BUILD_") })
    }

    @Test
    fun `a loop followed by builds on the same node and beat warns`() {
        val later = Build.Emphasis(beat = 1, effect = "spin")
        val issues = DeckDocumentCodec.validate(doc(pulse(repeat = BuildRepeat.Loop), later))
        assertTrue(issues.any { it.code == "BUILD_LOOP_NOT_LAST" && it.severity == IssueSeverity.LintWarning }, "$issues")
        // Playback and particle commands do not wait for the builds of the step, so the loop does not hold them up.
        val clip = Build.Playback(beat = 1, action = PlaybackAction.Play)
        assertTrue(DeckDocumentCodec.validate(doc(pulse(repeat = BuildRepeat.Loop), clip)).none { it.code == "BUILD_LOOP_NOT_LAST" })
        val otherBeat = Build.Emphasis(beat = 0, effect = "spin")
        assertTrue(DeckDocumentCodec.validate(doc(otherBeat, pulse(repeat = BuildRepeat.Loop))).none { it.code == "BUILD_LOOP_NOT_LAST" })
    }

    @Test
    fun `counts multiply the track and autoReverse doubles each iteration`() {
        assertEquals(600, track(pulse()).durationMs)
        assertNull(track(pulse(repeat = BuildRepeat.Count(1))).repeat)
        assertEquals(1800, track(pulse(repeat = BuildRepeat.Count(3))).durationMs)
        assertEquals(1200, track(pulse(autoReverse = true)).durationMs)
        assertEquals(2400, track(pulse(repeat = BuildRepeat.Count(2), autoReverse = true)).durationMs)
        val rep = track(pulse(repeat = BuildRepeat.Count(2), autoReverse = true)).repeat!!
        assertEquals(TrackRepeat(passMs = 600, passes = 4, autoReverse = true, loops = false), rep)
    }

    @Test
    fun `a loop counts as one iteration for the beat`() {
        val loop = track(pulse(repeat = BuildRepeat.Loop))
        assertEquals(600, loop.durationMs)
        assertTrue(loop.repeat!!.loops)
        assertEquals(1200, track(pulse(repeat = BuildRepeat.Loop, autoReverse = true)).durationMs)
        val plan = SegmentPlanner.planSegment(doc(pulse(repeat = BuildRepeat.Loop)), "s0", beat = 1)
        assertEquals(600, plan.segmentMs)
    }

    @Test
    fun `pieces repeat independently after their stagger offset`() {
        val stagger = Stagger(ms = 100)
        val counted = track(pulse(repeat = BuildRepeat.Count(2), by = DeliveryBy.Word, stagger = stagger))
        val slots = counted.pieces!!.slots
        assertEquals(listOf(0, 100, 200), slots.map { it.startMs })
        assertTrue(slots.all { it.durationMs == 1200 })
        assertEquals(200 + 1200, counted.durationMs)

        val loop = track(pulse(repeat = BuildRepeat.Loop, by = DeliveryBy.Word, stagger = stagger))
        assertEquals(200 + 600, loop.durationMs)
        assertTrue(loop.pieces!!.slots.all { it.durationMs == 600 })
        val horizon = loop.loopPieces!!.slots
        assertEquals(listOf(0, 100, 200), horizon.map { it.startMs })
        assertTrue(horizon.all { it.durationMs >= BuildRepeatTiming.LOOP_HORIZON_MS })
    }

    @Test
    fun `reduced motion plays a single pass`() {
        for (build in listOf(pulse(repeat = BuildRepeat.Count(5), autoReverse = true), pulse(repeat = BuildRepeat.Loop))) {
            val t = track(build, reducedMotion = true)
            assertEquals(REDUCED_MOTION_FADE_DURATION_MS, t.durationMs)
            assertNull(t.repeat)
        }
    }

    @Test
    fun `passes fold forward and mirror back`() {
        val forward = TrackRepeat(passMs = 100, passes = 3, autoReverse = false, loops = false)
        assertEquals(0f, BuildRepeatTiming.progress(0f, forward))
        assertEquals(0.5f, BuildRepeatTiming.progress(50f, forward), 1e-4f)
        assertEquals(0.25f, BuildRepeatTiming.progress(125f, forward), 1e-4f)
        assertEquals(1f, BuildRepeatTiming.progress(300f, forward))
        assertEquals(1f, BuildRepeatTiming.progress(10_000f, forward))

        val reverse = TrackRepeat(passMs = 100, passes = 4, autoReverse = true, loops = false)
        assertEquals(0.25f, BuildRepeatTiming.progress(25f, reverse), 1e-4f)
        assertEquals(0.75f, BuildRepeatTiming.progress(125f, reverse), 1e-4f)
        assertEquals(0.25f, BuildRepeatTiming.progress(225f, reverse), 1e-4f)
        // After a reverse half the build lands back at the start.
        assertEquals(0f, BuildRepeatTiming.progress(400f, reverse))
        assertEquals(0f, BuildRepeatTiming.progress(5_000f, reverse))

        assertEquals(0.75f, BuildRepeatTiming.fold(0.3125f, 4, autoReverse = true), 1e-4f)
        assertEquals(0f, BuildRepeatTiming.fold(1f, 4, autoReverse = true))
        assertEquals(1f, BuildRepeatTiming.fold(1f, 3, autoReverse = false))
    }

    @Test
    fun `a loop keeps folding for an hour and is exact late in the loop`() {
        val loop = TrackRepeat(passMs = 600, passes = 2, autoReverse = true, loops = true)
        assertTrue(loop.renderPasses % 2 == 0 && loop.renderPasses * 600 >= BuildRepeatTiming.LOOP_HORIZON_MS)
        // 50 minutes in: an even pass, 150 ms into it.
        val late = 50 * 60_000f + 150f
        assertEquals(0.25f, BuildRepeatTiming.progress(late, loop), 1e-3f)
        assertEquals(BuildRepeatTiming.progress(late, loop), BuildRepeatTiming.progress(late, loop))
        assertEquals(0f, BuildRepeatTiming.progress(BuildRepeatTiming.LOOP_HORIZON_MS + 10_000f, loop))
    }

    @Test
    fun `held rests count from their first frame and only where loops may play`() {
        val d = doc(pulse(repeat = BuildRepeat.Loop))
        val rest = DocSegment.Rest("s0", 1)
        fun run(): List<Long?> {
            val video = RenderSession.forVideo(d)
            return listOf(
                video.heldRestMillis(DocSegment.Beat("s0", 0), emittedFrameIndex = 10, exportFps = 60),
                video.heldRestMillis(rest, emittedFrameIndex = 30, exportFps = 60),
                video.heldRestMillis(rest, emittedFrameIndex = 45, exportFps = 60),
                // A measurement pass has no frame index and shows the settled frame.
                video.heldRestMillis(rest, emittedFrameIndex = null, exportFps = 60),
                // Leaving the rest and coming back starts the count again.
                video.heldRestMillis(DocSegment.Beat("s0", 0), emittedFrameIndex = 50, exportFps = 60),
                video.heldRestMillis(rest, emittedFrameIndex = 90, exportFps = 60),
                video.heldRestMillis(rest, emittedFrameIndex = 96, exportFps = 60),
            )
        }
        val frames = run()
        assertEquals(listOf(null, 0L, 250L, null, null, 0L, 100L), frames)
        assertEquals(frames, run(), "every export plays the same frames")

        assertNull(RenderSession.forStill(d).heldRestMillis(rest, emittedFrameIndex = 30, exportFps = 60))
        val preview = RenderSession.forVideo(d).also { it.playsHeldLoops = false }
        assertNull(preview.heldRestMillis(rest, emittedFrameIndex = 30, exportFps = 60))
    }

    @Test
    fun `the transition that leaves a held slide goes on with its count`() {
        val d = doc(pulse(repeat = BuildRepeat.Loop))
        val rest = DocSegment.Rest("s0", 1)
        val leave = DocSegment.Cross("s0", "s1")
        fun RenderSession.at(segment: DocSegment, frame: Long) = heldRestMillis(segment, emittedFrameIndex = frame, exportFps = 50)

        val video = RenderSession.forVideo(d)
        assertNull(video.at(leave, 5), "nothing was held before")
        assertEquals(0L, video.at(rest, 10))
        assertEquals(true, video.holdsRest("s0", 1))
        // The count depends only on the frame, in any order.
        assertEquals(listOf(500L, 300L, 400L), listOf(35L, 25L, 30L).map { video.at(leave, it) })
        assertEquals(600L, video.at(rest, 40), "turning back goes on too")

        assertNull(video.at(DocSegment.Cross("s1", "s2"), 41), "another slide leaves")
        assertNull(video.at(leave, 42))

        video.at(rest, 50)
        video.releaseHeldRest(DocSegment.Rest("s1", 0))
        assertNull(video.at(leave, 60), "the next slide was held since")

        val capture = RenderSession.forVideo(d, playheadSlideTiming = { null })
        capture.at(rest, 10)
        assertNull(capture.at(leave, 20), "a capture shows a transition as scrubbing does")
    }
}
