package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.holdDurationForState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A step that moves on at once has nothing to move on to at the end of a video, so the video rests on it. */
class VideoEndHoldTest {
    private val movesOnAtOnce = BeatSpec(autoAdvanceMs = 0)

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "video-end",
        title = "Video end",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = slides.toList(),
    )

    private val one = SlideSpec(id = "one", beats = listOf(movesOnAtOnce))
    private val two = SlideSpec(id = "two", beats = listOf(BeatSpec(), movesOnAtOnce))
    private val three = SlideSpec(id = "three", beats = listOf(BeatSpec()))

    private val stepsOfOneAndTwo = listOf(Storyboard.Index(0, 0), Storyboard.Index(1, 0), Storyboard.Index(1, 1))

    @Test
    fun aRangeRestsOnItsLastStep() {
        val prepared = DeckAgentCli.prepareExportDocument(deck(one, two, three), slideRanges1Based = listOf(1..2))
        val holds = stepsOfOneAndTwo.map { DeckAgentCli.exportHoldDuration(prepared.document, it) }
        assertEquals(listOf(Duration.ZERO, 1.seconds, 2.seconds), holds)
    }

    @Test
    fun aBackwardVideoRestsOnTheFirstStep() {
        val prepared = DeckAgentCli.prepareExportDocument(deck(one, two, three), slideRanges1Based = listOf(1..2))
        val holds = stepsOfOneAndTwo.map { exportHoldDurationInternal(prepared.document, it, backward = true) }
        assertEquals(listOf(2.seconds, 1.seconds, 2.seconds), holds)
    }

    @Test
    fun aStudioExportRestsOnTheLastStepOfTheDeck() {
        val hold = holdDurationForState(RenderSession.forVideo(deck(one, two)), defaultHoldMs = 400L)
        assertEquals(listOf(Duration.ZERO, 400.milliseconds, 400.milliseconds), stepsOfOneAndTwo.map(hold))
    }
}
