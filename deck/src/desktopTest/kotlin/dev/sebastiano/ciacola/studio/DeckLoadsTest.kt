package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.welcome.NewDeckChoice
import dev.sebastiano.ciacola.welcome.StalledDispatcher
import dev.sebastiano.ciacola.welcome.createNewDeck
import dev.sebastiano.ciacola.welcome.deckEntryToOpen
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Loads that are stopped while a slow disk still holds them. The deck files and their locks are the real ones. */
@OptIn(ExperimentalPathApi::class)
class DeckLoadsTest {
    private val root: Path = Files.createTempDirectory("ciacola-deck-loads-").toRealPath()
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val windowScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loads = DeckLoads(loadScope)

    private val disk = StalledDispatcher()

    /** Runs in every load once it has its lock. */
    private var whileLoading: suspend () -> Unit = { withContext(disk) {} }
    private val sessions = CopyOnWriteArrayList<ActiveDeckSession>()

    @AfterTest
    fun cleanUp() {
        disk.runAll()
        windowScope.cancel()
        loadScope.cancel()
        sessions.forEach { it.closeFiles() }
        root.deleteRecursively()
    }

    private fun writeDeck(id: String): Path {
        val deck = DeckDocument(id = id, title = id, slides = listOf(SlideSpec(id = "s1")))
        return Files.writeString(root.resolve("$id.deck.json"), CanonicalJson.print(deck))
    }

    /** Loads the deck in [file] as a window does, in a coroutine that the window can cancel. */
    private fun startLoad(file: Path, dispatcher: CoroutineDispatcher = Dispatchers.Default): Deferred<ActiveDeckSession> {
        val entry = deckEntryToOpen(file)
        return windowScope.async(dispatcher) {
            loads.load(entry, release = { it.closeFiles() }) {
                val session = preOpenDeckSession(
                    entry,
                    recoveryRootDir = root.resolve("recovery"),
                    loadToken = 0,
                    decksDirProperty = null,
                    dataDir = root.resolve("data"),
                )
                sessions += session
                try {
                    whileLoading()
                } catch (t: Throwable) {
                    // As preOpenDeckSession does when it is cancelled or fails.
                    session.closeFiles()
                    throw t
                }
                session
            }
        }
    }

    private suspend fun await(condition: () -> Boolean) = withTimeout(30_000) { while (!condition()) delay(5) }

    /** Starts to load [file], and stops that while the disk does not answer. */
    private suspend fun stopLoadOf(file: Path) {
        val stopped = startLoad(file)
        await { disk.isWaiting }
        stopped.cancel()
        assertNotNull(withTimeoutOrNull(5_000) { stopped.join() }, "the window does not wait for the disk")
        assertTrue(disk.isWaiting)
    }

    private suspend fun assertOpensWritable(load: Deferred<ActiveDeckSession>) {
        val session = withTimeout(30_000) { load.await() }
        assertFalse(session.store.isReadOnly, "the app did not lock itself out")
    }

    /** Chooses [again] while the stopped load of [first] holds its lock. Then the disk answers. */
    private fun opensWritableAfterAStoppedLoad(first: Path, again: () -> Path) = runBlocking {
        stopLoadOf(first)
        val next = startLoad(again())
        // Time for the second load to find the lock. For a document, it tries for one second.
        delay(2_000)
        assertFalse(next.isCompleted, "it waits for the first load")
        disk.answers = true
        disk.runAll()
        assertOpensWritable(next)
    }

    @Test
    fun aDeckChosenAgainThroughALinkWaitsForItsStoppedLoad() {
        val file = writeDeck("talk")
        val link = Files.createSymbolicLink(root.resolve("link.deck.json"), file)
        opensWritableAfterAStoppedLoad(file) { link }
    }

    @Test
    fun aDocumentChosenAgainThroughALinkWaitsForItsStoppedLoad() {
        val document = createNewDeck(NewDeckChoice(root, "Talk"))
        val link = Files.createSymbolicLink(root.resolve("Link.ciacola"), document)
        opensWritableAfterAStoppedLoad(document) { link }
    }

    @Test
    fun theUnpackedFileOfADocumentWaitsForTheStoppedLoadOfTheDocument() {
        val document = createNewDeck(NewDeckChoice(root, "Talk"))
        opensWritableAfterAStoppedLoad(document) { (sessions.single().source as DeckSource.File).file }
    }

    @Test
    fun aStoppedLoadThatFailsLetsTheNextOneOpen() {
        val file = writeDeck("talk")
        var isFirst = true
        whileLoading = {
            if (isFirst) {
                isFirst = false
                // Nothing interrupts a read that the disk already has, so the stopped load gets its error.
                withContext(NonCancellable + disk) { throw IOException("The disk is gone") }
            }
            withContext(disk) {}
        }
        opensWritableAfterAStoppedLoad(file) { file }
    }

    @Test
    fun aLoadThatNeverEndsDoesNotKeepAnotherDeckFromOpening() = runBlocking {
        stopLoadOf(writeDeck("slow"))
        disk.answers = true
        assertOpensWritable(startLoad(writeDeck("talk")))
        assertTrue(disk.isWaiting, "the first load did not end")
    }

    @Test
    fun aDeckThatOpenedJustBeforeItsLoadWasStoppedGivesItsLockBack() = runBlocking {
        val file = writeDeck("talk")
        val window = StalledDispatcher()
        disk.answers = true
        val stopped = startLoad(file, window)
        window.runAll()
        // The deck is open, and the window did not take it yet.
        await { window.isWaiting }
        stopped.cancel()
        window.runAll()
        stopped.join()
        assertOpensWritable(startLoad(file))
    }
}
