package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** An animation that waited for another one does not jump to the start of the step when that one goes or moves. */
class BuildWaitsTest {

    private fun enter(id: String, after: String? = null, durationMs: Int = 300, beat: Int = 1) =
        Build.Enter(beat = beat, id = id, effect = "dissolve", after = after, durationMs = durationMs)

    private fun pulse(id: String, after: String? = null, durationMs: Int = 300, beat: Int = 1) =
        Build.Emphasis(beat = beat, id = id, effect = "pulse", after = after, durationMs = durationMs)

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun deck(vararg nodes: NodeSpec, manual: Map<String, Int> = emptyMap()) = DeckDocument(
        id = "waits",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = manual).takeIf { manual.isNotEmpty() }), BeatSpec()),
                nodes = nodes.toList(),
            ),
        ),
    )

    /** Where each animation starts on step [beat], by its id. The edited deck has no broken `after`. */
    private fun DeckDocument.starts(beat: Int = 1): Map<String?, Int> {
        val issues = DeckDocumentCodec.validate(this).map { it.code }.filter { it.startsWith("AFTER_") || it.startsWith("DANGLING_AFTER") }
        assertEquals(emptyList(), issues)
        return SegmentPlanner.planSegment(this, "s", beat).tracks.associate { it.buildId to it.startMs }
    }

    private fun DeckDocument.afters(): Map<String?, String?> =
        slides.single().nodes.flatMap { it.builds }.associate { it.id to it.after }

    private fun DeckDocument.manual() = slides.single().beats[1].stagger?.manual.orEmpty()

    private fun DeckDocument.deleteBuild(nodeId: String, index: Int) = DeckStructureEdits.deleteBuild(this, "s", nodeId, index)

    private fun DeckDocument.deleteNodes(vararg ids: String) =
        ids.fold(this) { doc, id -> DeckStructureEdits.deleteNode(doc, "s", id, removeReferences = true) }

    @Test
    fun `the next animation takes over the wait of the deleted one`() {
        val first = deck(box("a", enter("a1")), box("n", enter("n1", after = "a"), pulse("n2")))
        assertEquals(mapOf<String?, Int>("a1" to 0, "n1" to 300, "n2" to 600), first.starts())
        assertEquals(mapOf<String?, Int>("a1" to 0, "n2" to 300), first.deleteBuild("n", 0).starts())

        val middle = deck(box("a", enter("a1")), box("n", enter("n1", durationMs = 100), pulse("n2", after = "a"), pulse("n3")))
        assertEquals(mapOf<String?, Int>("a1" to 0, "n1" to 0, "n3" to 300), middle.deleteBuild("n", 1).starts())

        val ownWait = deck(box("a", enter("a1")), box("b", enter("b1")), box("n", enter("n1", after = "a"), pulse("n2", after = "b")))
        assertEquals("b", ownWait.deleteBuild("n", 0).afters()["n2"], "it already waits for something")
    }

    @Test
    fun `another element waits for what ends last of the waits of the deleted animation`() {
        fun startOfX(n1Ms: Int, after: String) = deck(
            box("a", enter("a1")),
            box("n", enter("n1", durationMs = n1Ms), pulse("n2", after = "a")),
            box("x", enter("x1", after = after)),
        ).deleteBuild("n", 1).starts()["x1"]
        for (after in listOf("n", "n#n2")) {
            assertEquals(1_000, startOfX(n1Ms = 1_000, after), "$after: the first animation of n ends last")
            assertEquals(300, startOfX(n1Ms = 100, after), "$after: a ends last")
        }
    }

    @Test
    fun `an element that waited for the entrance of a clip does not jump when the clip also plays on the step`() {
        val clip = NodeSpec(
            id = "clip",
            image = ImagePayload("clip.webp"),
            builds = listOf(enter("in", after = "a"), Build.Playback(beat = 1, id = "play", action = PlaybackAction.Play)),
        )
        val deck = deck(box("a", enter("a1")), clip, box("x", enter("x1", after = "clip")))
        assertEquals(mapOf<String?, Int>("a1" to 0, "in" to 300, "x1" to 600), deck.starts())
        assertEquals(mapOf<String?, Int>("a1" to 0, "x1" to 300), deck.deleteBuild("clip", 0).starts())
    }

    @Test
    fun `an animation moved to the front takes over the wait of the old first one`() {
        val before = deck(box("a", enter("a1")), box("n", pulse("n1", after = "a"), pulse("n2", durationMs = 200)))
        val moved = DeckStructureEdits.moveBuild(before, "s", "n", 1, 0)
        assertEquals(mapOf<String?, Int>("a1" to 0, "n2" to 300, "n1" to 500), moved.starts())
        assertEquals(mapOf<String?, String?>("a1" to null, "n2" to "a", "n1" to null), moved.afters())
        assertEquals(before, DeckStructureEdits.moveBuild(moved, "s", "n", 0, 1), "moving it back restores the deck")
    }

    @Test
    fun `an animation that loses its own wait to a loop takes over the wait of the old first one`() {
        val before = deck(
            box("c", enter("c1")),
            box("n", pulse("n1", after = "c"), pulse("n2", after = "b")),
            box("b", enter("b1", after = "n#n1")),
        )
        assertEquals(mapOf<String?, Int>("c1" to 0, "n1" to 300, "b1" to 600, "n2" to 900), before.starts())
        // b waits for n1, which now plays after n2, so n2 cannot wait for b.
        val moved = DeckStructureEdits.moveBuild(before, "s", "n", 1, 0)
        assertEquals(mapOf<String?, Int>("c1" to 0, "n2" to 300, "n1" to 600, "b1" to 900), moved.starts())
    }

    @Test
    fun `deleting an element in the middle of a chain keeps the rest of the chain`() {
        for (after in listOf("n", "n#n1")) {
            val chain = deck(box("a", enter("a1")), box("n", enter("n1", after = "a")), box("x", enter("x1", after = after)), box("y", enter("y1", after = "x")))
            assertEquals(mapOf<String?, Int>("a1" to 0, "x1" to 300, "y1" to 600), chain.deleteNodes("n").starts(), after)
        }
    }

    @Test
    fun `deleting several elements of a chain waits for the first one that stays`() {
        val m = box("m", enter("m1", after = "a"))
        // The first animation of n leads on: the last one has no wait of its own.
        val n = box("n", enter("n1", after = "m"), pulse("n2"))
        val x = box("x", enter("x1", after = "n"))
        val chain = deck(box("a", enter("a1")), m, n, x)
        val group = NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 200.0, 200.0), stack = ContainerPayload(children = listOf(m, n)))
        val edits = mapOf(
            "m, then n" to chain.deleteNodes("m", "n"),
            "n, then m" to chain.deleteNodes("n", "m"),
            "their group" to deck(box("a", enter("a1")), group, x).deleteNodes("g"),
        )
        for ((name, edited) in edits) assertEquals(mapOf<String?, Int>("a1" to 0, "x1" to 300), edited.starts(), name)
        assertEquals(mapOf<String?, Int>("x1" to 0), chain.deleteNodes("a", "n", "m").starts(), "nothing is left to wait for")
    }

    @Test
    fun `each step keeps its own chain when an element goes`() {
        val doc = deck(
            box("a", enter("a1")),
            box("b", enter("b2", beat = 2, durationMs = 500)),
            box("n", enter("n1", after = "a"), pulse("n2", after = "b", beat = 2)),
            box("x", enter("x1", after = "n"), pulse("x2", after = "n", beat = 2)),
        )
        val deleted = doc.deleteNodes("n")
        assertEquals(mapOf<String?, Int>("a1" to 0, "x1" to 300), deleted.starts(beat = 1))
        assertEquals(mapOf<String?, Int>("b2" to 0, "x2" to 500), deleted.starts(beat = 2))
    }

    @Test
    fun `a start by hand that did not count still does not count`() {
        val doc = deck(
            box("a", enter("a1")),
            box("n", enter("n1", after = "a"), pulse("n2")),
            box("x", enter("x1", after = "n#n1")),
            box("y", enter("y1")),
            manual = mapOf("n" to 700, "x" to 800, "y" to 90),
        )
        assertEquals(mapOf<String?, Int>("a1" to 0, "n1" to 300, "n2" to 600, "x1" to 600, "y1" to 90), doc.starts())

        val withoutBuild = doc.deleteBuild("n", 0)
        assertEquals(mapOf<String?, Int>("a1" to 0, "n2" to 300, "x1" to 300, "y1" to 90), withoutBuild.starts())
        assertEquals(mapOf("x" to 800, "y" to 90), withoutBuild.manual())

        val withoutElement = doc.deleteNodes("n")
        assertEquals(mapOf<String?, Int>("a1" to 0, "x1" to 300, "y1" to 90), withoutElement.starts())
        assertEquals(mapOf("x" to 800, "y" to 90), withoutElement.manual())
    }
}
