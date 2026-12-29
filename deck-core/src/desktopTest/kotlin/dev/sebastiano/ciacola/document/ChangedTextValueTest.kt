package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The text values that a `change` build sets get the checks that the element's own text has. */
class ChangedTextValueTest {

    private fun decode(set: String): DeckDecodeResult = DeckDocumentCodec.decode(
        """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "changed-text",
              "slides": [ { "id": "s0", "beats": [{}, {}], "nodes": [
                { "id": "word", "text": { "value": "ONE" }, "builds": [ { "kind": "change", "beat": 1, "set": { "text": $set } } ] }
              ] } ]
            }
        """.trimIndent(),
    )

    @Test
    fun `a morph curve that cannot play is a load error`() {
        val morph = """{ "phases": { "move": { "durationMs": 300, "curve": { "bezier": [0.2, 0, 1.5, 1] } } } }"""
        val failure = assertIs<DeckDecodeResult.Failure>(decode("""{ "value": "TWO", "morph": $morph }"""))
        assertEquals(listOf("BEZIER_X_OUT_OF_RANGE"), failure.errors.map { it.code }, failure.errors.toString())
    }

    @Test
    fun `an unknown layout and vertical place are lint errors`() {
        val success = assertIs<DeckDecodeResult.Success>(decode("""{ "layout": "auto", "verticalAlign": "center" }"""))
        assertEquals(
            setOf("INVALID_TEXT_LAYOUT", "INVALID_TEXT_VERTICAL_ALIGN"),
            success.lintIssues.filter { it.code.startsWith("INVALID_TEXT_") }.mapTo(mutableSetOf()) { it.code },
        )
    }

    @Test
    fun `a morph that can play loads`() {
        val morph = """{ "phases": { "move": { "durationMs": 300, "curve": { "bezier": [0.2, 0, 0.5, 1] } } } }"""
        assertIs<DeckDecodeResult.Success>(decode("""{ "value": "TWO", "morph": $morph }"""))
    }
}
