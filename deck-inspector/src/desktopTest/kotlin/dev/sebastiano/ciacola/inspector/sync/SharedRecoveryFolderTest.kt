package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.insights.TestFoldersRule
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The picker marks the copies in the folder that older versions shared between decks with one file name. */
class SharedRecoveryFolderTest {
    @get:Rule
    val folders = TestFoldersRule()

    @Test
    fun onlyTheCopiesInTheOldFolderAreMarked() {
        val root = Files.createTempDirectory("shared-recovery-folder").also(folders::deleteAfterTest)
        val text = CanonicalJson.print(DeckDocument(id = "deck", title = "Deck", slides = listOf(SlideSpec(id = "s", title = "S"))))
        val deckFile = Files.writeString(root.resolve("talk.deck.json"), text)
        val recovery = root.resolve("recovery")
        val old = Files.writeString(Files.createDirectories(recovery.resolve("talk")).resolve("1-manual.deck.json"), text)
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, recovery, store)
        val controller = DocumentSyncController(store, sync)
        try {
            runBlocking {
                sync.open()
                val own = sync.saveRecoveryCopy().getOrThrow()
                // The author can have put the same copy in both folders.
                Files.copy(own, old.resolveSibling(own.fileName))

                val entries = controller.refreshRecoveryEntries()
                assertEquals(3, entries.map { it.id }.toSet().size, "each row needs its own id")
                val marked = entries.filter { "another deck" in it.source.label }.map { it.path }.toSet()
                assertEquals(setOf(old, old.resolveSibling(own.fileName)), marked)
            }
        } finally {
            controller.close()
            sync.close()
        }
    }
}
