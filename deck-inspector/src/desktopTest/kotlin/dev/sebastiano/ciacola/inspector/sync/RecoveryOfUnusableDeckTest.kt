package dev.sebastiano.ciacola.inspector.sync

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
}
