package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.STORYBOARD_STATE_DIR_NAME
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Verifies that [StudioSessionStore] keeps `session.json` in the app config folder and migrates
 * the `.storyboard/session.json` of earlier releases once, without touching the old file.
 */
class StudioSessionStoreMigrationTest {
    private val root: Path = Files.createTempDirectory("ciacola-session-migration-")
    private val appPaths = CiacolaAppPaths.resolve(
        property = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to root.resolve("home").toString())::get,
        env = { null },
        hostOs = CiacolaAppPaths.HostOs.MacOs,
    )
    private val storyboardDir: Path = root.resolve("workspace/.storyboard")
    private val legacyFile: Path = storyboardDir.resolve("session.json")
    private val newFile: Path = appPaths.storyboardStateDir(storyboardDir).resolve("session.json")

    private fun store() = StudioSessionStore(newFile, legacySessionFile = legacyFile)

    private fun writeLegacy(text: String) {
        Files.createDirectories(storyboardDir)
        Files.writeString(legacyFile, text, StandardCharsets.UTF_8)
    }

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    @Test
    fun `state dir lives under the app config folder, one per storyboard folder`() {
        val stateDir = appPaths.storyboardStateDir(storyboardDir)
        assertEquals(appPaths.configDir.resolve(STORYBOARD_STATE_DIR_NAME), stateDir.parent)
        assertTrue(stateDir.fileName.toString().startsWith("workspace-"), "Readable hint: $stateDir")
        assertEquals(stateDir, appPaths.storyboardStateDir(root.resolve("workspace/./.storyboard")))
        assertNotEquals(stateDir, appPaths.storyboardStateDir(root.resolve("other/.storyboard")))
        assertNotEquals(stateDir, appPaths.storyboardStateDir(storyboardDir.resolve("decks/talk")))
    }

    @Test
    fun `writes go to the new location only`() {
        store().update { it.copy(activeDeckId = "talk") }

        assertTrue(Files.isRegularFile(newFile))
        assertFalse(Files.exists(legacyFile), "No legacy file may be created")
        assertFalse(Files.exists(storyboardDir), "The workspace folder must stay untouched")
        assertEquals("talk", store().load().activeDeckId)
    }

    @Test
    fun `new location wins over the legacy file`() {
        writeLegacy("""{"activeDeckId":"old"}""")
        Files.createDirectories(newFile.parent)
        Files.writeString(newFile, """{"activeDeckId":"new"}""")

        assertEquals("new", store().load().activeDeckId)
        assertEquals("""{"activeDeckId":"old"}""", Files.readString(legacyFile))
    }

    @Test
    fun `legacy file is migrated once and left in place`() {
        val legacyText = """{"activeDeckId":"old","lastBeatByDeck":{"old":2}}"""
        writeLegacy(legacyText)
        assertTrue(store().hasSavedSession())

        val loaded = store().load()
        assertEquals("old", loaded.activeDeckId)
        assertEquals(mapOf("old" to 2), loaded.lastBeatByDeck)
        assertTrue(Files.isRegularFile(newFile), "The first read copies the legacy file")
        assertEquals(legacyText, Files.readString(legacyFile), "The legacy file must stay as it was")

        // Later changes go to the new file; a newer legacy file no longer counts.
        store().update { it.copy(activeDeckId = "next") }
        Files.writeString(legacyFile, """{"activeDeckId":"stale"}""")
        assertEquals("next", store().load().activeDeckId)
        assertEquals("""{"activeDeckId":"stale"}""", Files.readString(legacyFile))
    }

    @Test
    fun `unreadable legacy file gives defaults, as before, and is not copied`() {
        writeLegacy("{ not json")

        assertEquals(StudioSessionState(), store().load())
        assertFalse(Files.exists(newFile), "An unreadable legacy file must not be copied")

        store().update { it.copy(activeDeckId = "fresh") }
        assertEquals("fresh", store().load().activeDeckId)
        assertEquals("{ not json", Files.readString(legacyFile), "The legacy file must stay as it was")
    }

    @Test
    fun `no saved session without either file`() {
        assertFalse(store().hasSavedSession())
        assertEquals(StudioSessionState(), store().load())
        assertFalse(Files.exists(newFile))
    }

    @Test
    fun `a damaged session file is kept when the next change replaces it`() {
        val damaged = """{"activeDeckId":"talk","lastBeatByDeck":{"talk":"""
        Files.createDirectories(newFile.parent)
        Files.writeString(newFile, damaged)
        assertEquals(StudioSessionState(), store().load())

        store().update { it.copy(activeDeckId = "next") }

        assertEquals("next", store().load().activeDeckId)
        val copy = newFile.resolveSibling("session.corrupt.json")
        assertTrue(Files.isRegularFile(copy), "The damaged file must survive")
        assertEquals(damaged, Files.readString(copy))

        // A readable file is replaced without a new copy.
        store().update { it.copy(activeDeckId = "later") }
        assertEquals(damaged, Files.readString(copy))
    }
}
