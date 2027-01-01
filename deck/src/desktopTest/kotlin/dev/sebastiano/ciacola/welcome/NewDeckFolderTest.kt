package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where the New Deck dialog starts. */
@OptIn(ExperimentalPathApi::class)
class NewDeckFolderTest {
    private val home: Path = Files.createTempDirectory("ciacola-home-").toRealPath()

    @AfterTest
    fun cleanUp() = home.deleteRecursively()

    private fun folder(name: String): Path = Files.createDirectories(home.resolve(name))

    private fun userDirs(text: String, config: Path = folder(".config")) {
        Files.writeString(config.resolve("user-dirs.dirs"), text)
    }

    private fun documents(hostOs: HostOs, env: Map<String, String> = emptyMap(), windowsDocuments: () -> Path = { error("not Windows") }) =
        documentsFolder(hostOs, home, env::get, windowsDocuments)

    @Test
    fun aNewDeckStartsBesideTheOpenOne() {
        val documents = folder("Documents")
        val talks = folder("talks")
        assertEquals(talks, newDeckFolder(talks.resolve("a.ciacola")) { documents }, "the deck itself can be gone")
        assertEquals(documents, newDeckFolder(openDeck = null) { documents }, "no deck, or an example")
        assertEquals(documents, newDeckFolder(home.resolve("gone/a.ciacola")) { documents }, "the folder is gone")
    }

    @Test
    fun withoutADocumentsFolderItIsTheHomeFolder() {
        for (hostOs in HostOs.entries) assertEquals(home, documents(hostOs, windowsDocuments = { throw IOException() }), "$hostOs")
        val documents = folder("Documents")
        for (hostOs in HostOs.entries) assertEquals(documents, documents(hostOs, windowsDocuments = { throw IOException() }), "$hostOs")
    }

    @Test
    fun windowsSaysWhereItsDocumentsAre() {
        folder("Documents")
        val moved = folder("OneDrive/Documents")
        assertEquals(moved, documents(HostOs.Windows) { moved })
    }

    @Test
    fun linuxNamesTheFolderInTheLanguageOfTheUser() {
        folder("Documents")
        val italian = folder("Documenti")
        userDirs("# XDG_DOCUMENTS_DIR=\"\$HOME/Documents\"\nXDG_MUSIC_DIR=\"\$HOME/Musica\"\nXDG_DOCUMENTS_DIR=\"\$HOME/Documenti\"\n")
        assertEquals(italian, documents(HostOs.Linux))

        val quoted = folder("my \"own\" files")
        userDirs("XDG_DOCUMENTS_DIR=\"${home.toString().replace("\\", "\\\\")}/my \\\"own\\\" files\"\n", config = folder("config"))
        assertEquals(quoted, documents(HostOs.Linux, mapOf("XDG_CONFIG_HOME" to home.resolve("config").toString())))

        userDirs("XDG_DOCUMENTS_DIR=\"\$HOME/\"\n")
        assertEquals(home, documents(HostOs.Linux), "a folder that the user turned off")
    }

    @Test
    fun theRealFolderIsThere() {
        assertTrue(Files.isDirectory(documentsFolder()))
    }
}
