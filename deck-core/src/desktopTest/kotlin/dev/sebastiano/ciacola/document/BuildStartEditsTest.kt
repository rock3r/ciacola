package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** On click / With previous / After previous over steps and `after` (#147). */
class BuildStartEditsTest {

    private fun text(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 40.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = builds.toList(),
    )

    private fun enter(beat: Int, after: String? = null) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 200, after = after)

    /** Step 1: a, b (after a), c; step 2: d; step 3: e. Every step has its own notes. */
    private fun deck(vararg nodes: NodeSpec = arrayOf(
        text("a", enter(1)),
        text("b", enter(1, after = "a")),
        text("c", enter(1)),
        text("d", enter(2)),
        text("e", enter(3)),
    )) = DeckDocument(
        id = "start-test",
        slides = listOf(
            SlideSpec(id = "s", beats = List(4) { BeatSpec(notes = "n$it") }, nodes = nodes.toList()),
        ),
    )

    private fun DeckDocument.slide() = slides.single()
    private fun DeckDocument.build(nodeId: String, index: Int = 0) = slide().nodes.first { it.id == nodeId }.builds[index]
    private fun DeckDocument.beats(vararg ids: String) = ids.map { build(it).beat }

    @Test
    fun `reads each build's start`() {
        val slide = deck().slide()
        assertEquals(
            listOf(BuildStart.OnClick, BuildStart.AfterPrevious, BuildStart.WithPrevious, BuildStart.OnClick, BuildStart.OnClick),
            listOf("a", "b", "c", "d", "e").map { BuildStartEdits.startOf(slide, it, 0) },
        )
    }

    @Test
    fun `on click opens a new step with the rest of the click group and renumbers the later steps`() {
        val doc = BuildStartEdits.setStart(deck(), "s", "b", 0, BuildStart.OnClick)
        assertEquals(listOf(1, 2, 2, 3, 4), doc.beats("a", "b", "c", "d", "e"))
        assertNull(doc.build("b").after, "b now opens its step, so its after on a is cleared")
        assertEquals(listOf("n0", "n1", null, "n2", "n3"), doc.slide().beats.map { it.notes })
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(doc.slide(), "b", 0))
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(doc.slide(), "c", 0))
    }

    @Test
    fun `on click clears an after that would point across the new step`() {
        // a waits for c; when b's click group (b, c) moves on, a would wait for a later step.
        val doc = BuildStartEdits.setStart(
            deck(text("a", enter(1, after = "c")), text("b", enter(1)), text("c", enter(1)), text("d", enter(2))),
            "s", "b", 0, BuildStart.OnClick,
        )
        assertEquals(listOf(1, 2, 2, 3), doc.beats("a", "b", "c", "d"))
        assertNull(doc.build("a").after)
        assertEquals(emptyList(), DeckDocumentCodec.validate(doc).filter { it.code.startsWith("AFTER_") || it.code.startsWith("DANGLING") })
    }

    @Test
    fun `with previous merges the step into the one before, with its notes, and renumbers the later steps`() {
        val doc = BuildStartEdits.setStart(deck(), "s", "d", 0, BuildStart.WithPrevious)
        assertEquals(listOf(1, 1, 2), doc.beats("c", "d", "e"))
        assertNull(doc.build("d").after)
        assertEquals(listOf("n0", "n1\nn2", "n3"), doc.slide().beats.map { it.notes })
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(doc.slide(), "d", 0))
    }

    @Test
    fun `after previous points at the previous build`() {
        val doc = BuildStartEdits.setStart(deck(), "s", "d", 0, BuildStart.AfterPrevious)
        assertEquals(1, doc.build("d").beat)
        assertEquals("c", doc.build("d").after, "c's only build on the step needs no id")
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(doc.slide(), "d", 0))
    }

    @Test
    fun `after previous gives the previous build a free bN id when it needs one`() {
        // y: an enter on step 1, one on step 2, and an emphasis already called b1 on step 3.
        val y = text("y", enter(1), enter(2), Build.Emphasis(beat = 3, effect = "pulse", id = "b1"))
        val doc = BuildStartEdits.setStart(deck(text("w", enter(1)), y), "s", "y", 1, BuildStart.AfterPrevious)
        val builds = doc.slide().nodes.first { it.id == "y" }.builds
        assertEquals(listOf(1, 1, 2), builds.map { it.beat })
        // Its previous build is not y's last on the step any more, so a bare "y" would point at itself.
        assertEquals("b2", builds[0].id)
        assertEquals("y#b2", builds[1].after)
    }

    @Test
    fun `the first build of step 0 starts with the slide, and with previous needs another node`() {
        val slide = deck(text("a", enter(0)), text("b", enter(0)), text("c", enter(1), Build.Emphasis(beat = 1, effect = "pulse"))).slide()
        assertEquals(setOf(BuildStart.WithSlide), BuildStartEdits.available(slide, "a", 0))
        assertEquals(setOf(BuildStart.OnClick, BuildStart.WithPrevious, BuildStart.AfterPrevious), BuildStartEdits.available(slide, "b", 0))
        assertEquals(setOf(BuildStart.OnClick, BuildStart.AfterPrevious), BuildStartEdits.available(slide, "c", 1))
    }

    /** Step 1: a; step 2: b (own 50 ms delay), c; step 3: d. [autoAdvance] sets each step's `autoAdvanceMs`. */
    private fun autoDeck(vararg autoAdvance: Int?) = DeckDocument(
        id = "auto-start-test",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(4) { BeatSpec(notes = "n$it", autoAdvanceMs = autoAdvance.getOrNull(it)) },
                nodes = listOf(
                    text("a", enter(1)),
                    text("b", Build.Enter(beat = 2, effect = "dissolve", durationMs = 200, delayMs = 50)),
                    text("c", enter(2)),
                    text("d", enter(3)),
                ),
            ),
        ),
    )

    @Test
    fun `a step opener without auto-advance waits for the click`() {
        val slide = autoDeck().slide()
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(slide, "b", 0))
        assertEquals("On click", BuildStartEdits.startOf(slide, "b", 0)!!.label)
        assertEquals(setOf(BuildStart.OnClick, BuildStart.WithPrevious, BuildStart.AfterPrevious), BuildStartEdits.available(slide, "b", 0))
        assertNull(BuildStartEdits.autoAdvanceWaitMs(slide, "b", 0))
    }

    @Test
    fun `a step opener after an auto-advancing step plays after previous, with that wait`() {
        val slide = autoDeck(null, 200).slide()
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(slide, "b", 0))
        assertEquals("After previous", BuildStartEdits.startOf(slide, "b", 0)!!.label)
        assertEquals(setOf(BuildStart.OnClick, BuildStart.WithPrevious, BuildStart.AfterPrevious), BuildStartEdits.available(slide, "b", 0))
        assertEquals(250, BuildStartEdits.autoAdvanceWaitMs(slide, "b", 0), "Step 1's 200 ms plus b's own 50 ms delay")
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(slide, "c", 0), "c still plays with b")
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(slide, "d", 0))
    }

    @Test
    fun `the opener of step 1 after an auto-advancing slide arrival plays after previous`() {
        // Step 0 has no builds: the previous thing is the slide arriving.
        val slide = autoDeck(300).slide()
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(slide, "a", 0))
        assertEquals(setOf(BuildStart.OnClick, BuildStart.AfterPrevious), BuildStartEdits.available(slide, "a", 0))
        assertEquals(300, BuildStartEdits.autoAdvanceWaitMs(slide, "a", 0))
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(autoDeck().slide(), "a", 0))
        assertEquals(setOf(BuildStart.OnClick), BuildStartEdits.available(autoDeck().slide(), "a", 0))
    }

    @Test
    fun `on click clears the step before's auto-advance and nothing else`() {
        val before = autoDeck(null, 200, 400)
        val doc = BuildStartEdits.setStart(before, "s", "b", 0, BuildStart.OnClick)
        assertEquals(listOf(null, null, 400, null), doc.slide().beats.map { it.autoAdvanceMs })
        assertEquals(before.slide().nodes, doc.slide().nodes)
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(doc.slide(), "b", 0))
        assertEquals(before, BuildStartEdits.setStart(before, "s", "b", 0, BuildStart.AfterPrevious), "Already after previous")
    }

    @Test
    fun `editing the wait edits autoAdvanceMs`() {
        val doc = BuildStartEdits.setAutoAdvanceWait(autoDeck(null, 200), "s", "b", 0, 450)
        assertEquals(400, doc.slide().beats[1].autoAdvanceMs, "b keeps its own 50 ms delay")
        assertEquals(450, BuildStartEdits.autoAdvanceWaitMs(doc.slide(), "b", 0))
        val shorter = BuildStartEdits.setAutoAdvanceWait(autoDeck(null, 200), "s", "b", 0, 30)
        assertEquals(0, shorter.slide().beats[1].autoAdvanceMs)
        assertEquals(30, shorter.build("b").delayMs)
        assertEquals(autoDeck(), BuildStartEdits.setAutoAdvanceWait(autoDeck(), "s", "b", 0, 450), "A click opener has no wait to edit")
    }

    @Test
    fun `the wait counts inherited phase and stagger offsets, which editing keeps`() {
        // A 300 ms phase delay on b's step: b starts 200 + 50 + 300 ms after step 1 rests.
        val slide = autoDeck(null, 200).slide()
        assertEquals(550, BuildStartEdits.autoAdvanceWaitMs(slide, "b", 0, inheritedMs = 300))
        val doc = BuildStartEdits.setAutoAdvanceWait(autoDeck(null, 200), "s", "b", 0, 700, inheritedMs = 300)
        assertEquals(350, doc.slide().beats[1].autoAdvanceMs)
        assertEquals(50, doc.build("b").delayMs)
        val floor = BuildStartEdits.setAutoAdvanceWait(autoDeck(null, 200), "s", "b", 0, 100, inheritedMs = 300)
        assertEquals(0, floor.slide().beats[1].autoAdvanceMs, "The inherited 300 ms is the shortest wait")
        assertEquals(0, floor.build("b").delayMs)
    }

    @Test
    fun `merging an auto-advanced step keeps how the deck leaves it`() {
        // Step 1 auto-advances into step 2, step 2 auto-advances into step 3.
        val doc = BuildStartEdits.setStart(autoDeck(null, 200, 400), "s", "b", 0, BuildStart.WithPrevious)
        assertEquals(listOf(1, 1, 1, 2), doc.beats("a", "b", "c", "d"))
        assertEquals(listOf(null, 400, null), doc.slide().beats.map { it.autoAdvanceMs })
    }

    @Test
    fun `splitting an auto-advancing step moves its auto-advance to the new step`() {
        val doc = BuildStartEdits.setStart(autoDeck(null, null, 400), "s", "c", 0, BuildStart.OnClick)
        assertEquals(listOf(2, 3, 4), doc.beats("b", "c", "d"))
        assertEquals(listOf(null, null, null, 400, null), doc.slide().beats.map { it.autoAdvanceMs })
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(doc.slide(), "c", 0))
    }

    @Test
    fun `an auto-advance start change is one undo step`() {
        val store = DeckDocumentStore(autoDeck(null, 200), initialLoad = DeckLoadState.Loaded)
        store.edit("Start b on click") { BuildStartEdits.setStart(it, "s", "b", 0, BuildStart.OnClick) }
        assertNull(store.document.slide().beats[1].autoAdvanceMs)
        store.undo()
        assertEquals(autoDeck(null, 200), store.document)
    }

    @Test
    fun `a start change is one undo step`() {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        store.edit("Start b on click") { BuildStartEdits.setStart(it, "s", "b", 0, BuildStart.OnClick) }
        assertEquals(listOf(1, 2, 2, 3, 4), store.document.beats("a", "b", "c", "d", "e"))
        store.undo()
        assertEquals(deck(), store.document)
    }

    /** The ⌘V shape: enter on step 0, exit on click, enter again, exit again. */
    private fun reuseDeck() = DeckDocument(
        id = "reuse",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(4) { BeatSpec() },
                nodes = listOf(
                    text(
                        "k",
                        enter(0),
                        Build.Exit(beat = 1, effect = "dissolve", durationMs = 200),
                        enter(2),
                        Build.Exit(beat = 3, effect = "dissolve", durationMs = 200),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `an exit moved onto step 0 and back on click round-trips`() {
        val original = reuseDeck()
        for (start in listOf(BuildStart.AfterPrevious, BuildStart.WithPrevious)) {
            val slide = original.slide()
            if (start !in BuildStartEdits.available(slide, "k", 1)) continue
            val (merged, index) = BuildStartEdits.setStartLocating(original, "s", "k", 1, start)
            assertEquals(1, index)
            assertEquals(listOf(0, 0, 1, 2), merged.slide().nodes.single().builds.map { it.beat })
            assertEquals(3, merged.slide().beats.size)
            assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(merged.slide(), "k", 1), "same-node builds on one step chain")
            val split = BuildStartEdits.setStart(merged, "s", "k", 1, BuildStart.OnClick)
            val builds = split.slide().nodes.single().builds
            assertEquals(listOf(0, 1, 2, 3), builds.map { it.beat })
            assertEquals(original.slide().nodes.single().builds.map { it::class }, builds.map { it::class })
            assertNull(builds[1].after, "the split exit opens its own step again")
            assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(split.slide(), "k", 1))
            assertEquals(4, split.slide().beats.size)
        }
    }

    @Test
    fun `an exit on step 0 after another node's enter reads after previous and splits back`() {
        val doc = deck(text("a", enter(0)), text("k", Build.Exit(beat = 1, effect = "dissolve")))
        val (merged, index) = BuildStartEdits.setStartLocating(doc, "s", "k", 0, BuildStart.AfterPrevious)
        assertEquals(0, merged.build("k", index).beat)
        assertEquals("a", merged.build("k", index).after)
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(merged.slide(), "k", index))
        val with = BuildStartEdits.setStart(merged, "s", "k", index, BuildStart.WithPrevious)
        assertNull(with.build("k").after)
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(with.slide(), "k", 0))
        val split = BuildStartEdits.setStart(with, "s", "k", 0, BuildStart.OnClick)
        assertEquals(1, split.build("k").beat)
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(split.slide(), "k", 0))
    }

    @Test
    fun `a change cannot join step 0, where it is the resting state`() {
        val change = Build.Change(beat = 1, set = kotlinx.serialization.json.buildJsonObject { put("opacity", kotlinx.serialization.json.JsonPrimitive(0.5)) })
        val slide = deck(text("a", enter(0)), text("c", change)).slide()
        assertEquals(setOf(BuildStart.OnClick), BuildStartEdits.available(slide, "c", 0))
        val onTwo = deck(text("a", enter(0)), text("b", enter(1)), text("c", change.copy(beat = 2))).slide()
        assertEquals(setOf(BuildStart.OnClick, BuildStart.WithPrevious, BuildStart.AfterPrevious), BuildStartEdits.available(onTwo, "c", 0))
        // After an auto-advancing step 0 the change plays by itself: that start stays the selectable current one.
        val auto = deck(text("a", enter(0)), text("c", change)).let { d ->
            d.copy(slides = d.slides.map { s -> s.copy(beats = s.beats.mapIndexed { i, b -> if (i == 0) b.copy(autoAdvanceMs = 200) else b }) })
        }.slide()
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(auto, "c", 0))
        assertEquals(setOf(BuildStart.OnClick, BuildStart.AfterPrevious), BuildStartEdits.available(auto, "c", 0))
    }
}
