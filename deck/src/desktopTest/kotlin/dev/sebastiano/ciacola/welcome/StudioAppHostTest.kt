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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** The way from the welcome window to a deck and back. */
@OptIn(ExperimentalPathApi::class)
class StudioAppHostTest {
    private val root: Path = Files.createTempDirectory("ciacola-app-host-").toRealPath()
    private val store = RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME))
    private val hosts = mutableListOf<StudioAppHost>()
    private val hostJobs = mutableListOf<Job>()

    @AfterTest
    fun cleanUp() {
        hosts.forEach { it.close() }
        // The recent decks can still be read, and that uses the folder.
        runBlocking { withTimeoutOrNull(10_000) { hostJobs.joinAll() } }
        root.deleteRecursively()
    }

    private suspend fun launchFor(entry: DeckEntry): StudioLaunch {
        val recovery = root.resolve("recovery")
        val session = preOpenDeckSession(entry, recoveryRootDir = recovery, loadToken = 0)
        return StudioLaunch(root, root.resolve(".storyboard"), recovery, session, mutableListOf(), firstDeckWasChosen = true)
    }

    private fun host(open: suspend (DeckEntry) -> StudioLaunch = ::launchFor): StudioAppHost {
        val job = SupervisorJob().also { hostJobs += it }
        val scope = CoroutineScope(job + Dispatchers.Default.limitedParallelism(1))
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

    /** Opens decks with real files and locks. The disk answers only after a deck has its lock. */
    private fun slowHost(disk: StalledDispatcher) = host { entry ->
        val launch = launchFor(entry)
        try {
            withContext(disk) {}
        } catch (t: Throwable) {
            launch.sessions.close()
            throw t
        }
        launch
    }

    private fun StudioAppHost.opensWritableOnceItAnswers(disk: StalledDispatcher, id: String) {
        // Time for the last choice to find a lock that an earlier one still holds.
        runBlocking { delay(2_000) }
        assertNull(launch, "the disk did not answer yet")
        disk.answers = true
        disk.runAll()
        waitUntil { launch != null }
        val session = assertNotNull(launch).sessions.active
        assertEquals(id, session.entry.id)
        assertFalse(session.store.isReadOnly, "the app did not lock itself out")
        assertNull(problem)
    }

    @Test
    fun aDeckChosenTwiceOnASlowDiskDoesNotOpenReadOnly() {
        val file = createNewDeck(NewDeckChoice(root, "Talk"))
        val disk = StalledDispatcher()
        val host = slowHost(disk)
        host.openFile(file)
        waitUntil { disk.isWaiting }
        host.openFile(file)
        host.opensWritableOnceItAnswers(disk, "talk")
    }

    @Test
    fun goingBackToTheFirstDeckOnASlowDiskDoesNotOpenItReadOnly() {
        val first = createNewDeck(NewDeckChoice(root, "Talk"))
        val other = createNewDeck(NewDeckChoice(root, "Other"))
        val disk = StalledDispatcher()
        val host = slowHost(disk)
        host.openFile(first)
        waitUntil { disk.isWaiting }
        host.openFile(other)
        host.openFile(first)
        host.opensWritableOnceItAnswers(disk, "talk")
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
