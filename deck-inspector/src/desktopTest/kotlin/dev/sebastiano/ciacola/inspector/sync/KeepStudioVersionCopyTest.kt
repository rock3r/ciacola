package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Keep Studio Version names the copy of the other version, and the recovery picker opens it. */
@OptIn(ExperimentalPathApi::class)
class KeepStudioVersionCopyTest {
    private lateinit var root: Path
    private lateinit var deckFile: Path
    private lateinit var recovery: Path
    private val store = DeckDocumentStore()
    private val opened = mutableListOf<Path>()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("keep-studio-version-copy")
        deckFile = root.resolve("talk.deck.json")
        recovery = root.resolve("recovery")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deckText(title: String): String = CanonicalJson.print(
        DeckDocument(id = "keep-copy-deck", title = title, slides = listOf(SlideSpec(id = "slide-1", title = "Title"))),
    )

    private fun inConflict(block: suspend (DocumentSyncController) -> Unit) = runBlocking {
        Files.writeString(deckFile, deckText("Original"))
        val sync = DeckFileSync(deckFile, recovery, store)
        val controller = DocumentSyncController(store, sync, onOpenRecoveryFile = { opened.add(it) })
        try {
            sync.open()
            store.edit("Local") { it.copy(title = "Local") }
            Files.writeString(deckFile, deckText("External"))
            sync.flushNow()
            assertIs<SyncState.Conflict>(store.sync)
            block(controller)
        } finally {
            controller.close()
            sync.close()
        }
    }

    @Test
    fun theRecoveryPickerListsAndOpensTheOtherVersion() = inConflict { controller ->
        assertEquals(SyncState.Saved, controller.keepMine())

        controller.openRecoveryPicker()
        val entry = controller.recoveryEntries.single { it.source == RecoverySource.AppDataRecovery }
        assertEquals(deckText("External"), Files.readString(entry.path))
        assertEquals("Version from another app", entry.label)
        assertTrue(controller.recoveryEntries.none { it.path.fileName.toString() in it.label }, "no file names with ids as labels")
        controller.openRecoveryEntry(entry)
        assertEquals(listOf(entry.path), opened)

        assertEquals(SyncStatusSeverity.Success, controller.statusNotice?.severity)
        assertEquals(
            "Kept the Studio version. Saved the other version to ${entry.path.fileName}. " +
                "To open it, choose File ▸ Open Recovery Copy…",
            controller.statusMessage,
        )
    }

    @Test
    fun theAuthorIsToldWhenTheCopyCannotBeSaved() = inConflict { controller ->
        // A file where the recovery folder should be: creating the folder fails.
        Files.writeString(recovery, "")

        assertIs<SyncState.Conflict>(controller.keepMine())

        assertEquals(deckText("External"), Files.readString(deckFile), "the other version must not be overwritten")
        assertEquals(SyncStatusSeverity.Error, controller.statusNotice?.severity)
        assertTrue(controller.statusMessage.orEmpty().startsWith("Keep Studio Version failed:"))
    }
}
