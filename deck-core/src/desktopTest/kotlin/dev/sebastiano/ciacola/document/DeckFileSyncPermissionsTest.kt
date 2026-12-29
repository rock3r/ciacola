package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue

/** A save puts a new file in the place of the deck file. The new file keeps the access rights of the old one. */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncPermissionsTest {
    private val root: Path = Files.createTempDirectory("deck-permissions")
    private val target: Path = root.resolve("talk.deck.json")

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))

    private var permissions: String
        get() = PosixFilePermissions.toString(Files.getPosixFilePermissions(target))
        set(value) {
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString(value))
        }

    /** Opens the deck, calls [whileOpen], and then checks that two edits are saved and the rights stay [expected]. */
    private fun assertSavesKeep(expected: String, whileOpen: () -> Unit = {}) = runBlocking {
        val store = DeckDocumentStore()
        val sync = DeckFileSync(targetFile = target, recoveryRootDir = root.resolve("recovery"), store = store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            whileOpen()
            for (title in listOf("V2", "V3")) {
                assertTrue(store.edit { it.copy(title = title) })
                assertEquals(SyncState.Saved, sync.flushNow())
                assertEquals(CanonicalJson.print(deck(title)), Files.readString(target))
                assertEquals(expected, permissions, "the access rights after saving $title")
            }
        } finally {
            sync.close()
        }
    }

    private fun writeDeck() {
        assumeTrue("posix" in root.fileSystem.supportedFileAttributeViews())
        Files.writeString(target, CanonicalJson.print(deck("V1")))
    }

    @Test
    fun aPrivateDeckStaysPrivate() {
        writeDeck()
        permissions = "rw-------"
        assertSavesKeep("rw-------")
    }

    @Test
    fun aDeckThatAGroupCanEditStaysSo() {
        writeDeck()
        permissions = "rw-rw-r--"
        assertSavesKeep("rw-rw-r--")
    }

    @Test
    fun aDeckThatIsMadeReadOnlyWhileItIsOpenStaysReadOnly() {
        writeDeck()
        permissions = "rw-r--r--"
        assertSavesKeep("r--r--r--") { permissions = "r--r--r--" }
    }
}
