package dev.sebastiano.ciacola.document

import com.sun.nio.file.ExtendedOpenOption
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/** The real calls of Windows. [WindowsAtomicFileOpsTest] has every error and every stop, on any system. */
@OptIn(ExperimentalPathApi::class)
class WindowsSaveTest {
    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        assumeTrue("needs Windows", System.getProperty("os.name").orEmpty().startsWith("Windows"))
        root = Files.createTempDirectory("windows-save").toRealPath()
    }

    @AfterTest
    fun tearDown() {
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun swapIn(folder: Path, name: String = "talk.deck.json") {
        val new = Files.writeString(folder.resolve("save.tmp"), "new")
        val target = Files.writeString(folder.resolve(name), "old")
        assertEquals(AtomicExchangeResult.Success, NativeAtomicFileOps.exchange(new, target))
        assertEquals("new", Files.readString(target))
        assertEquals("old", Files.readString(new))
        assertEquals(setOf(new, target), Files.list(folder).use { it.toList() }.toSet())
    }

    @Test
    fun theRealCallsLoadAndTheDiskIsSupported() {
        assertNotNull(Kernel32FileCalls.createOrNull())
        assertEquals(AtomicExchangeResult.Success, NativeAtomicFileOps.probeExchangeSupport(root))
        assertEquals(emptyList(), Files.list(root).use { it.toList() })
    }

    @Test
    fun twoFilesChangePlaces() = swapIn(root)

    @Test
    fun aNameWithOtherLettersWorks() =
        swapIn(Files.createDirectory(root.resolve("\u30d7\u30ec\u30bc\u30f3")), "\u041b\u0435\u043a\u0446\u0438\u044f \u4f60\u597d \ud83c\udfa4.deck.json")

    @Test
    fun aPathOfMoreThan260CharactersWorks() {
        val folder = Files.createDirectories((1..6).fold(root) { path, _ -> path.resolve("a".repeat(60)) })
        assertTrue(folder.toString().length > 260)
        swapIn(folder)
        NativeAtomicFileOps.moveToNewFile(folder.resolve("save.tmp"), folder.resolve("moved"))
        assertEquals("old", Files.readString(folder.resolve("moved")))
    }

    @Test
    fun aMoveToANewFileNeverReplaces() {
        val from = Files.writeString(root.resolve("from"), "new")
        val to = Files.writeString(root.resolve("to"), "old")
        assertFailsWith<FileAlreadyExistsException> { NativeAtomicFileOps.moveToNewFile(from, to) }
        assertEquals("old", Files.readString(to))
        NativeAtomicFileOps.moveToNewFile(from, root.resolve("free"))
        assertEquals("new", Files.readString(root.resolve("free")))
    }

    @Test
    fun aFileThatAnotherProgramReadsCanBeReplacedWhenItAllowsThat() {
        val new = Files.writeString(root.resolve("save.tmp"), "new")
        val target = Files.writeString(root.resolve("talk.deck.json"), "old")
        FileChannel.open(target, StandardOpenOption.READ).use {
            assertEquals(AtomicExchangeResult.Success, NativeAtomicFileOps.exchange(new, target))
        }
        assertEquals("new", Files.readString(target))
    }

    @Test
    fun aFileThatAnotherProgramHoldsStaysAndTheSaveWorksLater() {
        val new = Files.writeString(root.resolve("save.tmp"), "new")
        val target = Files.writeString(root.resolve("talk.deck.json"), "old")
        FileChannel.open(target, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE).use {
            assertIs<AtomicExchangeResult.Failed>(NativeAtomicFileOps.exchange(new, target))
            assertEquals("old", Files.readString(target))
            assertEquals("new", Files.readString(new))
        }
        assertEquals(AtomicExchangeResult.Success, NativeAtomicFileOps.exchange(new, target))
    }

    @Test
    fun aReadOnlyFileIsNotReplaced() {
        val new = Files.writeString(root.resolve("save.tmp"), "new")
        val target = Files.writeString(root.resolve("talk.deck.json"), "old")
        Files.setAttribute(target, "dos:readonly", true)
        try {
            assertIs<AtomicExchangeResult.Failed>(NativeAtomicFileOps.exchange(new, target))
            assertEquals("old", Files.readString(target))
        } finally {
            Files.setAttribute(target, "dos:readonly", false)
        }
    }

    @Test
    fun aFileKeepsItsIdWhenItMovesAndANewFileHasAnotherOne() {
        val file = Files.writeString(root.resolve("talk"), "same")
        val id = assertNotNull(TargetStat.readOrNull(file)?.fileKey)
        assertEquals(id, TargetStat.readOrNull(file)?.fileKey)
        val moved = Files.move(file, root.resolve("moved"))
        Files.writeString(file, "same")
        assertEquals(id, TargetStat.readOrNull(moved)?.fileKey)
        assertNotEquals(id, assertNotNull(TargetStat.readOrNull(file)?.fileKey))
    }

    @Test
    fun aLockFileOfAnotherStudioIsNotOurLock() {
        val file = root.resolve("lock")
        SyncDirectoryLock(root, root, root.resolve("quarantine"), file, NativeAtomicFileOps).use { lock ->
            assertTrue(lock.ensureDirectoriesAndAcquire())
            assertTrue(lock.isHeld())
            // Java opens a file so that others can rename it.
            Files.move(file, root.resolve("old-lock"))
            Files.createFile(file)
            assertFalse(lock.isHeld())
        }
    }

    @Test
    fun aFileThatIsOpenCanBeDeletedOrReplaced() {
        val file = Files.writeString(root.resolve("journal"), "old")
        FileChannel.open(file, StandardOpenOption.READ).use { NativeAtomicFileOps.deleteIfExists(file) }
        assertFalse(Files.exists(file))
        val from = Files.writeString(root.resolve("from"), "new")
        FileChannel.open(from, StandardOpenOption.READ).use { NativeAtomicFileOps.atomicMove(from, file) }
        assertEquals("new", Files.readString(file))
    }

    private fun textOf(title: String): String = CanonicalJson.print(
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec())))),
    )

    /** Opens the deck, saves [title], and closes it. Returns the title that it had. */
    private fun editAndSave(file: Path, title: String): String = runBlocking {
        val store = DeckDocumentStore()
        DeckFileSync(file, root.resolve("recovery"), store).use { sync ->
            assertEquals(DeckLoadState.Loaded, sync.open())
            assertEquals(SyncState.Saved, store.sync, "the deck is not read-only")
            val before = store.document.title
            assertTrue(store.edit { it.copy(title = title) })
            assertEquals(SyncState.Saved, sync.flushNow())
            before
        }
    }

    @Test
    fun aDeckFileIsEditedSavedAndOpenedAgain() {
        val file = Files.writeString(root.resolve("talk.deck.json"), textOf("Base"))
        assertEquals("Base", editAndSave(file, "First edit"))
        assertEquals("First edit", editAndSave(file, "Second edit"))
        assertEquals(textOf("Second edit"), Files.readString(file))
    }

    @Test
    fun aDocumentIsEditedSavedAndOpenedAgain() {
        val document = root.resolve("My talk.ciacola")
        val entry = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, textOf("Base").toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(entry))
        for ((before, title) in listOf("Base" to "First edit", "First edit" to "The second edit")) {
            val opening = openCiacolaDocument(document, root.resolve("data"), root.resolve("recovery"), hasUnsavedEdits = { false })
            assertIs<CiacolaDocumentOpening.Editable>(opening).sync.use { sync ->
                assertEquals(before, editAndSave(sync.deckFile, title))
                assertEquals(CloseFlushResult.Clean, runBlocking { sync.writeBackNow() })
            }
        }
        val saved = CiacolaDocumentReader.open(document).use { it.readDeck().decodeToString() }
        assertEquals(textOf("The second edit"), saved)
    }
}
