package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.MarkdownSyntaxLexer
import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownNestedListSyntaxLexerTest {

    @Test
    fun readsBlocksInAListItemThatIsIndentedByFourSpaces() {
        val code = """
            - Fruit
                - Apple
                    - Green

            1. Install the tool:

                ```kotlin
                val version = 2
                ```

                Then run `setup` again.

            Done.

                indented code
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-nested-list")
        val markers = tokens.filter { it.slice(code) == "-" }.map { it.kind }
        assertEquals(List(3) { SyntaxTokenKind.Punctuation }, markers)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "val" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Then" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code).contains("indented") }.kind)
    }

    @Test
    fun endsAnUnclosedFenceWithItsListItem() {
        val code = """
            - item

                ```kotlin
                val x = 1

            # Heading

            Then run `setup` again.
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-unclosed-fence-in-item")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "val" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "Heading" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Then" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "`setup`" }.kind)
    }

    @Test
    fun endsAnUnclosedFenceOnTheMarkerLineWithItsListItem() {
        val code = """
            - ```kotlin
              val x = 1

            # Heading

            Then run `setup` again.
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-unclosed-fence-on-marker")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "val" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "Heading" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Then" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "`setup`" }.kind)
    }

    @Test
    fun keepsBlankLinesInAClosedFenceOfAListItem() {
        val code = """
            1. Install the tool:

                ```kotlin
                val first = 1

                fun second() = 2
                ```

            # Heading

            ```kotlin
            var third = 3

            class Fourth
            ```
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-closed-fence-in-item")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "val" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "fun" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "Heading" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "var" }.kind)
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "class" }.kind)
    }

    @Test
    fun endsAnHtmlBlockWithItsListItem() {
        val code = """
            - First
                <div>Box</div>
            - Second has `code`
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-html-in-item")
        val markers = tokens.filter { it.slice(code) == "-" }.map { it.kind }
        assertEquals(List(2) { SyntaxTokenKind.Punctuation }, markers)
        assertEquals(SyntaxTokenKind.String, tokens.first { it.slice(code) == "`code`" }.kind)
    }

    @Test
    fun endsAnUnclosedHtmlCommentWithItsListItem() {
        val code = """
            - item

                <!-- write this later

            # Heading
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-html-comment-in-item")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "Heading" }.kind)
    }

    @Test
    fun readsAHeadingAfterAnUnclosedHtmlCommentInAQuote() {
        val code = "> <!-- write this later\r\n# Heading\r\nThen `code`"
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-html-comment-in-quote")
        assertEquals(SyntaxTokenKind.Keyword, tokens.first { it.slice(code) == "Heading" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Then" }.kind)
    }

    @Test
    fun readsARuleAfterAListItemAsARule() {
        val code = """
            - item

                Text in the item
            ---
            Then more text
        """.trimIndent()
        val tokens = assertValidSnippetHasNoInvalidTokens(MarkdownSyntaxLexer, code, "md-rule-after-item")
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Text" }.kind)
        assertEquals(SyntaxTokenKind.Punctuation, tokens.first { it.slice(code) == "---" }.kind)
        assertEquals(SyntaxTokenKind.Plain, tokens.first { it.slice(code) == "Then" }.kind)
    }
}
