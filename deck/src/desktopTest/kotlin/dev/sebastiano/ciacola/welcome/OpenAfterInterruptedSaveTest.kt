package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.AtomicFileOps
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NativeAtomicFileOps
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.forExternalFile
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** On Windows, a save that did not end can leave a deck under another name. Studio must not say that it is gone. */
class OpenAfterInterruptedSaveTest {
    private val dir: Path = Files.createTempDirectory("open-after-interrupted-save").toRealPath()
    private val deckFile: Path = dir.resolve("talk.deck.json")
    private val document: Path = dir.resolve("talk.ciacola")

    /** An interrupted save, as Windows leaves it. */
    private val ops = object : AtomicFileOps by NativeAtomicFileOps {
        private fun displacedOf(folder: Path, file: Path) = folder.resolve("${file.fileName}.displaced")

        override fun interruptedExchanges(folder: Path, pathB: Path): List<Path> =
            listOf(displacedOf(folder, pathB)).filter { Files.exists(it) }

        override fun finishInterruptedExchanges(folder: Path, pathB: Path, keepAs: (attempt: Int) -> Path) {
            Files.move(displacedOf(folder, pathB), pathB)
        }
    }

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun interruptSaveOfDeck() {
        val deck = DeckDocument(id = "talk", title = "Talk", slides = listOf(SlideSpec(id = "s1")))
        val syncFolder = Files.createDirectories(dir.resolve(".talk.deck.json.sync"))
        Files.writeString(syncFolder.resolve("talk.deck.json.displaced"), CanonicalJson.print(deck))
    }

    @Test
    fun aDeckFileIsPutBackBeforeItOpens() {
        interruptSaveOfDeck()
        assertEquals("talk", deckEntryToOpen(deckFile, fileOps = ops).id)
        assertTrue(Files.exists(deckFile))
    }

    @Test
    fun aDocumentIsNotGone() {
        Files.writeString(dir.resolve("talk.ciacola.displaced"), "document")
        deckEntryToOpen(document, rememberedId = "talk", fileOps = ops)
        assertFalse(Files.exists(document), "only opening it, with its lock, puts it back")
    }

    @Test
    fun aDeckThatIsReallyGoneIsStillGone() {
        assertFailsWith<DeckFileException> { deckEntryToOpen(deckFile, fileOps = ops) }
        assertFalse(checkRecentDeck(RecentDeck(deckFile.toString()), ops).exists)
    }

    @Test
    fun aRecentDeckIsNotMissing() {
        interruptSaveOfDeck()
        assertTrue(checkRecentDeck(RecentDeck(deckFile.toString()), ops).exists)
        assertFalse(Files.exists(deckFile), "a look changes nothing")
    }

    @Test
    fun theDeckOfTheDecksFolderOpensAndNotTheOneOfTheApp() {
        interruptSaveOfDeck()
        val named = DeckEntry.forExternalFile(deckFile, "talk").copy(externalFilePath = null)
        val source = resolveDeckSource(named, decksDirProperty = dir.toString(), fileOps = ops)
        assertEquals(deckFile, assertIs<DeckSource.File>(source).file)
    }
}
