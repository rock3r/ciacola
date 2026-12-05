package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A `change` build whose `set` does not decode is a load error (`SET_INVALID_PATCH`), reported once
 * by the patch validator. No other validator may throw on it: `decode` returns the structured error.
 */
class MalformedChangePatchTest {

    private fun deck(node: String) = """
        {
          "format": $CURRENT_DECK_FORMAT_VERSION,
          "id": "malformed",
          "slides": [
            { "id": "s0", "beats": [{}, {}, {}], "nodes": [ $node ] }
          ]
        }
    """.trimIndent()

    private fun textNode(builds: String) =
        """{ "id": "word", "text": { "value": "WORD" }, "builds": [ $builds ] }"""

    private fun decodeFailure(json: String): DeckDecodeResult.Failure =
        assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(json), "decode returns structured load errors")

    @Test
    fun `a malformed repeat in a change is one SET_INVALID_PATCH, not an exception`() {
        val failure = decodeFailure(deck(textNode("""{ "kind": "change", "beat": 1, "set": { "repeat": { "count": "invalid" } } }""")))
        assertEquals(listOf("SET_INVALID_PATCH"), failure.errors.map { it.code }, failure.errors.toString())
    }

    @Test
    fun `validators that resolve patches across slides do not throw on a malformed one`() {
        // The node with the bad patch is paired by a magic move, settled by a reprise, flown through by
        // a zoom, and ordered by a reading-order stagger: every validator that resolves it must cope.
        val node = """
            { "id": "word", "frame": { "x": 100, "y": 100, "w": 300, "h": 80 }, "text": { "value": "WORD" },
              "builds": [
                { "kind": "change", "beat": 1, "set": { "repeat": { "count": "invalid" } } },
                { "kind": "enter", "beat": 1, "effect": "fade" }
              ] }
        """.trimIndent()
        val json = """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "malformed-wide",
              "slides": [
                { "id": "hub", "beats": [{}, { "stagger": { "ms": 40, "order": "readingOrder" } }], "nodes": [ $node ] },
                { "id": "next", "beats": [{}, {}], "transition": { "type": "magicMove" }, "nodes": [ $node ] },
                { "id": "hub-2", "reprise": "hub", "transition": { "type": "zoom", "via": "word" } }
              ]
            }
        """.trimIndent()
        val failure = decodeFailure(json)
        assertTrue(failure.errors.all { it.code == "SET_INVALID_PATCH" }, failure.errors.toString())
        assertEquals(2, failure.errors.size, "one report per malformed build: ${failure.errors}")
    }

    @Test
    fun `a valid repeat change and a repeat set to null both load`() {
        val json = deck(
            textNode(
                """
                { "kind": "change", "beat": 1, "set": { "repeat": { "count": 5, "step": { "x": 4, "y": 4 } } } },
                { "kind": "change", "beat": 2, "set": { "repeat": null } }
                """.trimIndent(),
            ),
        )
        val result = DeckDocumentCodec.decode(json)
        assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
    }

    @Test
    fun `a bad earlier change followed by a valid repeat change does not throw`() {
        val failure = decodeFailure(
            deck(
                textNode(
                    """
                    { "kind": "change", "beat": 1, "set": { "opacity": "half" } },
                    { "kind": "change", "beat": 2, "set": { "repeat": { "count": 5 } } }
                    """.trimIndent(),
                ),
            ),
        )
        assertTrue(failure.errors.any { it.code == "SET_INVALID_PATCH" }, failure.errors.toString())
        assertEquals(1, failure.errors.count { it.code == "SET_INVALID_PATCH" && it.address.endsWith("builds[0]") }, failure.errors.toString())
    }
}
