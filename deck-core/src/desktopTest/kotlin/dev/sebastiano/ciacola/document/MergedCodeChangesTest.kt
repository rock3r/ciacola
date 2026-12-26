package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * An edit that brings the code changes of several steps to one step leaves one new code there: the last one.
 * All edits go through the store, which refuses a step with two.
 */
class MergedCodeChangesTest {

    private fun lines(vararg lines: Int) = JsonArray(lines.map(::JsonPrimitive))

    /** A change to the code [value], with other [fields] of `code`. */
    private fun code(
        beat: Int,
        value: String,
        vararg fields: Pair<String, JsonElement>,
        opacity: Double? = null,
        id: String? = null,
        after: String? = null,
        durationMs: Int? = null,
    ) = Build.Change(
        beat = beat,
        id = id,
        set = JsonObject(
            buildMap {
                put("code", JsonObject(mapOf("value" to JsonPrimitive(value), *fields)))
                if (opacity != null) put("opacity", JsonPrimitive(opacity))
            },
        ),
        after = after,
        durationMs = durationMs,
    )

    private fun card(vararg builds: Build) = NodeSpec(
        id = "card",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 300.0),
        code = CodePayload(value = "zero\n0", language = "kotlin"),
        builds = builds.toList(),
    )

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(beat: Int, after: String? = null) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300, after = after)

    private fun slide(id: String, steps: Int, vararg nodes: NodeSpec) = SlideSpec(id = id, beats = List(steps) { BeatSpec() }, nodes = nodes.toList())

    private fun store(vararg slides: SlideSpec) =
        DeckDocumentStore(DeckDocument(id = "deck", slides = slides.toList()), initialLoad = DeckLoadState.Loaded)

    private fun DeckDocumentStore.mustEdit(transform: (DeckDocument) -> DeckDocument) =
        assertTrue(edit("Edit", transform), "the edit was refused: $lastRejectedEditErrors")

    private fun DeckDocumentStore.node(id: String, slide: String = "s") =
        SegmentStaggerOrdering.flattenSlideNodes(document.slides.first { it.id == slide }.nodes).first { it.node.id == id }.node

    /** The element as it rests on each step. */
    private fun DeckDocumentStore.states(id: String = "card", slide: String = "s"): List<NodeSpec> {
        val node = node(id, slide)
        return document.slides.first { it.id == slide }.beats.indices.map { JsonMergePatch.resolveNodeAtBeat(node, it).copy(builds = emptyList()) }
    }

    private val first = code(1, "one\n1", "highlightLines" to lines(0))
    private val second = code(2, "two\n2", "highlightLines" to lines(1))
    private val third = code(3, "three\n3")

    @Test
    fun `deleting a step keeps the later code on the merged step, and undo brings both back`() {
        val store = store(slide("s", 4, card(first, second, third)))
        val original = store.document
        val before = store.states()

        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(listOf(before[0], before[2], before[3]), store.states())
        assertEquals(listOf(1, 2), store.node("card").builds.map { it.beat }, "nothing is left of the first change")

        store.undo()
        assertEquals(original, store.document)
    }

    @Test
    fun `deleting steps one after another ends with the last code`() {
        val store = store(slide("s", 4, card(first, second, third)))
        val before = store.states()
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 3) }
        assertEquals(listOf(before[0], before[1], before[3]), store.states())
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(listOf(before[0], before[3]), store.states())
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 1) }
        assertEquals(listOf(before[3]), store.states(), "also on the first step")
    }

    @Test
    fun `the highlighted lines are the ones that the later step showed`() {
        fun merged(later: Build): Pair<List<Int>, List<Int>> {
            val store = store(slide("s", 3, card(first, later)))
            val before = store.states()[2].code!!.highlightLines
            store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
            return before to store.states()[1].code!!.highlightLines
        }
        assertEquals(listOf(1) to listOf(1), merged(second), "lines of its own")
        assertEquals(emptyList<Int>() to emptyList<Int>(), merged(code(2, "two\n2", "highlightLines" to JsonNull)), "no lines")
        assertEquals(listOf(0) to listOf(0), merged(code(2, "two\n2")), "a change without lines showed the ones before it")
    }

    @Test
    fun `lines that were highlighted on their own go into the later change`() {
        val highlight = Build.Change(beat = 2, set = JsonObject(mapOf("code" to JsonObject(mapOf("highlightLines" to lines(0, 1))))))
        val store = store(slide("s", 3, card(first, highlight, code(2, "two\n2"))))
        val before = store.states()
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(listOf(before[0], before[2]), store.states())
        assertEquals(1, store.node("card").builds.size)
    }

    @Test
    fun `what else the earlier change does stays, with its own timing`() {
        val fading = code(1, "one\n1", "highlightLines" to lines(0), opacity = 0.5, id = "fade", durationMs = 700)
        val store = store(slide("s", 3, card(fading, code(2, "two\n2", durationMs = 200))))
        val before = store.states()
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(listOf(before[0], before[2]), store.states())
        val (fade, change) = store.node("card").builds.map { it as Build.Change }
        assertEquals(fading.copy(set = JsonObject(mapOf("opacity" to JsonPrimitive(0.5)))), fade)
        assertEquals(200, change.durationMs)
    }

    @Test
    fun `what waited for the removed change waits for what that one waited for`() {
        val store = store(
            slide(
                "s", 3,
                box("title", enter(1)),
                card(code(1, "one\n1", id = "c1", after = "title"), second),
                box("box", enter(1, after = "card#c1")),
            ),
        )
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals("title", store.node("box").builds.single().after)
        assertEquals("title", store.node("card").builds.single().after)
    }

    @Test
    fun `the manual delay of the removed change goes with it`() {
        val delayed = slide("s", 3, card(first, second)).copy(beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("card" to 300))), BeatSpec()))
        val store = store(delayed)
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(emptyMap<String, Int>(), store.document.slides.single().beats[1].stagger?.manual.orEmpty())
    }

    @Test
    fun `a start that merges two steps leaves one code change and finds it`() {
        val store = store(slide("s", 3, card(first, second)))
        val before = store.states()
        val (_, index) = BuildStartEdits.setStartLocating(store.document, "s", "card", 1, BuildStart.AfterPrevious)
        store.mustEdit { BuildStartEdits.setStart(it, "s", "card", 1, BuildStart.AfterPrevious) }
        assertEquals(listOf(before[0], before[2]), store.states())
        assertEquals(0, index)
        assertEquals(1, store.node("card").builds.size)
        store.undo()
        assertEquals(before, store.states())
    }

    @Test
    fun `an animation set to start after a code change that goes starts with the one that stays`() {
        val store = store(slide("s", 3, box("title", enter(1)), box("box", enter(2)), card(code(1, "one\n1", after = "title"), second)))
        val before = store.states()
        store.mustEdit { BuildStartEdits.setStart(it, "s", "box", 0, BuildStart.AfterPrevious) }
        assertEquals(listOf(before[0], before[2]), store.states())
        assertEquals("title", store.node("box").builds.single().after)
        assertEquals("title", store.node("card").builds.single().after)
    }

    @Test
    fun `an animation set to start after a code change that stays waits for it`() {
        val fading = code(1, "one\n1", opacity = 0.5, id = "fade")
        val store = store(slide("s", 3, box("box", enter(2)), card(fading, second)))
        store.mustEdit { BuildStartEdits.setStart(it, "s", "box", 0, BuildStart.AfterPrevious) }
        assertEquals("card#fade", store.node("box").builds.single().after)
        assertEquals(2, store.node("card").builds.size)
    }

    /** Pastes a card with three code changes on a slide with [steps] steps. */
    private fun pasted(steps: Int): Pair<List<CodePayload?>, List<CodePayload?>> {
        val store = store(slide("s", 4, card(first, second, third)), slide("t", steps))
        val original = store.document
        var id = ""
        store.mustEdit { doc ->
            val (next, ids) = DeckStructureEdits.insertCopiedNodes(doc, "t", doc.slides.first().nodes, sourceSlideId = "s")
            id = ids.single()
            next
        }
        val result = store.states().map { it.code } to store.states(id, "t").map { it.code }
        store.undo()
        assertEquals(original, store.document)
        return result
    }

    @Test
    fun `a paste on a slide with fewer steps shows the last code on the last step`() {
        val (source, twoOnLast) = pasted(steps = 3)
        assertEquals(listOf(source[0], source[1], source[3]), twoOnLast)
        val (_, threeOnLast) = pasted(steps = 2)
        assertEquals(listOf(source[0], source[3]), threeOnLast)
    }

    /** Pastes [node] of a slide with four steps on a slide with two, and returns the store and the id of the copy. */
    private fun pastedOnTwoSteps(node: NodeSpec, delays: Map<Int, Int> = emptyMap()): Pair<DeckDocumentStore, String> {
        val source = slide("s", 4, node).copy(
            beats = List(4) { step -> BeatSpec(stagger = delays[step]?.let { Stagger(manual = mapOf(node.id to it)) }) },
        )
        val store = store(source, slide("t", 2))
        var id = ""
        store.mustEdit { doc ->
            val settings = DeckStructureEdits.copiedNodeSettings(doc, "s", listOf(node.id))
            val (next, ids) = DeckStructureEdits.insertCopiedNodes(doc, "t", listOf(node), sourceSlideId = "s", settings = settings)
            id = ids.single()
            next
        }
        return store to id
    }

    @Test
    fun `a paste shows the last code also when the deck lists a later step first`() {
        val (store, id) = pastedOnTwoSteps(card(second, third, first))
        val source = store.states()
        assertEquals("three\n3", source.last().code?.value)
        assertEquals(listOf(source.first().code, source.last().code), store.states(id, "t").map { it.code })
    }

    @Test
    fun `other changes of a pasted element also end as on its slide when a later step is listed first`() {
        fun fade(beat: Int, opacity: Double) = Build.Change(beat = beat, set = JsonObject(mapOf("opacity" to JsonPrimitive(opacity))))
        val (store, id) = pastedOnTwoSteps(box("box", fade(2, 0.2), fade(1, 0.6)))
        assertEquals(0.2, store.states("box").last().opacity)
        assertEquals(0.2, store.states(id, "t").last().opacity)
    }

    @Test
    fun `a manual delay stays with its build when a later step is listed first`() {
        fun fade(beat: Int, opacity: Double) = Build.Change(beat = beat, set = JsonObject(mapOf("opacity" to JsonPrimitive(opacity))))
        val (store, id) = pastedOnTwoSteps(box("box", fade(2, 0.2), fade(1, 0.6)), delays = mapOf(1 to 300))
        assertEquals(mapOf(id to 300), store.document.slides.last().beats[1].stagger?.manual.orEmpty())
    }

    @Test
    fun `deleting a step keeps the later code also when the deck lists it first`() {
        val store = store(slide("s", 4, card(third, second, first)))
        val before = store.states()
        store.mustEdit { DeckStructureEdits.deleteBeat(it, "s", 2) }
        assertEquals(listOf(before[0], before[2], before[3]), store.states())
    }
}
