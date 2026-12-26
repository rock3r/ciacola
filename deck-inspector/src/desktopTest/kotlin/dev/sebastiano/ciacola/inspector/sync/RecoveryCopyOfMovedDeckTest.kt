package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** After a rename or a move, the picker still lists the copies of the deck, after its new ones. */
class RecoveryCopyOfMovedDeckTest {
    @get:Rule
    val folders = TestFoldersRule()

    @Test
    fun theCopiesOfTheOldPathComeLastWithALabel() {
        val root = Files.createTempDirectory("recovery-moved-deck").also(folders::deleteAfterTest)
        val text = CanonicalJson.print(DeckDocument(id = "deck", title = "Deck", slides = listOf(SlideSpec(id = "s", title = "S"))))
        val before = Files.writeString(root.resolve("draft.deck.json"), text)
        val oldCopy = saveCopy(root, before)
        // The order is not by date only: the copy of the old path is the newest file.
        Files.setLastModifiedTime(oldCopy, FileTime.fromMillis(System.currentTimeMillis() + 60_000))
        val after = Files.move(before, root.resolve("talk.deck.json"))
        val newCopy = saveCopy(root, after)

        val store = DeckDocumentStore()
        val sync = DeckFileSync(after, root.resolve("recovery"), store)
        val controller = DocumentSyncController(store, sync)
        try {
            runBlocking {
                sync.open()
                val entries = controller.refreshRecoveryEntries()
                assertEquals(listOf(newCopy, oldCopy), entries.map { it.path })
                assertTrue("another file name or folder" in entries.last().source.label, entries.last().source.label)
                assertTrue(Files.exists(oldCopy))
            }
        } finally {
            controller.close()
            sync.close()
        }
    }

    private fun saveCopy(root: Path, deckFile: Path): Path = runBlocking {
        DeckFileSync(deckFile, root.resolve("recovery"), DeckDocumentStore()).use {
            it.open()
            it.saveRecoveryCopy().getOrThrow()
        }
    }
}
