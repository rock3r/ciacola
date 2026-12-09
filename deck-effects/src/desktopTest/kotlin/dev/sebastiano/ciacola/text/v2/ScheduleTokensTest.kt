package dev.sebastiano.ciacola.text.v2

import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.TextTokenizer
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which unit's tokens a build plan matches pieces against when the schedule is coarser than the pieces. */
class ScheduleTokensTest {

    private fun scheduleFor(text: String, unit: DeliveryBy): PieceScheduleV2 {
        val tokens = TextTokenizer.tokenizeForDelivery(text, unit)
        val slots = tokens.mapIndexed { i, tok -> tok.address to PieceSlotV2(tok.address, startMs = i * 100, endMs = i * 100 + 300) }
        return PieceScheduleV2(totalDurationMs = tokens.size * 100 + 200, slots = slots.toMap())
    }

    @Test
    fun `character pieces use a paragraph schedule even when a character address matches a slot`() {
        // The second paragraph "a" has the address a#0, which is also the first character's address.
        val text = "ab\na"
        val schedule = scheduleFor(text, DeliveryBy.Paragraph)
        val tokens = JointGroupingPlanner.scheduleTokens(text, DeliveryBy.Character, schedule)
        assertEquals(TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Paragraph), tokens)
    }

    @Test
    fun `a schedule in the pieces' own unit uses that unit`() {
        val text = "ab\na"
        val schedule = scheduleFor(text, DeliveryBy.Character)
        assertEquals(TextTokenizer.tokenizeForDelivery(text, DeliveryBy.Character), JointGroupingPlanner.scheduleTokens(text, DeliveryBy.Character, schedule))
    }
}
