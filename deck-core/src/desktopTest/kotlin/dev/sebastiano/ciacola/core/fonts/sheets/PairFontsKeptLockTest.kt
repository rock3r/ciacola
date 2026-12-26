package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pair Fonts opens on the font of its picker, and Use pairing leaves a locked role alone until the author changes it. */
class PairFontsKeptLockTest {
    private val deck = mapOf(FontRole.Display to "Inter", FontRole.Body to "Inter", FontRole.Code to "JetBrains Mono")

    /** The fonts of a suggested pairing: a locked role has the font of its lock. */
    private fun PairFontsState.kit() =
        mapOf(FontRole.Display to "Fraunces", FontRole.Body to "Lora", FontRole.Code to "Fira Code") + locks

    @Test
    fun `the first lock is the font that the picker shows`() {
        val hero = PairFontsState.forPicker(deck, FontRole.Display, "Bitter")
        assertEquals(mapOf(FontRole.Display to "Bitter"), hero.locks)
        assertEquals(mapOf(FontRole.Display to "Inter"), PairFontsState.forPicker(deck, FontRole.Display, null).locks)
        assertEquals(mapOf(FontRole.Display to "Inter"), PairFontsState.forPicker(deck, null, null).locks)
    }

    @Test
    fun `a locked role that nobody changed is not set`() {
        val state = PairFontsState.forPicker(deck, FontRole.Display, "Bitter")
        val shown = state.showingKit(state.kit())
        assertEquals(mapOf(FontRole.Body to "Lora", FontRole.Code to "Fira Code"), shown.appliedRoles(shown.kit()))
        assertEquals("Bitter", shown.rolesFor(shown.kit())[FontRole.Display], "the sheet still names it")
        assertEquals(setOf(FontRole.Body, FontRole.Code), shown.select(2).shuffled(emptyList()).appliedRoles(shown.kit()).keys)
    }

    @Test
    fun `a font that the author picks for a role is set, also the same one`() {
        for (family in listOf("Fraunces", "Bitter")) {
            val state = PairFontsState.forPicker(deck, FontRole.Display, "Bitter").withFamily(FontRole.Display, family)
            assertEquals(family, state.appliedRoles(state.kit())[FontRole.Display])
        }
    }

    @Test
    fun `an open role is set, and so is a suggestion that gets locked`() {
        val opened = PairFontsState.forPicker(deck, FontRole.Display, "Bitter").toggleLock(FontRole.Display)
        assertEquals("Fraunces", opened.appliedRoles(opened.kit())[FontRole.Display])
        val locked = opened.showingKit(opened.kit()).toggleLock(FontRole.Display)
        assertEquals("Fraunces", locked.appliedRoles(locked.kit())[FontRole.Display])
        val reopened = PairFontsState.forPicker(deck, FontRole.Display, "Bitter").toggleLock(FontRole.Display).toggleLock(FontRole.Display)
        assertEquals(setOf(FontRole.Body, FontRole.Code), reopened.appliedRoles(reopened.kit()).keys, "unlocked and locked again: still the same font")
    }

    @Test
    fun `a family that Browse brings is set`() {
        for (family in listOf("Bitter", "Inter")) {
            val state = PairFontsState.forChoice(deck, FontRole.Body, family)
            assertEquals(mapOf(FontRole.Body to family), state.locks)
            assertEquals(family, state.appliedRoles(state.kit())[FontRole.Body])
        }
    }
}
