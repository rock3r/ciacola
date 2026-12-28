package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.isValidDeckId
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue

/** New Deck: the file name, the id, the content, and every reason not to write. */
@OptIn(ExperimentalPathApi::class)
class NewDeckTest {
    private val root: Path = Files.createTempDirectory("ciacola-new-deck-").toRealPath()

    @AfterTest
    fun cleanUp() {
        root.toFile().setWritable(true)
        root.deleteRecursively()
    }

    private fun filesIn(folder: Path): List<String> =
        Files.list(folder).use { all -> all.map { it.fileName.toString() }.sorted().toList() }

    private fun decode(file: Path): DeckDecodeResult.Success =
        assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(Files.readString(file), AllDocumentDecks.resolveSpecimensForDeck("")),
        )

    @Test
    fun theFileNameAlwaysEndsInDeckJson() {
        for (typed in listOf("My talk", "My talk.deck.json", "My talk.json", "My talk.deck", " My talk.DECK.JSON ")) {
            assertEquals("My talk.deck.json", newDeckFileName(typed), typed)
        }
        assertEquals("v1.2.deck.json", newDeckFileName("v1.2"))
        for (typed in listOf("", "  ", ".deck.json", "..")) assertNull(newDeckFileName(typed), typed)
    }

    @Test
    fun theIdIsValidAndUnique() {
        assertEquals("my-talk", newDeckId("My talk", emptySet()))
        assertEquals("perche-no", newDeckId("Perché no?", emptySet()))
        assertEquals("my-talk-3", newDeckId("My talk", setOf("my-talk", "My-Talk-2")))
        val long = newDeckId("a".repeat(300), setOf("a".repeat(100)))
        assertTrue(isValidDeckId(long), long)
        assertTrue(long.endsWith("-2"))
    }

    @Test
    fun aNameWithoutUsableLettersGetsAnIdOfItsOwn() {
        val parts = listOf("aaaa", "bbbb").iterator()
        assertEquals("deck-bbbb", newDeckId("発表", setOf("deck-aaaa")) { parts.next() })
        val first = newDeckId("発表", emptySet())
        assertTrue(isValidDeckId(first), first)
        assertNotEquals(first, newDeckId("発表", emptySet()))
    }

    @Test
    fun aNewDeckLoadsWithoutAFinding() {
        val file = createNewDeck(NewDeckChoice(root, "Perché no"))
        assertEquals(root.resolve("Perché no.deck.json"), file)
        assertEquals(listOf(file.fileName.toString()), filesIn(root), "no temporary file stays")

        val result = decode(file)
        val document = result.document
        assertEquals("Perché no", document.title)
        assertEquals("perche-no", document.id)
        assertEquals(setOf("dark", "light"), document.themes.keys)
        assertEquals("dark", document.defaultTheme)
        assertEquals(listOf("title", "subtitle"), document.slides.single().nodes.map { it.id })
        assertEquals(emptyList(), result.lintIssues)
        assertEquals(CanonicalJson.print(document), Files.readString(file), "the file has the canonical form")

        val issues = runBlocking {
            DocumentDeckLintEngine().use { it.lintFullDeck(document, themeNames = document.themes.keys.toList()).issues }
        }
        assertEquals(emptyList(), issues.map { "${it.code}: ${it.title}" })
    }

    @Test
    fun aNewDeckOpensForEditing() {
        val file = createNewDeck(NewDeckChoice(root, "Talk"))
        val session = runBlocking {
            preOpenDeckSession(deckEntryToOpen(file), recoveryRootDir = root.resolve("recovery"), loadToken = 0)
        }
        try {
            assertEquals(DeckLoadState.Loaded, session.store.load)
            assertFalse(session.store.isReadOnly)
        } finally {
            session.fileSync?.close()
        }
    }

    @Test
    fun theIdDiffersFromTheDecksThatStudioKnows() {
        fun idOf(name: String, known: Set<String> = emptySet()) =
            decode(createNewDeck(NewDeckChoice(root, name), known)).document.id
        assertEquals("foundation-2", idOf("Foundation"), "an example has this id")
        assertEquals("talk", idOf("Talk"))
        assertEquals("talk-2", idOf("Talk!"), "a deck in the same folder has this id")
        assertEquals("other-2", idOf("Other", known = setOf("other")))
    }

    @Test
    fun anExistingFileIsReplacedOnlyWhenTheDialogAskedAboutIt() {
        val target = root.resolve("Talk.deck.json")
        fun create(name: String, confirms: Boolean, open: Path? = null) =
            createNewDeck(NewDeckChoice(root, name), openFile = open, dialogConfirms = confirms)
        Files.writeString(target, "old")

        // The dialog saw "Talk", which is no file, so it did not ask.
        assertFailsWith<DeckFileException> { create("Talk", confirms = true) }
        assertFailsWith<DeckFileException> { create("Talk.deck.json", confirms = false) }
        val open = assertFailsWith<DeckFileException> { create("Talk.deck.json", confirms = true, open = target) }
        assertEquals("this deck is open. Choose another name.", open.message)
        assertEquals("old", Files.readString(target))

        create("Talk.deck.json", confirms = true)
        assertEquals("Talk", decode(target).document.title)
        assertEquals(listOf("Talk.deck.json"), filesIn(root))
    }

    @Test
    fun aFolderWithTheNameIsNeverReplaced() {
        val folder = Files.createDirectory(root.resolve("Talk.deck.json"))
        assertFailsWith<DeckFileException> {
            createNewDeck(NewDeckChoice(root, "Talk.deck.json"), dialogConfirms = true)
        }
        assertTrue(Files.isDirectory(folder))
    }

    @Test
    fun aFolderThatCannotBeWrittenGivesAReason() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        root.toFile().setWritable(false)
        assumeTrue("an administrator can write everywhere", !Files.isWritable(root))
        val error = assertFailsWith<DeckFileException> { createNewDeck(NewDeckChoice(root, "Talk")) }
        assertEquals("you cannot write to the folder “${root.fileName}”. Choose another folder.", error.message)
        root.toFile().setWritable(true)
        assertEquals(emptyList(), filesIn(root))
    }

    @Test
    fun aFolderThatIsGoneGivesAReason() {
        val error = assertFailsWith<DeckFileException> { createNewDeck(NewDeckChoice(root.resolve("gone"), "Talk")) }
        assertEquals("the folder “gone” is not there.", error.message)
    }

    @Test
    fun onlyTheDialogsOfMacOsAndWindowsAreTrustedToAsk() {
        assertTrue(saveDialogAsksBeforeReplacing("Mac OS X"))
        assertTrue(saveDialogAsksBeforeReplacing("Windows 11"))
        assertFalse(saveDialogAsksBeforeReplacing("Linux"))
    }
}
