package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A letter of whole-text typing with a hand-set start: where it plays, and how it follows its letter. */
class KeyboardManualDelayTest {

    private val letters = "abcdefghijkl"

    private fun doc(value: String, build: Build, phases: Phases? = null) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "typing",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec(phases = phases)),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(0.0, 0.0, 800.0, 400.0),
                        text = TextPayload(value = RichTextValue.Plain(value)),
                        builds = listOf(build),
                    ),
                ),
            ),
        ),
    )

    private fun enter(durationMs: Int?, stagger: Stagger? = null) =
        Build.Enter(beat = 1, effect = "keyboard", durationMs = durationMs, stagger = stagger)

    /** [enter], and the same typing as an exit and as an emphasis. */
    private fun kinds(durationMs: Int?, stagger: Stagger?): List<Build> = listOf(
        enter(durationMs, stagger),
        Build.Exit(beat = 1, effect = "keyboard", durationMs = durationMs, stagger = stagger),
        Build.Emphasis(beat = 1, effect = "keyboard", durationMs = durationMs, stagger = stagger),
    )

    private fun hand(vararg starts: Pair<String, Int>, reverse: Boolean = false) = Stagger(manual = mapOf(*starts), reverse = reverse)

    private fun DeckDocument.track(): TrackPlan = SegmentPlanner.planSegment(this, "s0", beat = 1).tracks.single()

    private fun TrackPlan.starts(): Map<String, Int> = pieces!!.slots.associate { it.address to it.startMs }

    private fun starts(build: Build, value: String = letters): Map<String, Int> = doc(value, build).track().starts()

    private fun DeckDocument.manual(): Map<String, Int> = when (val build = slides.single().nodes.single().builds.single()) {
        is Build.Enter -> build.stagger
        is Build.Exit -> build.stagger
        is Build.Emphasis -> build.stagger
        else -> null
    }?.manual.orEmpty()

    @Test
    fun `a hand-set letter starts at its time and the others keep theirs`() {
        val long = listOf(0, 210, 406, 601, 782, 928, 1127, 1289, 1435, 1619, 1811, 1950)
        assertEquals(long, starts(enter(2000)).values.toList())
        assertEquals(long.toMutableList().apply { set(5, 978) }, starts(enter(2000, hand("f#0" to 978))).values.toList())

        val short = listOf(0, 27, 52, 77, 100, 119, 145, 165, 184, 208, 232, 250)
        assertEquals(short, starts(enter(300)).values.toList())
        assertEquals(short.toMutableList().apply { set(5, 169) }, starts(enter(300, hand("f#0" to 169))).values.toList())
    }

    @Test
    fun `the last letter can move without moving the others`() {
        for (durationMs in listOf(300, 2000)) {
            val automatic = starts(enter(durationMs))
            for (startMs in listOf(0, 120, durationMs + 500)) {
                assertEquals(automatic + ("l#0" to startMs), starts(enter(durationMs, hand("l#0" to startMs))), "$startMs in $durationMs")
            }
        }
    }

    @Test
    fun `the only letter starts at its hand-set time`() {
        assertEquals(mapOf("a#0" to 950), starts(enter(1000), "a"))
        assertEquals(mapOf("a#0" to 300), starts(enter(1000, hand("a#0" to 300)), "a"))
    }

    @Test
    fun `the duration of the phase does not scale a hand-set start either`() {
        val phases = Phases(enter = Timing(durationMs = 2000))
        val automatic = doc(letters, enter(null), phases).track().starts()
        assertEquals(1950, automatic["l#0"])
        assertEquals(automatic + ("f#0" to 978), doc(letters, enter(null, hand("f#0" to 978)), phases).track().starts())
    }

    @Test
    fun `exits, emphasis and reversed typing keep the other letters too`() {
        for (reverse in listOf(false, true)) {
            val automatic = kinds(2000, Stagger(reverse = reverse)).map { starts(it) }
            val dragged = kinds(2000, hand("a#0" to 700, "f#0" to 978, "l#0" to 2400, reverse = reverse)).map { starts(it) }
            assertEquals(automatic.map { it + mapOf("a#0" to 700, "f#0" to 978, "l#0" to 2400) }, dragged, "reverse $reverse")
        }
    }

    @Test
    fun `a letter after the duration makes the track longer and an earlier one does not make it shorter`() {
        fun length(durationMs: Int?, vararg starts: Pair<String, Int>) = doc(letters, enter(durationMs, hand(*starts))).track().durationMs
        assertEquals(2000, length(2000))
        assertEquals(2550, length(2000, "f#0" to 2500))
        assertEquals(2000, length(2000, "l#0" to 100))
        // At the typing speed, the letters alone set the length.
        assertEquals(569, length(null))
        assertEquals(1050, length(null, "f#0" to 1000))
        assertEquals(532, length(null, "l#0" to 100))
    }

    @Test
    fun `a hand-set start follows its letter when the text changes`() {
        fun edited(build: Build, edit: TextRangeEdit) =
            DeckStructureEdits.applyTextRangeEdit(doc("banana", build), "s0", "t", 0, edit).first.manual()

        for (build in kinds(null, hand("a#1" to 700))) {
            assertEquals(mapOf("a#2" to 700), edited(build, TextRangeEdit(start = 0, removedLength = 0, insertedText = "a")), "$build")
            assertEquals(mapOf("a#0" to 700), edited(build, TextRangeEdit(start = 1, removedLength = 1, insertedText = "")), "$build")
            assertEquals(emptyMap(), edited(build, TextRangeEdit(start = 3, removedLength = 1, insertedText = "")), "$build")
        }
    }

    @Test
    fun `an edit of the text that a later change shows leaves the start alone`() {
        val insert = TextRangeEdit(start = 0, removedLength = 0, insertedText = "a")
        fun changeTo(value: String) = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("value", value) }) })
        fun withBuilds(build: Build, vararg builds: Build): DeckDocument {
            val slide = doc("banana", build).slides.single()
            val node = slide.nodes.single().copy(builds = builds.toList())
            return doc("banana", build).copy(slides = listOf(slide.copy(nodes = listOf(node))))
        }
        fun DeckDocument.edited(edit: TextRangeEdit) = DeckStructureEdits.applyTextRangeEdit(this, "s0", "t", 1, edit).first
        fun DeckDocument.build(index: Int) = slides.single().nodes.single().builds[index]
        // By character too: these delays had the same mistake.
        val byCharacter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Character, stagger = hand("a#1" to 700))
        for (build in kinds(null, hand("a#1" to 700)) + byCharacter) {
            val before = withBuilds(build, build, changeTo("bananas"))
            val after = before.edited(insert)
            assertEquals(build, after.build(0), "the build plays before the change")
            assertEquals(changeTo("abananas"), after.build(1))
            assertEquals(emptyList(), FragmentProvenance.lintExternalDocumentEdit(before, after), "$build")
        }
        // A build after the change plays its text.
        val emphasis = Build.Emphasis(beat = 1, effect = "keyboard", stagger = hand("a#1" to 700))
        val after = withBuilds(emphasis, changeTo("bananas"), emphasis).edited(insert)
        assertEquals(emphasis.copy(stagger = hand("a#2" to 700)), after.build(1))
    }

    @Test
    fun `whole text with another effect has no letters to follow`() {
        val build = Build.Enter(beat = 1, effect = "dissolve", stagger = hand("a#1" to 700))
        val edit = TextRangeEdit(start = 0, removedLength = 0, insertedText = "a")
        assertEquals(mapOf("a#1" to 700), DeckStructureEdits.applyTextRangeEdit(doc("banana", build), "s0", "t", 0, edit).first.manual())
    }

    @Test
    fun `an edit outside the Studio warns that the start may be on another letter`() {
        for (build in kinds(null, hand("a#1" to 700))) {
            val codes = FragmentProvenance.lintExternalDocumentEdit(doc("banana", build), doc("abanana", build)).map { it.code }
            assertEquals(listOf("MANUAL_DELAY_EXTERNAL_EDIT_AMBIGUOUS"), codes, "$build")
        }
    }

    @Test
    fun `the check names a hand-set start without a letter`() {
        for (build in kinds(null, hand("a#0" to 100, "z#0" to 700))) {
            val dangling = DeckDocumentCodec.validate(doc("banana", build)).filter { it.code == "MANUAL_DELAY_DANGLING_FRAGMENT" }
            assertEquals(1, dangling.size, "$build")
            assertEquals(true, "'z#0'" in dangling.single().message, dangling.single().message)
        }
    }

    @Test
    fun `a duration next to a spring is a mistake only when the typing does not use it`() {
        val spring = Curve.Spring(damping = 0.7, stiffness = 300.0)
        fun reports(build: Build) = DeckDocumentCodec.validate(doc(letters, build)).any { it.code == "DURATION_WITH_SPRING" }

        val typing = listOf(
            Build.Enter(beat = 1, effect = "keyboard", durationMs = 1500, curve = spring),
            Build.Exit(beat = 1, effect = "keyboard", durationMs = 1500, curve = spring),
            Build.Emphasis(beat = 1, effect = "keyboard", durationMs = 1500, curve = spring),
        )
        for (build in typing) {
            assertEquals(1500, doc(letters, build).track().durationMs, "the typing takes the duration: $build")
            assertEquals(false, reports(build), "$build")
        }
        assertEquals(true, reports(Build.Enter(beat = 1, effect = "keyboard", by = DeliveryBy.Word, durationMs = 1500, curve = spring)))
        assertEquals(true, reports(Build.Enter(beat = 1, effect = "dissolve", durationMs = 1500, curve = spring)))
    }
}
