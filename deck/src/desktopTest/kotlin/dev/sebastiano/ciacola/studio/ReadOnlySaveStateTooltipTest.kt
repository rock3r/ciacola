package dev.sebastiano.ciacola.studio

import kotlin.test.Test
import kotlin.test.assertEquals

/** A deck file that is locked, or open in another Studio, is read-only too: it is not a bundled deck. */
class ReadOnlySaveStateTooltipTest {
    @Test
    fun theReadOnlyTooltipIsTrueForEveryReadOnlyDeck() {
        assertEquals("This deck is open read-only; edits are disabled", saveStateTooltip(StudioSaveState.ReadOnly))
    }
}
