package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Which marks go with copied elements. */
class CopiedMarksTest {

    private fun text(id: String) = NodeSpec(id = id, text = TextPayload(RichTextValue.Plain("Hello world")))

    private fun mark(id: String, on: String, laterOn: String? = null) = NodeSpec(
        id = id,
        mark = MarkPayload(anchor = on),
        builds = listOfNotNull(
            laterOn?.let { Build.Change(beat = 1, set = buildJsonObject { putJsonObject("mark") { put("anchor", it) } }) },
        ),
    )

    private fun stack(id: String, vararg children: NodeSpec) = NodeSpec(id = id, stack = ContainerPayload(children = children.toList()))

    private fun slide(vararg nodes: NodeSpec) = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())

    @Test
    fun `the marks of a copied text are found anywhere on the slide in paint order`() {
        val slide = slide(mark("under", "t"), text("t"), stack("box", mark("inside", "t")), text("other"), mark("theirs", "other"), mark("over", "t"))
        assertEquals(listOf("under", "inside", "over"), CopiedMarks.of(slide, listOf("t")).ids.toList())
    }

    @Test
    fun `a copied container takes the marks on the texts in it`() {
        val slide = slide(mark("m", "t"), stack("outer", stack("inner", text("t"))))
        assertEquals(setOf("m"), CopiedMarks.of(slide, listOf("outer")).ids)
    }

    @Test
    fun `a mark that is copied already is not found again`() {
        val slide = slide(mark("m", "t"), stack("box", text("t"), mark("inside", "t")))
        assertEquals(emptySet(), CopiedMarks.of(slide, listOf("box", "m")).ids)
        assertEquals(setOf("m"), CopiedMarks.of(slide, listOf("box")).ids)
    }

    @Test
    fun `a cut leaves a mark that moves to a text that stays`() {
        val slide = slide(text("a"), text("b"), mark("fixed", "a"), mark("moves", "a", laterOn = "b"))
        val one = CopiedMarks.of(slide, listOf("a"))
        assertEquals(setOf("fixed", "moves"), one.ids)
        assertEquals(setOf("fixed"), one.removedByCut)
        assertEquals(setOf("fixed", "moves"), CopiedMarks.of(slide, listOf("a", "b")).removedByCut)
        assertEquals(emptySet(), CopiedMarks.of(slide, listOf("b")).ids, "the mark starts on a text that was not copied")
    }
}
