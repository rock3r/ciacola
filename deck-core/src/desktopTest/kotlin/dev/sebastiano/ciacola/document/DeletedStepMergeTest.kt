package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Deleting a step moves its animations to the step before: they keep their timing, and the deck leaves the step the same way. */
class DeletedStepMergeTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)

    private fun deck(beats: List<BeatSpec>, vararg nodes: NodeSpec) =
        DeckDocument(id = "merge", slides = listOf(SlideSpec(id = "s", beats = beats, nodes = nodes.toList())))

    private fun DeckDocument.autoAdvances() = slides.single().beats.map { it.autoAdvanceMs }

    @Test
    fun `the merged step waits for a click when the deleted one did`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec(), BeatSpec()),
            box("a", enter(1)),
            box("b", enter(2)),
            box("c", enter(3)),
        )
        assertEquals(listOf<Int?>(null, null, null), DeckStructureEdits.deleteBeat(doc, "s", 2).autoAdvances())
    }

    @Test
    fun `the merged step advances by itself when the deleted one did`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(), BeatSpec(autoAdvanceMs = 0), BeatSpec()),
            box("a", enter(1)),
            box("b", enter(2)),
            box("c", enter(3)),
        )
        assertEquals(listOf(null, 0, null), DeckStructureEdits.deleteBeat(doc, "s", 2).autoAdvances())
    }

    @Test
    fun `adding an empty step and deleting it again changes nothing`() {
        val doc = deck(listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec()), box("a", enter(1)), box("b", enter(2)))
        assertEquals(doc, DeckStructureEdits.deleteBeat(DeckStructureEdits.insertBeat(doc, "s", 2), "s", 2))
    }

    @Test
    fun `an animation of the deleted step keeps its manual delay`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("a" to 90))), BeatSpec(stagger = Stagger(manual = mapOf("b" to 400)))),
            box("a", enter(1)),
            box("b", enter(2)),
        )
        val merged = DeckStructureEdits.deleteBeat(doc, "s", 2)
        val starts = SegmentPlanner.planSegment(merged, "s", beat = 1).tracks.associate { it.nodeId to it.startMs }
        assertEquals(mapOf("a" to 90, "b" to 400), starts)
    }

    @Test
    fun `an element that already animates on the step before keeps its start there`() {
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200)
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("a" to 400)))),
            box("a", enter(1), pulse),
        )
        val merged = DeckStructureEdits.deleteBeat(doc, "s", 2)
        assertEquals(0, SegmentPlanner.planSegment(merged, "s", beat = 1).tracks.first { it.nodeId == "a" }.startMs)
    }

    @Test
    fun `an animation of the first step keeps its start when the element it waits for gets one more there`() {
        val fadeIn = enter(0)
        val pulse = Build.Emphasis(beat = 0, effect = "pulse", durationMs = 200)
        val change = Build.Change(beat = 0, set = buildJsonObject { put("opacity", 0.5) })
        val exit = Build.Exit(beat = 1, effect = "dissolve", durationMs = 300)
        val cases = listOf<Triple<List<Build>, Build, Int>>(
            // The name means the last animation on the step, also when that is not an enter.
            Triple(listOf(fadeIn, pulse), fadeIn.copy(after = "n"), 500),
            // A change on the first step never plays, so nothing waits for it.
            Triple(listOf(fadeIn, change), pulse.copy(after = "n"), 300),
            Triple(listOf(change), fadeIn.copy(after = "n"), 0),
        )
        for ((onFirstStep, waiting, start) in cases) {
            val doc = deck(listOf(BeatSpec(), BeatSpec()), box("n", *onFirstStep.toTypedArray(), exit), box("x", waiting))
            fun DeckDocument.startOfX() = SegmentPlanner.planSegment(this, "s", beat = 0).tracks.single { it.nodeId == "x" }.startMs
            assertEquals(start, doc.startOfX())
            val merged = mapOf(
                "delete the step" to DeckStructureEdits.deleteBeat(doc, "s", 1),
                "with previous" to BuildStartEdits.setStart(doc, "s", "n", onFirstStep.size, BuildStart.WithPrevious),
                "after previous" to BuildStartEdits.setStart(doc, "s", "n", onFirstStep.size, BuildStart.AfterPrevious),
            )
            for ((edit, result) in merged) {
                assertEquals(1, result.slides.single().beats.size, edit)
                assertEquals(start, result.startOfX(), "$edit, $onFirstStep")
            }
        }
    }

    private fun DeckDocument.starts(beat: Int) =
        SegmentPlanner.planSegment(this, "s", beat).tracks.groupBy { it.nodeId }.mapValues { (_, tracks) -> tracks.map { it.startMs } }

    @Test
    fun `the merged step takes the stagger and the phases of the deleted one when nothing played before it`() {
        val timed = BeatSpec(
            phases = Phases(enter = Timing(delayMs = 100, durationMs = 700)),
            stagger = Stagger(ms = 150, manual = mapOf("c" to 40)),
        )
        val plain = Build.Enter(beat = 2, effect = "dissolve")
        val nodes = arrayOf(box("a", plain), box("b", plain), box("c", plain))
        val afterEmptyStep = deck(listOf(BeatSpec(), BeatSpec(), timed), *nodes)
        val starts = mapOf("a" to listOf(100), "b" to listOf(250), "c" to listOf(140))
        assertEquals(starts, afterEmptyStep.starts(2))
        val merged = DeckStructureEdits.deleteBeat(afterEmptyStep, "s", 2)
        assertEquals(starts, merged.starts(1))
        assertEquals(
            SegmentPlanner.planSegment(afterEmptyStep, "s", 2).tracks.map { it.endMs },
            SegmentPlanner.planSegment(merged, "s", 1).tracks.map { it.endMs },
            "the phase also gives the duration",
        )

        // A clip that starts to play is on the step, but no stagger or phase moves it.
        val clip = NodeSpec(
            id = "clip",
            frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
            image = ImagePayload("clip.webp"),
            builds = listOf(Build.Playback(beat = 1, action = PlaybackAction.Play)),
        )
        val afterClip = deck(listOf(BeatSpec(), BeatSpec(), timed), clip, *nodes)
        val withClip = BuildStartEdits.setStart(afterClip, "s", "a", 0, BuildStart.WithPrevious)
        assertEquals(2, withClip.slides.single().beats.size)
        assertEquals(starts, withClip.starts(1))
    }

    @Test
    fun `animations that join a step with another stagger keep their own offsets`() {
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200)
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(), BeatSpec(stagger = Stagger(ms = 150, reverse = true))),
            box("a", enter(1), pulse),
            box("b", enter(2)),
            box("c", enter(2)),
            box("d", enter(2)),
            box("e", enter(2).copy(after = "d")),
        )
        val joined = mapOf("b" to listOf(300), "c" to listOf(150), "d" to listOf(0), "e" to listOf(300))
        assertEquals(joined + ("a" to listOf(450)), doc.starts(2))
        val merged = DeckStructureEdits.deleteBeat(doc, "s", 2)
        assertEquals(joined + ("a" to listOf(0, 300)), merged.starts(1), "a already plays there, so its pulse follows its enter")
        assertEquals(Stagger(manual = mapOf("b" to 300, "c" to 150)), merged.slides.single().beats[1].stagger, "only what has an offset gets a delay")
    }

    @Test
    fun `the stagger of the step before does not move the animations that join it`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 100)), BeatSpec()),
            box("a", enter(1)),
            box("b", enter(1)),
            box("c", enter(2)),
            box("d", enter(2)),
        )
        val starts = mapOf("a" to listOf(0), "b" to listOf(100), "c" to listOf(0), "d" to listOf(0))
        assertEquals(starts, DeckStructureEdits.deleteBeat(doc, "s", 2).starts(1))
        assertEquals(starts, BuildStartEdits.setStart(doc, "s", "c", 0, BuildStart.WithPrevious).starts(1))
    }

    @Test
    fun `a step that on click splits and with previous merges again is as it was`() {
        val timed = BeatSpec(phases = Phases(enter = Timing(delayMs = 100)), stagger = Stagger(ms = 150, manual = mapOf("d" to 40)))
        val doc = deck(listOf(BeatSpec(), timed), box("a", enter(1)), box("b", enter(1)), box("c", enter(1)), box("d", enter(1)))
        val split = BuildStartEdits.setStart(doc, "s", "b", 0, BuildStart.OnClick)
        assertEquals(3, split.slides.single().beats.size)
        assertEquals(doc, BuildStartEdits.setStart(split, "s", "b", 0, BuildStart.WithPrevious))
    }

    private fun loopDeck(vararg slides: SlideSpec, loops: Map<String, Int>) = DeckDocument(
        id = "loops",
        slides = slides.toList(),
        loopConfigs = loops.mapValues { (_, beat) -> LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = beat)) },
    )

    private fun loopSlide(id: String, ref: String) = SlideSpec(
        id = id,
        beats = List(4) { BeatSpec() },
        nodes = listOf(NodeSpec(id = "spec", frame = FrameSpec(0.0, 0.0, 80.0, 40.0), specimen = SpecimenPayload(ref = ref))),
    )

    private fun DeckDocument.loopBeats() = loopConfigs.mapValues { (_, config) -> config.start?.beat }

    @Test
    fun `a loop that starts at a step follows it when a step is added or deleted before it`() {
        val doc = loopDeck(
            loopSlide("s", "spinner"),
            loopSlide("t", "other"),
            loops = mapOf("s/spec/own" to 2, "spinner/shared" to 2, "s/spec/early" to 1, "t/spec/own" to 2, "other/shared" to 2),
        )
        val added = DeckStructureEdits.insertBeat(doc, "s", 2)
        assertEquals(
            mapOf<String, Int?>("s/spec/own" to 3, "spinner/shared" to 3, "s/spec/early" to 1, "t/spec/own" to 2, "other/shared" to 2),
            added.loopBeats(),
        )
        assertEquals(doc, DeckStructureEdits.deleteBeat(added, "s", 2))
        assertEquals(1, DeckStructureEdits.deleteBeat(doc, "s", 1).loopBeats()["s/spec/own"])
    }

    @Test
    fun `a shared loop that another slide shows too keeps its start step`() {
        val doc = loopDeck(loopSlide("s", "spinner"), loopSlide("t", "spinner"), loops = mapOf("spinner/shared" to 2))
        assertEquals(doc.loopConfigs, DeckStructureEdits.insertBeat(doc, "s", 1).loopConfigs)
    }

    @Test
    fun `a shared loop that another slide shows only after a change keeps its start step`() {
        val toSpinner = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("specimen") { put("ref", "spinner") } })
        val changes = loopSlide("t", "other").let { slide -> slide.copy(nodes = slide.nodes.map { it.copy(builds = listOf(toSpinner)) }) }
        val doc = loopDeck(loopSlide("s", "spinner"), changes, loops = mapOf("spinner/shared" to 2, "other/shared" to 2))
        assertEquals(doc.loopConfigs, DeckStructureEdits.insertBeat(doc, "s", 1).loopConfigs)
        // The slide with the change is the only one that shows the other specimen.
        assertEquals(mapOf<String, Int?>("spinner/shared" to 2, "other/shared" to 3), DeckStructureEdits.insertBeat(doc, "t", 1).loopBeats())
    }

    @Test
    fun `a slide with the name of a specimen does not move the loops of that specimen on other slides`() {
        val doc = loopDeck(loopSlide("spinner", "other"), loopSlide("t", "spinner"), loops = mapOf("spinner/shared" to 2, "spinner/spec/own" to 2))
        assertEquals(mapOf<String, Int?>("spinner/shared" to 2, "spinner/spec/own" to 3), DeckStructureEdits.insertBeat(doc, "spinner", 1).loopBeats())
    }
}
