package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The way from the welcome window to a deck and back. */
@OptIn(ExperimentalPathApi::class)
class StudioAppHostTest {
    private val root: Path = Files.createTempDirectory("ciacola-app-host-").toRealPath()
    private val store = RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME))
    private val hosts = mutableListOf<StudioAppHost>()

    @AfterTest
    fun cleanUp() {
        hosts.forEach { it.close() }
        root.deleteRecursively()
    }

    private suspend fun launchFor(entry: DeckEntry): StudioLaunch {
        val recovery = root.resolve("recovery")
        val session = preOpenDeckSession(entry, recoveryRootDir = recovery, loadToken = 0)
        return StudioLaunch(root, root.resolve(".storyboard"), recovery, session, mutableListOf(), firstDeckWasChosen = true)
    }

    private fun host(open: suspend (DeckEntry) -> StudioLaunch = ::launchFor): StudioAppHost {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        return StudioAppHost(null, RecentDecks(store, scope), scope, openLaunch = open).also { hosts += it }
    }

    private fun waitUntil(condition: () -> Boolean) = runBlocking {
        withTimeout(30_000) { while (!condition()) delay(5) }
    }

    @Test
    fun aNewDeckOpensAndGoesOnTheListAndCanOpenAgainAfterItCloses() {
        val host = host()
        host.createDeck(NewDeckChoice(root, "Talk"))
        waitUntil { host.launch != null }
        assertNull(host.openingDeck)
        val first = assertNotNull(host.launch)
        val session = first.sessions.active
        assertEquals(DeckLoadState.Loaded, session.store.load)

        // The Studio root calls this once the deck is loaded.
        host.onDeckLoaded(session.entry, session)
        waitUntil { host.recentDecks.items.singleOrNull()?.status == RecentDeckItem.Status.Available }
        assertEquals("Talk", host.recentDecks.items.single().deck.title)
        assertEquals(root.resolve("Talk.ciacola").toString(), host.recentDecks.items.single().deck.path, "not the unpacked file")
        assertEquals("talk", host.restart.deckId)

        host.closeDeck()
        assertNull(host.launch)
        assertNull(host.restart.deckId)

        host.openRecent(host.recentDecks.items.single())
        waitUntil { host.launch != null }
        assertFalse(assertNotNull(host.launch).sessions.active.store.isReadOnly, "the first session gave its lock back")
    }

    @Test
    fun anExampleDoesNotGoOnTheList() {
        val host = host()
        val foundation = AllDocumentDecks.foundation
        host.openExample(DeckEntry(foundation.id, foundation.title, foundation.resourcePath, foundation.specimens))
        waitUntil { host.launch != null }
        val session = assertNotNull(host.launch).sessions.active
        host.onDeckLoaded(session.entry, session)
        host.recentDecks.refresh()
        waitUntil { host.recentDecks.isLoaded }
        assertEquals(emptyList(), host.recentDecks.items)
    }

    @Test
    fun aMissingFileSaysSoAndKeepsTheWelcomeWindow() {
        val gone = root.resolve("gone.deck.json")
        store.add(RecentDeck(gone.toString(), title = "Gone"))
        val host = host()
        host.openRecent(RecentDeckItem(RecentDeck(gone.toString(), title = "Gone")))
        waitUntil { host.problem != null && host.recentDecks.items.singleOrNull()?.isMissing == true }
        assertEquals("Could not open “Gone”: the file is not there any more.", host.problem?.message)
        assertNull(host.launch)
        assertNull(host.openingDeck)
        host.dismissProblem()
        assertNull(host.problem)
    }

    @Test
    fun aDeckThatCannotBeCreatedSaysWhy() {
        val host = host()
        host.createDeck(NewDeckChoice(root.resolve("gone"), "Talk"))
        waitUntil { host.problem != null }
        assertEquals("Could not create “Talk”: the folder “gone” is not there.", host.problem?.message)
        assertNull(host.launch)
    }

    @Test
    fun aNewerChoiceWinsOverADeckThatDoesNotAnswer() {
        val file = createNewDeck(NewDeckChoice(root, "Talk"))
        val host = host { entry -> if (entry.id == "stuck") awaitCancellation() else launchFor(entry) }
        host.openExample(DeckEntry(id = "stuck", title = "Stuck"))
        assertEquals("Stuck", host.openingDeck)
        host.openFile(file)
        waitUntil { host.launch != null }
        assertEquals("talk", assertNotNull(host.launch).sessions.active.entry.id)
        assertNull(host.problem)
    }

    @Test
    fun aWaitingChoiceDoesNothingOnceADeckIsOpen() {
        val host = host()
        host.createDeck(NewDeckChoice(root, "Talk"))
        waitUntil { host.launch != null }
        val open = host.launch
        host.createDeck(NewDeckChoice(root, "Other"))
        assertSame(open, host.launch)
        assertNull(host.openingDeck)
        assertTrue(Files.notExists(root.resolve("Other.ciacola")))
    }
}
