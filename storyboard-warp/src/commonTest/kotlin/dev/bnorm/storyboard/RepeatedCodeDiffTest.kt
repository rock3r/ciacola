package dev.bnorm.storyboard

import kotlin.test.Test
import kotlin.test.assertEquals

/** Code in which every word is there more than once, so no word is unique in both snippets. */
class RepeatedCodeDiffTest {

    private fun changes(before: String, after: String): List<State> =
        diff(parse(before, Kotlin), parse(after, Kotlin)).filter { it.content().isNotBlank() }

    private fun List<State>.inserted() = filterIsInstance<State.Insert>().joinToString("") { it.token.content }

    private fun List<State>.deleted() = filterIsInstance<State.Delete>().joinToString("") { it.token.content }

    @Test
    fun equalLinesMatchThemselves() {
        val states = changes("yield()\nyield()", "yield()\nyield()")
        assertEquals(6, states.size)
        for (state in states) {
            val match = state as State.Match
            assertEquals(match.previousIdx, match.currentIdx, "each token stays where it is")
        }
    }

    @Test
    fun aLineThatIsRepeatedStaysAndItsCopyArrives() {
        val added = changes("yield()", "yield()\nyield()")
        assertEquals("", added.deleted())
        assertEquals("yield()", added.inserted())

        val removed = changes("yield()\nyield()", "yield()")
        assertEquals("yield()", removed.deleted())
        assertEquals("", removed.inserted())
    }

    @Test
    fun oneChangedWordBetweenRepeatedOnesIsTheOnlyChange() {
        val states = changes("add(a)\nadd(a)", "add(a)\nadd(b)")
        assertEquals("a", states.deleted())
        assertEquals("b", states.inserted())
    }
}
