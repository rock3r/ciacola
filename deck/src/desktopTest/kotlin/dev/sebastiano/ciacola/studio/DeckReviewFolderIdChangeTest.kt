package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.reviewDirFor
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentSyncOptions
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.resolveDeckFilePath
import dev.sebastiano.ciacola.review.ReviewQueueFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking

/** Studio and the review commands keep the same comments when the id in the open deck file changes. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class DeckReviewFolderIdChangeTest {
    private val root: Path = Files.createTempDirectory("ciacola-review-id-change-").toRealPath()
    private val storage: Path = root.resolve("workspace/storyboard")
    private val talks: Path = Files.createDirectories(root.resolve("talks"))
    private val loose: Path = talks.resolve("talk.deck.json")
    private val document: Path = talks.resolve("My talk.ciacola")
    private val watching = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var session by mutableStateOf<ActiveDeckSession?>(null)
    private var shownFolder: Path? = null

    @AfterTest
    fun cleanUp() {
        closeFiles()
        root.deleteRecursively()
    }

    private fun closeFiles() {
        runBlocking { assertNotNull(watching.coroutineContext[Job]).children.toList().forEach { it.cancelAndJoin() } }
        session?.closeFiles()
    }

    private fun deck(id: String) = DeckDocument(id = id, title = "Talk", slides = listOf(SlideSpec(id = "slide-1", title = "One")))

    private fun writeLoose(id: String, file: Path = loose): Path = Files.writeString(file, CanonicalJson.print(deck(id)))

    private fun writeDocument(id: String) {
        val entry = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck(id)).toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(entry), overwrite = true)
    }

    /** Runs [block] with the part of the Studio window that chooses the review folder. */
    private fun studioTest(block: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            session?.let { open ->
                key(open) { shownFolder = rememberDeckReviewFolder(storage, open, resolveDeckFilePath(open.source, root)) }
            }
        }
        block()
    }

    /** Opens [file] and returns the review folder that Studio uses. Only [save] writes a document. */
    private fun ComposeUiTest.open(file: Path): Path {
        val entry = assertNotNull(externalDeckEntryFor(file))
        val recovery = root.resolve("recovery")
        val dataDir = root.resolve("data")
        val opened = runBlocking {
            if (file == document) {
                val options = CiacolaDocumentSyncOptions(quietTimeMs = { Long.MAX_VALUE }, pollIntervalMs = 10L)
                openDocumentSession(entry, document, dataDir, recovery, loadToken = 0, options)
            } else {
                preOpenDeckSession(entry, recovery, loadToken = 0, dataDir = dataDir)
            }
        }
        session = opened
        assertNotNull(opened.fileSync).startBackgroundSync(watching)
        opened.documentSync?.startBackgroundSync(watching)
        waitForIdle()
        return assertNotNull(shownFolder)
    }

    private fun ComposeUiTest.close() {
        closeFiles()
        session = null
        waitForIdle()
        shownFolder = null
    }

    private fun save() = assertEquals(CloseFlushResult.Clean, runBlocking { assertNotNull(session).saveForClose() })

    /** Replaces the open deck file, as a coding agent does, and waits until Studio shows the new id. */
    private fun ComposeUiTest.changeId(id: String) {
        val open = assertNotNull(session)
        val changed = Files.writeString(root.resolve("changed.json"), CanonicalJson.print(open.store.document.copy(id = id)))
        val file = assertIs<DeckSource.File>(open.source).file
        Files.move(changed, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        waitUntil(timeoutMillis = 30_000L) { open.store.document.id == id && open.store.sync == SyncState.Saved }
        open.documentSync?.let { sync -> waitUntil(timeoutMillis = 30_000L) { sync.sync == SyncState.Dirty } }
    }

    /** The folder that the review commands use for `--deck=<file>`. */
    private fun command(file: Path): Path = reviewDirFor(storage.toString(), file.toString())

    /** Studio records the id in the background, so this waits for it. */
    private fun ComposeUiTest.assertCommandUses(folder: Path, file: Path) {
        runCatching { waitUntil(timeoutMillis = 10_000L) { command(file) == folder } }
        assertEquals(folder, command(file))
    }

    private fun writeComments(folder: Path) {
        Files.writeString(folder.resolve(COMMENTS), """[{"id":"rc-1"}]""")
    }

    @Test
    fun `a loose deck keeps its comments when its id changes, changes again and changes back`() = studioTest {
        writeLoose("talk")
        val folder = open(loose)
        writeComments(folder)

        for (id in listOf("talk-2", "talk-3", "talk")) {
            changeId(id)
            assertCommandUses(folder, loose)
            assertEquals(folder, shownFolder)
        }
        changeId("talk-4")
        assertCommandUses(folder, loose)
        close()

        assertEquals(folder, open(loose), "the next open")
        assertEquals("talk-4", assertNotNull(session).entry.id)
        assertTrue(Files.exists(folder.resolve(COMMENTS)))
    }

    @Test
    fun `an undo of the id change in Studio keeps the comments`() = studioTest {
        writeLoose("talk")
        val folder = open(loose)
        changeId("talk-2")
        assertCommandUses(folder, loose)

        val store = assertNotNull(session).store
        store.undo()
        assertEquals("talk", store.document.id)
        save()
        assertCommandUses(folder, loose)
        store.redo()
        save()
        assertEquals("talk-2", store.document.id)
        assertCommandUses(folder, loose)
    }

    @Test
    fun `a document keeps its comments, also before Studio writes the new id into it`() = studioTest {
        writeDocument("talk")
        val folder = open(document)
        writeComments(folder)
        val unpacked = assertIs<DeckSource.File>(assertNotNull(session).source).file

        changeId("talk-2")
        assertCommandUses(folder, unpacked)
        assertCommandUses(folder, document)
        save()
        assertCommandUses(folder, unpacked)
        assertCommandUses(folder, document)
        close()

        assertEquals(folder, open(document), "the next open")
        assertEquals("talk-2", assertNotNull(session).entry.id)
    }

    @Test
    fun `a copy with the old id does not take the comments`() = studioTest {
        writeLoose("talk")
        val copy = Files.copy(loose, talks.resolve("talk copy.deck.json"))
        val folder = open(loose)
        writeComments(folder)
        changeId("talk-2")
        assertCommandUses(folder, loose)
        close()

        assertNotEquals(folder, command(copy))
        val copyFolder = open(copy)
        assertNotEquals(folder, copyFolder)
        assertFalse(Files.exists(copyFolder.resolve(COMMENTS)))
        close()
        assertEquals(folder, open(loose))
    }

    @Test
    fun `a moved deck takes its comments along after an id change, and a new deck at its old path gets none`() = studioTest {
        writeLoose("talk")
        val folder = open(loose)
        writeComments(folder)
        changeId("talk-2")
        assertCommandUses(folder, loose)
        close()

        val moved = Files.move(loose, talks.resolve("keynote.deck.json"))
        writeLoose("other")
        assertNotEquals(folder, open(loose))
        close()
        assertEquals(folder, open(moved))
        assertTrue(Files.exists(folder.resolve(COMMENTS)))
    }

    @Test
    fun `an id change while another process holds the lock is recorded later`() = studioTest {
        writeLoose("talk")
        val folder = open(loose)
        val isLocked = CountDownLatch(1)
        val isDone = CountDownLatch(1)
        val holder = thread {
            ReviewQueueFile.withLock(storage.resolve("decks")) {
                isLocked.countDown()
                isDone.await()
            }
        }
        try {
            assertTrue(isLocked.await(30, TimeUnit.SECONDS))
            changeId("talk-2")
            waitForIdle()
            // Longer than Studio waits for the lock the first time.
            Thread.sleep(CLAIM_LOCK_WAIT.toMillis() + 500L)
            assertNotEquals(folder, command(loose), "nobody can record the id yet")
        } finally {
            isDone.countDown()
            holder.join()
        }
        assertCommandUses(folder, loose)
    }

    @Test
    fun `a command finds the open deck by its new id`() = studioTest {
        writeLoose("review-id-old")
        val folder = open(loose)
        persistActiveDeck(storage, assertNotNull(session).entry, catalog = emptyList())
        changeId("review-id-new")
        assertCommandUses(folder, loose)
        assertEquals(folder, reviewDirFor(storage.toString(), "review-id-new"))
    }

    private companion object {
        const val COMMENTS = "review-comments.json"
    }
}
