package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.WriteFailure
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** What the author reads when the open deck's file was moved or deleted, and what Save as New File answers. */
@OptIn(ExperimentalTestApi::class)
class RetryOfMissingDeckFileTest {
    @get:Rule
    val folders = TestFoldersRule()

    private lateinit var root: Path
    private lateinit var folder: Path
    private lateinit var deckFile: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("retry-missing-file").also(folders::deleteAfterTest)
        folder = Files.createDirectory(root.resolve("talks"))
        deckFile = folder.resolve("talk.deck.json")
        Files.writeString(
            deckFile,
            CanonicalJson.print(
                DeckDocument(id = "missing", title = "Original", slides = listOf(SlideSpec(id = "slide-1", title = "Title"))),
            ),
        )
    }

    /** The deck is open with an edit that could not be saved, because [remove] took the file away. */
    private fun withMissingFile(remove: () -> Unit, block: (DocumentSyncController) -> Unit) {
        val sync = DeckFileSync(deckFile, root.resolve("recovery"), store)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            runBlocking {
                sync.open()
                remove()
                store.edit("Local") { it.copy(title = "Local") }
                assertIs<SyncState.WriteFailed>(sync.flushNow())
            }
            block(controller)
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun saveAsNewFileSaysThatItMadeANewFile() = withMissingFile({ Files.delete(deckFile) }) { controller ->
        assertEquals(SyncState.Saved, runBlocking { controller.saveAsNewFile() })
        assertTrue("Local" in Files.readString(deckFile))
        assertEquals(SyncStatusSeverity.Success, controller.statusNotice?.severity)
        assertTrue("talk.deck.json" in controller.statusMessage.orEmpty(), controller.statusMessage)
    }

    @Test
    fun saveAsNewFileSaysThatTheFolderIsMissing() =
        withMissingFile({ Files.move(folder, root.resolve("moved")) }) { controller ->
            assertIs<SyncState.WriteFailed>(runBlocking { controller.saveAsNewFile() })
            assertEquals(SyncStatusSeverity.Error, controller.statusNotice?.severity)
            assertTrue(folder.toString() in controller.statusMessage.orEmpty(), controller.statusMessage)
        }

    @Test
    fun theBannerSaysWhatHappenedAndOffersANewFile() = withMissingFile({ Files.delete(deckFile) }) { controller ->
        runComposeUiTest {
            setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) } }
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
            onNodeWithText("The deck file was moved or deleted.", substring = true, useUnmergedTree = true).assertExists()
            onNodeWithText(SyncBannerLabels.SAVE_AS_NEW_FILE, useUnmergedTree = true).assertExists()
            onNodeWithText("Retry", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun anEarlierSuccessWaitsWhileTheDeckCannotBeSaved() = withMissingFile({ Files.delete(deckFile) }) { controller ->
        runComposeUiTest {
            setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) } }
            assertEquals(SyncState.Saved, runBlocking { controller.saveAsNewFile() })
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertExists()

            val moved = root.resolve("moved")
            Files.move(folder, moved)
            store.edit("Second") { it.copy(title = "Second") }
            assertIs<SyncState.WriteFailed>(runBlocking { controller.fileSync.flushNow() })
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertExists()
            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertDoesNotExist()

            Files.move(moved, folder)
            runBlocking { controller.fileSync.retryUnresolvedTransaction() }
            runBlocking { controller.fileSync.flushNow() }
            waitForIdle()
            onNodeWithTag(SyncUiTestTags.STICKY_BANNER).assertDoesNotExist()
            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertExists()
        }
    }

    @Test
    fun theLinkIsThereOnlyWhileTheFolderIsThere() =
        withMissingFile({ Files.move(folder, root.resolve("moved")) }) { controller ->
            runComposeUiTest {
                setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) } }
                waitForIdle()
                onNodeWithText(SyncBannerLabels.FOLDER_MISSING_TEXT, useUnmergedTree = true).assertExists()
                onNodeWithText(SyncBannerLabels.SAVE_AS_NEW_FILE, useUnmergedTree = true).assertDoesNotExist()
                onNodeWithText(SyncBannerLabels.OPEN_RECOVERY, useUnmergedTree = true).assertExists()

                // The folder is back, but it is empty. The background sync looks in the same way.
                Files.createDirectory(folder)
                runBlocking { controller.fileSync.pollExternalChangesNow() }
                waitForIdle()
                onNodeWithText(SyncBannerLabels.FILE_MISSING_TEXT, useUnmergedTree = true).assertExists()
                onNodeWithText(SyncBannerLabels.SAVE_AS_NEW_FILE, useUnmergedTree = true).performClick()
                waitUntil(timeoutMillis = 10_000) { store.sync == SyncState.Saved && !controller.isBusy }
                assertTrue("Local" in Files.readString(deckFile))
            }
        }

    @Test
    fun anUnfinishedSaveOfAMissingFileAsksForThatFile() = withMissingFile({ Files.delete(deckFile) }) { controller ->
        store.setSyncState(SyncState.WriteFailed(WriteFailure.AfterExchange("/decks/old", "moved", isFileMissing = true)))
        runComposeUiTest {
            setKeymapContent { CiacolaJewelTheme(isDark = true) { DocumentSyncStatusBanner(controller) } }
            waitForIdle()
            onNodeWithText(SyncBannerLabels.UNFINISHED_SAVE_TEXT, useUnmergedTree = true).assertExists()
            onNodeWithText(SyncBannerLabels.SAVE_AS_NEW_FILE, useUnmergedTree = true).assertDoesNotExist()
        }
        // A click that comes late changes nothing either.
        runBlocking { controller.saveAsNewFile() }
        assertFalse(Files.exists(deckFile))
    }

    @Test
    fun theCloseDialogSaysWhereTheRecoveryCopyGoes() = withMissingFile({ Files.delete(deckFile) }) { controller ->
        assertIs<CloseFlushResult.HeldWriteFailed>(runBlocking { controller.requestClose {} })
        runComposeUiTest {
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) { DocumentCloseGuardDialog(controller = controller, onAllowClose = {}) }
            }
            waitForIdle()
            onNodeWithText("The deck file was moved or deleted.", substring = true, useUnmergedTree = true).assertExists()
            onNodeWithText(root.resolve("recovery").toString(), substring = true, useUnmergedTree = true).assertExists()
        }
        val copy = runBlocking { controller.saveRecoveryCopyAndClose {} }.getOrThrow()
        assertTrue("Local" in Files.readString(copy))
    }
}
