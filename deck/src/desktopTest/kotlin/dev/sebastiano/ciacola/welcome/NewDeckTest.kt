package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.isValidDeckId
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.studio.saveForClose
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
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

    /** The deck JSON in [file], a document or a deck file. */
    private fun deckTextIn(file: Path): String =
        if (isCiacolaDocument(file)) CiacolaDocumentReader.open(file).use { it.readDeck().decodeToString() } else Files.readString(file)

    private fun decode(file: Path): DeckDecodeResult.Success =
        assertIs<DeckDecodeResult.Success>(
            DeckDocumentCodec.decode(deckTextIn(file), AllDocumentDecks.resolveSpecimensForDeck("")),
        )

    @Test
    fun aNewDeckIsADocumentUnlessTheNameAsksForADeckFile() {
        for (typed in listOf("My talk", "My talk.ciacola", "My talk.deck", " My talk.CIACOLA ")) {
            assertEquals("My talk.ciacola", newDeckFileName(typed), typed)
        }
        for (typed in listOf("My talk.deck.json", "My talk.json", " My talk.DECK.JSON ")) {
            assertEquals("My talk.deck.json", newDeckFileName(typed), typed)
        }
        assertEquals("v1.2.ciacola", newDeckFileName("v1.2"))
        for (typed in listOf("", "  ", ".deck.json", ".ciacola", "..")) assertNull(newDeckFileName(typed), typed)
    }

    @Test
    fun theIdIsValidAndUnique() {
        assertEquals("my-talk", newDeckId("My talk", emptySet()))
        assertEquals("perche-no", newDeckId("Perché no?", emptySet()))
        assertEquals("grosse-plane", newDeckId("Große Pläne", emptySet()))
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
        assertEquals(root.resolve("Perché no.ciacola"), file)
        assertEquals(listOf(file.fileName.toString()), filesIn(root), "no temporary file stays")

        val result = decode(file)
        val document = result.document
        assertEquals("Perché no", document.title)
        assertEquals("perche-no", document.id)
        assertEquals(setOf("dark", "light"), document.themes.keys)
        assertEquals("dark", document.defaultTheme)
        assertEquals(listOf("title", "subtitle"), document.slides.single().nodes.map { it.id })
        assertEquals(emptyList(), result.lintIssues)
        assertEquals(CanonicalJson.print(document), deckTextIn(file), "the file has the canonical form")

        val issues = runBlocking {
            DocumentDeckLintEngine().use { it.lintFullDeck(document, themeNames = document.themes.keys.toList()).issues }
        }
        assertEquals(emptyList(), issues.map { "${it.code}: ${it.title}" })
    }

    @Test
    fun aNewDeckOpensForEditing() {
        for (name in listOf("Talk.ciacola", "Loose.deck.json")) opensForEditing(createNewDeck(NewDeckChoice(root, name)))
    }

    @Test
    fun theFirstFontOfANewDeckGivesNoFontErrors() {
        val dataDir = root.resolve("data")
        val recovery = root.resolve("recovery")
        val file = createNewDeck(NewDeckChoice(root, "Talk"), dataDir = dataDir, recoveryRootDir = recovery)
        val session = runBlocking {
            preOpenDeckSession(deckEntryToOpen(file), recoveryRootDir = recovery, loadToken = 0, dataDir = dataDir)
        }
        try {
            // The font menu of the Title style makes this call for a font under Built-in.
            val fredoka = DeckFontFamilyChoices.builtInDeclarations("Fredoka")
            assertTrue(DocumentThemeInspectorController(session.store).setTypographyFamily("title", "Fredoka", fredoka))

            val document = session.store.document
            assertEquals("Fredoka", document.themes.getValue("dark").typography["title"]?.font)
            val issues = runBlocking { DocumentDeckLintEngine().use { it.lintSingleSlide(document, 0).issues } }
            assertEquals(emptyList(), issues.filter { it.code == "UNKNOWN_FONT" }.map { it.detail })
        } finally {
            session.closeFiles()
        }
    }

    private fun opensForEditing(file: Path) {
        val session = runBlocking {
            preOpenDeckSession(deckEntryToOpen(file), recoveryRootDir = root.resolve("recovery"), loadToken = 0)
        }
        try {
            assertEquals(DeckLoadState.Loaded, session.store.load)
            assertFalse(session.store.isReadOnly)
        } finally {
            session.closeFiles()
        }
    }

    @Test
    fun aNewDeckDoesNotOpenWithTheEditsOfADeletedOne() {
        val talks = Files.createDirectory(root.resolve("talks"))
        val dataDir = root.resolve("data")
        val recovery = root.resolve("recovery")
        fun create() = createNewDeck(NewDeckChoice(talks, "Talk"), dataDir = dataDir, recoveryRootDir = recovery)
        fun open(file: Path) =
            runBlocking { preOpenDeckSession(deckEntryToOpen(file), recoveryRootDir = recovery, loadToken = 0, dataDir = dataDir) }

        val file = create()
        val old = open(file)
        try {
            old.store.edit { it.copy(title = "Old talk") }
            Files.delete(file)
            // The document is gone, so the edit stays in Studio's own folder.
            assertIs<CloseFlushResult.HeldWriteFailed>(runBlocking { old.saveForClose() })
        } finally {
            old.closeFiles()
        }

        val new = open(create())
        try {
            assertEquals("Talk", new.store.document.title)
            assertEquals(SyncState.Saved, new.documentSync?.sync)
        } finally {
            new.closeFiles()
        }
        val copies = Files.walk(recovery).use { all -> all.filter { isCiacolaDocument(it) }.toList() }
        assertEquals(listOf("Old talk"), copies.map { decode(it).document.title })
    }

    @Test
    fun aNewDeckDoesNotTakeThePlaceOfTheOpenDeckWhenItsFileIsGone() {
        val talks = Files.createDirectory(root.resolve("talks"))
        val dataDir = root.resolve("data")
        val recovery = root.resolve("recovery")
        for (name in listOf("Talk.ciacola", "Loose.deck.json")) {
            val file = createNewDeck(NewDeckChoice(talks, name), dataDir = dataDir, recoveryRootDir = recovery)
            val open = runBlocking {
                preOpenDeckSession(deckEntryToOpen(file), recoveryRootDir = recovery, loadToken = 0, dataDir = dataDir)
            }
            try {
                Files.delete(file)
                val place = assertIs<DeckSource.File>(open.source).place
                val error = assertFailsWith<DeckFileException>(name) {
                    createNewDeck(NewDeckChoice(talks, name), openFile = place, dataDir = dataDir, recoveryRootDir = recovery)
                }
                assertEquals("this deck is open. Choose another name.", error.message)
                assertTrue(Files.notExists(file), name)

                val other = NewDeckChoice(talks, "Other $name")
                assertTrue(Files.exists(createNewDeck(other, openFile = place, dataDir = dataDir, recoveryRootDir = recovery)))
            } finally {
                open.closeFiles()
            }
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

        // The dialog saw "Talk.json", which is no file, so it did not ask.
        assertFailsWith<DeckFileException> { create("Talk.json", confirms = true) }
        assertFailsWith<DeckFileException> { create("Talk.deck.json", confirms = false) }
        val open = assertFailsWith<DeckFileException> { create("Talk.deck.json", confirms = true, open = target) }
        assertEquals("this deck is open. Choose another name.", open.message)
        assertEquals("old", Files.readString(target))

        create("Talk.deck.json", confirms = true)
        assertEquals("Talk", decode(target).document.title)
        assertEquals(listOf("Talk.deck.json"), filesIn(root))
    }

    @Test
    fun aDocumentIsReplacedOnlyWhenTheDialogAskedAboutIt() {
        val target = createNewDeck(NewDeckChoice(root, "Talk"))
        val before = Files.readAllBytes(target)
        assertFailsWith<DeckFileException> { createNewDeck(NewDeckChoice(root, "Talk"), dialogConfirms = true) }
        val open = assertFailsWith<DeckFileException> {
            createNewDeck(NewDeckChoice(root, "Talk.ciacola"), openFile = target, dialogConfirms = true)
        }
        assertEquals("this deck is open. Choose another name.", open.message)
        assertContentEquals(before, Files.readAllBytes(target))

        Files.writeString(target, "not a document")
        createNewDeck(NewDeckChoice(root, "Talk.ciacola"), dialogConfirms = true)
        assertEquals("Talk", decode(target).document.title)
        assertEquals(listOf("Talk.ciacola"), filesIn(root))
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
