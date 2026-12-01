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

    @Test
    fun `a start change is one undo step`() {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        store.edit("Start b on click") { BuildStartEdits.setStart(it, "s", "b", 0, BuildStart.OnClick) }
        assertEquals(listOf(1, 2, 2, 3, 4), store.document.beats("a", "b", "c", "d", "e"))
        store.undo()
        assertEquals(deck(), store.document)
    }
}
