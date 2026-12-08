package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.theme.REDUCED_MOTION_FADE_DURATION_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Step 0 (the slide's Entrance) plans exits and emphasis like any later step: sequenced by `after`,
 * by the node's own build order, and by `delayMs`. A step-0 change stays the slide's resting state.
 */
class SegmentPlannerStepZeroTest {

    private fun node(id: String, y: Double, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = y, w = 200.0, h = 40.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = builds.toList(),
    )

    private fun doc(vararg nodes: NodeSpec, beats: Int = 3) = DeckDocument(
        id = "step-zero",
        slides = listOf(SlideSpec(id = "s", beats = List(beats) { BeatSpec() }, nodes = nodes.toList())),
    )

    private fun SegmentPlan.track(nodeId: String, kind: TrackKind) =
        assertNotNull(tracks.singleOrNull { it.nodeId == nodeId && it.kind == kind }, "no $kind track for $nodeId in $tracks")

    /** The ⌘V shape after "After previous" on its first exit: enter and exit on step 0, then again later. */
    private fun reuse(exitAfter: String? = null, exitDelayMs: Int? = null) = node(
        "k", 0.0,
        Build.Enter(beat = 0, effect = "dissolve", durationMs = 400, id = "in"),
        Build.Exit(beat = 0, effect = "dissolve", durationMs = 300, after = exitAfter, delayMs = exitDelayMs),
        Build.Enter(beat = 1, effect = "dissolve", durationMs = 400),
        Build.Exit(beat = 2, effect = "dissolve", durationMs = 300),
    )

    @Test
    fun `an exit chained after the enter on step 0 starts when the enter ends`() {
        val plan = SegmentPlanner.planSegment(doc(reuse(exitAfter = "k#in")), "s", beat = 0)
        val enter = plan.track("k", TrackKind.Enter)
        val exit = plan.track("k", TrackKind.Exit)
        assertEquals(0, enter.startMs)
        assertEquals(400, enter.endMs)
        assertEquals(400, exit.startMs, "the exit is bound to the end of the enter")
        assertEquals(700, exit.endMs)
        assertEquals(1, exit.buildIndex)
        assertTrue(exit.isSequenced)
        assertEquals(400, exit.dependencyEndMs)
        assertEquals(700, plan.segmentMs, "the Entrance lasts until the exit ends")
    }

    @Test
    fun `same-node builds on step 0 chain without an after, and a delay adds to the chain`() {
        val plan = SegmentPlanner.planSegment(doc(reuse(exitDelayMs = 150)), "s", beat = 0)
        val exit = plan.track("k", TrackKind.Exit)
        assertEquals(550, exit.startMs)
        assertEquals(400, exit.dependencyEndMs)
        // The later lifecycle stays on its own steps.
        assertEquals(listOf(2), SegmentPlanner.planSegment(doc(reuse()), "s", beat = 1).tracks.map { it.buildIndex })
        assertEquals(listOf(3), SegmentPlanner.planSegment(doc(reuse()), "s", beat = 2).tracks.map { it.buildIndex })
    }

    @Test
    fun `a with-previous exit on step 0 starts with the step plus its delay`() {
        val d = doc(
            node("a", 0.0, Build.Enter(beat = 0, effect = "dissolve", durationMs = 400)),
            node("k", 100.0, Build.Exit(beat = 0, effect = "dissolve", durationMs = 300, delayMs = 250)),
        )
        val plan = SegmentPlanner.planSegment(d, "s", beat = 0)
        val exit = plan.track("k", TrackKind.Exit)
        assertFalse(exit.isSequenced)
        assertEquals(250, exit.startMs)
        assertEquals(550, exit.endMs)
    }

    @Test
    fun `an exit after another node's enter on step 0 waits for it`() {
        val d = doc(
            node("a", 0.0, Build.Enter(beat = 0, effect = "dissolve", durationMs = 400)),
            node("k", 100.0, Build.Exit(beat = 0, effect = "dissolve", durationMs = 300, after = "a")),
        )
        val exit = SegmentPlanner.planSegment(d, "s", beat = 0).track("k", TrackKind.Exit)
        assertEquals(400, exit.startMs)
        assertEquals(700, exit.endMs)
    }

    @Test
    fun `emphasis plays on step 0 too`() {
        val d = doc(node("k", 0.0, Build.Enter(beat = 0, effect = "dissolve", durationMs = 400), Build.Emphasis(beat = 0, effect = "pulse", durationMs = 200)))
        val emphasis = SegmentPlanner.planSegment(d, "s", beat = 0).track("k", TrackKind.Emphasis)
        assertEquals(400, emphasis.startMs)
    }

    @Test
    fun `reduced motion fades the step 0 exit at the start of the step`() {
        val plan = SegmentPlanner.planSegment(doc(reuse(exitAfter = "k#in", exitDelayMs = 150)), "s", beat = 0, reducedMotion = true)
        val exit = plan.track("k", TrackKind.Exit)
        assertEquals(0, exit.startMs)
        assertEquals(REDUCED_MOTION_FADE_DURATION_MS, exit.endMs)
    }

    @Test
    fun `a step 0 change stays the resting state and gets no track`() {
        val d = doc(node("k", 0.0, Build.Change(beat = 0, set = buildJsonObject { put("opacity", 0.5) }), Build.Exit(beat = 0, effect = "dissolve", durationMs = 300)))
        val plan = SegmentPlanner.planSegment(d, "s", beat = 0)
        assertTrue(plan.tracks.none { it.kind == TrackKind.Change })
        assertEquals(0, plan.track("k", TrackKind.Exit).startMs)
    }

    @Test
    fun `at rest on step 0 the node that enters and exits there is absent`() {
        val k = reuse(exitAfter = "k#in")
        assertFalse(JsonMergePatch.isNodePresentAtBeat(k, 0))
        assertTrue(JsonMergePatch.isNodePresentAtBeat(k, 1))
        assertFalse(JsonMergePatch.isNodePresentAtStart(k))
    }
}
