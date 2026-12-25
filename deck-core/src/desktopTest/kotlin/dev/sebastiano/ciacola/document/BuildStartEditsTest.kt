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
            // c starts with the step while b, the one before it, waits for a: no start describes that.
            listOf(BuildStart.OnClick, BuildStart.AfterPrevious, null, BuildStart.OnClick, BuildStart.OnClick),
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
        // b and c both wait for a; when b's click group (b, c) moves on, c would wait for an earlier step.
        val doc = BuildStartEdits.setStart(
            deck(text("a", enter(1)), text("b", enter(1, after = "a")), text("c", enter(1, after = "a")), text("d", enter(2))),
            "s", "b", 0, BuildStart.OnClick,
        )
        assertEquals(listOf(1, 2, 2, 3), doc.beats("a", "b", "c", "d"))
        assertNull(doc.build("c").after)
        assertEquals(emptyList(), afterIssues(doc))
    }

    @Test
    fun `on click takes along a build that waits for the moved one, wherever its node is`() {
        // a waits for c, so the order on the step is b, c, a.
        val doc = BuildStartEdits.setStart(
            deck(text("a", enter(1, after = "c")), text("b", enter(1)), text("c", enter(1)), text("d", enter(2))),
            "s", "c", 0, BuildStart.OnClick,
        )
        assertEquals(listOf(2, 1, 2, 3), doc.beats("a", "b", "c", "d"))
        assertEquals("c", doc.build("a").after)
        assertEquals(emptyList(), afterIssues(doc))
    }

    @Test
    fun `after previous on a node that is earlier on the slide reads back and splits again`() {
        val original = deck(text("back", enter(2)), text("front", enter(1)))
        val doc = BuildStartEdits.setStart(original, "s", "back", 0, BuildStart.AfterPrevious)
        assertEquals("front", doc.build("back").after)
        assertEquals(200, startMs(doc, 1, "back"), "back plays when front ends")
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(doc.slide(), "back", 0))
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(doc.slide(), "front", 0))
        assertEquals(BuildStart.entries.toSet() - BuildStart.WithSlide, BuildStartEdits.available(doc.slide(), "back", 0))

        val split = BuildStartEdits.setStart(doc, "s", "back", 0, BuildStart.OnClick)
        assertEquals(listOf(1, 2), split.beats("front", "back"))
        assertNull(split.build("back").after)
    }

    @Test
    fun `with previous on a node that is earlier on the slide plays both on one click, and they separate again`() {
        val waiting = deck(text("back", enter(1, after = "front")), text("front", enter(1)))
        assertEquals(BuildStart.AfterPrevious, BuildStartEdits.startOf(waiting.slide(), "back", 0))

        val together = BuildStartEdits.setStart(waiting, "s", "back", 0, BuildStart.WithPrevious)
        assertNull(together.build("back").after)
        assertEquals(startMs(together, 1, "front"), startMs(together, 1, "back"))
        // Without a wait the node order decides which of the two is first.
        assertEquals(BuildStart.OnClick, BuildStartEdits.startOf(together.slide(), "back", 0))
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(together.slide(), "front", 0))

        val apart = BuildStartEdits.setStart(together, "s", "front", 0, BuildStart.OnClick)
        assertEquals(listOf(1, 2), apart.beats("back", "front"))
    }

    @Test
    fun `after previous never makes two builds wait for each other`() {
        // back already waits for front, so front has nothing before it on the step.
        val doc = deck(text("back", enter(1, after = "front")), text("front", enter(1)))
        assertEquals(setOf(BuildStart.OnClick), BuildStartEdits.available(doc.slide(), "front", 0))
        val edited = BuildStartEdits.setStart(doc, "s", "front", 0, BuildStart.AfterPrevious)
        assertNull(edited.build("front").after)
        assertEquals(emptyList(), afterIssues(edited))
    }

    @Test
    fun `after previous looks past a clip playback build, which nothing can wait for`() {
        val play = Build.Playback(beat = 1, action = PlaybackAction.Play)
        val alone = deck(text("clip", play), text("caption", enter(2)))
        assertEquals(setOf(BuildStart.OnClick, BuildStart.WithPrevious), BuildStartEdits.available(alone.slide(), "caption", 0))

        val withTitle = deck(text("title", enter(1)), text("clip", play), text("caption", enter(2)))
        val doc = BuildStartEdits.setStart(withTitle, "s", "caption", 0, BuildStart.AfterPrevious)
        assertEquals("title", doc.build("caption").after)
        assertEquals(200, startMs(doc, 1, "caption"))
        assertEquals(emptyList(), afterIssues(doc))
    }

    @Test
    fun `on click moves the manual delays of the builds that move`() {
        val doc = BuildStartEdits.setStart(
            deck(text("a", enter(1)), text("b", enter(1)), text("c", enter(1))).withManualDelays("a" to 50, "b" to 400, "c" to 150),
            "s", "b", 0, BuildStart.OnClick,
        )
        assertEquals(mapOf("a" to 50), doc.slide().beats[1].stagger?.manual)
        assertEquals(mapOf("b" to 400, "c" to 150), doc.slide().beats[2].stagger?.manual)
        assertEquals(400, startMs(doc, 2, "b"))
        assertEquals(150, startMs(doc, 2, "c"))
    }

    @Test
    fun `on click keeps the stagger and the phases of the step for the builds that move`() {
        val phases = Phases(enter = Timing(delayMs = 100, durationMs = 700))
        val stagger = Stagger(ms = 150, manual = mapOf("a" to 50))
        val plain = Build.Enter(beat = 1, effect = "dissolve")
        val before = deck(text("a", plain), text("b", plain), text("c", plain), text("d", enter(2))).let { doc ->
            doc.copy(
                slides = doc.slides.map { s ->
                    s.copy(beats = s.beats.mapIndexed { i, beat -> if (i == 1) beat.copy(phases = phases, stagger = stagger) else beat })
                },
            )
        }
        fun track(doc: DeckDocument, beat: Int, id: String) = SegmentPlanner.planSegment(doc, "s", beat).tracks.first { it.nodeId == id }
        assertEquals(150, startMs(before, 1, "c") - startMs(before, 1, "b"))

        val doc = BuildStartEdits.setStart(before, "s", "b", 0, BuildStart.OnClick)
        assertEquals(listOf(1, 2, 2, 3), doc.beats("a", "b", "c", "d"))
        assertEquals(100, startMs(doc, 2, "b"), "after the delay of its phase")
        assertEquals(150, startMs(doc, 2, "c") - startMs(doc, 2, "b"), "c still follows b")
        assertEquals(track(before, 1, "c").durationMs, track(doc, 2, "c").durationMs)
        assertEquals(stagger, doc.slide().beats[1].stagger, "the split step keeps its own")
        assertEquals(phases, doc.slide().beats[1].phases)
        assertNull(doc.slide().beats[3].stagger, "a later step does not get it")
    }

    @Test
    fun `on click leaves a manual delay with the node's first build on the step`() {
        // The delay holds back b's enter; its pulse follows the enter and never had a delay.
        val doc = BuildStartEdits.setStart(
            deck(text("a", enter(1)), text("b", enter(1), Build.Emphasis(beat = 1, effect = "pulse"))).withManualDelays("b" to 400),
            "s", "b", 1, BuildStart.OnClick,
        )
        assertEquals(listOf(1, 2), doc.slide().nodes.first { it.id == "b" }.builds.map { it.beat })
        assertEquals(mapOf("b" to 400), doc.slide().beats[1].stagger?.manual)
        assertNull(doc.slide().beats[2].stagger)
        assertEquals(400, startMs(doc, 1, "b"))
        assertEquals(0, startMs(doc, 2, "b"))
    }

    @Test
    fun `on click drops a manual delay that an after kept from counting`() {
        val doc = BuildStartEdits.setStart(deck().withManualDelays("b" to 400), "s", "b", 0, BuildStart.OnClick)
        assertNull(doc.slide().beats[1].stagger)
        assertEquals(0, startMs(doc, 2, "b"))
    }

    @Test
    fun `with previous drops a manual delay that an after kept from counting, and keeps one that counted`() {
        val doc = BuildStartEdits.setStart(deck().withManualDelays("b" to 400, "c" to 90), "s", "b", 0, BuildStart.WithPrevious)
        assertNull(doc.build("b").after)
        assertEquals(mapOf("c" to 90), doc.slide().beats[1].stagger?.manual)
        assertEquals(listOf(0, 90), listOf("b", "c").map { startMs(doc, 1, it) })

        // d opens step 2, so its delay counts there. It still does on the merged step.
        val counted = deck().let { deck ->
            deck.copy(
                slides = deck.slides.map { s ->
                    s.copy(beats = s.beats.mapIndexed { i, b -> if (i == 2) b.copy(stagger = Stagger(manual = mapOf("d" to 250))) else b })
                },
            )
        }
        assertEquals(250, startMs(BuildStartEdits.setStart(counted, "s", "d", 0, BuildStart.WithPrevious), 1, "d"))
    }

    private fun DeckDocument.withManualDelays(vararg delays: Pair<String, Int>) = copy(
        slides = slides.map { s ->
            s.copy(beats = s.beats.mapIndexed { i, b -> if (i == 1) b.copy(stagger = Stagger(manual = mapOf(*delays))) else b })
        },
    )

    private fun startMs(doc: DeckDocument, beat: Int, nodeId: String) =
        SegmentPlanner.planSegment(doc, "s", beat).tracks.first { it.nodeId == nodeId }.startMs

    private fun afterIssues(doc: DeckDocument) =
        DeckDocumentCodec.validate(doc).filter { it.code.startsWith("AFTER_") || it.code.startsWith("DANGLING") }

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

    private fun DeckDocument.start(nodeId: String, index: Int = 0) = BuildStartEdits.startOf(slide(), nodeId, index)
    private fun DeckDocument.withPrevious(nodeId: String) = BuildStartEdits.setStart(this, "s", nodeId, 0, BuildStart.WithPrevious)
    private fun DeckDocument.afterPrevious(nodeId: String) = BuildStartEdits.setStart(this, "s", nodeId, 0, BuildStart.AfterPrevious)
    private fun DeckDocument.onClick(nodeId: String) = BuildStartEdits.setStart(this, "s", nodeId, 0, BuildStart.OnClick)
    private fun DeckDocument.afters(vararg ids: String) = ids.map { build(it).after }

    @Test
    fun `with previous starts with a build that waits, and only its own delay counts from there`() {
        val before = deck(
            text("a", enter(1)),
            text("b", enter(1, after = "a").copy(delayMs = 70)),
            text("c", enter(2).copy(delayMs = 30)),
        )
        val doc = before.withPrevious("c")
        assertEquals(listOf(1, 1, 1), doc.beats("a", "b", "c"))
        assertEquals("a", doc.build("c").after)
        assertEquals(listOf(270, 230), listOf("b", "c").map { startMs(doc, 1, it) })
        assertEquals(BuildStart.WithPrevious, doc.start("c"))
        assertEquals(BuildStart.AfterPrevious, doc.start("b"))
        assertEquals(emptyList(), afterIssues(doc))
    }

    @Test
    fun `several in a row start with the same build, and the next one after them`() {
        val ids = listOf("a", "b", "c", "d", "e")
        val doc = deck(*ids.map { text(it, enter(1)) }.toTypedArray()).afterPrevious("b").withPrevious("c").withPrevious("d").afterPrevious("e")
        assertEquals(listOf(null, "a", "a", "a", "d"), doc.afters("a", "b", "c", "d", "e"))
        assertEquals(listOf(0, 200, 200, 200, 400), ids.map { startMs(doc, 1, it) })
        assertEquals(
            listOf(BuildStart.OnClick, BuildStart.AfterPrevious, BuildStart.WithPrevious, BuildStart.WithPrevious, BuildStart.AfterPrevious),
            ids.map { doc.start(it) },
        )
    }

    @Test
    fun `with previous starts with the second build of an element, which waits without an after`() {
        val doc = deck(text("a", enter(1), Build.Emphasis(beat = 1, effect = "pulse", durationMs = 300)), text("c", enter(2))).withPrevious("c")
        assertEquals("b1", doc.build("a").id, "the name of a alone means its pulse")
        assertEquals("a#b1", doc.build("c").after)
        assertEquals(200, startMs(doc, 1, "c"))
        assertEquals(BuildStart.WithPrevious, doc.start("c"))
    }

    @Test
    fun `with previous takes the longer wait of a build that waits for two`() {
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200, after = "x")
        val doc = deck(text("x", enter(1).copy(durationMs = 500)), text("y", enter(1), pulse), text("z", enter(2))).withPrevious("z")
        assertEquals("x", doc.build("z").after)
        assertEquals(500, startMs(doc, 1, "z"))
        assertEquals(BuildStart.WithPrevious, doc.start("z"))
    }

    @Test
    fun `sharing only the shorter of two waits is not with previous`() {
        // y's pulse waits for y's entrance (200 ms) and for x (500 ms). z waits for y's entrance only.
        val entrance = enter(1).copy(id = "in")
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200, after = "x")
        val doc = deck(
            text("x", enter(1).copy(durationMs = 500)),
            text("y", entrance, pulse),
            text("z", enter(1, after = "y#in")),
        )
        assertEquals(200, startMs(doc, 1, "z"))
        assertEquals(BuildStart.AfterPrevious, doc.start("z"))

        val with = doc.withPrevious("z")
        assertEquals("x", with.build("z").after)
        assertEquals(500, startMs(with, 1, "z"))
        assertEquals(BuildStart.WithPrevious, with.start("z"))
    }

    @Test
    fun `the lengths of the theme decide which of two waits counts`() {
        val move = Build.Change(beat = 1, set = kotlinx.serialization.json.buildJsonObject { put("opacity", kotlinx.serialization.json.JsonPrimitive(0.5)) })
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200, after = "x")
        val doc = deck(text("x", move), text("y", enter(1).copy(durationMs = 2_000), pulse), text("z", enter(2))).copy(
            defaultTheme = "slow",
            themes = mapOf("slow" to DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(durationMs = 3_000))),
        ).withPrevious("z")
        assertEquals("x", doc.build("z").after)
        assertEquals(3_000, startMs(doc, 1, "z"))
        assertEquals(BuildStart.WithPrevious, BuildStartEdits.startOf(doc.slide(), "z", 0, doc))
    }

    @Test
    fun `a stored build without a wait behind one that waits keeps its timing until a start is chosen`() {
        val old = deck()
        assertEquals(0, startMs(old, 1, "c"))
        assertNull(old.start("c"))
        assertEquals(true, BuildStartEdits.startsApart(old.slide(), "c", 0))
        assertEquals(listOf(false, false), listOf("a", "b").map { BuildStartEdits.startsApart(old.slide(), it, 0) })
        assertEquals(BuildStart.entries.toSet() - BuildStart.WithSlide, BuildStartEdits.available(old.slide(), "c", 0))

        val with = old.withPrevious("c")
        assertEquals("a", with.build("c").after)
        assertEquals(200, startMs(with, 1, "c"))
        assertEquals(BuildStart.WithPrevious, with.start("c"))
        assertEquals("b", old.afterPrevious("c").build("c").after)
        assertEquals(BuildStart.OnClick, old.onClick("c").start("c"))
    }

    @Test
    fun `a wait for a build further back reads after previous`() {
        val doc = deck(text("a", enter(1)), text("b", enter(1)), text("c", enter(1, after = "a")))
        assertEquals(BuildStart.WithPrevious, doc.start("b"))
        assertEquals(BuildStart.AfterPrevious, doc.start("c"))
    }

    @Test
    fun `builds that start on the click of a merged step get the new wait of its first one`() {
        val before = deck(text("a", enter(1)), text("b", enter(1, after = "a")), text("c", enter(2)), text("d", enter(2)), text("e", enter(3)))
        val with = before.withPrevious("c")
        assertEquals(listOf("a", "a"), with.afters("c", "d"))
        assertEquals(listOf(200, 200), listOf("c", "d").map { startMs(with, 1, it) })
        assertEquals(BuildStart.WithPrevious, with.start("d"))
        assertEquals(2, with.build("e").beat)

        val after = before.afterPrevious("c")
        assertEquals(listOf("b", "b"), after.afters("c", "d"))
        assertEquals(listOf(400, 400), listOf("c", "d").map { startMs(after, 1, it) })
        assertEquals(BuildStart.WithPrevious, after.start("d"))
    }

    @Test
    fun `builds that start with another one go along when its start changes`() {
        val waiting = deck(text("a", enter(1)), text("b", enter(1, after = "a")), text("c", enter(1, after = "a")), text("d", enter(1, after = "c")))
        val with = waiting.withPrevious("b")
        assertEquals(listOf(null, null, "c"), with.afters("b", "c", "d"))
        assertEquals(BuildStart.WithPrevious, with.start("c"))
        assertEquals(waiting, with.afterPrevious("b"), "and back")

        val split = waiting.onClick("b")
        assertEquals(listOf(1, 2, 2, 2), split.beats("a", "b", "c", "d"))
        assertEquals(listOf(null, null, "c"), split.afters("b", "c", "d"))
        assertEquals(listOf(0, 0), listOf("b", "c").map { startMs(split, 2, it) })
        assertEquals(listOf(BuildStart.OnClick, BuildStart.WithPrevious), listOf("b", "c").map { split.start(it) })
    }

    @Test
    fun `with previous after on click gives the same slide again`() {
        val with = deck(text("a", enter(1)), text("b", enter(1, after = "a")), text("c", enter(1, after = "a")))
        val split = with.onClick("c")
        assertEquals(BuildStart.OnClick, split.start("c"))
        assertNull(split.build("c").after)
        assertEquals(with.slide().nodes, split.withPrevious("c").slide().nodes)
    }

    @Test
    fun `both keep playing together when the build they wait for is deleted`() {
        val doc = deck(text("z", enter(1)), text("a", enter(1, after = "z")), text("b", enter(1, after = "a")), text("c", enter(2))).withPrevious("c")
        val deleted = DeckStructureEdits.deleteBuild(doc, "s", "a", 0)
        assertEquals(listOf("z", "z"), deleted.afters("b", "c"))
        assertEquals(BuildStart.WithPrevious, deleted.start("c"))
    }

    @Test
    fun `with previous puts a hand-set start out of use, and on click drops it`() {
        val with = deck().withManualDelays("c" to 90).withPrevious("c")
        assertEquals(200, startMs(with, 1, "c"))
        val split = with.onClick("c")
        assertEquals(0, startMs(split, 2, "c"))
        assertEquals(true, split.slide().beats.all { it.stagger?.manual.isNullOrEmpty() })
    }

    @Test
    fun `with previous on a node that is earlier on the slide shares the wait, and the node order names the first`() {
        val doc = deck(text("back", enter(2)), text("a", enter(1)), text("front", enter(1, after = "a"))).withPrevious("back")
        assertEquals("a", doc.build("back").after)
        assertEquals(startMs(doc, 1, "front"), startMs(doc, 1, "back"))
        assertEquals(BuildStart.AfterPrevious, doc.start("back"))
        assertEquals(BuildStart.WithPrevious, doc.start("front"))
    }
}
