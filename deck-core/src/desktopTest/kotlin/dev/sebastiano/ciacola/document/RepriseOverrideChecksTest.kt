package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The checks of the values in a reprise's `overrides`. */
class RepriseOverrideChecksTest {

    private fun decode(override: String, hubText: String = """{ "value": "ONE" }"""): DeckDecodeResult = DeckDocumentCodec.decode(
        """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "overrides",
              "slides": [
                { "id": "hub", "nodes": [ { "id": "box", "stack": { "children": [ { "id": "word", "text": $hubText } ] } } ] },
                { "id": "again", "reprise": "hub", "overrides": { "word": $override } }
              ]
            }
        """.trimIndent(),
    )

    private fun issues(override: String, hubText: String = """{ "value": "ONE" }"""): List<Pair<String, IssueSeverity>> {
        val result = decode(override, hubText)
        val success = assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
        return success.lintIssues.filter { it.address == "again/overrides/word" }.map { it.code to it.severity }
    }

    @Test
    fun `an override that gives an invalid node is a lint error`() {
        assertEquals(listOf("REPRISE_OVERRIDE_INVALID" to IssueSeverity.LintError), issues("""{ "opacity": "40%" }"""))
        assertEquals(listOf("REPRISE_OVERRIDE_INVALID" to IssueSeverity.LintError), issues("""{ "text": { "colour": "#FF0000" } }"""))
    }

    @Test
    fun `the values of an override get the checks of an element`() {
        assertEquals(listOf("NEGATIVE_LINE_HEIGHT" to IssueSeverity.LintError), issues("""{ "text": { "lineHeight": -2 } }"""))
        val failure = assertIs<DeckDecodeResult.Failure>(
            decode("""{ "text": { "morph": { "phases": { "move": { "curve": { "bezier": [2, 0, 0, 1] } } } } } }"""),
        )
        assertEquals(listOf("BEZIER_X_OUT_OF_RANGE"), failure.errors.map { it.code }, failure.errors.toString())
    }

    @Test
    fun `a good override has no issue, and a problem of the hub is not repeated`() {
        assertEquals(emptyList(), issues("""{ "opacity": 0.4 }"""))
        assertEquals(emptyList(), issues("""{ "opacity": 0.4 }""", hubText = """{ "value": "ONE", "lineHeight": -2 }"""))
    }
}
