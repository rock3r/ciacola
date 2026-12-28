package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.AtomicExchangeResult
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.SyncStep
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The recovery picker and the overwrite action when the deck file is damaged. */
@OptIn(ExperimentalPathApi::class)
class RecoveryOfUnusableDeckTest {
    private lateinit var root: Path
    private lateinit var deckFile: Path
    private lateinit var recovery: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("recovery-of-unusable-deck")
        deckFile = root.resolve("talk.deck.json")
        recovery = root.resolve("recovery")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deckText(title: String): String = CanonicalJson.print(
        DeckDocument(id = "damaged-deck", title = title, slides = listOf(SlideSpec(id = "slide-1", title = "Title"))),
    )

    @Test
    fun aCopyFromThePickerOpensWhenTheDeckFileIsDamaged() = runBlocking {
        Files.writeString(deckFile, "{ damaged")
        val copies = Files.createDirectories(recovery.resolve("talk"))
        Files.writeString(copies.resolve("1-manual.deck.json"), deckText("Copy"))
        val sync = DeckFileSync(deckFile, recovery, store)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            assertIs<DeckLoadState.Invalid>(sync.open())

            controller.openRecoveryPicker()
            controller.openRecoveryEntry(controller.recoveryEntries.single())?.join()

            assertEquals(DeckLoadState.Loaded, store.load)
            assertEquals("Copy", store.document.title)
            assertIs<SyncState.ExternalInvalid>(store.sync)
            assertEquals("{ damaged", Files.readString(deckFile))
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun theAuthorIsToldWhenTheCopyIsDamagedToo() = runBlocking {
        Files.writeString(deckFile, "{ damaged")
        val copies = Files.createDirectories(recovery.resolve("talk"))
        val damaged = copies.resolve("1-manual.deck.json").also { Files.writeString(it, "{ damaged too") }
        val good = copies.resolve("2-manual.deck.json").also { Files.writeString(it, deckText("Copy")) }
        val sync = DeckFileSync(deckFile, recovery, store)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            assertIs<DeckLoadState.Invalid>(sync.open())
            controller.openRecoveryPicker()

            controller.openRecoveryEntry(controller.recoveryEntries.single { it.path == damaged })?.join()
            assertIs<DeckLoadState.Invalid>(store.load)
            assertEquals(SyncStatusSeverity.Error, controller.statusNotice?.severity)
            assertTrue("1-manual.deck.json" in controller.statusMessage.orEmpty(), controller.statusMessage)

            controller.openRecoveryEntry(controller.recoveryEntries.single { it.path == good })?.join()
            assertEquals(DeckLoadState.Loaded, store.load)
            assertNull(controller.statusNotice, "a copy that opens clears the notice of the one that did not")
        } finally {
            controller.close()
            sync.close()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theNoticeShowsWhileNoDeckIsOnScreen() = runComposeUiTest {
        Files.writeString(deckFile, "{ damaged")
        val copy = root.resolve("copy.deck.json").also { Files.writeString(it, "{ damaged too") }
        val sync = DeckFileSync(deckFile, recovery, store)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            runBlocking { assertIs<DeckLoadState.Invalid>(sync.open()) }
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    DocumentLoadStateGate(store, controller, onAllowClose = {}, unusableFileInContent = true) {
                        Box(Modifier.fillMaxSize().testTag("no-deck"))
                    }
                }
            }
            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertDoesNotExist()

            val entry = RecoveryCopyEntry("copy", "copy", copy, RecoverySource.AppDataRecovery, modifiedMillis = 0L)
            runBlocking { controller.openRecoveryEntry(entry)?.join() }
            waitForIdle()

            onNodeWithTag(SyncUiTestTags.STATUS_NOTICE_BANNER).assertIsDisplayed()
            onNodeWithTag("no-deck").assertIsDisplayed()
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun aFailedOverwriteIsNotReportedAsDone() = runBlocking {
        val fullDisk = object : AtomicFileOps by NativeAtomicFileOps {
            override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult = throw IOException("Disk full")
        }
        Files.writeString(deckFile, deckText("Original"))
        val sync = DeckFileSync(deckFile, recovery, store, fileOps = fullDisk)
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            Files.writeString(deckFile, "{ damaged")
            assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())

            assertTrue(controller.overwriteExternalInvalid().isSuccess, "the damaged bytes were copied")

            assertIs<SyncState.WriteFailed>(store.sync)
            assertEquals("{ damaged", Files.readString(deckFile))
            assertNull(controller.statusNotice)
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun anOverwriteThatEndsInAConflictIsNotReportedAsDone() = runBlocking {
        var otherApp: (() -> Unit)? = null
        Files.writeString(deckFile, deckText("Original"))
        val sync = DeckFileSync(
            deckFile,
            recovery,
            store,
            stepHook = { step ->
                if (step == SyncStep.WriteBeforeCheck) {
                    otherApp?.invoke()
                    otherApp = null
                }
            },
        )
        val controller = DocumentSyncController(store, sync, ownerContext = Dispatchers.Unconfined)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            Files.writeString(deckFile, "{ damaged")
            assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())

            // Another app saves the deck after Studio copied the damaged bytes, and before it writes.
            otherApp = { Files.writeString(deckFile, deckText("Theirs")) }
            controller.overwriteExternalInvalid()

            assertIs<SyncState.Conflict>(store.sync)
            assertEquals(deckText("Theirs"), Files.readString(deckFile))
            assertNull(controller.statusNotice)
        } finally {
            controller.close()
            sync.close()
        }
    }
}
