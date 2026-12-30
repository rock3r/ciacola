package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals

/** The sentences of the Issues panel keep every word of the finding, and use the words of Studio. */
class LintSentenceWordsTest {

    private val deck = DeckDocument(
        id = "d",
        slides = listOf(
            SlideSpec(id = "s", nodes = listOf(NodeSpec(id = "n", name = "Heading", text = TextPayload(value = RichTextValue.Plain("Hi"))))),
        ),
    )

    private fun sentence(id: String, detail: String) = plainLintSentence(
        DocumentLintIssue(
            id = id,
            code = "SOME_CODE",
            severity = LintSeverity.Warning,
            source = DocumentLintSource.StaticValidation,
            slideIndex = 0,
            slideId = "s",
            nodeId = "n",
            title = "Title",
            detail = detail,
        ),
        deck,
    )

    @Test
    fun `only the address of a deck finding goes`() {
        assertEquals("Two parts: the first and the second.", sentence("doc:SOME_CODE:s/n:12", "s/n: Two parts: the first and the second."))
        assertEquals("Two parts: the first and the second.", sentence("doc:SOME_CODE:s/n#a:b:-12", "s/n#a:b: Two parts: the first and the second."))
    }

    @Test
    fun `a finding without an address keeps the text before its first colon`() {
        assertEquals("Two parts: the first and the second.", sentence("clip:x:s:n", "Two parts: the first and the second."))
    }

    @Test
    fun `the words of the file become the words of Studio, except in quotes`() {
        assertEquals(
            "'after' target 'a build on beat 2' is on Build Step 2, not Build Step 3.",
            sentence("doc:SOME_CODE:s/n:1", "s/n: 'after' target 'a build on beat 2' is on beat 1, not beat 2."),
        )
        assertEquals(
            "An animation of \u201CHeading\u201D runs on two Build Steps of the element's 'repeat'.",
            sentence("doc:SOME_CODE:s/n:1", "s/n: A build of 'n' runs on two beats of the node's 'repeat'."),
        )
        assertEquals(
            "An animation is on Build Step 6, but the slide has only 4 Build Steps.",
            sentence("doc:SOME_CODE:s/n:1", "s/n: Build beat 5 out of range 0..3."),
        )
    }
}
