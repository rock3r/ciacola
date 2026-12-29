package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.ShellSyntaxLexer
import kotlin.test.Test
import kotlin.test.assertEquals

class ShellQuotedDefaultValueTest {

    @Test
    fun anApostropheInAQuotedDefaultValueDoesNotOpenAString() {
        val code = """
            : "${'$'}{API_KEY:?API_KEY isn't set}"
            if [ -f .env ]; then
              echo "ready"
            fi
        """.trimIndent()

        val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

        assertEquals(
            listOf("if", "then", "fi"),
            tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
        )
    }

    @Test
    fun singleQuotesStillQuoteTheKeyOfAnArrayBeforeAQuotedDefaultValue() {
        for (key in listOf("'my key'", "'x}\"y'", "'a]b'")) {
            val code = "echo \"${'$'}{colors[$key]:-isn't set}\"; if true; then echo 'done'; fi"

            val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

            assertEquals(SyntaxTokenKind.String, tokens.single { it.slice(code) == key }.kind)
            assertEquals(
                listOf("if", "then", "fi"),
                tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
            )
        }
    }

    @Test
    fun aBracketInDoubleQuotesOrAfterABackslashDoesNotEndTheKeyOfAnArray() {
        for (bracket in listOf("\"]-\"", "\\]-")) {
            val code = "echo \"${'$'}{colors[$bracket'x}\"y']:-isn't set}\"; if true; then echo 'done'; fi"

            val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

            assertEquals(SyntaxTokenKind.String, tokens.single { it.slice(code) == "'x}\"y'" }.kind)
            assertEquals(
                listOf("if", "then", "fi"),
                tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
            )
        }
    }

    @Test
    fun singleQuotesStillQuoteInAnExpansionInsideTheKeyOfAnArray() {
        for (rest in listOf(":-isn't set", "")) {
            val code = "echo \"${'$'}{colors[${'$'}{key:-'x}y'}]$rest}\"; if true; then echo 'done'; fi"

            val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

            assertEquals(SyntaxTokenKind.String, tokens.single { it.slice(code) == "'x}y'" }.kind)
            assertEquals(
                listOf("if", "then", "fi"),
                tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
            )
        }
    }

    @Test
    fun anApostropheInAQuotedDefaultValueAfterAKeyWithBracketsDoesNotOpenAString() {
        val code = "echo \"${'$'}{colors[${'$'}{keys[0]}]:-isn't set}\"; if true; then echo 'done'; fi"

        val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

        assertEquals(
            listOf("if", "then", "fi"),
            tokens.filter { it.kind == SyntaxTokenKind.Keyword }.map { it.slice(code) },
        )
    }

    @Test
    fun singleQuotesStillQuoteInAnUnquotedDefaultValue() {
        val code = "echo ${'$'}{NAME:-'a } b'}; echo done"

        val tokens = assertValidSnippetHasNoInvalidTokens(ShellSyntaxLexer, code)

        assertEquals(SyntaxTokenKind.String, tokens.single { it.slice(code) == "'a } b'" }.kind)
    }
}
