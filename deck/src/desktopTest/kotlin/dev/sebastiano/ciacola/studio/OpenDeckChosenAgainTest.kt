package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.keepOpenDeck
import dev.sebastiano.ciacola.listChosenDeck
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.opensActiveDeck
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** An open deck holds the lock on its file, so the same app must not open that file a second time. */
@OptIn(ExperimentalPathApi::class)
class OpenDeckChosenAgainTest {
    private val root: Path = Files.createTempDirectory("ciacola-open-again-")
    private val decksDir: Path = Files.createDirectories(root.resolve("decks"))
    private val opened = mutableListOf<ActiveDeckSession>()

    @AfterTest
    fun cleanUp() {
        opened.forEach { session -> runCatching { session.fileSync?.close() } }
        root.deleteRecursively()
    }

    private fun writeDeck(id: String): Path {
        val file = decksDir.resolve("$id.deck.json")
        Files.writeString(file, CanonicalJson.print(loadFoundationTestDocument().copy(id = id)))
        return file
    }

    /** A deck of the decks folder: the entry has no path of its own. */
    private fun folderEntry(id: String) =
        DeckEntry(id = id, title = id, specimens = AllDocumentDecks.foundation.specimens)

    private fun open(entry: DeckEntry): ActiveDeckSession = runBlocking {
        preOpenDeckSession(
            entry = entry,
            recoveryRootDir = root.resolve("recovery"),
            loadToken = 0,
            decksDirProperty = decksDir.toString(),
        )
    }.also { opened += it }

    private fun opensActive(target: DeckEntry, session: ActiveDeckSession) =
        opensActiveDeck(target, session, decksDirProperty = decksDir.toString())

    @Test
    fun theFileOfTheOpenDeckIsTheOpenDeck() {
        val file = writeDeck("first")
        val otherFile = writeDeck("second")
        val active = open(folderEntry("first"))
        assertEquals(DeckLoadState.Loaded, active.store.load)
        assertFalse(active.store.isReadOnly)

        val sameFile = folderEntry("first").copy(externalFilePath = file.toString())
        assertTrue(opensActive(sameFile, active), "Open… on the file of the open deck")
        assertTrue(opensActive(sameFile.copy(id = "renamed"), active), "the same file under another id")
        assertFalse(opensActive(folderEntry("second"), active))
        assertFalse(opensActive(sameFile.copy(externalFilePath = otherFile.toString()), active))
    }

    @Test
    fun aReadOnlyDeckCanBeTriedAgain() {
        val file = writeDeck("first")
        open(folderEntry("first"))
        val readOnly = open(folderEntry("first"))
        assertTrue(readOnly.store.isReadOnly, "the first session holds the lock")

        val sameFile = folderEntry("first").copy(externalFilePath = file.toString())
        assertFalse(opensActive(sameFile, readOnly))
        val opened = mutableListOf<DeckEntry>()
        val toOpen = listChosenDeck(sameFile, readOnly.entry, listOf(readOnly.entry), opened, decksDir.toString())
        assertFalse(opensActive(toOpen, readOnly), "Open… on its file tries the deck again")
        assertEquals(emptyList(), opened, "it is in the list already")
    }

    @Test
    fun choosingTheOpenDeckStopsTheSwitchThatIsLoading() {
        writeDeck("first")
        writeDeck("second")
        val holder = StudioDeckSessionHolder(open(folderEntry("first")))
        val pendingToken = holder.nextSwitchToken()
        var stopped = 0
        fun keep(id: String, isSwitching: Boolean) =
            keepOpenDeck(folderEntry(id), holder, isSwitching, decksDir.toString()) { stopped++ }

        assertFalse(keep("second", isSwitching = true))
        assertTrue(keep("first", isSwitching = false))
        assertEquals(0, stopped)
        assertTrue(holder.isLatestSwitchToken(pendingToken))

        assertTrue(keep("first", isSwitching = true), "the open deck is not opened a second time")
        assertEquals(1, stopped)
        assertFalse(holder.isLatestSwitchToken(pendingToken), "the other deck can no longer take over")
    }

    @Test
    fun aDeckWhoseSwitchIsCancelledAfterItOpenedReleasesItsLock() {
        writeDeck("first")
        val caller = HeldDispatcher()
        val job = CoroutineScope(caller).launch {
            opened += preOpenDeckSession(
                entry = folderEntry("first"),
                recoveryRootDir = root.resolve("recovery"),
                loadToken = 1,
                decksDirProperty = decksDir.toString(),
            )
        }
        caller.next().run()
        // The deck is open now, and only the way back to the caller is left.
        val wayBack = caller.next()
        job.cancel()
        wayBack.run()
        runBlocking { job.join() }
        assertTrue(opened.isEmpty(), "the cancelled switch gets no session")

        val again = open(folderEntry("first"))
        assertEquals(DeckLoadState.Loaded, again.store.load)
        assertFalse(again.store.isReadOnly, "the cancelled switch must not keep the lock")
    }

    /** The deck list as Studio shows it, after Open… on each of [files] in turn. */
    private fun listAfterOpening(vararg files: Path): List<DeckEntry> {
        val discovered = DeckCatalog.discoverEntries(decksDir, forceRefresh = true)
        val opened = mutableListOf<DeckEntry>()
        for (file in files) {
            val chosen = assertNotNull(externalDeckEntryFor(file))
            val toOpen = listChosenDeck(chosen, folderEntry("other"), discovered, opened, decksDir.toString())
            assertTrue(toOpen in mergeDiscoveredAndExternalDecks(discovered, opened), "the deck that opens is a row of the list")
        }
        return mergeDiscoveredAndExternalDecks(discovered, opened)
    }

    @Test
    fun openingTheFileOfAListedDeckAddsNoRow() {
        val builtIn = writeDeck(DeckCatalog.FOUNDATION_ID)
        val custom = writeDeck("custom")
        val listed = DeckCatalog.discoverEntries(decksDir, forceRefresh = true).map { it.id }
        assertTrue("custom" in listed)
        assertEquals(listed, listAfterOpening(builtIn, custom).map { it.id })

        val link = Files.createSymbolicLink(root.resolve("link"), decksDir)
        assertEquals(listed, listAfterOpening(link.resolve(builtIn.fileName), link.resolve(custom.fileName)).map { it.id })
    }

    @Test
    fun aCopyOfAListedDeckGetsOneRowOfItsOwn() {
        val original = writeDeck(DeckCatalog.FOUNDATION_ID)
        val listed = DeckCatalog.discoverEntries(decksDir, forceRefresh = true).map { it.id }
        val elsewhere = Files.createDirectories(root.resolve("elsewhere"))
        val copy = Files.copy(original, elsewhere.resolve(original.fileName))
        val linkedCopy = Files.createSymbolicLink(root.resolve("link"), elsewhere).resolve(original.fileName)
        assertEquals(listed + DeckCatalog.FOUNDATION_ID, listAfterOpening(copy, linkedCopy).map { it.id })
    }

    /** Runs nothing by itself: the test takes each task and decides when it runs. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val tasks = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.put(block)
        }

        fun next(): Runnable = assertNotNull(tasks.poll(30, TimeUnit.SECONDS), "No task arrived in 30 s")
    }
}
