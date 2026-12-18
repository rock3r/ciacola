package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [BuildTimingEquivalence] leaves out only the times that start builds. */
class BuildTimingEquivalenceTest {

    private fun line(id: String, beat: Int, delayMs: Int? = null, durationMs: Int = 300) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 100.0, 400.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Line $id")),
        builds = listOf(Build.Enter(beat = beat, effect = "dissolve", durationMs = durationMs, delayMs = delayMs)),
    )

    private fun doc(
        manualMs: Int? = null,
        phaseMs: Int? = null,
        delayMs: Int? = null,
        childDelayMs: Int? = null,
        title: String = "Title",
        durationMs: Int = 300,
        beats: Int = 3,
    ) = DeckDocument(
        id = "timing",
        title = "Timing",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(beats) { b ->
                    if (b == 1) {
                        BeatSpec(stagger = manualMs?.let { Stagger(manual = mapOf("a" to it)) }, phases = phaseMs?.let { Phases(enter = Timing(delayMs = it)) })
                    } else {
                        BeatSpec()
                    }
                },
                nodes = listOf(
                    NodeSpec(id = "title", frame = FrameSpec(100.0, 10.0, 400.0, 80.0), text = TextPayload(value = RichTextValue.Plain(title))),
                    line("a", beat = 1, delayMs = delayMs, durationMs = durationMs),
                    NodeSpec(id = "group", frame = FrameSpec(100.0, 300.0, 400.0, 200.0), stack = ContainerPayload(children = listOf(line("child", beat = 2, delayMs = childDelayMs)))),
                ),
            ),
        ),
    )

    @Test
    fun `documents that differ only in build start times are equivalent`() {
        assertTrue(BuildTimingEquivalence.sameIgnoringBuildTiming(doc(), doc(manualMs = 120, phaseMs = 80, delayMs = 40, childDelayMs = 60)))
        assertTrue(BuildTimingEquivalence.sameIgnoringBuildTiming(doc().slides[0], doc(delayMs = 40).slides[0]))
        assertTrue(DocumentBuildTimingPolicy.equivalent(doc(), doc(childDelayMs = 25)))
    }

    @Test
    fun `any other change is not build timing`() {
        assertFalse(BuildTimingEquivalence.sameIgnoringBuildTiming(doc(), doc(title = "Renamed")), "a text edit")
        assertFalse(BuildTimingEquivalence.sameIgnoringBuildTiming(doc(), doc(beats = 4)), "a new step")
        assertFalse(BuildTimingEquivalence.sameIgnoringBuildTiming(doc(), doc(durationMs = 900)), "a build's duration")
        assertFalse(SlideBuildTimingPolicy.equivalent(doc().slides[0], null), "no slide")
    }
}
