package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.DeckEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What the app shows first: the welcome window, or a deck when one is named or when nobody can choose one. */
class StudioStartupTest {
    private fun start(
        named: String? = null,
        restart: StudioRestart? = null,
        hotReload: Boolean = false,
        hasLastDeck: Boolean = true,
        runsByItself: Boolean = false,
    ) = chooseStudioStart(named, restart, hotReload, { hasLastDeck }, runsByItself)

    @Test
    fun aNormalStartShowsTheWelcomeWindow() {
        assertEquals(StudioStart.Welcome, start())
        assertEquals(StudioStart.Welcome, start(named = " "))
        assertEquals(StudioStart.Welcome, start(hasLastDeck = false))
    }

    @Test
    fun aNamedDeckOpensAtOnce() {
        assertEquals(StudioStart.NamedOrLastDeck, start(named = "foundation"))
        assertEquals(StudioStart.NamedOrLastDeck, start(runsByItself = true))
    }

    @Test
    fun aHotReloadRunComesBackToTheLastDeck() {
        assertEquals(StudioStart.NamedOrLastDeck, start(hotReload = true))
        assertEquals(StudioStart.Welcome, start(hotReload = true, hasLastDeck = false))
    }

    @Test
    fun aRestartComesBackToTheDeckThatWasOpen() {
        val outside = StudioRestart("talk", "/talks/talk.deck.json")
        assertEquals(StudioStart.Reopen("talk", "/talks/talk.deck.json"), start(named = "foundation", restart = outside, hotReload = true))
        val welcome = StudioRestart(null, null)
        assertEquals(StudioStart.Welcome, start(named = "foundation", restart = welcome, hotReload = true))
    }

    @Test
    fun theRestartNoteGoesThroughTheEnvironmentAndGetsOld() {
        val environment = mutableMapOf("PATH" to "/bin")
        val note = StudioRestart.of(DeckEntry(id = "talk", title = "Talk", externalFilePath = "/talks/talk.deck.json"))
        note.writeTo(environment, nowMillis = 1_000_000L)
        assertEquals(note, StudioRestart.from(environment, nowMillis = 1_005_000L))
        assertNull(StudioRestart.from(environment, nowMillis = 2_000_000L))
        assertNull(StudioRestart.from(mapOf("PATH" to "/bin"), nowMillis = 1_000_000L))

        StudioRestart.of(null).writeTo(environment, nowMillis = 1_000_000L)
        assertEquals(StudioRestart(null, null), StudioRestart.from(environment, nowMillis = 1_000_001L))
    }
}
