package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** A return slide plays one step, whatever its list in the file holds. Quick Jump searches the notes of that step only. */
class ReturnSlideNotesSearchTest {
    private val steps = listOf(BeatSpec(notes = "Look back"), BeatSpec(notes = "Never shown"))

    private fun notesOf(slide: SlideSpec, vararg others: SlideSpec): String =
        buildOverviewSlideSearchTexts(listOf(slide), allSlides = listOf(*others, slide)).single().notes

    @Test
    fun theNotesOfStepsThatNeverPlayAreNotSearched() {
        val hub = SlideSpec(id = "hub", beats = listOf(BeatSpec(notes = "Hub one"), BeatSpec(notes = "Hub two")))
        assertEquals("Look back", notesOf(SlideSpec(id = "hub-2", reprise = "hub", beats = steps), hub))
    }

    @Test
    fun everyStepOfAnOrdinarySlideIsSearched() {
        assertEquals("Look back Never shown", notesOf(SlideSpec(id = "s1", beats = steps)))
    }

    @Test
    fun aReturnSlideWithoutItsHubPlaysAndSearchesAllItsSteps() {
        assertEquals("Look back Never shown", notesOf(SlideSpec(id = "hub-2", reprise = "gone", beats = steps)))
    }
}
