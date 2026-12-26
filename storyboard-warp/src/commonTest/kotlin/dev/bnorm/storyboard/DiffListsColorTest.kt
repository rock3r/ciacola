package dev.bnorm.storyboard

import dev.bnorm.storyboard.ui.Comment
import dev.bnorm.storyboard.ui.Keyword
import dev.bnorm.storyboard.ui.color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class DiffListsColorTest {

    /** The "val" that both snippets share, as the view draws it. */
    private fun DiffContents.sharedVal() =
        rows.flatten().filterIsInstance<State.Match>().single { it.content() == "val" }

    @Test
    fun theFirstSnippetHasItsOwnColoursWhenTheNextOneCommentsItOut() {
        val (first, second) = buildDiffList(listOf(BasicCode("val x = 1"), BasicCode("// val x = 1")), Kotlin)
        assertEquals(Keyword, first.sharedVal().color())
        assertEquals(Comment, second.sharedVal().color())
        assertEquals(first.sharedVal().current.key(), second.sharedVal().current.key(), "Still one token that travels")
    }

    @Test
    fun eachSnippetHasTheColoursOfItsOwnLanguage() {
        val code = BasicCode("// val x = 1")
        val (kotlin, python, kotlinAgain) = buildDiffList(listOf(code, code, code), listOf(Kotlin, Python, Kotlin))
        assertEquals(Comment, kotlin.sharedVal().color())
        assertNotEquals(Comment, python.sharedVal().color())
        assertEquals(Comment, kotlinAgain.sharedVal().color())
        assertEquals(kotlin.sharedVal().current.key(), python.sharedVal().current.key(), "Still one token that travels")
    }

    @Test
    fun aListOfLanguagesHasOneForEachSnippet() {
        assertFailsWith<IllegalArgumentException> { buildDiffList(listOf(BasicCode("a"), BasicCode("b")), listOf(Kotlin)) }
    }
}
