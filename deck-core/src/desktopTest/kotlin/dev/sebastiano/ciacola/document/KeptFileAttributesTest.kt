package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/** A save puts a new file in the place of the old one. On macOS the new file keeps the Finder tags of the old one. */
@OptIn(ExperimentalPathApi::class)
class KeptFileAttributesTest {
    private val root: Path = Files.createTempDirectory("kept-attributes")

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun assumeMacOs() = assumeTrue("mac" in System.getProperty("os.name").lowercase())

    /** Runs the `xattr` tool of macOS, so the test does not read with the code that it checks. */
    private fun xattr(vararg arguments: String): String {
        val process = ProcessBuilder("/usr/bin/xattr", *arguments).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        assertEquals(0, process.waitFor(), output)
        return output
    }

    private fun tag(file: Path) {
        xattr("-w", TAGS, "Talks", file.toString())
        xattr("-w", COMMENT, "For December", file.toString())
    }

    private fun assertTagged(file: Path, message: String) {
        assertEquals("Talks", xattr("-p", TAGS, file.toString()), message)
        assertEquals("For December", xattr("-p", COMMENT, file.toString()), message)
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))

    /** Opens a deck file, calls [whileOpen], saves two edits, and calls [afterSave] after each one. */
    private fun saveTwice(whileOpen: (Path) -> Unit, afterSave: (Path, String) -> Unit) = runBlocking {
        val target = root.resolve("talk.deck.json")
        Files.writeString(target, CanonicalJson.print(deck("V1")))
        val store = DeckDocumentStore()
        val sync = DeckFileSync(targetFile = target, recoveryRootDir = root.resolve("recovery"), store = store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            whileOpen(target)
            for (title in listOf("V2", "V3")) {
                assertTrue(store.edit { it.copy(title = title) })
                assertEquals(SyncState.Saved, sync.flushNow())
                assertEquals(CanonicalJson.print(deck(title)), Files.readString(target))
                afterSave(target, title)
            }
        } finally {
            sync.close()
        }
    }

    @Test
    fun aDeckFileKeepsItsTags() {
        assumeMacOs()
        saveTwice(whileOpen = ::tag) { file, title -> assertTagged(file, "after saving $title") }
    }

    @Test
    fun aReadOnlyDeckFileKeepsItsTagsAndItsRights() {
        assumeMacOs()
        saveTwice(
            whileOpen = { file ->
                tag(file)
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r--r--"))
            },
        ) { file, title ->
            assertTagged(file, "after saving $title")
            assertEquals("r--r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        }
    }

    @Test
    fun aDeckFileWithoutTagsGetsNone() {
        assumeMacOs()
        saveTwice(whileOpen = {}) { file, _ -> assertFalse(TAGS in xattr(file.toString())) }
    }

    @Test
    fun aCiacolaDocumentKeepsItsTags() {
        assumeMacOs()
        val document = root.resolve("talk.ciacola")
        fun write(title: String) = CiacolaDocumentWriter().write(
            document,
            CiacolaDocumentManifest(),
            listOf(CiacolaDocumentEntry.ofBytes("deck.json", "{\"id\":\"$title\"}".encodeToByteArray())),
            overwrite = true,
        )
        write("one")
        tag(document)
        write("two")

        assertTagged(document, "after the second write")
        val content = CiacolaDocumentReader.open(document).use { reader -> reader.openEntry("deck.json").use { it.readBytes().decodeToString() } }
        assertEquals("{\"id\":\"two\"}", content)
    }

    /** Runs on every system: a copy that cannot work is left out, and the save goes on. */
    @Test
    fun aCopyThatCannotWorkDoesNotThrow() {
        val file = Files.writeString(root.resolve("one"), "content")
        val missing = root.resolve("missing")
        keepExtendedAttributes(from = missing, to = file)
        keepExtendedAttributes(from = file, to = missing)

        assertEquals("content", Files.readString(file))
        assertFalse(Files.exists(missing))
    }

    /** macOS refuses new attributes on a read-only file. Nothing is thrown, and the content stays. */
    @Test
    fun aRefusedAttributeDoesNotThrow() {
        assumeMacOs()
        val from = Files.writeString(root.resolve("from"), "old")
        tag(from)
        val to = Files.writeString(root.resolve("to"), "new")
        Files.setPosixFilePermissions(to, PosixFilePermissions.fromString("r--r--r--"))
        keepExtendedAttributes(from, to)

        assertEquals("new", Files.readString(to))
    }

    private companion object {
        const val TAGS = "com.apple.metadata:_kMDItemUserTags"
        const val COMMENT = "com.apple.metadata:kMDItemFinderComment"
    }
}
