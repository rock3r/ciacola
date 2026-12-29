package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.PhpSyntaxLexer
import kotlin.test.Test
import kotlin.test.assertEquals

class PhpFragmentTest {

    @Test
    fun coloursPhpThatHasNoOpenTag() {
        val code = """
            // Say hello
            function greet(string ${'$'}name): string {
                return 'Hello ' . ${'$'}name;
            }
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(PhpSyntaxLexer, code)

        assertEquals(SyntaxTokenKind.Comment, tokens.first().kind)
        assertEquals(
            listOf("function", "return"),
            tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
        )
        assertEquals(SyntaxTokenKind.Function, tokens.single { it.slice(code) == "greet" }.kind)
        assertEquals(SyntaxTokenKind.String, tokens.single { it.slice(code) == "'Hello '" }.kind)
    }

    @Test
    fun keepsAPageWithoutPhpAsHtml() {
        val code = "<p>Hello</p>"

        val tokens = assertValidSnippetHasNoInvalidTokens(PhpSyntaxLexer, code)

        assertEquals(2, tokens.count { it.kind == SyntaxTokenKind.Tag && it.slice(code) == "p" })
    }
}
