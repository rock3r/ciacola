package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.render.ParticlePreRollSource
import dev.sebastiano.ciacola.document.render.ParticlePreRollStats
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * After the presentation warm-up has drawn the particles deck, Present takes each pre-warmed
 * particle system's pre-warm from what the warm-up computed: it starts no background work and
 * draws particles on every frame of the arrival, with no frame skipped.
 */
class ParticlePreWarmFromWarmUpSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val deckFile = listOf(File("docs/decks/particles.deck.json"), File("../docs/decks/particles.deck.json")).first { it.isFile }

    @Test
    fun presentUsesThePreWarmsTheWarmUpComputed(): Unit = runSpectreTest(timeout = 240.seconds) {
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(deckFile.readText()))
        val studio = qa.launchStudio(
            timelineDocked = true,
            worker = "warmup-particles-pre-warm",
            presentationWarmUp = true,
            documentFactory = { decoded.document to AllDocumentDecks.allSpecimens },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.waitUntil(description = "the whole deck is warmed up", timeout = 180.seconds) {
                warmUpController.phase == WarmUpPhase.Ready
            }
            automator.waitUntil(description = "the background pre-warms are finished", timeout = 30.seconds) {
                ParticlePreRollStats.pendingBackground == 0
            }
            onUi { ParticlePreRollStats.reset() }

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
            automator.waitUntil(description = "Present starts", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Present
            }
            settle()

            // The arrow keys' own navigation call, through every beat up to the spell slide's first one.
            val spell = Storyboard.Index(2, 0)
            while (animatic.presentedIndex != spell) {
                val from = animatic.presentedIndex
                onUi { animatic.advance(AdvanceDirection.Forward) }
                automator.waitUntil(description = "advanced from $from", timeout = 5.seconds) {
                    animatic.presentedIndex != from
                }
                // Long enough for the arrival transition to finish drawing.
                automator.waitUntil(description = "rests on ${animatic.presentedIndex}", timeout = 10.seconds) {
                    animatic.currentIndex == animatic.presentedIndex
                }
                settle()
            }

            val counts = ParticlePreRollStats.snapshot()
            println("particle pre-warm sources in Present: $counts")
            for (system in listOf("fields:stream", "spell:cloud")) {
                val c = counts[system] ?: ParticlePreRollStats.Counts()
                assertTrue(c.readyFrom(ParticlePreRollSource.Cache) >= 1, "$system takes its pre-warm from the warm-up: $c")
                assertEquals(0, c.readyFrom(ParticlePreRollSource.Background), "$system starts no background pre-warm: $c")
                assertEquals(0, c.readyFrom(ParticlePreRollSource.UiThread), "$system simulates no pre-warm on the UI thread: $c")
                assertEquals(0, c.framesSkipped, "$system draws particles on every arrival frame: $c")
            }
        }
    }
}
