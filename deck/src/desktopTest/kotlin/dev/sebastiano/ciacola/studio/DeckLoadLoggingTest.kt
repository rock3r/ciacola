package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readLines
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A deck load writes exactly one INFO line to the app log, with the deck id and slide count. */
class DeckLoadLoggingTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-deck-load-logging-test")

    @AfterTest
    fun restoreFallbackConfiguration() {
        CiacolaLogging.resetToFallback()
        tempDir.toFile().deleteRecursively()
    }

    private fun installLog(): Path {
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tempDir.resolve("logs").toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tempDir.resolve("user-home"),
        )
        return assertNotNull(CiacolaLogging.install(appPaths, console = false))
    }

    private fun deckLines(logFile: Path): List<String> =
        logFile.readLines().filter { "dev.sebastiano.ciacola.Deck " in it }

    @Test
    fun `loading a bundled deck writes one INFO line`() {
        val logFile = installLog()
        val entry = DeckCatalog.foundation

        val session = runBlocking {
            preOpenDeckSession(entry, tempDir.resolve("recovery"), loadToken = 0, decksDirProperty = null)
        }
        CiacolaLogging.shutdown()

        val lines = deckLines(logFile)
        assertEquals(1, lines.size, lines.joinToString("\n"))
        val line = lines.single()
        val slideCount = session.store.committedDocument.slides.size
        assertTrue(" INFO " in line, line)
        assertTrue("Loaded deck ${entry.id} ($slideCount slides, read-only)" in line, line)
        assertTrue("resource:" in line, line)
    }

    @Test
    fun `loading a deck file writes one INFO line and no slide text`() {
        val logFile = installLog()
        val entry = DeckCatalog.foundation
        val decksDir = Files.createDirectories(tempDir.resolve("decks"))
        val bytes = assertNotNull(javaClass.classLoader.getResourceAsStream(entry.resourcePath)).use { it.readBytes() }
        decksDir.resolve("${entry.id}.deck.json").writeBytes(bytes)

        val session = runBlocking {
            preOpenDeckSession(entry, tempDir.resolve("recovery"), loadToken = 0, decksDirProperty = decksDir.toString())
        }
        session.fileSync?.close()
        CiacolaLogging.shutdown()

        val lines = deckLines(logFile)
        assertEquals(1, lines.size, lines.joinToString("\n"))
        val line = lines.single()
        val slides = session.store.committedDocument.slides
        assertTrue(" INFO " in line, line)
        assertTrue("Loaded deck ${entry.id} (${slides.size} slides, writable)" in line, line)
        val titles = slides.mapNotNull { it.title?.trim()?.takeIf { title -> title.length > 3 } }
        assertTrue(titles.none { it in line }, line)
    }
}
