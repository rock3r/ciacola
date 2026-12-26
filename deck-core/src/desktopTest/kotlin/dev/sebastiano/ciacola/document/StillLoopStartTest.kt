package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a still (image, PDF page, thumbnail) shows of a loop with a start of its own (`loopConfigs[loopId].start`). */
class StillLoopStartTest {

    private val loop = LoopHandle(name = "spin", label = "Spin", periodMs = 1_000L)

    private fun slide(id: String, steps: Int, specimen: String? = "demo.spinner") = SlideSpec(
        id = id,
        beats = List(steps) { BeatSpec() },
        nodes = listOfNotNull(specimen?.let { NodeSpec(id = "spinner", specimen = SpecimenPayload(ref = it)) }),
    )

    private fun session(start: LoopStartSpec?, vararg slides: SlideSpec, pauseMs: Long? = null) = RenderSession.forStill(
        DeckDocument(
            id = "still-loop-start",
            loopConfigs = mapOf("demo.spinner/spin" to LoopConfigSpec(start = start, pauseMs = pauseMs)),
            slides = slides.toList(),
        ),
    )

    private fun RenderSession.scope(segment: DocSegment, slideId: String = "s2", steps: Int = 3) = DocumentSpecimenScope(
        slideId = slideId,
        nodeId = "spinner",
        specimenRef = "demo.spinner",
        session = this,
        clock = DeckClock(segment, t = 0f, effMs = 0f),
        beatsCount = steps,
        fromParams = emptyMap(),
        toParams = null,
        paramProgress = 1f,
        trackProgressProvider = { 0f },
        theme = DeckThemes.stageDark(),
    )

    private fun DocumentSpecimenScope.millis(): Long = loop()

    private fun RenderSession.millisOnSteps(): List<Long> = (0..2).map { scope(DocSegment.Rest("s2", it)).millis() }

    private fun atStep(beat: Int, delayMs: Long = 0L) = LoopStartSpec(after = LoopStartAnchor.Beat, beat = beat, delayMs = delayMs)

    @Test
    fun `a still shows the first frame until the step where the loop starts`() {
        assertEquals(listOf(0L, 250L, 250L), session(atStep(1), slide("s2", 3)).millisOnSteps())
        assertEquals(listOf(0L, 0L, 250L), session(atStep(9), slide("s2", 3)).millisOnSteps(), "a step past the last one means the last")
        assertEquals(listOf(0L, 250L, 250L), session(atStep(1, delayMs = 500L), slide("s2", 3)).millisOnSteps(), "a still has no clock for the delay")
    }

    @Test
    fun `every reading of a waiting loop gives its first frame`() {
        for (pauseMs in listOf(null, 200L)) {
            val session = session(atStep(1), slide("s2", 3), pauseMs = pauseMs)
            with(session.scope(DocSegment.Rest("s2", 0))) {
                assertEquals(0L, loop(), "milliseconds, pause $pauseMs")
                assertEquals(0f, loop.phaseRadians(), "phase, pause $pauseMs")
                assertEquals(0f, loop.activeProgress(), "progress, pause $pauseMs")
            }
            with(session.scope(DocSegment.Rest("s2", 1))) {
                assertEquals(250L, loop(), "milliseconds, pause $pauseMs")
                assertEquals((PI / 2.0).toFloat(), loop.phaseRadians(), 1e-4f, "phase, pause $pauseMs")
                assertEquals(0.25f, loop.activeProgress(), "progress, pause $pauseMs")
            }
        }
    }

    @Test
    fun `stills of one session each go by their own step`() {
        val session = session(atStep(1), slide("s2", 3))
        val before = session.scope(DocSegment.Rest("s2", 0))
        val after = session.scope(DocSegment.Rest("s2", 1))
        assertEquals(listOf(0L, 250L, 0L, 250L), listOf(before, after, before, after).map { it.millis() })
    }

    @Test
    fun `a loop whose start is reached keeps the usual still frame`() {
        val always = listOf(250L, 250L, 250L)
        assertEquals(always, session(null, slide("s2", 3)).millisOnSteps(), "no start")
        assertEquals(always, session(atStep(0), slide("s2", 3)).millisOnSteps(), "starts on the first step")
        val transition = LoopStartSpec(after = LoopStartAnchor.TransitionEnd)
        assertEquals(always, session(transition, slide("s2", 3)).millisOnSteps(), "starts after the transition")
        assertEquals(always, session(LoopStartSpec(delayMs = 500L), slide("s2", 3)).millisOnSteps(), "a still has no clock for a delay")
    }

    @Test
    fun `a shared loop that runs since the slide before does not wait`() {
        val always = listOf(250L, 250L, 250L)
        val waits = listOf(0L, 250L, 250L)
        assertEquals(always, session(atStep(1), slide("s1", 2), slide("s2", 3)).millisOnSteps())
        assertEquals(waits, session(atStep(1), slide("s1", 2, specimen = null), slide("s2", 3)).millisOnSteps(), "not on the slide before")
        assertEquals(waits, session(atStep(1), slide("s1", 2, specimen = "demo.other"), slide("s2", 3)).millisOnSteps(), "another loop")
        assertEquals(
            waits,
            session(atStep(1), slide("s1", 2).copy(skipped = true), slide("s2", 3)).millisOnSteps(),
            "the slide before does not play",
        )
        assertEquals(
            waits,
            session(atStep(1), slide("s1", 2), slide("gap", 1, specimen = null), slide("s2", 3)).millisOnSteps(),
            "the loop stopped on the slide between",
        )
        val hub = slide("hub", 1)
        val back = slide("back", 1, specimen = null).copy(reprise = "hub")
        assertEquals(
            always,
            session(atStep(1), hub, slide("s1", 1, specimen = null), back, slide("s2", 3)).millisOnSteps(),
            "a reprise shows its hub's loop",
        )
    }

    @Test
    fun `a slide that leaves shows its loop as on its last step`() {
        val session = session(atStep(1), slide("s2", 3), slide("s3", 2, specimen = null))
        assertEquals(250L, session.scope(DocSegment.Cross("s2", "s3")).millis())
    }
}
