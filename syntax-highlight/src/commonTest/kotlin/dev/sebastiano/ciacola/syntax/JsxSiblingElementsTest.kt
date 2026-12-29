package dev.sebastiano.ciacola.syntax

import dev.sebastiano.ciacola.syntax.lexer.JavaScriptSyntaxLexer
import dev.sebastiano.ciacola.syntax.lexer.TypeScriptSyntaxLexer
import kotlin.test.Test
import kotlin.test.assertEquals

class JsxSiblingElementsTest {

    @Test
    fun coloursEveryElementWhenSiblingsHaveNoParent() {
        val code = """
            <Header />
            <Button onClick={save}>Don't save</Button>
            <Footer />
        """.trimIndent()

        for (lexer in listOf(JavaScriptSyntaxLexer, TypeScriptSyntaxLexer)) {
            val tokens = assertValidSnippetHasNoInvalidTokens(lexer, code)
            assertEquals(
                listOf("Header", "Button", "Button", "Footer"),
                tokens.filter { it.kind == SyntaxTokenKind.Tag }.map { it.slice(code) },
            )
            assertEquals(
                listOf("onClick"),
                tokens.filter { it.kind == SyntaxTokenKind.Attribute }.map { it.slice(code) },
            )
            assertEquals(emptyList(), tokens.filter { it.kind == SyntaxTokenKind.String }.map { it.slice(code) })
        }
    }
}
