package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Guards the app log against deck content: a deck load, edits, a save, an external reload and an
 * invalid external change, all logged at TRACE, must never write slide text or speaker notes.
 */
class AppLogPrivacyTest {
    private val tempDir: Path = Files.createTempDirectory("ciacola-app-log-privacy-test")

    @AfterTest
    fun restoreFallbackConfiguration() {
        CiacolaLogging.resetToFallback()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `deck load, edit, save and reload never log slide text or notes`() {
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tempDir.resolve("logs").toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tempDir.resolve("user-home"),
        )
        // The most verbose level, through the same property a user would set.
        val previousLevel = System.setProperty(CiacolaLogging.LEVEL_PROPERTY, "TRACE")
        val logFile = try {
            assertNotNull(CiacolaLogging.install(appPaths, console = false))
        } finally {
            if (previousLevel == null) {
                System.clearProperty(CiacolaLogging.LEVEL_PROPERTY)
            } else {
                System.setProperty(CiacolaLogging.LEVEL_PROPERTY, previousLevel)
            }
        }

        val entry = DeckCatalog.foundation
        val decksDir = Files.createDirectories(tempDir.resolve("decks"))
        val deckFile = decksDir.resolve("${entry.id}.deck.json")
        val bytes = assertNotNull(javaClass.classLoader.getResourceAsStream(entry.resourcePath)).use { it.readBytes() }
        deckFile.writeBytes(bytes)
        val deckText = proseStrings(Json.parseToJsonElement(bytes.decodeToString()))
        assertTrue(deckText.size > 10, "the sample deck has slide text to look for: $deckText")

        val session = runBlocking {
            preOpenDeckSession(entry, tempDir.resolve("recovery"), loadToken = 0, decksDirProperty = decksDir.toString())
        }
        val sync = assertNotNull(session.fileSync)
        try {
            assertTrue(session.store.edit { it.withFirstSlide(EDITED_TITLE, EDITED_NOTES) }, "the edit applies")
            // Two slides with one id do not load, so Studio refuses this edit and logs it.
            assertFalse(session.store.edit { it.copy(slides = it.slides + it.slides.first()) }, "the edit is refused")
            runBlocking { sync.flushNow() }

            val external = session.store.document.withFirstSlide(EXTERNAL_TITLE, EXTERNAL_NOTES)
            writeAtomically(deckFile, CanonicalJson.print(external))
            runBlocking { sync.pollExternalChangesNow() }
            writeAtomically(deckFile, """{"id": "${entry.id}", "title": "$INVALID_TEXT", "slides": [""")
            runBlocking { sync.pollExternalChangesNow() }
        } finally {
            sync.close()
        }
        CiacolaLogging.shutdown()

        val log = logFile.readText()
        assertTrue("Loaded deck ${entry.id}" in log, log)
        assertTrue("Saved deck ${entry.id}" in log, log)
        assertTrue("Reloaded deck ${entry.id}" in log, log)
        assertTrue("is invalid" in log, log)
        assertTrue("refused an edit" in log, log)
        val markers = listOf(EDITED_TITLE, EDITED_NOTES, EXTERNAL_TITLE, EXTERNAL_NOTES, INVALID_TEXT)
        for (text in markers + deckText) {
            assertFalse(text in log, "the app log contains deck text \"$text\":\n$log")
        }
    }

    private fun DeckDocument.withFirstSlide(title: String, notes: String): DeckDocument {
        val first = slides.first()
        val beats = listOf(first.beats.firstOrNull()?.copy(notes = notes) ?: BeatSpec(notes = notes)) + first.beats.drop(1)
        return copy(slides = listOf(first.copy(title = title, beats = beats)) + slides.drop(1))
    }

    private fun writeAtomically(target: Path, text: String) {
        val tmp = target.resolveSibling(".ext-${System.nanoTime()}.tmp")
        Files.writeString(tmp, text)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Every string value in the deck that reads like prose (it has a space and a few words). */
    private fun proseStrings(element: JsonElement): Set<String> = when (element) {
        is JsonObject -> element.values.flatMapTo(mutableSetOf()) { proseStrings(it) }
        is JsonArray -> element.flatMapTo(mutableSetOf()) { proseStrings(it) }
        is JsonPrimitive -> if (element.isString && element.content.trim().let { it.length >= 12 && ' ' in it }) {
            setOf(element.content.trim())
        } else {
            emptySet()
        }
    }

    private companion object {
        const val EDITED_TITLE = "Privacy marker edited slide title"
        const val EDITED_NOTES = "Privacy marker edited speaker notes"
        const val EXTERNAL_TITLE = "Privacy marker external slide title"
        const val EXTERNAL_NOTES = "Privacy marker external speaker notes"
        const val INVALID_TEXT = "Privacy marker in an invalid file"
    }
}
