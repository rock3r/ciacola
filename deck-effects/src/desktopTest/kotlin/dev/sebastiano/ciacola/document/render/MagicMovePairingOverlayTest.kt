package dev.sebastiano.ciacola.document.render

import kotlin.test.Test
import kotlin.test.assertEquals

/** Overlay z-order interleaving when `match` keys pair nodes with different ids. */
class MagicMovePairingOverlayTest {

    private fun order(from: List<String>, to: List<String>, toIdOfFrom: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        interleaveByAnchor(
            presentFrom = from,
            presentTo = to,
            matchedIds = toIdOfFrom.values.toSet(),
            toIdOfFrom = { toIdOfFrom[it] },
            idOfFrom = { it },
            idOfTo = { it },
            emitMatched = { out += "move:$it" },
            emitUnmatchedExiting = { out += "exit:$it" },
            emitUnmatchedEntering = { out += "enter:$it" },
        )
        return out
    }

    @Test
    fun `unmatched source nodes stack after their matched anchor under its destination id`() {
        // a-hero pairs with b-hero; a-caption sits above a-hero on slide A.
        val result = order(
            from = listOf("a-back", "a-hero", "a-caption"),
            to = listOf("b-hero", "b-new"),
            toIdOfFrom = mapOf("a-hero" to "b-hero"),
        )
        assertEquals(listOf("exit:a-back", "move:b-hero", "exit:a-caption", "enter:b-new"), result)
        // The source id never shows up as an unmatched exit.
        assertEquals(false, result.contains("exit:a-hero"))
    }
}
