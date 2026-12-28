package dev.sebastiano.ciacola.replications.jewel

import dev.sebastiano.ciacola.replications.jewel.MarkdownInline.Code
import dev.sebastiano.ciacola.replications.jewel.MarkdownInline.Plain
import kotlin.test.Test
import kotlin.test.assertEquals

/** How the live Markdown slide reads the ends of lines, in paragraphs, list items and code. */
class LiveMarkdownLineBreaksTest {
    private fun paragraph(source: String) = assertParagraph(parseMarkdownDocument(source))

    private fun assertParagraph(blocks: List<MarkdownBlock>): List<MarkdownInline> =
        (blocks.single() as MarkdownBlock.Paragraph).inlines

    @Test
    fun `two spaces or a backslash at the end of a line break it`() {
        assertEquals(listOf(Plain("one\ntwo")), paragraph("one  \ntwo"))
        assertEquals(listOf(Plain("one\ntwo")), paragraph("one\\\ntwo"))
        assertEquals(listOf(Plain("one two")), paragraph("one \ntwo"))
        assertEquals(listOf(Plain("one\\ two")), paragraph("one\\\\\ntwo"), "an escaped backslash is text")
        assertEquals(listOf(Plain("one\\")), paragraph("one\\"), "nothing follows the last line")
        assertEquals(listOf(Code("a\\ b")), paragraph("`a\\\nb`"), "a code span has no line breaks")
    }

    @Test
    fun `an indented line continues the text of its list item`() {
        val list = parseMarkdownDocument("- one\n  two  \n  three\n  - child\n- next\n\n  own paragraph").single() as MarkdownBlock.BulletList
        assertEquals(listOf(listOf(Plain("one two\nthree")), listOf(Plain("next"))), list.items.map { it.inlines })
        val child = list.items[0].children.single() as MarkdownBlock.BulletList
        assertEquals(listOf(Plain("child")), child.items.single().inlines)
        assertEquals(listOf(Plain("own paragraph")), assertParagraph(list.items[1].children))

        val tasks = parseMarkdownDocument("- [x] one\n  two\n  > quote").single() as MarkdownBlock.TaskList
        assertEquals(listOf(Plain("one two")), tasks.items.single().content)
        assertEquals(1, tasks.items.single().children.filterIsInstance<MarkdownBlock.BlockQuote>().size)
    }

    @Test
    fun `a line that looks like a link definition stays in indented code`() {
        for (indent in listOf("    ", "\t")) {
            val code = parseMarkdownDocument("${indent}first\n$indent[x]: y").single()
            assertEquals(MarkdownBlock.CodeBlock(language = "", code = "first\n[x]: y"), code)
        }
    }
}
