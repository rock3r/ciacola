package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * An open deck holds the lock on its file, so the same app must not open that file a second time. The
 * next start opens the file that was open last, also when it is outside the decks folder.
 */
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
    fun openTriesAReadOnlyDeckWithItsOwnPathAgain() {
        writeDeck("first")
        val outside = writeOutside("guest")
        val inFolder = writeDeck("custom")
        for (file in listOf(outside, inFolder)) {
            val discovered = catalog()
            val chosen = assertNotNull(externalDeckEntryFor(file))
            val holdsTheLock = open(chosen)
            val holder = StudioDeckSessionHolder(open(chosen))
            assertTrue(holder.active.store.isReadOnly, "the first session holds the lock")
            assertNotNull(holdsTheLock.fileSync).close()

            fun keep(entry: DeckEntry, fromFilePicker: Boolean) =
                keepOpenDeck(entry, holder, isSwitching = false, decksDir.toString(), fromFilePicker) {}

            val again = assertNotNull(externalDeckEntryFor(file))
            assertTrue(keep(again, fromFilePicker = false), "its row in the deck list does nothing: $file")
            assertFalse(keep(again, fromFilePicker = true), "Open… tries the file again: $file")
            val toOpen = listChosenDeck(again, holder.active.entry, discovered, mutableListOf(), decksDir.toString())
            assertFalse(keep(toOpen, fromFilePicker = true), "also with the entry from the deck list: $file")

            val reopened = open(toOpen)
            assertFalse(reopened.store.isReadOnly, "the lock is free now: $file")
            holder.switchTo(reopened)
            assertTrue(keep(again, fromFilePicker = true), "a writable deck is not opened a second time: $file")
        }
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

    private val storyboardDir = root.resolve(".storyboard")
    private val elsewhere: Path = Files.createDirectories(root.resolve("elsewhere"))

    private fun catalog() = DeckCatalog.discoverEntries(decksDir, forceRefresh = true)

    /** A deck file outside the decks folder. Its title tells it apart from a folder deck with the same id. */
    private fun writeOutside(name: String, id: String = name): Path {
        val file = elsewhere.resolve("$name.deck.json")
        Files.writeString(file, CanonicalJson.print(loadFoundationTestDocument().copy(id = id, title = OUTSIDE_TITLE)))
        return file
    }

    /** What Studio saves once the deck in [file], from Open…, has loaded. */
    private fun rememberOpened(file: Path): DeckEntry =
        assertNotNull(externalDeckEntryFor(file)).also { persistActiveDeck(storyboardDir, it, catalog()) }

    /** The deck that the next start opens. [listed] gets the decks that the deck list shows after the catalog. */
    private fun nextStart(deckProperty: String? = null, listed: MutableList<DeckEntry> = mutableListOf()) =
        open(resolveInitialDeck(storyboardDir, deckProperty, catalog(), listed, decksDir.toString()))

    private fun fileOf(session: ActiveDeckSession) = assertIs<DeckSource.File>(session.source).file

    @Test
    fun theNextStartOpensTheExternalFileAgain() {
        writeDeck("first")
        val file = writeOutside("guest")
        val chosen = rememberOpened(file)

        val listed = mutableListOf<DeckEntry>()
        val session = nextStart(listed = listed)
        assertEquals(file, fileOf(session))
        assertEquals(DeckLoadState.Loaded, session.store.load)
        assertFalse(session.store.isReadOnly)
        assertEquals(listOf(chosen.externalFilePath), listed.map { it.externalFilePath }, "the deck list shows it, as after Open…")

        assertEquals("first", nextStart(deckProperty = "first").entry.id, "-Dciacola.deck comes first")
    }

    @Test
    fun theNextStartOpensACopyAndNotTheFolderDeckWithItsId() {
        writeDeck("talk")
        val copy = writeOutside("talk")
        rememberOpened(copy)

        val listed = mutableListOf<DeckEntry>()
        val session = nextStart(listed = listed)
        assertEquals(copy, fileOf(session))
        assertEquals(OUTSIDE_TITLE, session.store.document.title)
        val rows = mergeDiscoveredAndExternalDecks(catalog(), listed)
        assertEquals(2, rows.count { it.id == "talk" }, "the folder deck and the copy")
        assertEquals(copy.toString(), rows[openDeckIndex(rows, session.entry)].externalFilePath)
    }

    @Test
    fun aCopyWithItsOwnTitleDoesNotShowTheTitleOfTheFolderDeckWithItsId() {
        writeDeck("talk")
        val copy = assertNotNull(externalDeckEntryFor(writeOutside("talk"), catalog()))
        assertEquals("talk", copy.id)
        assertEquals(OUTSIDE_TITLE, copy.title)
    }

    @Test
    fun aCatalogDeckReplacesTheRememberedFile() {
        val folderFile = writeDeck("talk")
        rememberOpened(writeOutside("talk"))
        // A deck found in the folder has a path in its entry too, but it is a catalog deck.
        persistActiveDeck(storyboardDir, catalog().single { it.id == "talk" }, catalog())

        val saved = studioSessionStore(storyboardDir).load()
        assertEquals("talk", saved.activeDeckId)
        assertNull(saved.activeDeckFile)
        assertEquals(folderFile, fileOf(nextStart()))
    }

    @Test
    fun aMissingFileIsReportedAndLoadsWhenItIsBack() {
        writeDeck("talk")
        val file = writeOutside("guest-copy", id = "talk")
        rememberOpened(file)
        val away = Files.move(file, root.resolve("away.json"))

        val session = nextStart()
        assertEquals(file, fileOf(session), "never the folder deck with the same id")
        assertIs<StudioNoUsableDeck.Unreadable>(studioNoUsableDeck(session.store))

        Files.move(away, file)
        runBlocking { assertNotNull(session.fileSync).pollExternalChangesNow() }
        assertEquals(DeckLoadState.Loaded, session.store.load)
        assertEquals(OUTSIDE_TITLE, session.store.document.title)
    }

    @Test
    fun aDamagedFileIsReportedToo() {
        writeDeck("talk")
        val file = elsewhere.resolve("damaged-copy.deck.json")
        Files.writeString(file, "{ \"id\": ")
        persistActiveDeck(storyboardDir, DeckEntry(id = "talk", title = "Talk", externalFilePath = file.toString()), catalog())

        val session = nextStart()
        assertEquals(file, fileOf(session))
        assertEquals("talk", session.entry.id, "the file cannot give its id, so the saved one is used")
        assertIs<StudioNoUsableDeck.Unreadable>(studioNoUsableDeck(session.store))
    }

    @Test
    fun aSessionWithNoUsableFilePathOpensTheDeckWithTheSavedId() {
        val folderFile = writeDeck("talk")
        val sessionFile = studioSessionStore(storyboardDir).sessionFile
        Files.createDirectories(sessionFile.parent)
        // The first one is from a release that did not save the file.
        for (value in listOf(null, "null", "\" \"", "\"notes.json\"", "\"\\u0000\"")) {
            val field = value?.let { ""","activeDeckFile":$it""" }.orEmpty()
            Files.writeString(sessionFile, """{"activeDeckId":"talk"$field}""")
            val session = nextStart()
            assertEquals(folderFile, fileOf(session), field)
            session.fileSync?.close()
        }
    }

    @Test
    fun theAppLaunchOpensTheExternalFile() {
        val file = writeOutside(DeckCatalog.FOUNDATION_ID)
        rememberOpened(file)
        val launch = StudioLaunch.resolve(root, storyboardDir)
        opened += launch.initialSession
        assertEquals(file, fileOf(launch.initialSession))
        assertEquals(listOf(file.toString()), launch.openedExternalDecks.map { it.externalFilePath })
    }

    /** Runs nothing by itself: the test takes each task and decides when it runs. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val tasks = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.put(block)
        }

        fun next(): Runnable = assertNotNull(tasks.poll(30, TimeUnit.SECONDS), "No task arrived in 30 s")
    }

    private companion object {
        const val OUTSIDE_TITLE = "The file outside the folder"
    }
}
