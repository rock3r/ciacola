package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SyncStep
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** What the hot-reload problem window says when a save wrote the deck file and still holds the exit back. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class HeldSaveNoticeTest {
    private val dir: Path = Files.createTempDirectory("ciacola-held-save-")
    private val deckFile: Path = Files.createDirectories(dir.resolve("deck")).resolve("talk.deck.json")
    private var sync: DeckFileSync? = null
    private var exits = 0

    @AfterTest
    fun cleanUp() {
        sync?.close()
        dir.deleteRecursively()
    }

    private fun deck(title: String): String = CanonicalJson.print(loadFoundationTestDocument().copy(title = title))

    /** A deck whose next save runs [afterCheck] just before it writes, and fails after the write with [failsToFinish]. */
    private fun openDeck(failsToFinish: Boolean = false, afterCheck: () -> Unit = {}): ActiveDeckSession {
        Files.writeString(deckFile, deck("talk v1"))
        val store = DeckDocumentStore()
        val fileOps = object : AtomicFileOps by NativeAtomicFileOps {
            override fun atomicMove(from: Path, to: Path) {
                if (failsToFinish) throw IOException("Simulated failure")
                NativeAtomicFileOps.atomicMove(from, to)
            }
        }
        val opened = DeckFileSync(
            targetFile = deckFile,
            recoveryRootDir = dir.resolve("recovery"),
            store = store,
            pollIntervalMs = 60_000L,
            specimenRegistry = AllDocumentDecks.foundation.specimens,
            fileOps = fileOps,
            stepHook = { step -> if (step == SyncStep.WriteAfterCheck) afterCheck() },
        )
        sync = opened
        runBlocking { assertEquals(DeckLoadState.Loaded, opened.open()) }
        return ActiveDeckSession(
            entry = DeckEntry(id = "talk", title = "talk", externalFilePath = deckFile.toString()),
            source = DeckSource.File(deckFile, assetsDir = null),
            store = store,
            fileSync = opened,
            loadToken = 0,
        )
    }

    private fun safeExitOf(session: ActiveDeckSession) = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))

    private fun ComposeUiTest.quit(safeExit: StudioSafeExit) {
        runBlocking { safeExit.saveThenExit(this, restart = false) { exits++ } }
        assertEquals(0, exits)
        val reason = assertNotNull(safeExit.saveFailure)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(900.dp, 300.dp)) { UnsavedDeckNotice(safeExit, reason, onSaveCopy = {}) }
            }
        }
        waitForIdle()
        onNodeWithText(reason).assertExists()
    }

    @Test
    fun aSaveThatDidNotFinishIsNotCalledUnsaved() = runComposeUiTest {
        val session = openDeck(failsToFinish = true)
        val safeExit = safeExitOf(session)
        session.store.edit { it.copy(title = "talk v2") }

        quit(safeExit)

        assertContains(Files.readString(deckFile), "talk v2")
        onNodeWithText("The last save didn’t finish, so Studio did not quit.").assertExists()
        onNodeWithText("The deck could not be saved", substring = true).assertDoesNotExist()
        onNodeWithText("Your unsaved edits are still in Studio", substring = true).assertDoesNotExist()
        onNodeWithText("Quit Without Saving").assertDoesNotExist()
        onNodeWithText("Quit").performClick()
        waitForIdle()
        assertEquals(1, exits)
    }

    @Test
    fun aSaveOverAnotherVersionIsNotCalledUnsavedUntilTheNextEdit() = runComposeUiTest {
        val session = openDeck(afterCheck = { Files.writeString(deckFile, deck("outside")) })
        val safeExit = safeExitOf(session)
        session.store.edit { it.copy(title = "talk v2") }

        quit(safeExit)

        assertContains(Files.readString(deckFile), "talk v2")
        onNodeWithText("You haven’t chosen a version yet, so Studio did not quit.").assertExists()
        onNodeWithText("Quit").assertExists()

        // Only Studio has this edit, so the button has to say what an exit loses.
        runOnIdle { session.store.edit { it.copy(title = "talk v3") } }
        waitForIdle()
        onNodeWithText("Quit").assertDoesNotExist()
        onNodeWithText("Quit Without Saving").assertExists()
        onNodeWithText("Your unsaved edits are still in Studio", substring = true).assertExists()
    }

    @Test
    fun textThatTheDeckRefusesStillCountsAsUnsaved() {
        val session = openDeck()
        val result = CloseFlushResult.HeldWriteFailed(WriteFailure.AfterExchange(displacedAt = "copy.tmp", message = "Simulated failure"))

        runBlocking {
            assertEquals(session.store.revision, heldSaveInFile(session, result, hasRefusedText = false)?.savedRevision)
            assertNull(assertNotNull(heldSaveInFile(session, result, hasRefusedText = true)).savedRevision)
        }
    }

    @Test
    fun aSaveThatNeverWroteTheFileIsStillCalledUnsaved() = runComposeUiTest {
        val session = openDeck()
        val safeExit = safeExitOf(session)
        session.store.edit { it.copy(title = "talk v2") }
        // Another app changed the file first, so Studio does not write over it.
        Files.writeString(deckFile, deck("outside"))

        quit(safeExit)

        assertContains(Files.readString(deckFile), "outside")
        onNodeWithText("The deck could not be saved, so Studio did not quit.").assertExists()
        onNodeWithText("Quit Without Saving").assertExists()
    }
}
