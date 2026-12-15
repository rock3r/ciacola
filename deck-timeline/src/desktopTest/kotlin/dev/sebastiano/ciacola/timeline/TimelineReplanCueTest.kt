package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which build steps the re-plan cue highlights after Add Build Step, Undo or Redo (#514). */
class TimelineReplanCueTest {

    private fun beat(slide: String, scene: Int, index: Int, startMs: Int, lengthMs: Int, notes: String? = null) =
        DocumentBeatHeaderInfo(
            slideId = slide,
            sceneIndex = scene,
            beatIndex = index,
            startMs = startMs,
            segmentMs = lengthMs,
            beatSpec = BeatSpec(notes = notes),
            participatingNodeIds = emptyList(),
        )

    /** Slide `a` with two 1 s steps, then slide `b` with one step. */
    private val plan = listOf(
        beat("a", 0, 0, 0, 1_000),
        beat("a", 0, 1, 1_000, 1_000),
        beat("b", 1, 0, 2_500, 1_000),
    )

    @Test
    fun `a new step at the end of a slide is cued, and the slide it pushed right is not`() {
        val after = listOf(
            beat("a", 0, 0, 0, 1_000),
            beat("a", 0, 1, 1_000, 1_000),
            beat("a", 0, 2, 2_000, 800),
            beat("b", 1, 0, 3_300, 1_000),
        )
        assertEquals(listOf(TimelineCueSpan(2_000, 2_800)), timelineReplanCueSpans(plan, after))
    }

    @Test
    fun `a step inserted inside a slide is found after the steps both plans share`() {
        val after = listOf(
            beat("a", 0, 0, 0, 1_000),
            beat("a", 0, 1, 1_000, 500, notes = "new"),
            beat("a", 0, 2, 1_500, 1_000),
            beat("b", 1, 0, 3_000, 1_000),
        )
        assertEquals(listOf(TimelineCueSpan(1_000, 1_500)), timelineReplanCueSpans(plan, after))
    }

    @Test
    fun `a slide that lost a step is cued as a whole`() {
        val after = listOf(
            beat("a", 0, 0, 0, 1_000),
            beat("b", 1, 0, 1_500, 1_000),
        )
        assertEquals(listOf(TimelineCueSpan(0, 1_000)), timelineReplanCueSpans(plan, after))
    }

    @Test
    fun `a step whose length or settings changed is cued alone`() {
        val after = listOf(
            beat("a", 0, 0, 0, 1_000),
            beat("a", 0, 1, 1_000, 1_400),
            beat("b", 1, 0, 2_900, 1_000, notes = "edited"),
        )
        assertEquals(
            listOf(TimelineCueSpan(1_000, 2_400), TimelineCueSpan(2_900, 3_900)),
            timelineReplanCueSpans(plan, after),
        )
    }

    @Test
    fun `a slide that is new in the plan is cued as a whole`() {
        val after = plan + listOf(beat("c", 2, 0, 4_000, 700), beat("c", 2, 1, 4_700, 300))
        assertEquals(listOf(TimelineCueSpan(4_000, 5_000)), timelineReplanCueSpans(plan, after))
    }

    @Test
    fun `nothing is cued when the steps did not change`() {
        assertEquals(emptyList(), timelineReplanCueSpans(plan, plan))
        // A change outside the timeline, such as a text edit, can re-plan without moving any step.
        assertEquals(emptyList(), timelineReplanCueSpans(plan, plan.map { it.copy(participatingNodeIds = listOf("n")) }))
    }

    @Test
    fun `nothing is cued before the first plan`() {
        assertEquals(emptyList(), timelineReplanCueSpans(emptyList(), plan))
    }
}
