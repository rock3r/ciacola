package dev.sebastiano.ciacola.decks

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The format command rewrites a deck only while the file is still the one it read. */
@OptIn(ExperimentalPathApi::class)
class DeckCanonicalizerCliTest {
    private lateinit var root: Path
    private lateinit var decksDir: Path
    private lateinit var deckFile: Path
    private lateinit var canonicalBytes: ByteArray

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("format-decks-cli")
        decksDir = Files.createDirectories(root.resolve("decks"))
        deckFile = decksDir.resolve("foundation.deck.json")
        canonicalBytes = checkNotNull(javaClass.classLoader.getResourceAsStream("decks/foundation.deck.json")) {
            "The foundation deck is not on the test classpath"
        }.use { it.readBytes() }
        Files.write(deckFile, unformatted())
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    /** The same deck with extra blank lines at the end, so that the format command has to write it. */
    private fun unformatted(): ByteArray = canonicalBytes + "\n\n".toByteArray()

    private fun format(beforeWrite: (Path) -> Unit = {}): Int =
        DeckCanonicalizerCli.run(arrayOf("--dir=$decksDir"), beforeWrite)

    @Test
    fun formatsADeckThatIsNotCanonical() {
        assertEquals(0, format())
        assertContentEquals(canonicalBytes, Files.readAllBytes(deckFile))
        assertEquals(listOf(deckFile), decksDir.listDirectoryEntries(), "a temporary file was left behind")
    }

    @Test
    fun keepsASaveMadeWhileTheDeckWasBeingFormatted() {
        val newerSave = canonicalBytes + "\n\n\n\n".toByteArray()

        val exit = format(beforeWrite = { Files.write(it, newerSave) })

        assertEquals(1, exit)
        assertContentEquals(newerSave, Files.readAllBytes(deckFile), "the newer save was overwritten")
    }

    @Test
    fun formatsTheFileBehindASymbolicLinkAndKeepsTheLink() {
        val real = Files.createDirectories(root.resolve("real")).resolve("foundation.deck.json")
        Files.move(deckFile, real)
        Files.createSymbolicLink(deckFile, decksDir.relativize(real))

        assertEquals(0, format())

        assertTrue(Files.isSymbolicLink(deckFile), "the link was replaced with a regular file")
        assertContentEquals(canonicalBytes, Files.readAllBytes(real))
    }

    @Test
    fun keepsThePermissionsOfTheDeck() {
        if ("posix" !in deckFile.fileSystem.supportedFileAttributeViews()) return
        for (permissions in listOf("rw-r--r--", "rw-rw-r--", "rw-------")) {
            Files.write(deckFile, unformatted())
            Files.setPosixFilePermissions(deckFile, PosixFilePermissions.fromString(permissions))

            assertEquals(0, format())

            assertContentEquals(canonicalBytes, Files.readAllBytes(deckFile))
            assertEquals(permissions, PosixFilePermissions.toString(Files.getPosixFilePermissions(deckFile)))
        }
    }
}
