package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/**
 * Verifies that [ReviewCommentStore] keeps `review-config.json` in the app config folder and
 * migrates the copy earlier releases kept in the deck's `.storyboard/` folder once.
 */
class ReviewConfigMigrationTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val root: Path = Files.createTempDirectory("ciacola-review-config-migration-")
    private val storyboardDir: Path = root.resolve("workspace/.storyboard")
    private val appPaths = CiacolaAppPaths.resolve(
        property = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to root.resolve("home").toString())::get,
        env = { null },
        hostOs = CiacolaAppPaths.HostOs.MacOs,
    )
    private val configFile: Path = appPaths.storyboardStateDir(storyboardDir).resolve(ReviewCommentStore.CONFIG_FILE_NAME)
    private val legacyFile: Path = storyboardDir.resolve(ReviewCommentStore.CONFIG_FILE_NAME)

    private fun <T> withStore(block: suspend (ReviewCommentStore) -> T): T = runBlocking {
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = configFile,
        )
        try {
            store.awaitReady()
            block(store)
        } finally {
            store.closeAndAwait()
        }
    }

    private fun writeLegacy(text: String) {
        Files.createDirectories(storyboardDir)
        legacyFile.writeText(text)
    }

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    @Test
    fun `default config file lives in the test app config folder, not in the workspace`() {
        val store = ReviewCommentStore(storyboardDir = storyboardDir, workspaceRoot = root, useWatchService = false)
        try {
            val configured = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
            assertTrue(!configured.isNullOrBlank(), "Tests must run with -D${CiacolaAppPaths.HOME_DIR_PROPERTY}")
            val home = Path.of(configured).toAbsolutePath().normalize()
            assertTrue(store.configFile.startsWith(home), "Config ${store.configFile} must stay under $home")
            assertEquals(CiacolaAppPaths.current().storyboardStateDir(storyboardDir).resolve("review-config.json"), store.configFile)
            assertEquals(legacyFile, store.legacyConfigFile)
        } finally {
            runBlocking { store.closeAndAwait() }
        }
    }

    @Test
    fun `saving writes the new location only`() {
        withStore { store ->
            store.saveConfig(ReviewConfig(conversationId = "conv-new"))
            store.awaitIdle()
        }
        assertEquals("conv-new", json.decodeFromString<ReviewConfig>(configFile.readText()).conversationId)
        assertFalse(Files.exists(legacyFile), "No legacy file may be created")
    }

    @Test
    fun `new location wins over the legacy file`() {
        writeLegacy("""{"conversationId":"conv-old"}""")
        Files.createDirectories(configFile.parent)
        configFile.writeText("""{"conversationId":"conv-new"}""")

        assertEquals("conv-new", withStore { it.config.conversationId })
        assertEquals("""{"conversationId":"conv-old"}""", legacyFile.readText())
    }

    @Test
    fun `legacy config is migrated once and left in place`() {
        val legacyText = """{"conversationId":"conv-old","gradleTaskHint":":deck:custom"}"""
        writeLegacy(legacyText)

        val loaded = withStore { it.config }
        assertEquals("conv-old", loaded.conversationId)
        assertEquals(":deck:custom", loaded.gradleTaskHint)
        assertEquals(legacyText, configFile.readText(), "The first read copies the legacy file")
        assertEquals(legacyText, legacyFile.readText(), "The legacy file must stay as it was")

        withStore { store ->
            store.saveConfig(ReviewConfig(conversationId = "conv-next"))
            store.awaitIdle()
        }
        legacyFile.writeText("""{"conversationId":"conv-stale"}""")
        assertEquals("conv-next", withStore { it.config.conversationId })
        assertEquals("""{"conversationId":"conv-stale"}""", legacyFile.readText())
    }

    @Test
    fun `unreadable legacy config gives defaults, as before, and is not copied`() {
        writeLegacy("{ not json")

        assertEquals(ReviewConfig(), withStore { it.config })
        assertFalse(Files.exists(configFile), "An unreadable legacy file must not be copied")
        assertEquals("{ not json", legacyFile.readText(), "The legacy file must stay as it was")
    }

    @Test
    fun `settings that cannot be read are kept when the next change replaces them`() {
        val damaged = listOf("""{"conversationId":"conv-first" """, """{"conversationId":"conv-second" """)
        Files.createDirectories(configFile.parent)
        for (text in damaged) {
            configFile.writeText(text)
            withStore { store ->
                store.saveConfig(ReviewConfig(conversationId = "conv-new"))
                store.awaitIdle()
            }
            assertEquals("conv-new", json.decodeFromString<ReviewConfig>(configFile.readText()).conversationId)
        }

        assertEquals(damaged[0], configFile.resolveSibling("review-config.corrupt.json").readText())
        assertEquals(damaged[1], configFile.resolveSibling("review-config.corrupt-2.json").readText())
    }
}
